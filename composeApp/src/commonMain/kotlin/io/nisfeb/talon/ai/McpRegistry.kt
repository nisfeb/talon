package io.nisfeb.talon.ai

import io.ktor.client.HttpClient
import io.nisfeb.talon.ui.isLocalMcpSupported
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.nowMs
import io.nisfeb.talon.util.problemOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** How an MCP server is reached. */
@Serializable
enum class McpTransportKind {
    /** Built-in Urbit ship Eyre `/mcp` endpoint (reuses session cookie). */
    ShipEyre,
    /** Any external Streamable HTTP (MCP 2025-11-25) HTTPS endpoint. */
    StreamableHttp,
    /** Local Desktop child-process `stdio` server (Desktop only). */
    Stdio,
}

/** Trust posture for an MCP server's non-destructive write tools. */
@Serializable
enum class McpTrustPolicy {
    /** Reads run automatically; writes prompt for confirmation. */
    AskOnWrites,
    /** Only read-only tools are exposed; all write tools are filtered out. */
    ReadOnlyOnly,
    /** Reads and non-destructive writes run without prompting (destructive tools still always prompt). */
    TrustAll,
}

/** Talon surfaces that can consume an MCP server's tools. */
@Serializable
enum class McpSurface {
    Assistant,
    Loops,
    Voice,
}

/**
 * Configuration for one MCP server (either the built-in ship preset, an
 * external Streamable HTTP server, or a Desktop local `stdio` server).
 *
 * [surfaces] lists where this server is active; [approvedSurfaces] tracks
 * sticky one-time user opt-in for elevated surfaces (`Voice` and `Loops`)
 * so once approved, Talon never re-prompts for that server + surface.
 */
@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val transport: McpTransportKind = McpTransportKind.StreamableHttp,
    val url: String = "",
    val command: String = "",
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val bearerToken: String = "",
    val headers: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val trustPolicy: McpTrustPolicy = McpTrustPolicy.AskOnWrites,
    val disabledTools: Set<String> = emptySet(),
    val surfaces: Set<McpSurface> = setOf(McpSurface.Assistant),
    val approvedSurfaces: Set<McpSurface> = setOf(McpSurface.Assistant),
    /** When true, this server never leaves the device via `%settings` sync (e.g. URLs with embedded path secrets). */
    val localOnly: Boolean = false,
    /** Epoch millis of the last user edit to synced fields (`name`, `url`, `transport`, `localOnly`), for per-id sync merge. */
    val updatedAt: Long = 0L,
) {
    /** External servers have untrusted outputs wrapped in `<quoted>` tags. */
    val isExternal: Boolean get() = transport != McpTransportKind.ShipEyre

    /** Whether this server can run on the current platform. */
    val supportedHere: Boolean get() = transport != McpTransportKind.Stdio || isLocalMcpSupported

    /** Whether this server definition should travel in cross-device `%settings` sync. */
    val isSyncable: Boolean
        get() = transport != McpTransportKind.Stdio && !localOnly && id != SHIP_SERVER_ID

    /** Whether enabling [surface] requires a first-time opt-in confirmation. */
    fun needsApproval(surface: McpSurface): Boolean =
        surface != McpSurface.Assistant && surface !in approvedSurfaces

    /** Enable [surface] and record sticky approval so future toggles don't re-ask. */
    fun approveAndEnable(surface: McpSurface): McpServerConfig =
        copy(surfaces = surfaces + surface, approvedSurfaces = approvedSurfaces + surface)

    /** Toggle [surface] off while preserving sticky approval in [approvedSurfaces]. */
    fun disableSurface(surface: McpSurface): McpServerConfig =
        copy(surfaces = surfaces - surface)

    /** Toggle a single tool name on or off for this server. */
    fun withToolEnabled(toolName: String, on: Boolean): McpServerConfig =
        copy(disabledTools = if (on) disabledTools - toolName else disabledTools + toolName)

    /**
     * Return a copy guaranteed to contain zero credentials, secret headers, or
     * stdio env vars so secrets never enter `%settings` sync payloads or
     * plaintext config files once migrated to [McpSecretStore].
     */
    fun strippedForSync(): McpServerConfig = copy(
        bearerToken = "",
        headers = emptyMap(),
        env = emptyMap(),
    )

    /** HTTP headers merging static/OAuth credentials from [secrets] with any legacy inline headers. */
    fun resolvedHeaders(secrets: McpServerSecrets = McpServerSecrets.Empty): Map<String, String> = buildMap {
        putAll(headers)
        putAll(secrets.headers)
        val token = secrets.oauthAccessToken.trim()
            .ifBlank { secrets.bearerToken.trim() }
            .ifBlank { bearerToken.trim() }
        if (token.isNotBlank() && keys.none { it.equals("Authorization", ignoreCase = true) }) {
            put("Authorization", "Bearer $token")
        }
    }

    /** Stdio subprocess environment merging secret store `env` over any legacy inline `env`. */
    fun resolvedEnv(secrets: McpServerSecrets = McpServerSecrets.Empty): Map<String, String> = buildMap {
        putAll(env)
        putAll(secrets.env)
    }

    /**
     * Non-secret fingerprint of connection-affecting fields for [McpHub] cache
     * invalidation. Deliberately omits raw OAuth access/refresh tokens because
     * [McpClient.resolveHeaders] supplies fresh headers per request without
     * needing to tear down the session.
     */
    internal fun connectionKey(secrets: McpServerSecrets = McpServerSecrets.Empty): String = when (transport) {
        McpTransportKind.StreamableHttp -> listOf(
            id,
            transport.name,
            url,
            secrets.oauthIssuer,
            secrets.oauthResource,
        ).joinToString("|")
        McpTransportKind.Stdio -> listOf(
            id,
            transport.name,
            command,
            args.joinToString("\u0000"),
            secrets.envDigest(env),
        ).joinToString("|")
        McpTransportKind.ShipEyre -> listOf(
            id,
            transport.name,
            secrets.headersDigest(resolvedHeaders(secrets)),
        ).joinToString("|")
    }

    companion object {
        const val SHIP_SERVER_ID = "ship-mcp"

        /** Built-in default entry representing the user's own Urbit ship `/mcp`. */
        fun shipDefault(): McpServerConfig = McpServerConfig(
            id = SHIP_SERVER_ID,
            name = "This node (/mcp)",
            transport = McpTransportKind.ShipEyre,
            enabled = true,
            trustPolicy = McpTrustPolicy.AskOnWrites,
            surfaces = setOf(McpSurface.Assistant),
            approvedSurfaces = setOf(McpSurface.Assistant),
        )

        /** Ensure the built-in ship preset exists alongside user-configured servers. */
        fun withShipDefault(configured: List<McpServerConfig>): List<McpServerConfig> =
            if (configured.any { it.id == SHIP_SERVER_ID }) configured
            else listOf(shipDefault()) + configured
    }
}

