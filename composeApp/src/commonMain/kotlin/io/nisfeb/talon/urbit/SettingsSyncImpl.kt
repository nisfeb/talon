package io.nisfeb.talon.urbit
import io.nisfeb.talon.ui.toJson
import io.nisfeb.talon.ai.profile
import io.nisfeb.talon.ai.switches
import io.nisfeb.talon.ai.withSwitches
import kotlin.concurrent.Volatile
import io.nisfeb.talon.util.nowMs

import io.nisfeb.talon.ai.AiSettings
import io.nisfeb.talon.ai.AiSettingsRepository
import io.nisfeb.talon.ai.McpHub
import io.nisfeb.talon.ai.McpSecretStore
import io.nisfeb.talon.ai.McpSecretStores
import io.nisfeb.talon.ai.McpSyncCodec
import io.nisfeb.talon.ai.applyMcpSyncSideEffects
import io.nisfeb.talon.ai.mergeRemoteMcpServers
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.BookmarkEntity
import io.nisfeb.talon.data.BookmarkFolderEntity
import io.nisfeb.talon.data.BookmarkFolderMemberEntity
import io.nisfeb.talon.data.FolderEntity
import io.nisfeb.talon.data.FolderMemberEntity
import io.nisfeb.talon.data.GroupOrderEntity
import io.nisfeb.talon.data.MarkDao
import io.nisfeb.talon.data.MarkEntity
import io.nisfeb.talon.data.NotifyPreferenceEntity
import io.nisfeb.talon.data.RailItemPrefEntity
import io.nisfeb.talon.data.SettingsOutboxEntity
import io.nisfeb.talon.util.runSuspendCatching
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import io.nisfeb.talon.ui.RailItem
import io.nisfeb.talon.ui.railItemOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Mirrors local UI-state (pins, group order, folders, notify prefs)
 * to the user's %settings agent on the ship. Source of truth is the
 * ship — on login we scry and replace Room with whatever %settings
 * holds, then pokes flow both ways: local change → poke, remote
 * change → subscription event → Room write. A local change the ship
 * has not taken yet is kept (the settings outbox), held over the
 * ship's word, and sent again at the next connect.
 *
 * All per-row values are small JSON blobs; we never store message
 * content here.
 */
