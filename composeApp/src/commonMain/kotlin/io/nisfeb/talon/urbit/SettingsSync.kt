package io.nisfeb.talon.urbit

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

/** Shared empty flow for the [SettingsSync.statusesSeenMs] default. */
private val ZERO_STATUSES_SEEN: StateFlow<Long> = MutableStateFlow(0L).asStateFlow()

/**
 * Narrow interface — the slice of the rich [SettingsSyncImpl] that
 * [TlonChatRepo]'s session loop pokes. Kept minimal so commonMain
 * doesn't depend on the full Android-flavored impl: UI callers reach
 * pushAiSettings / etc. on the concrete class
 * directly.
 *
 * Android wires the real [SettingsSyncImpl] (which implements this).
 * Desktop passes `null` and the relevant code paths short-circuit
 * until a desktop %settings bridge is wired.
 */
interface SettingsSync : io.nisfeb.talon.ai.LoopWriteCoordinator {
    fun attach(channel: UrbitChannel)

    /**
     * A lease on [key] in the ship's %settings: true on the one device
     * that holds it, false on every other and whenever the ship cannot
     * be asked. A holder silent for [staleMs] can be taken over.
     */
    suspend fun claimKey(key: String, staleMs: Long, settleMs: Long = 3_000L): Boolean = false

    /**
     * Hand over the device's UI settings store so preferences that
     * belong to the *user* (naming, ordering, accent) can ride
     * %settings to their other devices. Screen-shaped settings — font
     * scale, density, pane split, active tab — deliberately stay local:
     * a phone's text size has no business resizing a desktop.
     *
     * Optional: hosts that don't call it simply don't sync those.
     */
    fun attachUiSettings(settings: io.nisfeb.talon.ui.UiSettings, scope: kotlinx.coroutines.CoroutineScope) {}
    suspend fun bootstrap()

    /** A quick reconnect's: watch the desk again, without reading it whole. */
    suspend fun resubscribe() = bootstrap()

    /**
     * Send the writes kept for the ship (made before the channel was
     * attached, or while the ship did not answer), oldest first, stopping
     * at the first it still does not take. A resumed channel and a drain
     * of the chat queue call this; [bootstrap] and [resubscribe] do too.
     */
    suspend fun flushPending() {}
    suspend fun applySettingsEvent(payload: JsonObject)

    /**
     * Push the current AI settings to %settings: the switches and the
     * instructions, never a key. Default no-op for any future impl that
     * doesn't support AI sync.
     */
    suspend fun pushAiSettings() {}

    /** Push the current non-secret, non-stdio MCP server definitions to `%settings` (`ui-prefs / mcp-servers`). */
    suspend fun pushMcpServers() {}

    /** Push the always-show-@p preference (ui-prefs bucket). Naming is
     *  one decision to the user, so both halves travel together. */
    suspend fun pushAlwaysPatp(enabled: Boolean) {}
    suspend fun pushNonCometNames(enabled: Boolean) {}

    // ───────── assistant history sync ─────────
    /**
     * Push one assistant turn + its conversation metadata to %settings
     * so the exchange shows up on the user's other devices. Turns are
     * append-only (keyed by [io.nisfeb.talon.data.AssistantHistoryEntity.gid])
     * so concurrent writes from two devices can't clobber each other.
     * Embeddings are NOT pushed — only the conversation's title/counts
     * and the turn's text. Default no-op.
     */
    suspend fun pushAssistantTurn(
        conversation: io.nisfeb.talon.data.AssistantConversationEntity,
        turn: io.nisfeb.talon.data.AssistantHistoryEntity,
    ) {}

    /** Drop all assistant conversations + turns from the ship — the
     *  user-initiated "clear history" action. Default no-op. */
    suspend fun clearAssistantHistoryOnShip() {}

    // ───────── loop definition sync ─────────
    /**
     * Push one loop's *definition* (name, prompt, interval, enabled,
     * timestamps) to %settings, keyed by
     * [io.nisfeb.talon.data.LoopEntity.gid], so it follows the ship to
     * other devices. lastRunAt, run history, AND the writesAuthorized
     * grant are device-local and never travel (the unattended-write grant
     * is a per-device decision). Default no-op for hosts without loop sync.
     */
    suspend fun pushLoop(loop: io.nisfeb.talon.data.LoopEntity) {}

    /** Remove a loop from the ship's %settings store by gid. Default
     *  no-op. */
    suspend fun deleteLoop(gid: String) {}

    // ───────── home-list reorder hooks ─────────
    // Called from DmListScreen drag callbacks. The Android impl writes
    // through to Room and (for the push variants) sends pokes to
    // %settings on the ship; the desktop default is a no-op.