const val MCP_SYNC_SCHEMA_VERSION = 1

/**
 * Device-local sync state persisted alongside `mcpServers`:
 *  - [tombstones]: deleted syncable server ids -> deletion epoch millis.
 *  - [unknownEntriesJson]: raw JSON strings for undecodable/future server
 *    entries from newer clients so this client never wipes them fleet-wide.
 *  - [extraFieldsJson]: serverId -> JSON object string of unknown future fields
 *    preserved on decodable server entries.
 */
@Serializable
data class McpSyncMetadata(
    val tombstones: Map<String, Long> = emptyMap(),
    val unknownEntriesJson: List<String> = emptyList(),
    val extraFieldsJson: Map<String, String> = emptyMap(),
) {
    fun recordingDeletion(serverId: String, deletedAtMs: Long = nowMs()): McpSyncMetadata = copy(
        tombstones = tombstones + (serverId to maxOf(tombstones[serverId] ?: 0L, deletedAtMs)),
        extraFieldsJson = extraFieldsJson - serverId,
    )

    fun clearingTombstone(serverId: String): McpSyncMetadata =
        if (serverId in tombstones) copy(tombstones = tombstones - serverId) else this

    /**
     * Update sync metadata when saving a created or edited [McpServerConfig]:
     *  - Switching an existing syncable server to non-syncable (e.g. toggling
     *    `localOnly` "Don't sync" from `false` -> `true`) records a deletion
     *    tombstone so its URL is removed from `%settings` on the ship while
     *    keeping the local entry intact.
     *  - Saving a syncable server (including toggling `localOnly` from
     *    `true` -> `false`) clears any local tombstone for its `id`.
     */
    fun updatedForServerSave(
        previous: McpServerConfig?,
        updated: McpServerConfig,
        nowMs: Long = nowMs(),
    ): McpSyncMetadata = when {
        previous != null && previous.isSyncable && !updated.isSyncable ->
            recordingDeletion(updated.id, maxOf(updated.updatedAt, nowMs))
        updated.isSyncable ->
            clearingTombstone(updated.id)
        else -> this
    }

    companion object {
        val Empty = McpSyncMetadata()
    }
}

/** One synced MCP server entry on the `%settings` wire (server list & URLs ONLY). */
data class SyncedMcpServerEntry(
    val id: String,
    val name: String,
    val transport: McpTransportKind,
    val url: String,
    val updatedAt: Long = 0L,
    val extraFields: Map<String, JsonElement> = emptyMap(),
)