class SettingsSyncImpl(
    private val db: AppDatabase,
    private val aiSettings: AiSettingsRepository,
    /** Re-arm the loop alarm after a remote-applied loop change (enabled/
     *  interval can shift the next-fire time). commonMain can't reach the
     *  Android Loops facade, so the host injects this. No-op on desktop /
     *  tests (the while-open ticker re-reads loops every tick). */
    private val rearmLoops: () -> Unit = {},
    private val mcpSecretStore: () -> McpSecretStore = { McpSecretStores.default },
) : SettingsSync {

    companion object {
        private const val TAG = "SettingsSync"

        /**
         * Per-bucket recovery decision used by [bootstrap]. Returns
         * true when the ship's bucket is either missing entirely or
         * present but empty — i.e., when this device should seed the
         * bucket from its local state rather than treat the ship as
         * authoritative. `internal` so tests can pin the rc9 recovery
         * contract that fixed Android's silent-don't-sync AI bucket.
         */
        internal fun bucketIsMissingOrEmpty(bucket: JsonObject?): Boolean =
            bucket == null || bucket.isEmpty()

        /**
         * Whether [bucket], a bucket as the ship holds it (null: none),
         * already has what the settings write [poke] makes of it: taken,
         * or made moot. A seen mark at or above the one written holds it,
         * as the mark only rises: sent, a stale one lowered it.
         */
        internal fun holds(bucket: JsonObject?, poke: JsonObject): Boolean {
            (poke["put-entry"] as? JsonObject)?.let { e ->
                val have = unwrap(bucket?.get(e["entry-key"].asStr() ?: return false)) ?: return false
                val want = unwrap(e["value"])
                if (e["bucket-key"].asStr() == BUCKET_STATUS_SEEN) {
                    val seen = (have as? JsonObject)?.get("ms").asLong() ?: return false
                    return seen >= ((want as? JsonObject)?.get("ms").asLong() ?: return true)
                }
                return have == want
            }
            (poke["del-entry"] as? JsonObject)?.let { e ->
                return bucket?.containsKey(e["entry-key"].asStr() ?: return false) != true
            }
            (poke["put-bucket"] as? JsonObject)?.let { e ->
                fun JsonObject?.values() = orEmpty().mapValues { unwrap(it.value) }
                return bucket.values() == (e["bucket"] as? JsonObject).values()
            }
            if (poke["del-bucket"] is JsonObject) return bucketIsMissingOrEmpty(bucket)
            return false
        }

        /**
         * %settings stores each entry's value as a cord; Tlon wraps
         * structured values as JSON strings. Un-stringify so downstream
         * handlers can use the normal `asJsonObject` path. Falls through
         * for non-string values in case some ship version still serves
         * raw JSON.
         */
        private fun unwrap(v: JsonElement?): JsonElement? {
            if (v == null) return null
            if (v is JsonPrimitive && v.isString) {
                return runCatching { Json.parseToJsonElement(v.content) }.getOrNull()
                    ?: v
            }
            return v
        }

        const val DESK = "talon"
        const val BUCKET_GROUP_ORDERS = "group-orders"
        const val BUCKET_FOLDERS = "folders"
        const val BUCKET_FOLDER_MEMBERS = "folder-members"
        const val BUCKET_NOTIFY_PREFS = "notify-prefs"
        /**
         * Legacy v1 rail-items bucket where absence meant `visible = true` and
         * showing an item sent `del-entry`. Read once during bootstrap migration
         * when [BUCKET_RAIL_ITEMS] is absent; live legacy events on this bucket
         * never modify v2 state.
         */
        const val BUCKET_RAIL_ITEMS_LEGACY = "rail-items"
        /**
         * Versioned v2 rail-items bucket where absence means [RailItem.defaultVisible]
         * and entries carry `schemaVersion = 2`. Separate from [BUCKET_RAIL_ITEMS_LEGACY]
         * so a legacy client's `del-entry` ("show this") on `rail-items` can never
         * hide items on v2 clients.
         */
        const val BUCKET_RAIL_ITEMS = "rail-items-v2"
        internal const val RAIL_ITEMS_SCHEMA_ENTRY = "_schema"
        internal const val RAIL_ITEMS_SCHEMA = 2

        /**
         * Convert a legacy v1 `rail-items` bucket (where absence meant visible = true)
         * into sparse v2 [RailItemPrefEntity] rows (where absence means [RailItem.defaultVisible]).
         */
        internal fun migratedRailRowsFromLegacyBucket(legacy: Map<String, JsonObject>): List<RailItemPrefEntity> {
            val hidden = legacy.mapNotNull { (key, obj) ->
                val item = railItemOrNull(key) ?: return@mapNotNull null
                if (obj["visible"].asBool() == false) item else null
            }.toSet()
            return RailItem.entries.mapNotNull { item ->
                if (item == RailItem.Chats) return@mapNotNull null
                val wasVisible = item !in hidden
                if (wasVisible == item.defaultVisible) null
                else RailItemPrefEntity(item.name, visible = wasVisible)
            }
        }

        /**
         * Convert pre-migration local [RailItemPrefEntity] rows (where absence meant
         * visible = true) into sparse v2 rows (where absence means [RailItem.defaultVisible]).
         */
        internal fun migratedRailRowsFromLocal(local: List<RailItemPrefEntity>): List<RailItemPrefEntity> {
            val byItem = local.mapNotNull { row ->
                val item = railItemOrNull(row.itemName) ?: return@mapNotNull null
                item to row.visible
            }.toMap()
            return RailItem.entries.mapNotNull { item ->
                if (item == RailItem.Chats) return@mapNotNull null
                val wasVisible = byItem[item] ?: true
                if (wasVisible == item.defaultVisible) null
                else RailItemPrefEntity(item.name, visible = wasVisible)
            }
        }

        private fun railItemEntry(visible: Boolean): JsonObject = buildJsonObject {
            put("schemaVersion", RAIL_ITEMS_SCHEMA)
            put("visible", visible)
        }

        private fun railItemsSchemaMarker(): JsonObject = buildJsonObject {
            put("schemaVersion", RAIL_ITEMS_SCHEMA)
        }
        const val BUCKET_BOOKMARKS = "bookmarks"
        const val BUCKET_BOOKMARK_FOLDERS = "bookmark-folders"
        const val BUCKET_BOOKMARK_FOLDER_MEMBERS = "bookmark-folder-members"
        const val BUCKET_STICKER_PACKS = "sticker-packs"
        const val BUCKET_AI_SETTINGS = "ai-settings"
        const val BUCKET_STATUS_SEEN = "status-seen"
        // Cross-device UI preferences that don't warrant a Room table.
        // One entry per pref.
        const val BUCKET_UI_PREFS = "ui-prefs"
        // Retired: it gated word names for every ship, which is no
        // longer a question anyone is asked. Still named here so a
        // peer that has not upgraded cannot have its stale value
        // applied to something it never meant.
        const val ENTRY_MNEMONYM_NAMES = "mnemonym-names"
        const val ENTRY_NON_COMET_NAMES = "non-comet-names"
        const val ENTRY_ALWAYS_PATP = "always-patp"
        // Per-ship 128-bit salt for deterministic S3 upload keys (lives in Room upload_salt).
        const val ENTRY_UPLOAD_SALT = "upload-salt"

        /** Entries this file applies by name; everything else in the
         *  bucket goes to the generic [applyUiPref]. */
        val HANDLED_UI_PREFS = setOf(
            ENTRY_MNEMONYM_NAMES, ENTRY_ALWAYS_PATP, ENTRY_NON_COMET_NAMES, ENTRY_UPLOAD_SALT,
        )
        // User-shaped UI preferences. Screen-shaped ones (density,
        // fontScale, chatPaneListFraction, activeRailTab) are absent on
        // purpose — see SettingsSync.attachUiSettings.
        const val ENTRY_GROUP_CHANNEL_ORDER = "group-channel-order"
        const val ENTRY_FOLDER_ITEM_ORDER = "folder-item-order"
        const val ENTRY_RAIL_ITEM_ORDER = "rail-item-order"
        // The phone's bottom tabs, once the owner has chosen them.
        const val ENTRY_BAR_TABS = "bar-tabs"
        const val ENTRY_SMART_SEARCH = "smart-search-preferred"
        const val ENTRY_POWER_FEATURES = "power-features"
        const val ENTRY_HIDE_COMPOSER_BUTTONS = "hide-composer-buttons"
        const val ENTRY_CHAT_BUBBLES = "chat-bubbles"
        // Who can reach the owner and when: who can message, favourites,
        // quiet hours (io.nisfeb.talon.ui.ReachSettings). The relay reads
        // it too, to hold an iPhone's pushes in quiet hours.
        const val ENTRY_REACH = "reach"
        const val ENTRY_ACCENT = "accent"
        const val ENTRY_THEMES = "themes"
        // Installed fonts and the chosen family; the files themselves
        // live on the ship's grubbery (see FontRepo). Text size stays
        // per device, like density.
        const val ENTRY_FONTS = "fonts"
        // Non-secret external MCP server list & URLs (schemaVersion: 1); credentials
        // stay in McpSecretStore, trustPolicy/approvedSurfaces stay device-local,
        // and Desktop stdio + localOnly ("Don't sync") servers never travel.
        const val ENTRY_MCP_SERVERS = "mcp-servers"
        // Assistant history (Stage 2). Conversation metadata + append-only
        // turns, keyed by global id; embeddings stay device-local.
        const val BUCKET_ASSISTANT_CONVERSATIONS = "assistant-conversations"
        const val BUCKET_ASSISTANT_TURNS = "assistant-turns"
        // Loop definitions, keyed by gid. lastRunAt + run history are
        // device-local and never sync — only the definition travels.
        const val BUCKET_LOOPS = "loops"
        // Cross-device leases, keyed by loop gid or by the job's own key
        // (orrery-brief): { holder: <deviceId>, claimedAt: <ms> }. Pure coordination state,
        // not a user pref — it rides the desk scry but no applyBucket /
        // applyEntry branch maps it, so it never touches Room. See claim().
        const val BUCKET_AUTOMATION_CLAIMS = "automation-claims"
        // How long to let concurrent claims settle on the ship before
        // deciding the winner. Load-bearing: too short and two devices can
        // both read themselves as holder and double-fire.
        // ponytail: last-write-wins + settle. If it ever double-fires,
        // upgrade to per-device claim sub-keys (<gid>~<deviceId>, lowest id
        // wins) — deterministic, no settle window.
        /** Buckets whose apply path writes Room tables. [bootstrap]
         *  ship-wins applies these, and the recovery pass below re-seeds
         *  the ones the ship is missing; ai-settings / ui-prefs /
         *  status-seen / assistant / loops apply (and recover) on
         *  their own paths. */
        val ROOM_BACKED_BUCKETS = setOf(
            BUCKET_GROUP_ORDERS, BUCKET_FOLDERS, BUCKET_FOLDER_MEMBERS,
            BUCKET_NOTIFY_PREFS, BUCKET_RAIL_ITEMS,
            BUCKET_BOOKMARKS, BUCKET_BOOKMARK_FOLDERS, BUCKET_BOOKMARK_FOLDER_MEMBERS,
            BUCKET_STICKER_PACKS,
        )

        /**
         * The entry a list bucket holds once a delete here left it empty
         * ([markIfEmptied]). No decoder reads it as a row, rc10's
         * included: each wants a numeric key, a `:` or `|` in it, or a
         * field this has none of. Never put in notify-prefs, which
         * trunk reads too (see [markIfEmptied]).
         */
        const val ENTRY_EMPTIED = "emptied"

        private const val CLAIM_SETTLE_MS = 3_000L
        // Single-entry bucket: the seen high-water mark is global to the
        // user, not per-anything, so one stable key holds it.
        private const val STATUS_SEEN_ENTRY = "me"
        private const val AI_ENTRY = "config"

        /**
         * Where builds before Armillary-only kept AI keys. Keys no longer
         * travel: this build reads nothing from it and takes it off the
         * ship when it finds it ([bootstrap]).
         */
        internal const val AI_KEYS_ENTRY = "credentials"

        // Wire schema version for the ai-settings entry. v1 (no
        // marker) is everything written before rc33 — treated as
        // legacy because the rc8-era Android push gap silently
        // seeded defaults to the ship that then overwrote post-rc30
        // local default-true values on every fresh install. v2
        // entries are explicit user writes from rc33+ and authoritative.
        private const val AI_SCHEMA_V2 = 2

        // v3: Armillary-only (docs/superpowers/specs/2026-10-16-armillary-only-design.md).
        // No keys or providers travel, and every switch defaults on, so
        // an entry before v3 says nothing about the switches: an older
        // build's "off" was mostly "no key yet". Its prompts still apply.
        private const val AI_SCHEMA = 3
    }

    @Volatile private var channel: UrbitChannel? = null
    @Volatile private var ui: io.nisfeb.talon.ui.UiSettings? = null
    /** Where a push that an arriving entry calls for runs, off the event stream: the shell's scope. */
    @Volatile private var pushScope: kotlinx.coroutines.CoroutineScope? = null
    // Bootstrap can beat the host's attachUiSettings call. Hold what
    // the ship said until there's somewhere to put it.
    @Volatile private var pendingUiPrefs: JsonObject? = null
    // The value each ui-prefs entry last took from the ship (an apply)
    // or sent to it (a push). The watch collectors compare every
    // emission against this to tell a user edit from our own apply
    // coming back through the StateFlow — a flag window used to do
    // that job, but the flag cleared synchronously while the emission
    // arrived a coroutine later, and the just-received remote value
    // bounced straight back to the ship as a fresh poke.
    private val lastSyncedUiPref = HashMap<String, JsonElement>()
    private val lastSyncedUiPrefLock = kotlinx.atomicfu.locks.SynchronizedObject()

    private fun lastSyncedUiPref(entry: String): JsonElement? =
        kotlinx.atomicfu.locks.synchronized(lastSyncedUiPrefLock) { lastSyncedUiPref[entry] }

    private fun noteSyncedUiPref(entry: String, value: JsonElement) =
        kotlinx.atomicfu.locks.synchronized(lastSyncedUiPrefLock) { lastSyncedUiPref[entry] = value }

    private val _statusesSeenMs = MutableStateFlow(0L)
    override val statusesSeenMs: StateFlow<Long> = _statusesSeenMs.asStateFlow()

    /** Monotonic merge: the seen marker is a high-water mark, so a stale
     *  remote value (or the "ship wins" bootstrap) can never move a
     *  device that's already viewed more recently backwards. */
    private fun bumpStatusesSeen(ms: Long) {
        if (ms > _statusesSeenMs.value) _statusesSeenMs.value = ms
    }

    override suspend fun pushStatusesSeen(ms: Long) {
        bumpStatusesSeen(ms)
        pokePutEntry(
            BUCKET_STATUS_SEEN,
            STATUS_SEEN_ENTRY,
            buildJsonObject { put("ms", ms) },
        )
    }

    override suspend fun pushNonCometNames(enabled: Boolean) {
        pokePutEntry(
            BUCKET_UI_PREFS,
            ENTRY_NON_COMET_NAMES,
            buildJsonObject { put("enabled", enabled) },
        )
    }

    override suspend fun pushAlwaysPatp(enabled: Boolean) {
        pokePutEntry(
            BUCKET_UI_PREFS,
            ENTRY_ALWAYS_PATP,
            buildJsonObject { put("enabled", enabled) },
        )
    }

    override fun attach(channel: UrbitChannel) {
        this.channel = channel
    }

    override fun attachUiSettings(
        settings: io.nisfeb.talon.ui.UiSettings,
        scope: kotlinx.coroutines.CoroutineScope,
    ) {
        if (ui != null) return
        ui = settings
        // The watchers' own job, so [detachUiSettings] ends them and
        // nothing else on the host's scope.
        val job = kotlinx.coroutines.SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job])
        watching = job
        @Suppress("NAME_SHADOWING")
        val scope = kotlinx.coroutines.CoroutineScope(scope.coroutineContext + job)
        pushScope = scope
        // Drain anything bootstrap parked before we had a store.
        pendingUiPrefs?.let { parked ->
            pendingUiPrefs = null
            parked.forEach { (key, v) ->
                if (key !in HANDLED_UI_PREFS) {
                    applyUiPref(key, unwrap(v))
                }
            }
        }
        // Watch each synced preference and push changes the user makes
        // here. drop(1) skips the current value — attaching is not an
        // edit — and the last-synced value keeps an incoming change
        // from echoing back out. Subscribed before this returns: started
        // later, a change made in between was the value skipped.
        fun <T> watch(flow: Flow<T>, entry: String, encode: (T) -> JsonElement) {
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                flow.drop(1).collect { v ->
                    val encoded = encode(v)
                    // Our own apply coming back through the StateFlow,
                    // or a duplicate of what we last pushed: not an edit.
                    if (lastSyncedUiPref(entry) == encoded) return@collect
                    // Mark synced only once the push lands. Marking first
                    // recorded a push that never happened on a slow ship, so
                    // a re-edit to the same value would not re-push and the
                    // next launch's "ship wins" bootstrap silently reverted
                    // the change. (A failed push still is not retried before
                    // the next edit — a pending-push queue would close that.)
                    runCatching { pokePutEntry(BUCKET_UI_PREFS, entry, encoded) }
                        .onSuccess { noteSyncedUiPref(entry, encoded) }
                }
            }
        }
        watch(settings.groupChannelOrder, ENTRY_GROUP_CHANNEL_ORDER) { str(it.name) }
        watch(settings.folderItemOrder, ENTRY_FOLDER_ITEM_ORDER) { str(it.name) }
        watch(settings.smartSearchPreferred, ENTRY_SMART_SEARCH) { bool(it) }
        watch(settings.powerFeaturesEnabled, ENTRY_POWER_FEATURES) { bool(it) }
        watch(settings.hideComposerButtons, ENTRY_HIDE_COMPOSER_BUTTONS) { bool(it) }
        watch(settings.chatBubbles, ENTRY_CHAT_BUBBLES) { bool(it) }
        watch(settings.reach, ENTRY_REACH, ::encodeReach)
        watch(settings.railItemOrder, ENTRY_RAIL_ITEM_ORDER, ::encodeRailItemOrder)
        watch(settings.barTabs, ENTRY_BAR_TABS) { encodeBarTabs(it.orEmpty()) }
        watch(settings.accentSettings, ENTRY_ACCENT, ::encodeAccent)
        watch(settings.themeSettings, ENTRY_THEMES, ::encodeThemes)
        watch(settings.fontSettings, ENTRY_FONTS, ::encodeFonts)
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            settings.mcpServers.drop(1).collect { servers ->
                val meta = settings.mcpSyncMetadata.value
                val encoded = encodeMcpServers(servers, meta)
                val prev = lastSyncedUiPref(ENTRY_MCP_SERVERS)
                if (prev == encoded) return@collect
                if (prev == null && !McpSyncCodec.hasAnySyncableContent(servers, meta)) return@collect
                runCatching { pokePutEntry(BUCKET_UI_PREFS, ENTRY_MCP_SERVERS, encoded) }
                    .onSuccess { noteSyncedUiPref(ENTRY_MCP_SERVERS, encoded) }
            }
        }
    }

    @Volatile private var watching: kotlinx.coroutines.Job? = null

    /**
     * Let go of the settings store: for a host whose store outlives this
     * sync, as Android's does a ship. It builds a sync for each ship it
     * moves to and keeps one store, on a scope that never ends. Left
     * attached, the old ship's sync went on hearing every change.
     */
    fun detachUiSettings() {
        watching?.cancel()
        watching = null
        pushScope = null
        ui = null
    }

    private fun encodeFonts(f: io.nisfeb.talon.ui.FontSettings): JsonElement = Json.parseToJsonElement(f.toJson())

    private fun encodeMcpServers(
        servers: List<io.nisfeb.talon.ai.McpServerConfig>,
        metadata: io.nisfeb.talon.ai.McpSyncMetadata = io.nisfeb.talon.ai.McpSyncMetadata.Empty,
    ): JsonElement = McpSyncCodec.encodePayload(servers, metadata)

    override suspend fun pushMcpServers() {
        val settings = ui ?: return
        val encoded = encodeMcpServers(settings.mcpServers.value, settings.mcpSyncMetadata.value)
        runCatching { pokePutEntry(BUCKET_UI_PREFS, ENTRY_MCP_SERVERS, encoded) }
            .onSuccess { noteSyncedUiPref(ENTRY_MCP_SERVERS, encoded) }
    }

    private fun encodeRailItemOrder(order: List<RailItem>): JsonElement =
        buildJsonObject {
            put("order", JsonArray(order.map { JsonPrimitive(it.name) }))
        }

    /** In one order, so the same choice is the same entry on every device. */
    private fun encodeBarTabs(tabs: Set<RailItem>): JsonElement = buildJsonObject {
        put("schemaVersion", 1)
        put("tabs", JsonArray(tabs.sorted().map { JsonPrimitive(it.name) }))
    }

    private fun encodeAccent(a: io.nisfeb.talon.ui.AccentSettings): JsonElement =
        buildJsonObject {
            a.enabled?.let { put("enabled", it) }
            put("mode", a.mode.name)
            a.customHex?.let { put("customHex", it) }
        }

    private fun encodeThemes(t: io.nisfeb.talon.ui.theme.ThemeSettings): JsonElement =
        Json.parseToJsonElement(t.toJson())

    private fun encodeReach(r: io.nisfeb.talon.ui.ReachSettings): JsonElement = Json.parseToJsonElement(r.toJson())

    private fun bool(v: Boolean): JsonElement = buildJsonObject { put("enabled", v) }
    private fun str(v: String): JsonElement = buildJsonObject { put("value", v) }

    /** Write a remote ui-prefs entry into the local store without
     *  bouncing it back out as a push: the watch collectors compare
     *  every emission against the value noted here. */
    private inline fun applyLocal(entry: String, value: JsonElement, block: () -> Unit) {
        noteSyncedUiPref(entry, value)
        block()
    }

    /** Apply one ui-prefs entry that lives in [io.nisfeb.talon.ui.UiSettings]. */
    private fun applyUiPref(entry: String, value: JsonElement?) {
        val settings = ui ?: run {
            // Live facts can beat attachUiSettings; park the single
            // entry the way applyBucket parks the whole bucket, or the
            // ship's word is lost. (Values park unwrapped — the drain's
            // unwrap leaves an already-decoded object untouched.)
            val parked = pendingUiPrefs ?: JsonObject(emptyMap())
            pendingUiPrefs = JsonObject(parked + (entry to (value ?: JsonNull)))
            return
        }
        val obj = value as? JsonObject ?: return
        // Noted as the watcher will encode what the store then holds,
        // not as it arrived: a rail order from a build with fewer items
        // came back completed, differed from the raw value, and was
        // pushed straight back — between an older and a newer build, a
        // loop, each dropping the other's items and re-sending.
        when (entry) {
            ENTRY_GROUP_CHANNEL_ORDER -> obj["value"].asStr()
                ?.let { runCatching { io.nisfeb.talon.ui.GroupChannelOrder.valueOf(it) }.getOrNull() }
                ?.let { applyLocal(entry, str(it.name)) { settings.setGroupChannelOrder(it) } }
            ENTRY_FOLDER_ITEM_ORDER -> obj["value"].asStr()
                ?.let { runCatching { io.nisfeb.talon.ui.FolderItemOrder.valueOf(it) }.getOrNull() }
                ?.let { applyLocal(entry, str(it.name)) { settings.setFolderItemOrder(it) } }
            ENTRY_SMART_SEARCH -> obj["enabled"].asBool()
                ?.let { applyLocal(entry, bool(it)) { settings.setSmartSearchPreferred(it) } }
            ENTRY_POWER_FEATURES -> obj["enabled"].asBool()
                ?.let { applyLocal(entry, bool(it)) { settings.setPowerFeaturesEnabled(it) } }
            ENTRY_HIDE_COMPOSER_BUTTONS -> obj["enabled"].asBool()
                ?.let { applyLocal(entry, bool(it)) { settings.setHideComposerButtons(it) } }
            ENTRY_CHAT_BUBBLES -> obj["enabled"].asBool()
                ?.let { applyLocal(entry, bool(it)) { settings.setChatBubbles(it) } }
            ENTRY_REACH -> io.nisfeb.talon.ui.reachFromJson(obj.toString())
                ?.let { r -> applyLocal(entry, encodeReach(r)) { settings.setReach(r) } }
            ENTRY_RAIL_ITEM_ORDER -> {
                val names = (obj["order"] as? JsonArray)?.mapNotNull { it.asStr() } ?: return
                val items = names.mapNotNull { n ->
                    runCatching { io.nisfeb.talon.ui.RailItem.valueOf(n) }.getOrNull()
                }
                if (items.isEmpty()) return
                val order = io.nisfeb.talon.ui.sanitizeRailItemOrder(items)
                applyLocal(entry, encodeRailItemOrder(order)) { settings.setRailItemOrder(order) }
            }
            ENTRY_BAR_TABS -> (obj["tabs"] as? JsonArray)
                ?.let { names -> io.nisfeb.talon.ui.barTabsOf(names.mapNotNull { it.asStr() }) }
                ?.let { applyLocal(entry, encodeBarTabs(it)) { settings.setBarTabs(it) } }
            ENTRY_ACCENT -> {
                val accent = io.nisfeb.talon.ui.AccentSettings(
                    enabled = obj["enabled"].asBool(),
                    mode = obj["mode"].asStr()
                        ?.let { m ->
                            runCatching { io.nisfeb.talon.ui.AccentMode.valueOf(m) }.getOrNull()
                        }
                        ?: io.nisfeb.talon.ui.AccentMode.Profile,
                    customHex = obj["customHex"].asStr(),
                )
                applyLocal(entry, encodeAccent(accent)) { settings.setAccentSettings(accent) }
            }
            // A theme from a writer that does not know the extras keeps
            // this device's: absent is not a choice to clear one.
            ENTRY_THEMES -> io.nisfeb.talon.ui.theme.ThemeSettings.fromJson(obj.toString())
                ?.keepingLocalExtras(settings.themeSettings.value)
                ?.let { themes -> applyLocal(entry, encodeThemes(themes)) { settings.setThemeSettings(themes) } }
            // Merged, never replaced: a list without a font this device has
            // does not take it off; only a removal it carries does. What
            // this device adds goes back up, so the ship holds the union.
            // The union is the same from either side, so this settles.
            ENTRY_FONTS -> io.nisfeb.talon.ui.FontSettings.fromJson(obj.toString())?.let { remote ->
                val merged = settings.fontSettings.value.mergedWith(remote)
                val encoded = encodeFonts(merged)
                applyLocal(entry, encoded) { settings.setFontSettings(merged) }
                if (merged != remote) pushScope?.launch { runCatching { pokePutEntry(BUCKET_UI_PREFS, entry, encoded) } }
            }
            // Per-id merge with updatedAt timestamps, tombstones, and raw-JSON
            // preservation for unknown/future entries. Trust policy, approved
            // surfaces, Desktop stdio, localOnly servers, and McpSecretStore
            // stay strictly device-local; deleted or origin-changed servers
            // clean up / drop their credentials.
            ENTRY_MCP_SERVERS -> McpSyncCodec.decodePayload(obj)?.let { remote ->
                val result = mergeRemoteMcpServers(
                    local = settings.mcpServers.value,
                    localMetadata = settings.mcpSyncMetadata.value,
                    remote = remote,
                )
                applyMcpSyncSideEffects(result, mcpSecretStore())
                val toEvict = result.deletedServerIds + result.originChangedServerIds
                if (toEvict.isNotEmpty()) {
                    pushScope?.launch { toEvict.forEach { McpHub.evict(it) } }
                }
                val encoded = encodeMcpServers(result.servers, result.metadata)
                applyLocal(entry, encoded) {
                    settings.setMcpServersAndSyncMetadata(result.servers, result.metadata)
                }
                if (result.shouldPushBack) {
                    pushScope?.launch { runCatching { pokePutEntry(BUCKET_UI_PREFS, entry, encoded) } }
                }
            }
        }
    }

    /**
     * On session start: scry `%settings /desk/<DESK>` for everything
     * we care about and overwrite local Room tables with whatever the
     * ship holds. Ship wins, except over a local edit the ship has not
     * taken yet: those are applied again on top ([reapplyPending]) and
     * sent ([resubscribe]). Subscribe afterward so live changes flow in.
     */
    override suspend fun bootstrap() {
        val ch = channel
        if (ch == null) {
            Log.w(TAG, "bootstrap skipped: channel not attached")
            return
        }
        // While the desk is read and applied, a write made here is kept,
        // not sent, and one the ship answers meanwhile stays kept ([taken]):
        // taken after the read but before the apply, it was applied away,
        // and no longer kept to apply again. Kept, it is applied again over
        // the desk and sent after, or dropped where the desk has it. A write
        // already on the wire is not waited out: to a silent ship, it held
        // every connect for its whole ack wait.
        holdingWrites = true
        val read = try { readDesk(ch) } finally { holdingWrites = false }
        if (!read) return
        // Subscribe for live updates from other devices.
        resubscribe()
        Log.i(TAG, "bootstrap done")
    }

    /** See [send]: true while [bootstrap] reads and applies the desk. */
    @Volatile private var holdingWrites = false

    /** [bootstrap]'s read and apply; false when the ship could not be read. */
    private suspend fun readDesk(ch: UrbitChannel): Boolean {
        Log.i(TAG, "bootstrap starting")
        val scried = runCatching { ch.scry("settings", "/desk/$DESK") }
        if (scried.isFailure) {
            // A ship we could not reach is not a ship with no settings:
            // seeding local state now would push this device's values
            // over whatever the ship and other devices hold. The next
            // connect runs bootstrap again.
            Log.w(TAG, "bootstrap scry failed; not seeding", scried.exceptionOrNull())
            return false
        }
        val body = scried.getOrNull() as? JsonObject

        // Ship returns { "desk": { <bucket>: { <entry>: <value> } } }
        // or the inner desk map directly. Handle both.
        val deskMap = (body?.get("desk") as? JsonObject) ?: body

        val bucketSummary = deskMap?.entries?.joinToString(",") { (k, v) ->
            val size = (v as? JsonObject)?.size ?: 0
            "$k=$size"
        } ?: "<no desk>"
        Log.i(TAG, "bootstrap scry returned buckets: $bucketSummary")

        val hasAnyBucket = deskMap != null && deskMap.keys.any {
            (deskMap[it] as? JsonObject)?.isNotEmpty() == true
        }

        if (!hasAnyBucket) {
            // Ship has nothing yet for this desk — upload local state
            // so this device's existing pins/folders/etc. survive and
            // become the starting point for cross-device sync.
            Log.i(TAG, "seeding %settings from local state")
            seedFromLocal()
            db.marks().put(MarkEntity(MarkDao.RAIL_DEFAULTS_MIGRATED, nowMs()))
        } else {
            val v2Rail = deskMap[BUCKET_RAIL_ITEMS] as? JsonObject
            val migratingRailFromLegacy = bucketIsMissingOrEmpty(v2Rail)
            // Ship has state: treat it as authoritative, replace local.
            // Only what the ship has. A missing or empty bucket means this
            // device's copy stands (see bucketIsMissingOrEmpty) and is
            // seeded below; applying it as empty first wiped the rows the
            // seed was about to send, so a bucket new to the ship erased
            // that data here.
            // The ship's bucket is authoritative on bootstrap; any prior
            // echo expectations from an earlier session no longer apply.
            clearSentFolderMemberEchoes()
            for (bucket in listOf(
                BUCKET_GROUP_ORDERS, BUCKET_FOLDERS, BUCKET_FOLDER_MEMBERS,
                BUCKET_NOTIFY_PREFS, BUCKET_RAIL_ITEMS, BUCKET_BOOKMARKS,
                BUCKET_BOOKMARK_FOLDERS, BUCKET_BOOKMARK_FOLDER_MEMBERS,
                BUCKET_STICKER_PACKS,
                // The switches and instructions follow the user; no key travels.
                BUCKET_AI_SETTINGS,
                // Pulled here too: a preference used to reach only a device
                // connected when it changed, and a fresh login kept its
                // local defaults.
                BUCKET_UI_PREFS,
                BUCKET_STATUS_SEEN,
                // Upserted, not replaced, so conversations made offline here
                // survive; conversations before turns, so turns resolve
                // their convGid (a stub is made either way).
                BUCKET_ASSISTANT_CONVERSATIONS, BUCKET_ASSISTANT_TURNS,
                // Upserted too, so loops made offline survive; lastRunAt is
                // kept per row.
                BUCKET_LOOPS,
            )) {
                val entries = deskMap[bucket] as? JsonObject
                if (!bucketIsMissingOrEmpty(entries)) applyBucket(bucket, entries)
            }
            if (migratingRailFromLegacy) {
                migrateRailItemsFromLegacy(deskMap[BUCKET_RAIL_ITEMS_LEGACY] as? JsonObject)
            } else {
                db.marks().put(MarkEntity(MarkDao.RAIL_DEFAULTS_MIGRATED, nowMs()))
            }
            // Before the orphan check, so a folder made here and not yet
            // sent still has its members. Mark BUCKET_RAIL_ITEMS reshaped
            // when we just migrated it locally so pending deletes aren't
            // dropped against the absent v2 bucket on the ship.
            val initialReshaped = if (migratingRailFromLegacy) setOf(BUCKET_RAIL_ITEMS) else emptySet()
            runCatching { reapplyPending(deskMap, initialReshaped) }.onFailure { Log.w(TAG, "unsent settings not applied again", it) }
            runCatching { dropOrphanedMembers() }.onFailure { Log.w(TAG, "orphaned folder members", it) }

            // Per-bucket recovery for the Room-backed buckets: any the
            // ship is missing (or holds empty) gets re-seeded from the
            // local tables. Buckets the ship holds were applied above
            // and stay ship-wins. The pushes are idempotent (put-entry
            // is upsert) and only fire on a gap, so we never overwrite
            // a peer device's good state with ours.
            for (bucket in ROOM_BACKED_BUCKETS) {
                if ((deskMap[bucket] as? JsonObject).isNullOrEmpty()) {
                    Log.i(TAG, "ship missing $bucket bucket — seeding from local")
                    runCatching { seedBucketFromLocal(bucket) }
                        .onFailure { Log.w(TAG, "$bucket seed push failed", it) }
                }
            }
            // ui-prefs isn't Room-backed (it lives in the UiSettings
            // flows + name-display singletons), so it recovers through
            // its own push rather than seedBucketFromLocal.
            if ((deskMap[BUCKET_UI_PREFS] as? JsonObject).isNullOrEmpty()) {
                Log.i(TAG, "ship missing ui-prefs bucket — seeding from local")
                runCatching { pushUiPrefsFromLocal() }
                    .onFailure { Log.w(TAG, "ui-prefs seed push failed", it) }
            } else {
                val uiBucket = deskMap[BUCKET_UI_PREFS] as? JsonObject
                if (uiBucket?.containsKey(ENTRY_FONTS) != true) {
                    // A list that never got up (its push went while the channel
                    // was down) was not sent again: the fonts' files sat on the
                    // ship and no other device offered them. The list merges,
                    // so this device's can always go up; one with none sends
                    // nothing.
                    ui?.fontSettings?.value?.takeIf { it.fonts.isNotEmpty() || it.removed.isNotEmpty() }?.let { f ->
                        val encoded = encodeFonts(f)
                        noteSyncedUiPref(ENTRY_FONTS, encoded)
                        runCatching { pokePutEntry(BUCKET_UI_PREFS, ENTRY_FONTS, encoded, keep = false) }
                    }
                }
                if (uiBucket?.containsKey(ENTRY_MCP_SERVERS) != true) {
                    ui?.let { settings ->
                        val local = settings.mcpServers.value
                        val meta = settings.mcpSyncMetadata.value
                        if (McpSyncCodec.hasAnySyncableContent(local, meta)) {
                            val encoded = encodeMcpServers(local, meta)
                            noteSyncedUiPref(ENTRY_MCP_SERVERS, encoded)
                            runCatching { pokePutEntry(BUCKET_UI_PREFS, ENTRY_MCP_SERVERS, encoded, keep = false) }
                        }
                    }
                }
            }
            if ((deskMap[BUCKET_UI_PREFS] as? JsonObject)?.containsKey(ENTRY_UPLOAD_SALT) != true) {
                db.uploadCache().getSalt()?.takeIf { it.isNotBlank() }?.let { salt ->
                    runCatching {
                        pokePutEntry(BUCKET_UI_PREFS, ENTRY_UPLOAD_SALT, buildJsonObject { put("salt", salt) }, keep = false)
                    }
                }
            }
        }

        // ai-settings recovers on its own path (it runs either way:
        // in the seed case above it doubles as the bucket's first
        // push). The 0.11.0-rc8 era ran for months with Android's
        // aiSettings.onStateChange unwired — every phone-side AI
        // feature toggle stayed local, so the ship's ai-settings
        // bucket was empty for affected users even though their
        // group-orders / folders / etc. were populated. Without
        // per-bucket recovery a fresh install would inherit the gap
        // forever. Same idempotent-gap-fill rules as the Room-backed
        // recovery above.
        if ((deskMap?.get(BUCKET_AI_SETTINGS) as? JsonObject).isNullOrEmpty()) {
            Log.i(TAG, "ship missing ai-settings bucket — seeding from local")
            runCatching { putAiSettings(keep = false) }
                .onFailure { Log.w(TAG, "ai-settings seed push failed", it) }
        } else {
            // Schema upgrade: an entry older than this build's says
            // nothing applyAiEntry takes about the switches, so this
            // device's own (everything on, or what its owner set since)
            // goes on the ship, stamped. Once it is, this is a no-op.
            val aiEntry = (deskMap?.get(BUCKET_AI_SETTINGS) as? JsonObject)?.get(AI_ENTRY)
            val legacy = (unwrap(aiEntry) as? JsonObject)?.let {
                (it["schemaVersion"].asInt() ?: 0) < AI_SCHEMA
            } ?: false
            if (legacy) {
                Log.i(TAG, "ship has an older ai-settings entry, upgrading to schemaVersion=$AI_SCHEMA")
                runCatching { putAiSettings(keep = false) }
                    .onFailure { Log.w(TAG, "ai-settings upgrade push failed", it) }
            }
            // Keys no longer travel. The ones an older build left on the
            // ship are taken off it; an older build sees the entry go and
            // keeps what it has.
            if ((deskMap?.get(BUCKET_AI_SETTINGS) as? JsonObject)?.containsKey(AI_KEYS_ENTRY) == true) {
                Log.i(TAG, "ship holds AI keys from an older build, taking them off")
                runCatching { pokeDelEntry(BUCKET_AI_SETTINGS, AI_KEYS_ENTRY, keep = false) }
                    .onFailure { Log.w(TAG, "removing the old credentials entry failed", it) }
            }
        }
        return true
    }

    override suspend fun resubscribe() {
        val ch = channel ?: return
        // What waited for the ship goes now it answers: after a bootstrap's
        // apply, which held it over the ship's word, or on a quick reconnect.
        runCatching { flushPending() }.onFailure { Log.w(TAG, "unsent settings not sent", it) }
        runCatching { ch.subscribe("settings", "/desk/$DESK") }
            .onFailure {
                // A resumed channel watches nothing again: kept, it would go
                // without this watch for good. Given up, the next connect
                // makes a new one with every watch.
                Log.w(TAG, "subscribe failed; giving the channel up", it)
                ch.deleteSoon(kotlinx.coroutines.CoroutineScope(io.nisfeb.talon.util.ioDispatcher))
            }
    }

    private fun JsonObject?.isNullOrEmpty(): Boolean = bucketIsMissingOrEmpty(this)

    /** First-time setup: push whatever's local to the ship. */
    private suspend fun seedFromLocal() {
        seedGroupOrders()
        seedFolders()
        seedFolderMembers()
        seedNotifyPrefs()
        seedRailItems()
        seedBookmarks()
        seedBookmarkFolders()
        seedBookmarkFolderMembers()
        seedStickerPacks()
        // UI prefs live in the UiSettings flows + name-display
        // singletons, not Room.
        pushUiPrefsFromLocal()
    }

    /** Re-seed one Room-backed bucket from local state — the recovery
     *  counterpart of [seedFromLocal], dispatched per [ROOM_BACKED_BUCKETS]. */
    private suspend fun seedBucketFromLocal(bucket: String) {
        when (bucket) {
            BUCKET_GROUP_ORDERS -> seedGroupOrders()
            BUCKET_FOLDERS -> seedFolders()
            BUCKET_FOLDER_MEMBERS -> seedFolderMembers()
            BUCKET_NOTIFY_PREFS -> seedNotifyPrefs()
            BUCKET_RAIL_ITEMS -> seedRailItems()
            BUCKET_BOOKMARKS -> seedBookmarks()
            BUCKET_BOOKMARK_FOLDERS -> seedBookmarkFolders()
            BUCKET_BOOKMARK_FOLDER_MEMBERS -> seedBookmarkFolderMembers()
            BUCKET_STICKER_PACKS -> seedStickerPacks()
        }
    }

    private suspend fun seedGroupOrders() {
        db.groupOrders().stream().first()
            .takeIf { it.isNotEmpty() }?.let { orders ->
                pokePutBucket(
                    BUCKET_GROUP_ORDERS,
                    buildJsonObject {
                        orders.forEach { o ->
                            put(o.flag, buildJsonObject { put("ordinal", o.ordinal) })
                        }
                    },
                    keep = false,
                )
            }
    }

    private suspend fun seedFolders() {
        db.folders().streamFolders().first()
            .takeIf { it.isNotEmpty() }?.let { folders ->
                pokePutBucket(
                    BUCKET_FOLDERS,
                    buildJsonObject {
                        folders.forEach { f ->
                            put(f.id.toString(), buildJsonObject {
                                put("name", f.name)
                                put("sortOrder", f.sortOrder)
                            })
                        }
                    },
                    keep = false,
                )
            }
    }

    private suspend fun seedFolderMembers() {
        db.folders().streamMembers().first()
            .takeIf { it.isNotEmpty() }?.let { members ->
                pokePutBucket(
                    BUCKET_FOLDER_MEMBERS,
                    buildJsonObject {
                        members.forEach { m ->
                            put(folderMemberKey(m.folderId, m.whom), buildJsonObject {
                                put("ordinal", m.ordinal)
                                put("kind", m.kind)
                            })
                        }
                    },
                    keep = false,
                )
            }
    }

    private suspend fun seedNotifyPrefs() {
        db.notifyPrefs().streamAll().first()
            .takeIf { it.isNotEmpty() }?.let { prefs ->
                pokePutBucket(
                    BUCKET_NOTIFY_PREFS,
                    buildJsonObject {
                        prefs.forEach { p ->
                            put(p.whom, buildJsonObject { put("level", p.level) })
                        }
                    },
                    keep = false,
                )
            }
    }

    private suspend fun migrateRailItemsFromLegacy(legacyEntries: JsonObject?) {
        val rows = if (!bucketIsMissingOrEmpty(legacyEntries)) {
            migratedRailRowsFromLegacyBucket(objects(legacyEntries))
        } else {
            migratedRailRowsFromLocal(db.railItemPrefs().streamAll().first())
        }
        db.railItemPrefs().replaceAll(rows)
        db.marks().put(MarkEntity(MarkDao.RAIL_DEFAULTS_MIGRATED, nowMs()))
    }

    private suspend fun normalizedLocalRailRows(): List<RailItemPrefEntity> {
        val all = db.railItemPrefs().streamAll().first()
        val normalized = all.filter { row ->
            val item = railItemOrNull(row.itemName)
            item != null && item != RailItem.Chats && row.visible != item.defaultVisible
        }
        if (normalized.size != all.size) {
            db.railItemPrefs().replaceAll(normalized)
        }
        return normalized
    }

    private suspend fun seedRailItems() {
        val rows = normalizedLocalRailRows()
        // One atomic put-bucket carrying the v2 schema marker plus all overrides:
        // a dropped network midway can never leave a half-migrated bucket on the
        // ship, and a fresh ship gets `_schema: 2` so a second device keeps minimal
        // defaults rather than running the legacy migration.
        pokePutBucket(
            BUCKET_RAIL_ITEMS,
            buildJsonObject {
                put(RAIL_ITEMS_SCHEMA_ENTRY, railItemsSchemaMarker())
                rows.forEach { r ->
                    put(r.itemName, railItemEntry(r.visible))
                }
            },
            keep = false,
        )
    }

    private suspend fun seedBookmarks() {
        db.bookmarks().streamAll().first()
            .takeIf { it.isNotEmpty() }?.let { bookmarks ->
                pokePutBucket(
                    BUCKET_BOOKMARKS,
                    buildJsonObject {
                        bookmarks.forEach { b ->
                            put(bookmarkKey(b.whom, b.postId), buildJsonObject {
                                put("ts", b.bookmarkedMs)
                            })
                        }
                    },
                    keep = false,
                )
            }
    }

    private suspend fun seedBookmarkFolders() {
        db.bookmarkFolders().streamFolders().first()
            .takeIf { it.isNotEmpty() }?.let { folders ->
                pokePutBucket(
                    BUCKET_BOOKMARK_FOLDERS,
                    buildJsonObject {
                        folders.forEach { f ->
                            put(f.id.toString(), buildJsonObject {
                                put("name", f.name)
                                put("sortOrder", f.sortOrder)
                            })
                        }
                    },
                    keep = false,
                )
            }
    }

    private suspend fun seedBookmarkFolderMembers() {
        db.bookmarkFolders().streamMembers().first()
            .takeIf { it.isNotEmpty() }?.let { members ->
                pokePutBucket(
                    BUCKET_BOOKMARK_FOLDER_MEMBERS,
                    buildJsonObject {
                        members.forEach { m ->
                            put(
                                bookmarkFolderMemberKey(m.folderId, m.whom, m.postId),
                                buildJsonObject { put("ordinal", m.ordinal) },
                            )
                        }
                    },
                    keep = false,
                )
            }
    }

    private suspend fun seedStickerPacks() {
        db.stickers().allPacks()
            .takeIf { it.isNotEmpty() }?.let { packs ->
                pokePutBucket(
                    BUCKET_STICKER_PACKS,
                    buildJsonObject {
                        packs.forEach { p -> put(p.packId, encodeStickerPack(p)) }
                    },
                    keep = false,
                )
            }
    }

    private fun encodeStickerPack(p: io.nisfeb.talon.data.StickerPackEntity): JsonObject =
        buildJsonObject {
            put("schemaVersion", 1)
            put("manifestUrl", p.manifestUrl)
            put("title", p.title)
            p.author?.let { put("author", it) }
            p.source?.let { put("source", it) }
            put("version", p.version)
            put("sortOrder", p.sortOrder)
            p.coverUrl?.let { put("coverUrl", it) }
            put("installedAt", p.installedAtMs)
            put("updatedAt", p.updatedAtMs)
        }

    private fun mergeIncomingStickerPack(
        existing: io.nisfeb.talon.data.StickerPackEntity?,
        incoming: io.nisfeb.talon.data.StickerPackEntity,
    ): io.nisfeb.talon.data.StickerPackEntity {
        if (existing == null) return incoming
        // Keep the newer pack version (tie-break by updatedAtMs) so a stale
        // reorder from a behind device cannot roll back manifestUrl/version.
        val incomingWinsContent = incoming.version > existing.version ||
            (incoming.version == existing.version && incoming.updatedAtMs >= existing.updatedAtMs)
        return if (incomingWinsContent) {
            incoming.copy(hydratedManifestUrl = existing.hydratedManifestUrl)
        } else {
            existing.copy(sortOrder = incoming.sortOrder)
        }
    }

    /**
     * Push the current local UI preferences to %settings — the seed
     * counterpart of the attachUiSettings watchers, which only fire on
     * edits. Reads the flows' current values directly, so it serves
     * both bootstrap's first seed and the missing-bucket recovery.
     * Name-display toggles live on singletons rather than in
     * UiSettings; they push through their existing entry points.
     */
    private suspend fun pushUiPrefsFromLocal() {
        // A seed, decided by the ship's state as read: not kept to send
        // again later, when it may be stale ([send]).
        suspend fun push(entry: String, encoded: JsonElement) {
            noteSyncedUiPref(entry, encoded)
            pokePutEntry(BUCKET_UI_PREFS, entry, encoded, keep = false)
        }
        val settings = ui
        if (settings != null) {
            push(ENTRY_GROUP_CHANNEL_ORDER, str(settings.groupChannelOrder.value.name))
            push(ENTRY_FOLDER_ITEM_ORDER, str(settings.folderItemOrder.value.name))
            push(ENTRY_SMART_SEARCH, bool(settings.smartSearchPreferred.value))
            push(ENTRY_POWER_FEATURES, bool(settings.powerFeaturesEnabled.value))
            push(ENTRY_HIDE_COMPOSER_BUTTONS, bool(settings.hideComposerButtons.value))
            push(ENTRY_CHAT_BUBBLES, bool(settings.chatBubbles.value))
            push(ENTRY_REACH, encodeReach(settings.reach.value))
            push(ENTRY_RAIL_ITEM_ORDER, encodeRailItemOrder(settings.railItemOrder.value))
            settings.barTabs.value?.let { push(ENTRY_BAR_TABS, encodeBarTabs(it)) }
            push(ENTRY_ACCENT, encodeAccent(settings.accentSettings.value))
            push(ENTRY_THEMES, encodeThemes(settings.themeSettings.value))
            push(ENTRY_FONTS, encodeFonts(settings.fontSettings.value))
            val localMcp = settings.mcpServers.value
            val mcpMeta = settings.mcpSyncMetadata.value
            if (McpSyncCodec.hasAnySyncableContent(localMcp, mcpMeta)) {
                push(ENTRY_MCP_SERVERS, encodeMcpServers(localMcp, mcpMeta))
            }
        }
        push(ENTRY_ALWAYS_PATP, bool(io.nisfeb.talon.ui.ShipNames.alwaysPatp.value))
        push(ENTRY_NON_COMET_NAMES, bool(io.nisfeb.talon.ui.AzimuthNames.enabled.value))
        db.uploadCache().getSalt()?.takeIf { it.isNotBlank() }?.let { salt ->
            pokePutEntry(BUCKET_UI_PREFS, ENTRY_UPLOAD_SALT, buildJsonObject { put("salt", salt) }, keep = false)
        }
    }

    // Our own folder-members pokes echoed back as %settings SSE facts must
    // not overwrite newer local Room ordinals (e.g. a second drag started
    // while the first drag's pokes are still echoing back). Keyed by
    // entry-key (`folderId:whom`), FIFO queue of (ordinal, kind) sent on
    // the wire. Cleared on bootstrap (which applies the authoritative desk).
    private val sentFolderMemberEchoes = HashMap<String, ArrayDeque<Pair<Int, String>>>()
    private val sentFolderMemberEchoesLock = kotlinx.atomicfu.locks.SynchronizedObject()

    private fun recordSentFolderMember(key: String, ordinal: Int, kind: String) =
        kotlinx.atomicfu.locks.synchronized(sentFolderMemberEchoesLock) {
            val q = sentFolderMemberEchoes.getOrPut(key) { ArrayDeque() }
            q.addLast(ordinal to kind)
            if (q.size > 32) q.removeFirst()
        }

    private fun unrecordSentFolderMember(key: String, ordinal: Int, kind: String) =
        kotlinx.atomicfu.locks.synchronized(sentFolderMemberEchoesLock) {
            val q = sentFolderMemberEchoes[key] ?: return@synchronized
            val idx = q.indexOfLast { it.first == ordinal && it.second == kind }
            if (idx >= 0) q.removeAt(idx)
            if (q.isEmpty()) sentFolderMemberEchoes.remove(key)
        }

    private fun consumeSentFolderMember(key: String, ordinal: Int, kind: String): Boolean =
        kotlinx.atomicfu.locks.synchronized(sentFolderMemberEchoesLock) {
            val q = sentFolderMemberEchoes[key] ?: return@synchronized false
            val idx = q.indexOfFirst { it.first == ordinal && it.second == kind }
            if (idx < 0) return@synchronized false
            q.removeAt(idx)
            if (q.isEmpty()) sentFolderMemberEchoes.remove(key)
            true
        }

    private fun clearSentFolderMemberEchoes() =
        kotlinx.atomicfu.locks.synchronized(sentFolderMemberEchoesLock) {
            sentFolderMemberEchoes.clear()
        }

    private fun folderMemberPutOf(payload: JsonObject): Triple<String, Int, String>? {
        val e = payload["put-entry"] as? JsonObject ?: return null
        if (e.desk() != DESK || e.bucketKey() != BUCKET_FOLDER_MEMBERS) return null
        val key = e.entryKey() ?: return null
        val (_, whom) = parseFolderMemberKey(key) ?: return null
        val obj = unwrap(e["value"]) as? JsonObject ?: return null
        val ordinal = obj["ordinal"].asInt() ?: 0
        val kind = if (io.nisfeb.talon.data.isGroupFlag(whom)) {
            FolderMemberEntity.KIND_GROUP
        } else {
            obj["kind"].asStr() ?: FolderMemberEntity.KIND_WHOM
        }
        return Triple(key, ordinal, kind)
    }

    /** Apply a %settings SSE fact to the right bucket. */
    override suspend fun applySettingsEvent(wrapper: JsonObject) {
        // %settings wraps the action; tolerate both shapes.
        val payload = (wrapper["settings-event"] as? JsonObject) ?: wrapper
        applyFact(payload, fromShip = true)
        holdPending(payload)
    }

    /** One write, as the ship tells it: a fact, or a kept write applied again. */
    private suspend fun applyFact(payload: JsonObject, fromShip: Boolean = false) {
        // Expected shapes (defensively handled):
        //   {put-entry: {desk, bucket-key, entry-key, value}}
        //   {del-entry: {desk, bucket-key, entry-key}}
        //   {put-bucket: {desk, bucket-key, bucket}}
        //   {del-bucket: {desk, bucket-key}}
        (payload["put-entry"] as? JsonObject)?.let { e ->
            if (e.desk() != DESK) return
            val bucket = e.bucketKey() ?: return
            val entry = e.entryKey() ?: return
            val value = e["value"] ?: JsonNull
            applyEntry(bucket, entry, value, fromShip = fromShip)
            return
        }
        (payload["del-entry"] as? JsonObject)?.let { e ->
            if (e.desk() != DESK) return
            val bucket = e.bucketKey() ?: return
            val entry = e.entryKey() ?: return
            removeEntry(bucket, entry)
            return
        }
        (payload["put-bucket"] as? JsonObject)?.let { e ->
            if (e.desk() != DESK) return
            val bucket = e.bucketKey() ?: return
            applyBucket(bucket, e["bucket"] as? JsonObject)
            return
        }
        (payload["del-bucket"] as? JsonObject)?.let { e ->
            if (e.desk() != DESK) return
            val bucket = e.bucketKey() ?: return
            clearBucketLocally(bucket)
            return
        }
    }

    // ───────── outbound ─────────

    /**
     * Fast local-only reorder. Use this from a drag `onMove` callback —
     * it writes Room without touching the ship, so the LazyColumn can
     * animate the swap in the same frame. Call [pushGroupOrders] once
     * when the drag ends to sync the final order.
     */
    override suspend fun reorderGroupOrdersLocal(flags: List<String>) {
        db.groupOrders().reorder(flags)
    }

    /** Push the current local group order to %settings in one batch. */
    override suspend fun pushGroupOrders() {
        val flags = db.groupOrders().stream().first()
            .sortedBy { it.ordinal }
            .map { it.flag }
        pokePutBucket(
            BUCKET_GROUP_ORDERS,
            buildJsonObject {
                flags.forEachIndexed { i, f ->
                    put(f, buildJsonObject { put("ordinal", i) })
                }
                // None left: marked so, as a delete marks a list it empties.
                if (flags.isEmpty()) put(ENTRY_EMPTIED, emptiedMarker())
            },
        )
    }

    private fun folderPut(id: Long, name: String, sortOrder: Int) = "$BUCKET_FOLDERS/$id" to putEntryPayload(
        BUCKET_FOLDERS, id.toString(),
        buildJsonObject {
            put("name", name)
            put("sortOrder", sortOrder)
        },
    )

    private fun memberPut(folderId: Long, whom: String, ordinal: Int, kind: String) =
        "$BUCKET_FOLDER_MEMBERS/${folderMemberKey(folderId, whom)}" to putEntryPayload(
            BUCKET_FOLDER_MEMBERS, folderMemberKey(folderId, whom),
            buildJsonObject {
                put("ordinal", ordinal)
                put("kind", kind)
            },
        )

    private fun entryDel(bucket: String, entry: String) = "$bucket/$entry" to buildJsonObject {
        put("del-entry", buildJsonObject {
            put("desk", DESK)
            put("bucket-key", bucket)
            put("entry-key", entry)
        })
    }

    override suspend fun createFolder(name: String, sortOrder: Int): Long {
        var id = 0L
        sendBatch {
            id = db.folders().createFolder(FolderEntity(id = newFolderId(), name = name, sortOrder = sortOrder))
            listOf(folderPut(id, name, sortOrder))
        }
        return id
    }

    override suspend fun createFolderWithMember(
        name: String,
        sortOrder: Int,
        whom: String,
        kind: String,
    ): Long {
        val resolvedKind = if (io.nisfeb.talon.data.isGroupFlag(whom)) FolderMemberEntity.KIND_GROUP else kind
        var id = 0L
        // Both writes are queued to the outbox before any network wait, so an
        // app kill / ship switch mid-poke cannot lose the member, and an
        // immediate untick replaces the waiting member put rather than racing ahead.
        sendBatch {
            id = db.folders().createFolder(FolderEntity(id = newFolderId(), name = name, sortOrder = sortOrder))
            db.folders().addMemberRaw(id, whom, 0, resolvedKind)
            listOf(folderPut(id, name, sortOrder), memberPut(id, whom, 0, resolvedKind))
        }
        return id
    }

    override suspend fun renameFolder(id: Long, name: String) {
        sendBatch {
            db.folders().rename(id, name)
            // Send the full folder row so remote devices don't regress
            // sortOrder to 0 when they apply the put-entry.
            listOf(folderPut(id, name, db.folders().get(id)?.sortOrder ?: 0))
        }
    }

    override suspend fun deleteFolder(id: Long) {
        var hadMembers = false
        sendBatch {
            val members = db.folders().streamMembers().first().filter { it.folderId == id }
            hadMembers = members.isNotEmpty()
            db.folders().deleteMembersOf(id)
            db.folders().delete(id)
            // %settings has no wildcard del, so each member entry goes by
            // name. Left behind, they were given to the next folder a new
            // device made under this id.
            listOf(entryDel(BUCKET_FOLDERS, id.toString())) +
                members.map { entryDel(BUCKET_FOLDER_MEMBERS, folderMemberKey(id, it.whom)) }
        }
        markIfEmptied(BUCKET_FOLDERS)
        if (hadMembers) markIfEmptied(BUCKET_FOLDER_MEMBERS)
    }

    override suspend fun addFolderMember(folderId: Long, whom: String) = addMember(folderId, whom, FolderMemberEntity.KIND_WHOM)

    override suspend fun addGroupToFolder(folderId: Long, groupFlag: String) =
        addMember(folderId, groupFlag, FolderMemberEntity.KIND_GROUP)

    private suspend fun addMember(folderId: Long, whom: String, kind: String) {
        sendBatch {
            val next = db.folders().maxOrdinalIn(folderId) + 1
            db.folders().addMemberRaw(folderId, whom, next, kind)
            afterMemberWrite?.invoke()
            listOf(memberPut(folderId, whom, next, kind))
        }
    }

    override suspend fun removeFolderMember(folderId: Long, whom: String) {
        sendBatch {
            db.folders().removeMember(folderId, whom)
            listOf(entryDel(BUCKET_FOLDER_MEMBERS, folderMemberKey(folderId, whom)))
        }
        markIfEmptied(BUCKET_FOLDER_MEMBERS)
    }

    /** Alias for clarity — groups live in the same table as whoms. */
    override suspend fun removeGroupFromFolder(folderId: Long, groupFlag: String) =
        removeFolderMember(folderId, groupFlag)

    /**
     * Fast local-only reorder — Room write, no ship I/O. Call from a
     * drag's `onMove` so the LazyColumn animates smoothly. Follow up
     * with [pushFolderMembersOrder] when the drag ends.
     */
    override suspend fun reorderFolderMembersLocal(folderId: Long, whoms: List<String>) {
        db.folders().reorderMembers(folderId, whoms)
    }

    /**
     * Push the current folder's member order to %settings. N pokes for
     * N members — kept off the drag-hot-path so it doesn't stall the
     * reorder animation. Read and queued together, so a member removed
     * meanwhile is not put back after its del.
     */
    override suspend fun pushFolderMembersOrder(folderId: Long) {
        sendBatch {
            db.folders().streamMembers().first()
                .filter { it.folderId == folderId }
                .sortedBy { it.ordinal }
                .mapIndexed { i, m -> memberPut(folderId, m.whom, i, m.kind) }
        }
    }

    /**
     * The AI settings on the ship: the switches, the old toggles that
     * older builds read, and the instructions. No key, provider or model:
     * Armillary is per ship and each device asks its own ship for a key.
     */
    override suspend fun pushAiSettings() = putAiSettings(keep = true)

    /** [pushAiSettings]; [keep] false for the bootstrap's seed and upgrade, which are not edits. */
    private suspend fun putAiSettings(keep: Boolean) {
        val cfg = aiSettings.state.value
        pokePutEntry(
            BUCKET_AI_SETTINGS, AI_ENTRY,
            buildJsonObject {
                put("schemaVersion", AI_SCHEMA)
                put("catchMeUpEnabled", cfg.catchMeUpEnabled)
                put("smartFeaturesEnabled", cfg.smartFeaturesEnabled)
                put("askUrbitEnabled", cfg.askUrbitEnabled)
                put("agentEnabled", cfg.agentEnabled)
                // The owner's instructions (blank = built-in default).
                put("urbitKnowledgePrompt", cfg.urbitKnowledgePrompt)
                put("assistantPrompt", cfg.assistantPrompt)
                put("loopPrompt", cfg.loopPrompt)
                put("switches", cfg.profile().switches())
            },
            keep,
        )
    }

    /** Nuke the ship's AI settings bucket, for callers that want the user's AI prefs fully off the ship. */
    suspend fun clearAiSettingsOnShip() = pokeDelBucket(BUCKET_AI_SETTINGS)

    override suspend fun pushAssistantTurn(
        conversation: io.nisfeb.talon.data.AssistantConversationEntity,
        turn: io.nisfeb.talon.data.AssistantHistoryEntity,
    ) {
        if (conversation.gid.isBlank() || turn.gid.isBlank()) return
        pokePutEntry(
            BUCKET_ASSISTANT_CONVERSATIONS, conversation.gid,
            buildJsonObject {
                put("title", conversation.title)
                put("createdAt", conversation.createdAt)
                put("updatedAt", conversation.updatedAt)
                put("turnCount", conversation.turnCount)
            },
        )
        pokePutEntry(
            BUCKET_ASSISTANT_TURNS, turn.gid,
            buildJsonObject {
                // `mode` is intentionally not pushed — it's a vestigial
                // local field; the applier defaults it to "Assistant".
                put("convGid", conversation.gid)
                put("question", turn.question)
                put("answer", turn.answer)
                put("createdAt", turn.createdAt)
            },
        )
    }

    override suspend fun clearAssistantHistoryOnShip() {
        pokeDelBucket(BUCKET_ASSISTANT_CONVERSATIONS)
        pokeDelBucket(BUCKET_ASSISTANT_TURNS)
    }

    override suspend fun pushLoop(loop: io.nisfeb.talon.data.LoopEntity) {
        if (loop.gid.isBlank()) return
        pokePutEntry(
            BUCKET_LOOPS, loop.gid,
            buildJsonObject {
                // Definition only. id + lastRunAt + run history stay local;
                // so does writesAuthorized — the unattended-write grant is a
                // per-device decision (see upsertLoop), so we don't ship it.
                put("name", loop.name)
                put("prompt", loop.prompt)
                put("intervalMinutes", loop.intervalMinutes)
                put("enabled", loop.enabled)
                put("createdAt", loop.createdAt)
                put("updatedAt", loop.updatedAt)
                put("scheduleKind", loop.scheduleKind)
                put("atMinuteOfDay", loop.atMinuteOfDay)
                put("daysMask", loop.daysMask)
            },
        )
    }

    override suspend fun deleteLoop(gid: String) {
        if (gid.isBlank()) return
        pokeDelEntry(BUCKET_LOOPS, gid)
        // Drop any lease so a recreated loop with the same gid starts clean.
        pokeDelEntry(BUCKET_AUTOMATION_CLAIMS, gid)
    }

    /**
     * Cross-device lease so exactly one running device performs a scheduled
     * write-loop fire (see [io.nisfeb.talon.ai.LoopWriteCoordinator]). The
     * lease lives in %settings/[BUCKET_AUTOMATION_CLAIMS] keyed by gid; it
     * holds the current runner's device id + when it last claimed.
     *
     * I run if I already hold it (and refresh), or if it's unclaimed/stale
     * (holder went offline ~2 intervals) and I win the contest after a
     * settle. A fresh holder that isn't me → I skip. No channel, no gid, or
     * any ship error → I do NOT run: a write loop needs the ship anyway, so
     * a device that can't coordinate can't safely fire.
     */
    override fun canCoordinate(): Boolean = channel != null

    override suspend fun claim(loop: io.nisfeb.talon.data.LoopEntity): Boolean {
        if (channel == null) return false
        if (loop.gid.isBlank()) return true // unsynced loop: single-device, nothing to race
        if (aiSettings.state.value.deviceId.isBlank()) return true // no id (not a real platform store) — don't block
        // Stale after ~2 missed fires, clamped so sub-hour loops still fail
        // over reasonably and long loops don't pin a dead holder for days.
        return claimKey(loop.gid, (loop.intervalMinutes.toLong() * 2).coerceIn(30, 720) * 60_000L, CLAIM_SETTLE_MS)
    }

    override suspend fun claimKey(key: String, staleMs: Long, settleMs: Long): Boolean {
        val ch = channel ?: return false
        val me = aiSettings.state.value.deviceId
        if (me.isBlank()) return false
        val now = nowMs()
        return when (io.nisfeb.talon.ai.decideClaim(readClaim(ch, key), me, now, staleMs)) {
            io.nisfeb.talon.ai.ClaimDecision.RUN -> { writeClaim(key, me, now); true }
            io.nisfeb.talon.ai.ClaimDecision.SKIP -> false
            io.nisfeb.talon.ai.ClaimDecision.CONTEST -> {
                // Stake a claim, let concurrent claimants settle on the ship,
                // then run only if I'm still the holder.
                writeClaim(key, me, now)
                kotlinx.coroutines.delay(settleMs)
                readClaim(ch, key)?.first == me
            }
        }
    }

    /** Read the lease for [gid] → (holder deviceId, claimedAt ms), or null
     *  if unclaimed / unreadable. */
    private suspend fun readClaim(ch: UrbitChannel, gid: String): Pair<String, Long>? {
        // The one entry, not the whole desk: %settings' /x/entry/desk/bucket/key
        // answers {"entry": value}, and 404 where there is none.
        val body = runCatching { ch.scry("settings", "/entry/$DESK/$BUCKET_AUTOMATION_CLAIMS/$gid") }.getOrNull() as? JsonObject
        val obj = unwrap(body?.get("entry")) as? JsonObject ?: return null
        val holder = obj["holder"].asStr()?.takeIf { it.isNotBlank() } ?: return null
        return holder to (obj["claimedAt"].asLong() ?: 0L)
    }

    private suspend fun writeClaim(gid: String, holder: String, at: Long) {
        // Not kept: a lease sent late would claim a time long past.
        pokePutEntry(
            BUCKET_AUTOMATION_CLAIMS, gid,
            buildJsonObject {
                put("holder", holder)
                put("claimedAt", at)
            },
            keep = false,
        )
    }

    /**
     * An AI settings entry from the ship. Instructions from any explicit
     * write (v2 on); switches and toggles only from this build's (v3 on),
     * since an older build's "off" was mostly "no key yet". Keys,
     * providers and models are never read, from any entry: a device asks
     * its own ship for its Armillary key.
     */
    private fun applyAiEntry(obj: JsonObject) {
        val current = aiSettings.state.value
        fun bool(key: String, default: Boolean) =
            obj[key].asText()?.toBooleanStrictOrNull() ?: default
        val schemaVersion = obj["schemaVersion"].asInt() ?: 0
        // The field names only: an older build's entry may still hold keys.
        Log.i(TAG, "applyAiEntry schemaVersion=$schemaVersion fields=${obj.keys}")
        var next = current
        if (schemaVersion >= AI_SCHEMA_V2) next = next.copy(
            // Absent keeps local; present (even blank) is adopted, so a
            // peer's reset to the default ("") travels too.
            urbitKnowledgePrompt = obj["urbitKnowledgePrompt"].asStr() ?: current.urbitKnowledgePrompt,
            assistantPrompt = obj["assistantPrompt"].asStr() ?: current.assistantPrompt,
            loopPrompt = obj["loopPrompt"].asStr() ?: current.loopPrompt,
        )
        if (schemaVersion >= AI_SCHEMA) {
            next = next.copy(
                catchMeUpEnabled = bool("catchMeUpEnabled", current.catchMeUpEnabled),
                smartFeaturesEnabled = bool("smartFeaturesEnabled", current.smartFeaturesEnabled),
                askUrbitEnabled = bool("askUrbitEnabled", current.askUrbitEnabled),
                agentEnabled = bool("agentEnabled", current.agentEnabled),
            )
            (obj["switches"] as? JsonObject)?.let { next = next.copy(savedProfile = next.profile().withSwitches(it)) }
        } else {
            Log.i(TAG, "applyAiEntry: an older build's entry; its switches are not taken")
        }
        if (next == current) return
        aiSettings.applyRemote(next)
        // applyRemote bypasses onStateChange (anti-pingpong), which is also
        // the only rearm hook, so a switch arriving here rearms loops itself.
        rearmLoops()
    }

    override suspend fun addBookmark(whom: String, postId: String, ts: Long) {
        db.bookmarks().upsert(BookmarkEntity(whom, postId, ts))
        pokePutEntry(
            BUCKET_BOOKMARKS, bookmarkKey(whom, postId),
            buildJsonObject { put("ts", ts) },
        )
    }

    override suspend fun removeBookmark(whom: String, postId: String) {
        db.bookmarks().remove(whom, postId)
        pokeDelEntry(BUCKET_BOOKMARKS, bookmarkKey(whom, postId))
        markIfEmptied(BUCKET_BOOKMARKS)
    }

    // ───────── bookmark folder CRUD ───────────────────────────

    /** Create a new bookmark folder; returns its newly assigned id. */
    override suspend fun createBookmarkFolder(name: String, sortOrder: Int): Long {
        val id = db.bookmarkFolders().createFolder(
            BookmarkFolderEntity(id = newFolderId(), name = name, sortOrder = sortOrder),
        )
        pokePutEntry(
            BUCKET_BOOKMARK_FOLDERS, id.toString(),
            buildJsonObject {
                put("name", name)
                put("sortOrder", sortOrder)
            },
        )
        return id
    }

    override suspend fun createBookmarkFolderWithMember(
        name: String,
        whom: String,
        postId: String,
        sortOrder: Int,
    ): Long {
        var id = 0L
        sendBatch {
            id = db.bookmarkFolders().createFolder(
                BookmarkFolderEntity(id = newFolderId(), name = name, sortOrder = sortOrder),
            )
            db.bookmarkFolders().addMemberRaw(id, whom, postId, 0)
            listOf(
                "$BUCKET_BOOKMARK_FOLDERS/$id" to putEntryPayload(
                    BUCKET_BOOKMARK_FOLDERS,
                    id.toString(),
                    buildJsonObject {
                        put("name", name)
                        put("sortOrder", sortOrder)
                    },
                ),
                "$BUCKET_BOOKMARK_FOLDER_MEMBERS/${bookmarkFolderMemberKey(id, whom, postId)}" to putEntryPayload(
                    BUCKET_BOOKMARK_FOLDER_MEMBERS,
                    bookmarkFolderMemberKey(id, whom, postId),
                    buildJsonObject { put("ordinal", 0) },
                ),
            )
        }
        return id
    }

    override suspend fun renameBookmarkFolder(id: Long, name: String) {
        val current = db.bookmarkFolders().get(id) ?: return
        db.bookmarkFolders().rename(id, name)
        pokePutEntry(
            BUCKET_BOOKMARK_FOLDERS, id.toString(),
            buildJsonObject {
                put("name", name)
                put("sortOrder", current.sortOrder)
            },
        )
    }

    override suspend fun deleteBookmarkFolder(id: Long) {
        val members = db.bookmarkFolders().streamMembers().first().filter { it.folderId == id }
        db.bookmarkFolders().deleteMembersOf(id)
        db.bookmarkFolders().delete(id)
        pokeDelEntry(BUCKET_BOOKMARK_FOLDERS, id.toString())
        // As with a chat folder: its members go from the ship by name.
        members.forEach { pokeDelEntry(BUCKET_BOOKMARK_FOLDER_MEMBERS, bookmarkFolderMemberKey(id, it.whom, it.postId)) }
        markIfEmptied(BUCKET_BOOKMARK_FOLDERS)
        if (members.isNotEmpty()) markIfEmptied(BUCKET_BOOKMARK_FOLDER_MEMBERS)
    }

    override suspend fun addBookmarkToFolder(folderId: Long, whom: String, postId: String) {
        db.bookmarkFolders().addMember(folderId, whom, postId)
        // The DAO transaction picks the next ordinal; mirror that to
        // the ship by re-reading.
        val ordinal = db.bookmarkFolders().maxOrdinalIn(folderId)
        pokePutEntry(
            BUCKET_BOOKMARK_FOLDER_MEMBERS,
            bookmarkFolderMemberKey(folderId, whom, postId),
            buildJsonObject { put("ordinal", ordinal) },
        )
    }

    override suspend fun removeBookmarkFromFolder(folderId: Long, whom: String, postId: String) {
        db.bookmarkFolders().removeMember(folderId, whom, postId)
        pokeDelEntry(
            BUCKET_BOOKMARK_FOLDER_MEMBERS,
            bookmarkFolderMemberKey(folderId, whom, postId),
        )
        markIfEmptied(BUCKET_BOOKMARK_FOLDER_MEMBERS)
    }

    override suspend fun pushUploadSalt(salt: String) {
        if (salt.isBlank()) return
        pokePutEntry(BUCKET_UI_PREFS, ENTRY_UPLOAD_SALT, buildJsonObject { put("salt", salt) })
    }

    override suspend fun pushStickerPack(pack: io.nisfeb.talon.data.StickerPackEntity) {
        pokePutEntry(BUCKET_STICKER_PACKS, pack.packId, encodeStickerPack(pack))
    }

    override suspend fun deleteStickerPack(packId: String) {
        pokeDelEntry(BUCKET_STICKER_PACKS, packId)
        markIfEmptied(BUCKET_STICKER_PACKS)
    }

    override suspend fun pushStickerPackOrder(packs: List<io.nisfeb.talon.data.StickerPackEntity>) {
        packs.forEach { p ->
            pokePutEntry(BUCKET_STICKER_PACKS, p.packId, encodeStickerPack(p))
        }
    }

    /**
     * Told each level set here, to tell %activity too (TlonChatRepo.
     * mirrorLevel). Set by the repo; a level that arrives from another
     * device was told by that device.
     */
    var levelMirror: (suspend (whom: String, level: String?) -> Unit)? = null

    override suspend fun setNotifyLevel(whom: String, level: String) {
        db.notifyPrefs().upsert(NotifyPreferenceEntity(whom, level))
        pokePutEntry(
            BUCKET_NOTIFY_PREFS, whom,
            buildJsonObject { put("level", level) },
        )
        levelMirror?.invoke(whom, level)
    }

    // A deletion, not a "group" value: a del-entry removes the row on
    // every device, and an older Talon or trunk reading no entry falls
    // back to "mentions", where a value it did not know meant "all".
    override suspend fun clearNotifyLevel(whom: String) {
        db.notifyPrefs().clear(whom)
        pokeDelEntry(BUCKET_NOTIFY_PREFS, whom)
        levelMirror?.invoke(whom, null)
    }

    override suspend fun setRailItemVisibility(item: RailItem, visible: Boolean) {
        if (item == RailItem.Chats && !visible) return
        if (visible == item.defaultVisible) {
            // Items at their default visibility are absent from the table + bucket;
            // deleting restores the default.
            db.railItemPrefs().delete(item.name)
            pokeDelEntry(BUCKET_RAIL_ITEMS, item.name)
            markIfEmptied(BUCKET_RAIL_ITEMS)
        } else {
            db.railItemPrefs().upsert(RailItemPrefEntity(item.name, visible = visible))
            pokePutEntry(
                BUCKET_RAIL_ITEMS, item.name,
                railItemEntry(visible),
            )
        }
    }

    // ───────── inbound appliers ─────────

    // `internal` so the desktopTest source set can drive applyBucket
    // directly without the full bootstrap+UrbitChannel scaffolding.
    // Kept in lockstep with production app/'s SettingsSync.kt — when
    // that copy is retired in Stage F the visibility can stay internal.
    /**
     * A bucket whose entries are rows in a table.
     *
     * Most of them are: an entry is one row, keyed by its own id, and
     * sync does four things with it. Written out longhand that was a
     * branch in each of four `when`s, so a new bucket meant four edits
     * and a forgotten one meant a bucket that applied but never
     * cleared. Here each bucket says how an entry reads and what to do
     * with it, once.
     */
    private class Rows<T>(
        val decode: (key: String, obj: JsonObject) -> T?,
        val replaceAll: suspend (List<T>) -> Unit,
        val upsert: suspend (T) -> Unit,
        val remove: suspend (key: String) -> Unit,
        /** True when an entry means there should be no local row at all. */
        val drop: (key: String, obj: JsonObject) -> Boolean = { _, _ -> false },
    ) {
        /** The whole bucket, which is the ship's word: anything not in it goes. */
        suspend fun applyAll(entries: Map<String, JsonObject>) =
            replaceAll(entries.mapNotNull { (key, obj) -> if (drop(key, obj)) null else decode(key, obj) })

        suspend fun applyOne(key: String, obj: JsonObject) {
            if (drop(key, obj)) remove(key) else decode(key, obj)?.let { upsert(it) }
        }

        suspend fun clear() = replaceAll(emptyList())
    }

    /** Every bucket that is just rows, and how each one reads. */
    private val rowBuckets: Map<String, Rows<*>> by lazy {
        mapOf(
            BUCKET_GROUP_ORDERS to Rows(
                decode = { key, obj -> obj["ordinal"].asInt()?.let { GroupOrderEntity(flag = key, ordinal = it) } },
                replaceAll = { db.groupOrders().replaceAll(it) },
                upsert = { db.groupOrders().upsertRaw(it.flag, it.ordinal) },
                remove = { db.groupOrders().remove(it) },
            ),
            BUCKET_FOLDERS to Rows(
                decode = { key, obj ->
                    val id = key.toLongOrNull()
                    val name = obj["name"].asStr()
                    if (id == null || name == null) null
                    else FolderEntity(id = id, name = name, sortOrder = obj["sortOrder"].asInt() ?: 0)
                },
                replaceAll = { db.folders().replaceAll(it) },
                upsert = { db.folders().upsert(it) },
                remove = { key ->
                    key.toLongOrNull()?.let { id ->
                        db.folders().deleteMembersOf(id)
                        db.folders().delete(id)
                    }
                },
            ),
            BUCKET_FOLDER_MEMBERS to Rows(
                decode = { key, obj ->
                    parseFolderMemberKey(key)?.let { (folderId, whom) ->
                        val kind = if (io.nisfeb.talon.data.isGroupFlag(whom)) {
                            FolderMemberEntity.KIND_GROUP
                        } else {
                            obj["kind"].asStr() ?: FolderMemberEntity.KIND_WHOM
                        }
                        FolderMemberEntity(
                            folderId = folderId,
                            whom = whom,
                            ordinal = obj["ordinal"].asInt() ?: 0,
                            kind = kind,
                        )
                    }
                },
                replaceAll = { db.folders().replaceAllMembers(it) },
                upsert = { db.folders().addMemberRaw(it.folderId, it.whom, it.ordinal, it.kind) },
                remove = { key ->
                    parseFolderMemberKey(key)?.let { (folderId, whom) -> db.folders().removeMember(folderId, whom) }
                },
            ),
            BUCKET_NOTIFY_PREFS to Rows(
                decode = { key, obj -> obj["level"].asStr()?.let { NotifyPreferenceEntity(whom = key, level = it) } },
                replaceAll = { db.notifyPrefs().replaceAll(it) },
                upsert = { db.notifyPrefs().upsert(it) },
                remove = { db.notifyPrefs().clear(it) },
            ),
            BUCKET_RAIL_ITEMS to Rows(
                // Absence means the item's [RailItem.defaultVisible]; only
                // overrides (explicit `false` for default-on items or
                // explicit `true` for default-off items) stay as rows.
                decode = { key, obj ->
                    val vis = obj["visible"].asBool() ?: return@Rows null
                    railItemOrNull(key)?.let { RailItemPrefEntity(it.name, visible = vis) }
                },
                replaceAll = { db.railItemPrefs().replaceAll(it) },
                upsert = { db.railItemPrefs().upsert(it) },
                remove = { db.railItemPrefs().delete(it) },
                drop = { key, obj ->
                    val vis = obj["visible"].asBool()
                    val item = railItemOrNull(key)
                    vis != null && item != null && vis == item.defaultVisible
                },
            ),
            BUCKET_BOOKMARKS to Rows(
                decode = { key, obj ->
                    parseBookmarkKey(key)?.let { (whom, postId) ->
                        BookmarkEntity(whom = whom, postId = postId, bookmarkedMs = obj["ts"].asLong() ?: 0L)
                    }
                },
                replaceAll = { db.bookmarks().replaceAll(it) },
                upsert = { db.bookmarks().upsert(it) },
                remove = { key -> parseBookmarkKey(key)?.let { (whom, postId) -> db.bookmarks().remove(whom, postId) } },
            ),
            BUCKET_BOOKMARK_FOLDERS to Rows(
                decode = { key, obj ->
                    val id = key.toLongOrNull()
                    val name = obj["name"].asStr()
                    if (id == null || name == null) null
                    else BookmarkFolderEntity(id = id, name = name, sortOrder = obj["sortOrder"].asInt() ?: 0)
                },
                replaceAll = { db.bookmarkFolders().replaceAll(it) },
                upsert = { db.bookmarkFolders().upsert(it) },
                remove = { key ->
                    key.toLongOrNull()?.let { id ->
                        db.bookmarkFolders().deleteMembersOf(id)
                        db.bookmarkFolders().delete(id)
                    }
                },
            ),
            BUCKET_BOOKMARK_FOLDER_MEMBERS to Rows(
                decode = { key, obj ->
                    parseBookmarkFolderMemberKey(key)?.let { (folderId, whom, postId) ->
                        BookmarkFolderMemberEntity(
                            folderId = folderId,
                            whom = whom,
                            postId = postId,
                            ordinal = obj["ordinal"].asInt() ?: 0,
                        )
                    }
                },
                replaceAll = { db.bookmarkFolders().replaceAllMembers(it) },
                upsert = { db.bookmarkFolders().addMemberRaw(it.folderId, it.whom, it.postId, it.ordinal) },
                remove = { key ->
                    parseBookmarkFolderMemberKey(key)?.let { (folderId, whom, postId) ->
                        db.bookmarkFolders().removeMember(folderId, whom, postId)
                    }
                },
            ),
            BUCKET_STICKER_PACKS to Rows(
                decode = { key, obj ->
                    val manifestUrl = obj["manifestUrl"].asStr()?.takeIf { it.startsWith("https://") }
                    val title = obj["title"].asStr()?.takeIf { it.isNotBlank() }
                    if (key == ENTRY_EMPTIED || manifestUrl == null || title == null) null
                    else io.nisfeb.talon.data.StickerPackEntity(
                        packId = key,
                        title = title,
                        author = obj["author"].asStr(),
                        source = obj["source"].asStr(),
                        manifestUrl = manifestUrl,
                        version = obj["version"].asInt() ?: 1,
                        sortOrder = obj["sortOrder"].asInt() ?: 0,
                        coverUrl = obj["coverUrl"].asStr(),
                        installedAtMs = obj["installedAt"].asLong() ?: 0L,
                        updatedAtMs = obj["updatedAt"].asLong() ?: obj["installedAt"].asLong() ?: 0L,
                    )
                },
                replaceAll = { incoming ->
                    val existingList = db.stickers().allPacks()
                    val existingById = existingList.associateBy { it.packId }
                    val incomingIds = incoming.map { it.packId }.toSet()
                    existingList.filter { it.packId !in incomingIds }.forEach { removed ->
                        db.stickers().deletePackCascade(removed.packId)
                    }
                    if (incoming.isNotEmpty()) {
                        val merged = incoming.map { mergeIncomingStickerPack(existingById[it.packId], it) }
                        db.stickers().upsertPacks(merged)
                    }
                },
                upsert = { incoming ->
                    val existing = db.stickers().getPack(incoming.packId)
                    db.stickers().upsertPack(mergeIncomingStickerPack(existing, incoming))
                },
                remove = { packId ->
                    db.stickers().deletePackCascade(packId)
                },
            ),
        )
    }

    /** One bucket's entries, unwrapped and kept only where they are objects. */
    private fun objects(entries: JsonObject?): Map<String, JsonObject> =
        entries.orEmpty().mapNotNull { (k, v) -> (unwrap(v) as? JsonObject)?.let { k to it } }.toMap()

    internal suspend fun applyBucket(bucket: String, entries: JsonObject?) {
        // Replace-on-apply: any local row not in the incoming bucket
        // will be wiped. For bucket reorders this is the right call.
        rowBuckets[bucket]?.let { return it.applyAll(objects(entries)) }
        when (bucket) {
            BUCKET_AI_SETTINGS -> (unwrap(entries?.get(AI_ENTRY)) as? JsonObject)?.let { applyAiEntry(it) }
            BUCKET_STATUS_SEEN -> {
                val v = entries?.get(STATUS_SEEN_ENTRY) ?: return
                val ms = (unwrap(v) as? JsonObject)?.get("ms").asLong() ?: return
                bumpStatusesSeen(ms)
            }
            BUCKET_UI_PREFS -> {
                entries?.get(ENTRY_ALWAYS_PATP)?.let { v ->
                    (unwrap(v) as? JsonObject)?.get("enabled").asBool()?.let {
                        io.nisfeb.talon.ui.ShipNames.setAlwaysPatp(it)
                    }
                }
                entries?.get(ENTRY_NON_COMET_NAMES)?.let { v ->
                    (unwrap(v) as? JsonObject)?.get("enabled").asBool()?.let {
                        io.nisfeb.talon.ui.AzimuthNames.setEnabled(it)
                    }
                }
                entries?.get(ENTRY_UPLOAD_SALT)?.let { v ->
                    (unwrap(v) as? JsonObject)?.get("salt").asStr()?.let { applyUploadSalt(it) }
                }
                if (ui == null) {
                    pendingUiPrefs = entries
                } else {
                    entries?.forEach { (key, v) ->
                        if (key !in HANDLED_UI_PREFS) {
                            applyUiPref(key, unwrap(v))
                        }
                    }
                }
            }
            BUCKET_ASSISTANT_CONVERSATIONS -> {
                entries?.forEach { (gid, v) ->
                    (unwrap(v) as? JsonObject)?.let { upsertAssistantConversation(gid, it) }
                }
            }
            BUCKET_ASSISTANT_TURNS -> {
                // The ship's bucket is an append-only superset of what we
                // keep locally, and bootstrap replays it on EVERY connect.
                // Only the newest KEEP turns can survive the trim below, so
                // skip everything below the horizon up front — or a
                // long-lived ship pays O(bucket) insert+count+delete cycles
                // per reconnect (and a fresh device pays it on first sync)
                // for zero net change. The horizon is the stricter of:
                //  - the oldest LOCAL turn once we're at cap (locals are
                //    never deleted mid-apply, so anything older loses);
                //  - the KEEP-th newest createdAt among the bucket entries
                //    themselves (covers the fresh-device bootstrap, where
                //    there is no local horizon yet).
                // Strict '<' — ties at the boundary must not be skipped.
                val turnDao = db.assistantHistory()
                val keep = io.nisfeb.talon.data.ASSISTANT_HISTORY_KEEP
                val localHorizon = if (turnDao.count() >= keep) {
                    turnDao.oldestCreatedAt() ?: 0L
                } else 0L
                val bucketHorizon = entries?.values
                    ?.mapNotNull { (unwrap(it) as? JsonObject)?.get("createdAt").asLong() }
                    ?.sortedDescending()?.getOrNull(keep - 1) ?: 0L
                val horizon = maxOf(localHorizon, bucketHorizon)
                val touched = mutableSetOf<Long>()
                entries?.forEach { (gid, v) ->
                    val obj = unwrap(v) as? JsonObject ?: return@forEach
                    if ((obj["createdAt"].asLong() ?: 0L) < horizon) return@forEach
                    upsertAssistantTurn(gid, obj)?.let(touched::add)
                }
                // Re-apply the caps or they're a no-op after the first
                // sync and the tables grow to ship size forever. Recount
                // AFTER the trims so turnCount reflects what survived —
                // once per touched conversation, not once per insert.
                turnDao.trim(keep)
                db.assistantConversations().trim(io.nisfeb.talon.data.ASSISTANT_CONV_KEEP)
                touched.forEach { recountConversation(it) }
            }
            BUCKET_LOOPS -> {
                entries?.forEach { (gid, v) ->
                    (unwrap(v) as? JsonObject)?.let { upsertLoop(gid, it) }
                }
            }
        }
    }

    internal suspend fun applyEntry(
        bucket: String,
        entry: String,
        value: JsonElement,
        fromShip: Boolean = false,
    ) {
        val unwrapped = unwrap(value)
        val obj = unwrapped as? JsonObject
        if (fromShip && bucket == BUCKET_FOLDER_MEMBERS && obj != null) {
            parseFolderMemberKey(entry)?.let { (_, whom) ->
                val ordinal = obj["ordinal"].asInt() ?: 0
                val kind = if (io.nisfeb.talon.data.isGroupFlag(whom)) {
                    FolderMemberEntity.KIND_GROUP
                } else {
                    obj["kind"].asStr() ?: FolderMemberEntity.KIND_WHOM
                }
                if (consumeSentFolderMember(entry, ordinal, kind)) return
            }
        }
        rowBuckets[bucket]?.let { rows ->
            if (obj != null) rows.applyOne(entry, obj)
            return
        }
        when (bucket) {
            BUCKET_AI_SETTINGS -> if (entry == AI_ENTRY) (unwrapped as? JsonObject)?.let { applyAiEntry(it) }
            BUCKET_STATUS_SEEN -> {
                val ms = (unwrapped as? JsonObject)?.get("ms").asLong() ?: return
                bumpStatusesSeen(ms)
            }
            BUCKET_UI_PREFS -> {
                when (entry) {
                    ENTRY_ALWAYS_PATP ->
                        (unwrapped as? JsonObject)?.get("enabled").asBool()
                            ?.let { io.nisfeb.talon.ui.ShipNames.setAlwaysPatp(it) }
                    ENTRY_NON_COMET_NAMES ->
                        (unwrapped as? JsonObject)?.get("enabled").asBool()
                            ?.let { io.nisfeb.talon.ui.AzimuthNames.setEnabled(it) }
                    ENTRY_UPLOAD_SALT ->
                        (unwrapped as? JsonObject)?.get("salt").asStr()?.let { applyUploadSalt(it) }
                    // Retired; a peer still sending it is ignored.
                    ENTRY_MNEMONYM_NAMES -> Unit
                    else -> applyUiPref(entry, unwrapped)
                }
            }
            // Live put-entry facts must enforce the same caps applyBucket
            // does, or a device that stays connected grows the tables one
            // row per peer event until the next reconnect's bucket replay.
            BUCKET_ASSISTANT_CONVERSATIONS -> {
                (unwrapped as? JsonObject)?.let { upsertAssistantConversation(entry, it) }
                db.assistantConversations().trim(io.nisfeb.talon.data.ASSISTANT_CONV_KEEP)
            }
            BUCKET_ASSISTANT_TURNS -> {
                val convId = (unwrapped as? JsonObject)?.let { upsertAssistantTurn(entry, it) }
                db.assistantHistory().trim(io.nisfeb.talon.data.ASSISTANT_HISTORY_KEEP)
                convId?.let { recountConversation(it) }
            }
            BUCKET_LOOPS -> {
                (unwrapped as? JsonObject)?.let { upsertLoop(entry, it) }
            }
        }
    }

    internal suspend fun removeEntry(bucket: String, entry: String) {
        rowBuckets[bucket]?.let { return it.remove(entry) }
        when (bucket) {
            BUCKET_UI_PREFS -> {
                // Entry deleted on the ship → back to that entry's default.
                when (entry) {
                    ENTRY_ALWAYS_PATP -> io.nisfeb.talon.ui.ShipNames.setAlwaysPatp(false)
                    ENTRY_NON_COMET_NAMES -> io.nisfeb.talon.ui.AzimuthNames.setEnabled(false)
                }
            }
            // An AI settings entry going away takes nothing here: absent is not empty.
            BUCKET_AI_SETTINGS -> Unit
            BUCKET_ASSISTANT_CONVERSATIONS -> {
                // Deleting a conversation cascades to its turns locally.
                db.assistantConversations().getByGid(entry)?.let {
                    db.assistantHistory().deleteForConversation(it.id)
                }
                db.assistantConversations().deleteByGid(entry)
            }
            BUCKET_ASSISTANT_TURNS -> db.assistantHistory().deleteByGid(entry)
            BUCKET_LOOPS -> db.loops().getByGid(entry)?.let {
                db.loops().delete(it.id)
                db.loopRuns().deleteForLoop(it.id)
                // Re-arm like upsertLoop/clearBucketLocally do — otherwise a
                // stale alarm for the deleted loop stays armed (or, if it was
                // the only loop, an alarm that should be cancelled survives).
                rearmLoops()
            }
        }
    }

    // ───────── assistant history upsert (sync apply) ─────────
    // Upsert, not replace — a peer's bucket is merged into local state so
    // conversations created offline here survive.

    private suspend fun upsertAssistantConversation(gid: String, obj: JsonObject) {
        if (gid.isBlank()) return
        val dao = db.assistantConversations()
        val title = obj["title"].asStr() ?: ""
        val createdAt = obj["createdAt"].asLong() ?: 0L
        val updatedAt = obj["updatedAt"].asLong() ?: createdAt
        val existing = dao.getByGid(gid)
        if (existing != null) {
            // Preserve centroid/dim (device-local, not on the wire) AND
            // turnCount (derived from the turns THIS device actually holds,
            // maintained in upsertAssistantTurn) — the wire's turnCount
            // counts a peer's turns that may not have synced here yet, so
            // trusting it would claim more turns than exist locally.
            dao.update(existing.copy(title = title, updatedAt = updatedAt))
        } else {
            // turnCount starts at 0; each synced turn bumps it so it always
            // matches the local row count, never the peer's claim.
            dao.insert(
                io.nisfeb.talon.data.AssistantConversationEntity(
                    gid = gid, title = title, createdAt = createdAt,
                    updatedAt = updatedAt, centroid = ByteArray(0), dim = 0, turnCount = 0,
                ),
            )
        }
    }

    private suspend fun upsertLoop(gid: String, obj: JsonObject) {
        if (gid.isBlank()) return
        val dao = db.loops()
        val existing = dao.getByGid(gid)
        // Preserve the local id (so @Upsert updates rather than inserts a
        // dup) and lastRunAt (device-local schedule state, never on the
        // wire). Everything else comes from the synced definition — EXCEPT
        // writesAuthorized: that grant gives a loop unattended write access
        // to the ship, so it's a per-device decision the local user must
        // make here. We never honor it from the wire (a peer or anyone with
        // ship access could otherwise flip a read-only loop into one that
        // posts unattended). A freshly-synced loop arrives read-only; an
        // existing one keeps whatever this device granted.
        dao.upsert(
            io.nisfeb.talon.data.LoopEntity(
                id = existing?.id ?: 0L,
                gid = gid,
                name = obj["name"].asStr() ?: "",
                prompt = obj["prompt"].asStr() ?: "",
                intervalMinutes = obj["intervalMinutes"].asInt() ?: 60,
                enabled = (obj["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true,
                writesAuthorized = existing?.writesAuthorized ?: false,
                // This device's too, as the write grant it tightens.
                askBeforeSharing = existing?.askBeforeSharing ?: false,
                createdAt = obj["createdAt"].asLong() ?: 0L,
                updatedAt = obj["updatedAt"].asLong() ?: 0L,
                // First arrival on this device: stamp lastRunAt=now so the
                // first run is one interval out — matching the local create
                // path. Inheriting 0 would make the loop due since 1970 and
                // fire within a minute on EVERY peer device the definition
                // syncs to (read-only loops don't take the write lease, so
                // nothing would dedupe those surprise runs).
                lastRunAt = existing?.lastRunAt ?: nowMs(),
                // Schedule shape travels with the definition; absent fields
                // (a legacy peer) default to the interval behavior.
                scheduleKind = obj["scheduleKind"].asStr() ?: "interval",
                atMinuteOfDay = obj["atMinuteOfDay"].asInt() ?: 0,
                daysMask = obj["daysMask"].asInt() ?: 0,
            ),
        )
        rearmLoops()
    }

    /** Insert a synced turn; returns the local conversation id when a row
     *  was actually inserted (so the caller can recount turnCount once per
     *  conversation AFTER trimming), or null when the turn was skipped. */
    private suspend fun upsertAssistantTurn(gid: String, obj: JsonObject): Long? {
        if (gid.isBlank()) return null
        val turnDao = db.assistantHistory()
        if (turnDao.getByGid(gid) != null) return null // append-only → idempotent
        val convGid = obj["convGid"].asStr()
        if (convGid == null) {
            Log.w(TAG, "assistant turn $gid missing convGid; dropped")
            return null
        }
        val question = obj["question"].asStr() ?: ""
        val answer = obj["answer"].asStr() ?: ""
        val mode = obj["mode"].asStr() ?: "Assistant"
        val createdAt = obj["createdAt"].asLong() ?: 0L
        val convDao = db.assistantConversations()
        // The turn may arrive before its conversation's metadata — stub a
        // conversation (turnCount=0) so the turn always has a home; the
        // real metadata upserts (preserving this id) when it arrives.
        val conv = convDao.getByGid(convGid)
        val localConvId = conv?.id ?: convDao.insert(
            io.nisfeb.talon.data.AssistantConversationEntity(
                gid = convGid, title = question.take(60).trim(), createdAt = createdAt,
                updatedAt = createdAt, centroid = ByteArray(0), dim = 0, turnCount = 0,
            ),
        )
        turnDao.insert(
            io.nisfeb.talon.data.AssistantHistoryEntity(
                gid = gid, mode = mode, question = question, answer = answer,
                createdAt = createdAt, conversationId = localConvId, convGid = convGid,
            ),
        )
        return localConvId
    }

    /** Set turnCount to the rows this device actually holds. Counting (not
     *  incrementing) keeps re-applied ship supersets from inflating it
     *  without bound and freezing the grouping centroid, which weights new
     *  vectors by 1/turnCount. Run AFTER any trim so the count reflects
     *  what survived. */
    private suspend fun recountConversation(convId: Long) {
        val convDao = db.assistantConversations()
        convDao.get(convId)?.let {
            convDao.update(it.copy(turnCount = db.assistantHistory().countForConversation(convId)))
        }
    }

    internal suspend fun clearBucketLocally(bucket: String) {
        rowBuckets[bucket]?.let { return it.clear() }
        when (bucket) {
            BUCKET_UI_PREFS -> {
                io.nisfeb.talon.ui.ShipNames.setAlwaysPatp(false)
                io.nisfeb.talon.ui.AzimuthNames.setEnabled(false)
            }
            // A peer cleared assistant history (del-bucket) — mirror it
            // locally. Either bucket's del-bucket wipes both tables; turns
            // can't outlive their conversations.
            BUCKET_ASSISTANT_CONVERSATIONS, BUCKET_ASSISTANT_TURNS -> {
                db.assistantHistory().clearAll()
                db.assistantConversations().clearAll()
            }
            // A peer cleared all loops (del-bucket) — wipe definitions and
            // their local run history, then re-arm (the scheduler should
            // disarm when nothing is left).
            BUCKET_LOOPS -> {
                db.loops().clearAll()
                db.loopRuns().clearAll()
                rearmLoops()
            }
        }
    }

    /**
     * Members of a folder that is gone, dropped here and on the ship.
     * A folder deleted before its members went with it left them on
     * the ship, and the next folder a new device made under that id
     * showed them. Run once the ship's buckets are applied, so a
     * folder is judged gone by the ship's word.
     */
    private suspend fun dropOrphanedMembers() {
        val folders = db.folders().streamFolders().first().map { it.id }.toSet()
        db.folders().streamMembers().first().filter { it.folderId !in folders }.forEach {
            db.folders().removeMember(it.folderId, it.whom)
            pokeDelEntry(BUCKET_FOLDER_MEMBERS, folderMemberKey(it.folderId, it.whom), keep = false)
        }
        val marks = db.bookmarkFolders().streamFolders().first().map { it.id }.toSet()
        db.bookmarkFolders().streamMembers().first().filter { it.folderId !in marks }.forEach {
            db.bookmarkFolders().removeMember(it.folderId, it.whom, it.postId)
            pokeDelEntry(BUCKET_BOOKMARK_FOLDER_MEMBERS, bookmarkFolderMemberKey(it.folderId, it.whom, it.postId), keep = false)
        }
    }

    // ───────── poke helpers ─────────

    /**
     * Sends one at a time, the kept writes first, oldest first: a kept
     * write sent after a newer one undid it (Clear all kept, then a new
     * question; the clear went last and took the question with it).
     * Writes queue behind a slow poke, as they did behind the ship; a
     * bootstrap and a flush do not ([bootstrap], [flushPending]).
     */
    private val sending = Mutex()

    /**
     * Send one settings write. Kept first ([keep]), in the outbox, until
     * the ship takes or refuses it: a write made before the channel was
     * attached, while the ship was out of reach, or cut off midway used
     * to be dropped, and the next bootstrap's ship-wins apply then wiped
     * the change here too. A kept one is held over the ship's word
     * ([reapplyPending]) and sent at the next connect ([flushPending]).
     * Not kept: what a bootstrap decides from the ship's state as it read
     * it (seeds, orphan cleanup), and leases; sent days later, a seed
     * would overwrite what other devices wrote since.
     */
    private suspend fun send(slot: String, payload: JsonObject, keep: Boolean) {
        val id = if (keep) db.settingsOutbox().keep(SettingsOutboxEntity(slot = slot, payload = payload.toString())) else null
        sending.withLock {
            val ch = channel ?: return@withLock
            if (holdingWrites) {
                // A bootstrap is reading the desk: a kept write goes with its
                // last step; a seed or a cleanup, decided from that read, now.
                if (!keep) deliver(ch, slot, payload)
                return@withLock
            }
            // Superseded by a newer write to the same slot while waiting for [sending].
            if (id != null && !db.settingsOutbox().has(id)) return@withLock
            // The kept writes before this one go first. One the ship still
            // does not answer keeps this one waiting behind it; a write not
            // kept then goes nowhere, as it would have failed the same way.
            if (!sendKept(ch, before = id)) return@withLock
            if (id != null && !db.settingsOutbox().has(id)) return@withLock
            if (deliver(ch, slot, payload)) id?.let { taken(it) }
        }
        handOff()
    }

    /**
     * Run [local] (a database write that returns the pokes it implies),
     * queue them to the outbox together before any network wait, then
     * deliver in order. An app kill or follow-up toggle during the first
     * poke cannot drop or reorder the rest. Used for the folder writes.
     */
    private suspend fun sendBatch(local: suspend () -> List<Pair<String, JsonObject>>) {
        // The local write and the queueing are one step: a later write that sees
        // this one in the database queues after it, never before.
        val writes = localWrites.withLock {
            local().also { w ->
                for ((slot, payload) in w) {
                    db.settingsOutbox().keep(SettingsOutboxEntity(slot = slot, payload = payload.toString()))
                }
            }
        }
        if (writes.isEmpty()) return
        sending.withLock {
            val ch = channel ?: return@withLock
            if (holdingWrites) return@withLock
            sendKept(ch)
        }
        handOff()
    }

    /** Test hook: runs between a member's database write and its queueing. */
    internal var afterMemberWrite: (suspend () -> Unit)? = null

    /** Held from a database write to the queueing of its pokes ([sendBatch]); never across a send. */
    private val localWrites = Mutex()

    /** Answered: no longer kept, unless a bootstrap began reading the desk since ([bootstrap]). */
    private suspend fun taken(id: Long) {
        if (!holdingWrites) db.settingsOutbox().done(id)
    }

    /**
     * True once the ship has answered: it took the write, or refused it,
     * which sending again would not change. A PUT eyre took is taken, ack
     * or none: %settings is on our own ship, and eyre hands it the poke in
     * the event that answers the PUT. Kept as unanswered, a write acked
     * late was sent and applied again at the next connect, over what
     * another device had written since. Only a PUT that failed, or never
     * went, leaves a write to send again.
     */
    private suspend fun deliver(ch: UrbitChannel, slot: String, payload: JsonObject): Boolean {
        val echo = folderMemberPutOf(payload)
        if (echo != null) recordSentFolderMember(echo.first, echo.second, echo.third)
        val failed = runSuspendCatching {
            ch.poke(app = "settings", mark = "settings-event", payload = payload)
        }.exceptionOrNull()
        if (failed == null) return true
        if (echo != null) unrecordSentFolderMember(echo.first, echo.second, echo.third)
        Log.w(TAG, if (failed is PokeNacked) "$slot refused" else "$slot not sent", failed)
        return failed is PokeNacked
    }

    /**
     * The kept writes made before [before] (all of them when null),
     * oldest first, under [sending]. False at the first the ship does not
     * answer, or once a bootstrap reads the desk: the rest wait.
     */
    private suspend fun sendKept(ch: UrbitChannel, before: Long? = null): Boolean {
        for (row in db.settingsOutbox().all()) {
            if (before != null && row.id >= before) break
            // A bootstrap is reading the desk; it sends these after.
            if (holdingWrites) return false
            // Dropped since the list was read: the ship has it.
            if (!db.settingsOutbox().has(row.id)) continue
            val payload = runCatching { Json.parseToJsonElement(row.payload) as JsonObject }.getOrNull()
            if (payload != null && !deliver(ch, row.slot, payload)) return false
            taken(row.id)
        }
        return true
    }

    /**
     * Send what was kept, oldest first. Stops at the first the ship does
     * not answer: the rest go at the next connect, with the next write,
     * or with the next drain of the chat queue (TlonChatRepo.drainQueue).
     * Never waits on a write already on the wire: its sender sends these
     * once it is done ([handOff]). A bootstrap runs this, and on a resumed
     * channel that write's ack comes down a stream opened only after it,
     * so the wait was always the write's whole 15 s.
     */
    override suspend fun flushPending() {
        val ch = channel ?: return
        // Asked for before trying, so a sender letting go just after the
        // try still sees it.
        flushAsked = true
        if (!sending.tryLock()) return
        try {
            flushAsked = false
            sendKept(ch)
        } finally {
            sending.unlock()
        }
        handOff()
    }

    /** A flush found a write on the wire ([flushPending]). */
    @Volatile private var flushAsked = false

    /** After letting [sending] go: the flush asked for meanwhile. */
    private suspend fun handOff() {
        if (flushAsked && !holdingWrites) flushPending()
    }

    /**
     * What was written here and not yet taken, over what the ship said in
     * [desk]: dropped where the ship has it already ([holds]), else
     * applied again over the ship's word, which is from before it. Applied
     * as the fact its poke will bring back, so it lands the same way.
     */
    private suspend fun reapplyPending(desk: JsonObject, initialReshaped: Set<String> = emptySet()) {
        // Buckets a kept whole-bucket write still goes to: it will undo
        // what the ship holds of them, so nothing after it there is held.
        val reshaped = initialReshaped.toMutableSet()
        for (row in db.settingsOutbox().all()) {
            val payload = runCatching { Json.parseToJsonElement(row.payload) as JsonObject }.getOrNull() ?: continue
            val (bucket, entry) = payload.target() ?: continue
            if (bucket !in reshaped && holds(desk[bucket] as? JsonObject, payload)) {
                db.settingsOutbox().done(row.id)
                continue
            }
            if (entry == null) reshaped += bucket
            runSuspendCatching { applyFact(payload) }.onFailure { Log.w(TAG, "${row.slot} not applied again", it) }
        }
    }

    /**
     * After a fact from the ship, the kept writes to its bucket stand over
     * it, as over a bootstrap's read: a peer's whole bucket took a change
     * still waiting here off this device until the flush landed. One the
     * fact shows taken (ours coming back, or the same value) is dropped.
     * A fact for one entry says nothing of the bucket's others.
     */
    private suspend fun holdPending(fact: JsonObject) {
        val (bucket, entry) = fact.target() ?: return
        val rows = db.settingsOutbox().all()
        if (rows.isEmpty()) return
        // What the ship now holds, of the bucket or of the one entry.
        val known: JsonObject? = when {
            fact["put-entry"] != null -> buildJsonObject { (fact["put-entry"] as JsonObject)["value"]?.let { put(entry!!, it) } }
            fact["del-entry"] != null -> JsonObject(emptyMap())
            else -> (fact["put-bucket"] as? JsonObject)?.get("bucket") as? JsonObject
        }
        // As in [reapplyPending]: after a kept whole-bucket write, nothing is held.
        var reshaped = false
        for (row in rows) {
            val payload = runCatching { Json.parseToJsonElement(row.payload) as JsonObject }.getOrNull() ?: continue
            val (rowBucket, rowEntry) = payload.target() ?: continue
            if (rowBucket != bucket) continue
            if (entry != null && rowEntry != null && rowEntry != entry) continue
            // A whole bucket kept here, after a fact for one of its entries,
            // is applied again: it is what the ship will hold once it goes.
            if (!reshaped && (entry == null || rowEntry == entry) && holds(known, payload)) {
                db.settingsOutbox().done(row.id)
                continue
            }
            if (rowEntry == null) reshaped = true
            runSuspendCatching { applyFact(payload) }.onFailure { Log.w(TAG, "${row.slot} not applied again", it) }
        }
    }

    /**
     * After a delete here: a list left empty says so on the ship, with
     * [ENTRY_EMPTIED]. A bucket missing or empty is seeded from whichever
     * device connects next (bootstrap), so a deliberate deletion was
     * undone by any device that had not heard of it. A marked bucket is
     * not empty: every device applies it, as no rows, and none seeds it.
     */
    private suspend fun markIfEmptied(bucket: String) {
        val empty = when (bucket) {
            BUCKET_FOLDERS -> db.folders().streamFolders().first().isEmpty()
            BUCKET_FOLDER_MEMBERS -> db.folders().streamMembers().first().isEmpty()
            // Not notify-prefs: trunk reads that bucket on the ship, and
            // whether its reader takes an entry without a level is not
            // known here. Held until it is.
            BUCKET_RAIL_ITEMS -> db.railItemPrefs().streamAll().first().isEmpty()
            BUCKET_BOOKMARKS -> db.bookmarks().streamAll().first().isEmpty()
            BUCKET_BOOKMARK_FOLDERS -> db.bookmarkFolders().streamFolders().first().isEmpty()
            BUCKET_BOOKMARK_FOLDER_MEMBERS -> db.bookmarkFolders().streamMembers().first().isEmpty()
            BUCKET_STICKER_PACKS -> db.stickers().allPacks().isEmpty()
            else -> false
        }
        if (empty) pokePutEntry(bucket, ENTRY_EMPTIED, emptiedMarker())
    }

    private fun emptiedMarker(): JsonObject = buildJsonObject { put("emptied", nowMs()) }

    private fun putEntryPayload(bucket: String, entry: String, value: JsonElement): JsonObject =
        buildJsonObject {
            put("put-entry", buildJsonObject {
                put("desk", DESK)
                put("bucket-key", bucket)
                put("entry-key", entry)
                // %settings val is a cord — Tlon serializes complex
                // values via JSON.stringify. Match that so the mark
                // dejs accepts our pokes.
                put("value", JsonPrimitive(Json.encodeToString(JsonElement.serializer(), value)))
            })
        }

    private suspend fun pokePutEntry(bucket: String, entry: String, value: JsonElement, keep: Boolean = true) {
        send("$bucket/$entry", putEntryPayload(bucket, entry, value), keep)
    }

    private suspend fun pokeDelEntry(bucket: String, entry: String, keep: Boolean = true) {
        val payload = buildJsonObject {
            put("del-entry", buildJsonObject {
                put("desk", DESK)
                put("bucket-key", bucket)
                put("entry-key", entry)
            })
        }
        send("$bucket/$entry", payload, keep)
    }

    private suspend fun pokePutBucket(bucket: String, entries: JsonObject, keep: Boolean = true) {
        // Each entry's value must be sent as a JSON string — see
        // pokePutEntry for the reason.
        val stringified = buildJsonObject {
            entries.forEach { (k, v) ->
                put(k, JsonPrimitive(Json.encodeToString(JsonElement.serializer(), v)))
            }
        }
        val payload = buildJsonObject {
            put("put-bucket", buildJsonObject {
                put("desk", DESK)
                put("bucket-key", bucket)
                put("bucket", stringified)
            })
        }
        // A bucket's slot is its name, which holds no '/': an entry's is
        // bucket/entry, so the two never meet.
        send(bucket, payload, keep)
    }

    private suspend fun pokeDelBucket(bucket: String) {
        val payload = buildJsonObject {
            put("del-bucket", buildJsonObject {
                put("desk", DESK)
                put("bucket-key", bucket)
            })
        }
        send(bucket, payload, keep = true)
    }

    // ───────── helpers ─────────

    private suspend fun applyUploadSalt(remote: String) {
        val local = db.uploadCache().getSalt()
        val merged = mergeUploadSalt(local, remote) ?: return
        if (merged != local) {
            db.uploadCache().upsertSalt(io.nisfeb.talon.data.UploadSaltEntity(id = 0, salt = merged))
        }
        if (merged != remote) {
            pushScope?.launch {
                runCatching { pokePutEntry(BUCKET_UI_PREFS, ENTRY_UPLOAD_SALT, buildJsonObject { put("salt", merged) }, keep = false) }
            }
        }
    }

    private fun folderMemberKey(folderId: Long, whom: String) = "$folderId:$whom"
    private fun parseFolderMemberKey(key: String): Pair<Long, String>? {
        val colon = key.indexOf(':')
        if (colon <= 0 || colon >= key.length - 1) return null
        val id = key.substring(0, colon).toLongOrNull() ?: return null
        val whom = key.substring(colon + 1)
        return id to whom
    }

    // Bookmark keys use `|` as the separator because both whom and
    // postId can contain `:` (e.g. `chat/~host/name` whoms, or club
    // ids with dotted structure).
    private fun bookmarkKey(whom: String, postId: String) = "$whom|$postId"
    private fun parseBookmarkKey(key: String): Pair<String, String>? {
        val pipe = key.indexOf('|')
        if (pipe <= 0 || pipe >= key.length - 1) return null
        return key.substring(0, pipe) to key.substring(pipe + 1)
    }

    // Bookmark-folder-member key: `<folderId>|<whom>|<postId>`. Same
    // `|` separator since none of the components can carry a pipe.
    // Folder id is a positive Long.
    private fun bookmarkFolderMemberKey(folderId: Long, whom: String, postId: String) =
        "$folderId|$whom|$postId"

    private fun JsonObject.desk(): String? =
        this["desk"].asStr()
    private fun JsonObject.bucketKey(): String? =
        this["bucket-key"].asStr()
    private fun JsonObject.entryKey(): String? =
        this["entry-key"].asStr()

    /** The bucket of this desk a settings write or fact is for, and its entry (null: the whole bucket). */
    private fun JsonObject.target(): Pair<String, String?>? {
        for (shape in listOf("put-entry", "del-entry", "put-bucket", "del-bucket")) {
            val e = this[shape] as? JsonObject ?: continue
            if (e.desk() != DESK) return null
            val bucket = e.bucketKey() ?: return null
            return bucket to (if (shape.endsWith("entry")) e.entryKey() ?: return null else null)
        }
        return null
    }

    private fun parseBookmarkFolderMemberKey(key: String): Triple<Long, String, String>? =
        io.nisfeb.talon.urbit.parseBookmarkFolderMemberKey(key)
}

/**
 * A new folder's id, chat or bookmark: its key on the ship, so the same
 * on every device. Each device's own autoincrement gave two devices'
 * first folders the same key, and each overwrote the other's name. Still
 * a number, as every build reads one (rc10's decoder takes the key's
 * `toLongOrNull`): the time in ms and three random digits, so unique
 * across devices, ordered by when it was made, and under 2^53. An rc10
 * device that takes one counts its own on from it.
 */
// ponytail: two made on one device in the same ms can collide (1 in 1000):
// the insert then fails and nothing is made. A per-device counter if seen.
internal fun newFolderId(nowMs: Long = io.nisfeb.talon.util.nowMs()): Long =
    nowMs * 1000 + kotlin.random.Random.nextInt(1000)

/**
 * Parse `<folderId>|<whom>|<postId>` — pure helper exposed at file
 * scope so tests can lock the encoding without instantiating
 * SettingsSync. Returns null when the key isn't well-formed; callers
 * silently drop bad rows on inbound %settings sync rather than
 * crash.
 */
internal fun parseBookmarkFolderMemberKey(key: String): Triple<Long, String, String>? {
    val parts = key.split("|", limit = 3)
    if (parts.size != 3) return null
    val folderId = parts[0].toLongOrNull() ?: return null
    if (parts[1].isEmpty() || parts[2].isEmpty()) return null
    return Triple(folderId, parts[1], parts[2])
}