    suspend fun reorderGroupOrdersLocal(flags: List<String>) {}
    suspend fun pushGroupOrders() {}
    suspend fun reorderFolderMembersLocal(folderId: Long, whoms: List<String>) {}
    suspend fun pushFolderMembersOrder(folderId: Long) {}

    // ───────── bookmark mutations ─────────
    // Adds / removes a bookmark entry on the ship's %settings agent.
    // On desktop / null-settingsSync builds the action sheet hides the
    // button entirely, so these are never called in that path.

    suspend fun addBookmark(whom: String, postId: String, ts: Long) {}
    suspend fun removeBookmark(whom: String, postId: String) {}

    // ───────── status-feed seen sync ─────────
    /**
     * High-water mark (unix-ms) of the latest time ANY of the user's
     * devices opened the Status feed. Synced via %settings so the
     * fresh-status dot clears on every device once seen on one. The UI
     * maxes this with its local MenuSeenStore value; 0 until first sync.
     */
    val statusesSeenMs: StateFlow<Long> get() = ZERO_STATUSES_SEEN

    /** Record + broadcast that the user opened the Status feed at [ms].
     *  Other devices receive it via the %settings subscription and clear
     *  their fresh-status dot. Default no-op for hosts that don't sync. */
    suspend fun pushStatusesSeen(ms: Long) {}

    // ───────── notify level mutation ─────────
    // Persists the per-conversation notification volume locally and
    // pushes to the ship's %settings agent. `level` is one of the
    // string constants in [io.nisfeb.talon.data.NotifyLevel].

    suspend fun setNotifyLevel(whom: String, level: String) {}

    /** [whom] has no level of its own any more: a channel then follows its group's. */
    suspend fun clearNotifyLevel(whom: String) {}

    // ───────── rail visibility ─────────
    // Toggles whether a RailItem is visible on the desktop sidebar.
    // Default no-op for tests / hosts that don't sync.
    suspend fun setRailItemVisibility(item: io.nisfeb.talon.ui.RailItem, visible: Boolean) {}

    // ───────── folder mutations ─────────

    suspend fun createFolder(name: String, sortOrder: Int): Long = -1L
    /**
     * Create a folder and add one initial member (group or conversation) to it.
     * Implementations should persist both rows locally before awaiting any
     * network poke so the newly created folder never appears empty while the
     * ship acks the folder creation.
     */
    suspend fun createFolderWithMember(
        name: String,
        sortOrder: Int,
        whom: String,
        kind: String = io.nisfeb.talon.data.FolderMemberEntity.KIND_WHOM,
    ): Long {
        val id = createFolder(name, sortOrder)
        if (id >= 0) {
            if (kind == io.nisfeb.talon.data.FolderMemberEntity.KIND_GROUP) addGroupToFolder(id, whom)
            else addFolderMember(id, whom)
        }
        return id
    }
    suspend fun renameFolder(id: Long, name: String) {}
    suspend fun deleteFolder(id: Long) {}
    suspend fun addFolderMember(folderId: Long, whom: String) {}
    suspend fun addGroupToFolder(folderId: Long, groupFlag: String) {}
    suspend fun removeFolderMember(folderId: Long, whom: String) {}
    suspend fun removeGroupFromFolder(folderId: Long, groupFlag: String) {}

    // ───────── bookmark folder mutations ─────────
    // BookmarksScreen uses these to organize saved messages into
    // user-named buckets. Returns the new folder id from create.

    suspend fun createBookmarkFolder(name: String, sortOrder: Int = 0): Long = -1L
    suspend fun createBookmarkFolderWithMember(
        name: String,
        whom: String,
        postId: String,
        sortOrder: Int = 0,
    ): Long {
        val id = createBookmarkFolder(name, sortOrder)
        if (id >= 0) addBookmarkToFolder(id, whom, postId)
        return id
    }
    suspend fun renameBookmarkFolder(id: Long, name: String) {}
    suspend fun deleteBookmarkFolder(id: Long) {}
    suspend fun addBookmarkToFolder(folderId: Long, whom: String, postId: String) {}
    suspend fun removeBookmarkFromFolder(folderId: Long, whom: String, postId: String) {}

    // ───────── upload dedup salt & sticker packs ─────────

    /** Sync the per-ship deterministic S3 key salt (`ui-prefs / upload-salt`). */
    suspend fun pushUploadSalt(salt: String) {}

    /** Upsert an installed sticker pack to `%settings` (`sticker-packs`). */
    suspend fun pushStickerPack(pack: io.nisfeb.talon.data.StickerPackEntity) {}

    /** Remove an uninstalled sticker pack from `%settings` (`sticker-packs`). */
    suspend fun deleteStickerPack(packId: String) {}

    /** Push updated `sortOrder` for installed sticker packs. */
    suspend fun pushStickerPackOrder(packs: List<io.nisfeb.talon.data.StickerPackEntity>) {}

    companion object {
        const val DESK = "talon"
    }
}