/** Decoded `ui-prefs/mcp-servers` sync payload (`schemaVersion: 1`, plus legacy v0 support). */
data class McpSyncPayload(
    val schemaVersion: Int = MCP_SYNC_SCHEMA_VERSION,
    val servers: List<SyncedMcpServerEntry> = emptyList(),
    val deleted: Map<String, Long> = emptyMap(),
    val unknownEntries: List<JsonElement> = emptyList(),
)

/** Outcome of merging remote `%settings` MCP servers into local state. */
data class McpSyncMergeResult(
    val servers: List<McpServerConfig>,
    val metadata: McpSyncMetadata,
    val deletedServerIds: Set<String> = emptySet(),
    val originChangedServerIds: Set<String> = emptySet(),
    val shouldPushBack: Boolean = false,
)

/**
 * Wire codec for `ui-prefs/mcp-servers` (`schemaVersion: 1`).
 *
 * Syncs ONLY server identity and endpoint URL (`id`, `name`, `transport`, `url`,
 * `updatedAt`) plus deletion tombstones and preserved unknown JSON from newer
 * builds. Strictly excludes secrets (`bearerToken`, `headers`, `env`),
 * device-local security settings (`trustPolicy`, `approvedSurfaces`, `surfaces`,
 * `enabled`, `disabledTools`), Desktop `Stdio` servers, built-in `ship-mcp`,
 * and servers marked `localOnly` ("Don't sync").
 */
object McpSyncCodec {
    private val KNOWN_SYNC_KEYS = setOf("id", "name", "transport", "url", "updatedAt")
    private val NEVER_SYNC_KEYS = setOf(
        "bearerToken",
        "headers",
        "env",
        "command",
        "args",
        "trustPolicy",
        "approvedSurfaces",
        "surfaces",
        "enabled",
        "disabledTools",
        "localOnly",
    )

    fun hasAnySyncableContent(
        servers: List<McpServerConfig>,
        metadata: McpSyncMetadata = McpSyncMetadata.Empty,
    ): Boolean =
        servers.any { it.isSyncable } ||
            metadata.tombstones.isNotEmpty() ||
            metadata.unknownEntriesJson.isNotEmpty()

    fun encodePayload(
        servers: List<McpServerConfig>,
        metadata: McpSyncMetadata = McpSyncMetadata.Empty,
    ): JsonObject = buildJsonObject {
        put("schemaVersion", MCP_SYNC_SCHEMA_VERSION)
        put(
            "servers",
            buildJsonArray {
                for (srv in servers) {
                    if (!srv.isSyncable) continue
                    val extras = parseExtraFields(metadata.extraFieldsJson[srv.id])
                    add(
                        buildJsonObject {
                            for ((k, v) in extras) {
                                if (k !in KNOWN_SYNC_KEYS && k !in NEVER_SYNC_KEYS) put(k, v)
                            }
                            put("id", srv.id)
                            put("name", srv.name)
                            put("transport", srv.transport.name)
                            put("url", srv.url)
                            put("updatedAt", srv.updatedAt)
                        },
                    )
                }
                for (raw in metadata.unknownEntriesJson) {
                    runCatching { Json.parseToJsonElement(raw) }.getOrNull()?.let { add(it) }
                }
            },
        )
        if (metadata.tombstones.isNotEmpty()) {
            put(
                "deleted",
                buildJsonObject {
                    metadata.tombstones.entries.sortedBy { it.key }.forEach { (id, ts) ->
                        put(id, ts)
                    }
                },
            )
        }
    }

    fun decodePayload(obj: JsonObject): McpSyncPayload? {
        val rawServers = obj["servers"] as? JsonArray
        val rawDeleted = obj["deleted"] as? JsonObject
        if (rawServers == null && rawDeleted == null) return null

        val schemaVersion = obj["schemaVersion"]?.jsonPrimitive?.intOrNull ?: 0
        val deleted = buildMap {
            rawDeleted?.forEach { (k, v) ->
                val ts = v.jsonPrimitive.longOrNull
                if (k.isNotBlank() && ts != null && ts >= 0L) put(k, ts)
            }
        }
        val servers = mutableListOf<SyncedMcpServerEntry>()
        val unknown = mutableListOf<JsonElement>()
        val seenIds = HashSet<String>()

        for (el in rawServers.orEmpty()) {
            val item = el as? JsonObject
            if (item == null) {
                unknown += el
                continue
            }
            val transportRaw = item["transport"]?.jsonPrimitive?.contentOrNull
            if (transportRaw == McpTransportKind.Stdio.name) {
                // Never import Desktop stdio commands from remote wire payloads.
                continue
            }
            val id = item["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = item["name"]?.jsonPrimitive?.contentOrNull
            val transport = when (transportRaw) {
                null -> McpTransportKind.StreamableHttp
                else -> runCatching { McpTransportKind.valueOf(transportRaw) }.getOrNull()
            }
            if (id == null || name == null || transport == null) {
                // Future server type or unknown shape — preserve verbatim!
                unknown += item
                continue
            }
            if (id == McpServerConfig.SHIP_SERVER_ID || transport == McpTransportKind.ShipEyre) {
                continue
            }
            if (!seenIds.add(id)) continue
            val url = item["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val updatedAt = item["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L
            val extras = item.filterKeys { it !in KNOWN_SYNC_KEYS && it !in NEVER_SYNC_KEYS }
            servers += SyncedMcpServerEntry(
                id = id,
                name = name,
                transport = transport,
                url = url,
                updatedAt = updatedAt,
                extraFields = extras,
            )
        }

        return McpSyncPayload(
            schemaVersion = schemaVersion,
            servers = servers,
            deleted = deleted,
            unknownEntries = unknown,
        )
    }

    internal fun parseExtraFields(raw: String?): Map<String, JsonElement> {
        if (raw.isNullOrBlank()) return emptyMap()
        val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyMap()
        return obj.filterKeys { it !in KNOWN_SYNC_KEYS && it !in NEVER_SYNC_KEYS }
    }

    internal fun encodeExtraFields(fields: Map<String, JsonElement>): String? {
        val clean = fields.filterKeys { it !in KNOWN_SYNC_KEYS && it !in NEVER_SYNC_KEYS }
        if (clean.isEmpty()) return null
        return JsonObject(clean).toString()
    }
}

/**
 * Prepare local MCP server definitions for cross-device `%settings` sync:
 *  - Excludes Desktop-local [McpTransportKind.Stdio] entries, built-in ship
 *    preset, and servers marked `localOnly` ("Don't sync").
 *  - Scrubs all credentials (`bearerToken`, `headers`, `env`) and resets
 *    device-local trust/surface fields to defaults.
 */
fun List<McpServerConfig>.forCrossDeviceSync(): List<McpServerConfig> =
    filter { it.isSyncable }.map { srv ->
        McpServerConfig(
            id = srv.id,
            name = srv.name,
            transport = srv.transport,
            url = srv.url,
            updatedAt = srv.updatedAt,
        )
    }

/**
 * Per-`id` merge of pulled remote `%settings` MCP server payload with local
 * state:
 *  - Servers added offline or on another device are merged by `id` (never wiped).
 *  - Conflicts resolve per `id` using `updatedAt` timestamps and deletion tombstones.
 *  - Strictly keeps `trustPolicy`, `approvedSurfaces`, `surfaces`, `enabled`,
 *    `disabledTools`, `localOnly`, `Stdio`, and `ship-mcp` device-local.
 *  - Reports [McpSyncMergeResult.deletedServerIds] so callers can clean up
 *    orphaned secrets and [McpSyncMergeResult.originChangedServerIds] so callers
 *    drop OAuth/bearer tokens bound to a previous URL origin.
 *  - Preserves undecodable/future server entries and unknown JSON fields verbatim.
 */
fun mergeRemoteMcpServers(
    local: List<McpServerConfig>,
    localMetadata: McpSyncMetadata = McpSyncMetadata.Empty,
    remote: McpSyncPayload,
): McpSyncMergeResult {
    val mergedTombstones = LinkedHashMap<String, Long>()
    for ((id, ts) in localMetadata.tombstones) {
        mergedTombstones[id] = ts
    }
    for ((id, ts) in remote.deleted) {
        val cur = mergedTombstones[id]
        if (cur == null || ts > cur) mergedTombstones[id] = ts
    }

    val preservedLocalOnly = mutableListOf<McpServerConfig>()
    val localOnlyIds = HashSet<String>()
    val localSyncableById = LinkedHashMap<String, McpServerConfig>()
    for (srv in local) {
        if (srv.isSyncable) {
            localSyncableById[srv.id] = srv
        } else {
            preservedLocalOnly += srv
            localOnlyIds += srv.id
        }
    }

    val remoteById = LinkedHashMap<String, SyncedMcpServerEntry>()
    for (entry in remote.servers) {
        if (entry.transport == McpTransportKind.Stdio || entry.id == McpServerConfig.SHIP_SERVER_ID) continue
        if (entry.id in localOnlyIds) continue
        remoteById[entry.id] = entry
    }

    val mergedSyncable = mutableListOf<McpServerConfig>()
    val mergedExtras = LinkedHashMap<String, String>()
    val deletedServerIds = LinkedHashSet<String>()
    val originChangedIds = LinkedHashSet<String>()

    val allIds = LinkedHashSet<String>().apply {
        addAll(localSyncableById.keys)
        addAll(remoteById.keys)
    }

    for (id in allIds) {
        val loc = localSyncableById[id]
        val rem = remoteById[id]
        val tombAt = mergedTombstones[id]

        val locSurvivesTombstone = loc != null && (tombAt == null || loc.updatedAt > tombAt)
        val remSurvivesTombstone = rem != null && (tombAt == null || rem.updatedAt > tombAt)

        if (tombAt != null && !locSurvivesTombstone && !remSurvivesTombstone) {
            if (loc != null) deletedServerIds += id
            continue
        }
        if (tombAt != null) {
            // Re-created after deletion: clear obsolete tombstone.
            mergedTombstones.remove(id)
        }

        val effLoc = loc.takeIf { locSurvivesTombstone }
        val effRem = rem.takeIf { remSurvivesTombstone }

        val localExtra = McpSyncCodec.parseExtraFields(localMetadata.extraFieldsJson[id])
        val remoteExtra = effRem?.extraFields.orEmpty()

        val chosen = when {
            effLoc != null && effRem == null -> {
                McpSyncCodec.encodeExtraFields(localExtra)?.let { mergedExtras[id] = it }
                effLoc
            }
            effLoc == null && effRem != null -> {
                McpSyncCodec.encodeExtraFields(remoteExtra)?.let { mergedExtras[id] = it }
                McpServerConfig(
                    id = effRem.id,
                    name = effRem.name,
                    transport = effRem.transport,
                    url = effRem.url,
                    updatedAt = effRem.updatedAt,
                )
            }
            effLoc != null && effRem != null -> {
                val remoteWins = effRem.updatedAt > effLoc.updatedAt ||
                    (effLoc.updatedAt == 0L && effRem.updatedAt == 0L)
                if (remoteWins) {
                    if (McpOAuth.originChanged(effLoc.url, effRem.url)) {
                        originChangedIds += id
                    }
                    McpSyncCodec.encodeExtraFields(localExtra + remoteExtra)?.let { mergedExtras[id] = it }
                    effLoc.copy(
                        name = effRem.name,
                        transport = effRem.transport,
                        url = effRem.url,
                        updatedAt = effRem.updatedAt,
                    )
                } else {
                    McpSyncCodec.encodeExtraFields(remoteExtra + localExtra)?.let { mergedExtras[id] = it }
                    effLoc
                }
            }
            else -> continue
        }
        mergedSyncable += chosen
    }

    // Preserve undecodable/unknown server entries from both local metadata and remote payload.
    val unknownById = LinkedHashMap<String, JsonElement>()
    val anonymousUnknown = mutableListOf<JsonElement>()
    fun recordUnknown(el: JsonElement) {
        val obj = el as? JsonObject
        val uid = obj?.get("id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        if (uid != null) {
            val tomb = mergedTombstones[uid]
            val uTs = obj["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L
            if (tomb != null && uTs <= tomb) return
            if (uid in localOnlyIds || mergedSyncable.any { it.id == uid }) return
            unknownById[uid] = el
        } else if (el !in anonymousUnknown) {
            anonymousUnknown += el
        }
    }
    localMetadata.unknownEntriesJson.forEach { raw ->
        runCatching { Json.parseToJsonElement(raw) }.getOrNull()?.let(::recordUnknown)
    }
    remote.unknownEntries.forEach(::recordUnknown)
    val mergedUnknownElements = unknownById.values.toList() + anonymousUnknown
    val mergedUnknownJson = mergedUnknownElements.map { it.toString() }

    val mergedMetadata = McpSyncMetadata(
        tombstones = mergedTombstones,
        unknownEntriesJson = mergedUnknownJson,
        extraFieldsJson = mergedExtras,
    )

    // Keep ship-mcp first (if present locally), then merged syncable servers, then local-only/Stdio.
    val shipFirst = preservedLocalOnly.filter { it.id == McpServerConfig.SHIP_SERVER_ID }
    val otherLocalOnly = preservedLocalOnly.filter { it.id != McpServerConfig.SHIP_SERVER_ID }
    val mergedServers = shipFirst + mergedSyncable + otherLocalOnly

    // Push back only when merged synced state differs from what remote already holds
    // (e.g., local offline additions, newer local edits, or local tombstones).
    val mergedSyncedMap = mergedSyncable.associate { s ->
        s.id to SyncedMcpServerEntry(
            id = s.id,
            name = s.name,
            transport = s.transport,
            url = s.url,
            updatedAt = s.updatedAt,
            extraFields = McpSyncCodec.parseExtraFields(mergedExtras[s.id]),
        )
    }
    val remoteSyncedMap = remoteById
    val remoteHasTombstonedLocalOnly = remote.servers.any { entry ->
        entry.id in localOnlyIds && (mergedTombstones[entry.id]?.let { tomb -> entry.updatedAt <= tomb } == true)
    }
    val shouldPushBack = mergedSyncedMap != remoteSyncedMap ||
        mergedTombstones != remote.deleted ||
        mergedUnknownElements.toSet() != remote.unknownEntries.toSet() ||
        remoteHasTombstonedLocalOnly

    return McpSyncMergeResult(
        servers = mergedServers,
        metadata = mergedMetadata,
        deletedServerIds = deletedServerIds,
        originChangedServerIds = originChangedIds,
        shouldPushBack = shouldPushBack,
    )
}

/**
 * Apply credential cleanup required after a remote `%settings` merge:
 *  - Remove orphaned secrets for servers deleted by remote tombstones.
 *  - Drop OAuth and bearer tokens for servers whose URL origin changed.
 */
fun applyMcpSyncSideEffects(
    result: McpSyncMergeResult,
    secretStore: McpSecretStore,
) {
    for (id in result.deletedServerIds) {
        secretStore.remove(id)
    }
    for (id in result.originChangedServerIds) {
        val current = secretStore.get(id)
        val cleared = current.clearedAuthTokens()
        if (cleared.hasAnySecret) {
            secretStore.put(id, cleared)
        } else {
            secretStore.remove(id)
        }
    }
}

/**
 * Convenience overload for merging a raw list of remote [McpServerConfig] entries
 * (used by legacy callers and unit tests).
 */
fun mergeRemoteMcpServers(
    local: List<McpServerConfig>,
    remote: List<McpServerConfig>,
    secretStore: McpSecretStore? = null,
): List<McpServerConfig> {
    val payload = McpSyncPayload(
        servers = remote
            .filter { it.transport != McpTransportKind.Stdio && it.id != McpServerConfig.SHIP_SERVER_ID }
            .map {
                SyncedMcpServerEntry(
                    id = it.id,
                    name = it.name,
                    transport = it.transport,
                    url = it.url,
                    updatedAt = it.updatedAt,
                )
            },
    )
    val result = mergeRemoteMcpServers(local = local, localMetadata = McpSyncMetadata.Empty, remote = payload)
    if (secretStore != null) applyMcpSyncSideEffects(result, secretStore)
    return result.servers
}

/** Live discovery result for one configured MCP server. */
data class ConnectedMcpServer(
    val config: McpServerConfig,
    val connection: McpConnection?,
    val tools: List<McpToolDef> = emptyList(),
    val resources: List<McpResourceDef> = emptyList(),
    val prompts: List<McpPromptDef> = emptyList(),
    val error: String? = null,
) {
    val ok: Boolean get() = connection != null && error == null

    /** Agent tools for this server respecting disabled tools, annotations, and trust policy. */
    fun agentTools(
        onImages: ((toolName: String, List<AgentImage>) -> Unit)? = null,
    ): List<Tool> {
        val conn = connection ?: return emptyList()
        return mcpAgentTools(
            connection = conn,
            defs = tools,
            serverName = config.name,
            trustPolicy = config.trustPolicy,
            disabledTools = config.disabledTools,
            quoteOutputs = config.isExternal,
            onImages = onImages,
        )
    }
}

/** Result of a Settings "Test connection" probe. */
data class McpTestSummary(
    val toolCount: Int,
    val resourceCount: Int,
    val promptCount: Int,
)

/**
 * Multi-server MCP connection cache and lifecycle manager shared across
 * Assistant, Loops, and Voice. Caches healthy connections across navigation
 * (so reopening Assistant is instant) while supporting explicit [refresh] and
 * automatic re-listing when a server signals `notifications/tools/list_changed`.
 */
object McpHub {
    private const val TAG = "McpHub"

    private data class Cached(
        val shipHttp: HttpClient?,
        val shipBase: String?,
        val connKey: String,
        val server: ConnectedMcpServer,
    )

    private val lock = Mutex()
    private val cache = mutableMapOf<String, Cached>()

    /**
     * Connect (or reuse cached connections for) every enabled server opted
     * into [surface]. Passing [forceRefresh] = true closes cached connections
     * and performs a fresh `initialize` + `tools/list` + `resources/list` + `prompts/list`.
     */
    suspend fun connectAll(
        configs: List<McpServerConfig>,
        surface: McpSurface,
        shipHttp: HttpClient?,
        shipBaseUrl: String?,
        bareHttp: HttpClient,
        forceRefresh: Boolean = false,
        secretStore: McpSecretStore = McpSecretStores.default,
        nowMsProvider: () -> Long = ::nowMs,
    ): List<ConnectedMcpServer> {
        val active = McpServerConfig.withShipDefault(configs).filter { cfg ->
            cfg.enabled && cfg.supportedHere && surface in cfg.surfaces &&
                (cfg.transport != McpTransportKind.ShipEyre || (shipHttp != null && !shipBaseUrl.isNullOrBlank()))
        }
        return coroutineScope {
            active.map { cfg ->
                async { connectOne(cfg, shipHttp, shipBaseUrl, bareHttp, forceRefresh, secretStore, nowMsProvider) }
            }.awaitAll()
        }
    }

    /** Flatten all agent tools (including `list_mcp_resources` / `read_mcp_resource`) from [servers]. */
    fun allTools(
        servers: List<ConnectedMcpServer>,
        onImages: ((toolName: String, List<AgentImage>) -> Unit)? = null,
    ): List<Tool> =
        servers.flatMap { it.agentTools(onImages = onImages) } + mcpResourceTools(servers)

    /** Map sanitized MCP tool names to their owning server name (for timeline badges). */
    fun toolServerMap(servers: List<ConnectedMcpServer>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (srv in servers) {
            if (!srv.ok) continue
            for (t in srv.agentTools()) {
                if (t.spec.name !in out) out[t.spec.name] = srv.config.name
            }
        }
        if (servers.any { it.ok && it.resources.isNotEmpty() }) {
            if ("list_mcp_resources" !in out) out["list_mcp_resources"] = "MCP"
            if ("read_mcp_resource" !in out) out["read_mcp_resource"] = "MCP"
        }
        return out
    }

    /** All advertised resources across [servers], paired with their owning server. */
    fun allResources(servers: List<ConnectedMcpServer>): List<Pair<ConnectedMcpServer, McpResourceDef>> =
        servers.flatMap { srv -> srv.resources.map { srv to it } }

    /** All advertised prompts across [servers], paired with their server name & connection. */
    fun allPrompts(servers: List<ConnectedMcpServer>): List<Pair<ConnectedMcpServer, McpPromptDef>> =
        servers.flatMap { srv -> srv.prompts.map { srv to it } }

    /** Probe a single server config (used by Settings "Test connection") and immediately close it. */
    suspend fun testServer(
        config: McpServerConfig,
        shipHttp: HttpClient?,
        shipBaseUrl: String?,
        bareHttp: HttpClient,
        secretStore: McpSecretStore = McpSecretStores.default,
        nowMsProvider: () -> Long = ::nowMs,
    ): Result<McpTestSummary> = runCatching {
        val secrets = resolveFreshSecrets(config, bareHttp, secretStore, nowMsProvider)
        val conn = buildConnection(config, secrets, shipHttp, shipBaseUrl, bareHttp, secretStore, nowMsProvider)
            ?: error("Unsupported transport on this device")
        try {
            conn.initialize()
            val tools = conn.listTools()
            val resources = runCatching { conn.listResources() }.getOrDefault(emptyList())
            val prompts = runCatching { conn.listPrompts() }.getOrDefault(emptyList())
            McpTestSummary(tools.size, resources.size, prompts.size)
        } finally {
            runCatching { conn.close() }
        }
    }

    /** Evict and close the cached connection for a single server (e.g. after OAuth sign-in/out). */
    suspend fun evict(serverId: String) {
        val old = lock.withLock { cache.remove(serverId) }
        old?.server?.connection?.let { runCatching { it.close() } }
    }

    /** Close and evict all cached MCP connections (e.g. on sign-out or test reset). */
    suspend fun clearAll() {
        val old = lock.withLock { cache.values.toList().also { cache.clear() } }
        old.forEach { runCatching { it.server.connection?.close() } }
    }

    private suspend fun resolveFreshSecrets(
        cfg: McpServerConfig,
        bareHttp: HttpClient,
        secretStore: McpSecretStore,
        nowMsProvider: () -> Long,
    ): McpServerSecrets = if (cfg.transport == McpTransportKind.StreamableHttp) {
        McpOAuth.refreshIfNeeded(bareHttp, cfg, secretStore, nowMsProvider)
    } else {
        secretStore.get(cfg.id)
    }

    private suspend fun connectOne(
        cfg: McpServerConfig,
        shipHttp: HttpClient?,
        shipBaseUrl: String?,
        bareHttp: HttpClient,
        forceRefresh: Boolean,
        secretStore: McpSecretStore,
        nowMsProvider: () -> Long,
    ): ConnectedMcpServer {
        val secrets = runCatching {
            resolveFreshSecrets(cfg, bareHttp, secretStore, nowMsProvider)
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            val stale = lock.withLock { cache.remove(cfg.id) }
            stale?.server?.connection?.let { runCatching { it.close() } }
            Log.w(TAG, "MCP server '${cfg.name}' failed to resolve credentials", e)
            return ConnectedMcpServer(cfg, null, error = e.message?.takeIf { it.isNotBlank() } ?: "Sign in again")
        }
        val key = cfg.connectionKey(secrets)
        val shipKeyHttp = if (cfg.transport == McpTransportKind.ShipEyre) shipHttp else null
        val shipKeyBase = if (cfg.transport == McpTransportKind.ShipEyre) shipBaseUrl else null

        val hit = lock.withLock { cache[cfg.id] }
        if (!forceRefresh && hit != null && hit.connKey == key && hit.shipHttp === shipKeyHttp && hit.shipBase == shipKeyBase && hit.server.ok) {
            val conn = hit.server.connection
            if (conn != null && !conn.toolsChanged) {
                return hit.server.copy(config = cfg)
            }
            // Server signaled notifications/tools/list_changed: refresh tool list on the live session.
            if (conn != null) {
                val refreshed = runCatching {
                    val tools = conn.listTools()
                    val resources = runCatching { conn.listResources() }.getOrDefault(hit.server.resources)
                    val prompts = runCatching { conn.listPrompts() }.getOrDefault(hit.server.prompts)
                    hit.server.copy(config = cfg, tools = tools, resources = resources, prompts = prompts)
                }.getOrNull()
                if (refreshed != null) {
                    lock.withLock { cache[cfg.id] = hit.copy(server = refreshed) }
                    return refreshed
                }
            }
        }

        // Tear down any superseded connection for this server id.
        if (hit != null) {
            lock.withLock { if (cache[cfg.id] === hit) cache.remove(cfg.id) }
            runCatching { hit.server.connection?.close() }
        }

        val conn = runCatching {
            buildConnection(cfg, secrets, shipHttp, shipBaseUrl, bareHttp, secretStore, nowMsProvider)
        }
            .getOrElse { e ->
                if (e is CancellationException) throw e
                return ConnectedMcpServer(cfg, null, error = problemOf("${cfg.name} unavailable", e).line)
            }
            ?: return ConnectedMcpServer(cfg, null, error = "${cfg.name} is not supported on this device")

        return try {
            conn.initialize()
            val tools = conn.listTools()
            val resources = runCatching { conn.listResources() }.getOrDefault(emptyList())
            val prompts = runCatching { conn.listPrompts() }.getOrDefault(emptyList())
            val connected = ConnectedMcpServer(cfg, conn, tools, resources, prompts)
            lock.withLock { cache[cfg.id] = Cached(shipKeyHttp, shipKeyBase, key, connected) }
            connected
        } catch (e: CancellationException) {
            runCatching { conn.close() }
            throw e
        } catch (e: Throwable) {
            runCatching { conn.close() }
            Log.w(TAG, "MCP server '${cfg.name}' failed to connect", e)
            val errMsg = if (e is OAuthReauthRequiredException) {
                e.message?.takeIf { it.isNotBlank() } ?: "Sign in again"
            } else {
                problemOf("${cfg.name} unavailable", e).line
            }
            ConnectedMcpServer(cfg, null, error = errMsg)
        }
    }

    private fun buildConnection(
        cfg: McpServerConfig,
        secrets: McpServerSecrets,
        shipHttp: HttpClient?,
        shipBaseUrl: String?,
        bareHttp: HttpClient,
        secretStore: McpSecretStore,
        nowMsProvider: () -> Long,
    ): McpConnection? = when (cfg.transport) {
        McpTransportKind.ShipEyre -> {
            val h = shipHttp ?: return null
            val b = shipBaseUrl?.takeIf { it.isNotBlank() } ?: return null
            McpClient(h, b, fullEndpointUrl = false, extraHeaders = cfg.resolvedHeaders(secrets))
        }
        McpTransportKind.StreamableHttp -> {
            val u = cfg.url.trim()
            require(u.startsWith("https://") || u.startsWith("http://")) { "MCP URL must start with https:// or http://" }
            McpClient(
                http = bareHttp,
                baseUrl = u,
                fullEndpointUrl = true,
                extraHeaders = cfg.resolvedHeaders(secrets),
                resolveHeaders = {
                    val fresh = McpOAuth.refreshIfNeeded(bareHttp, cfg, secretStore, nowMsProvider)
                    cfg.resolvedHeaders(fresh)
                },
                onUnauthorized = {
                    val before = secretStore.get(cfg.id)
                    if (before.oauthRefreshToken.isBlank()) {
                        null
                    } else {
                        val refreshed = McpOAuth.refreshIfNeeded(
                            http = bareHttp,
                            config = cfg,
                            secretStore = secretStore,
                            nowMsProvider = nowMsProvider,
                            forceRefresh = true,
                        )
                        if (refreshed.oauthAccessToken.isNotBlank()) cfg.resolvedHeaders(refreshed) else null
                    }
                },
            )
        }
        McpTransportKind.Stdio -> {
            val cmd = cfg.command.trim()
            require(cmd.isNotBlank()) { "MCP stdio command cannot be blank" }
            createStdioMcpConnection(cmd, cfg.args, cfg.resolvedEnv(secrets))
        }
    }
}
