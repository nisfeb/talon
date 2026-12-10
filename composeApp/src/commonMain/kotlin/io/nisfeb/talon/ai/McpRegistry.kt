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
) {
    /** External servers have untrusted outputs wrapped in `<quoted>` tags. */
    val isExternal: Boolean get() = transport != McpTransportKind.ShipEyre

    /** Whether this server can run on the current platform. */
    val supportedHere: Boolean get() = transport != McpTransportKind.Stdio || isLocalMcpSupported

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
     * Return a copy guaranteed to contain zero credentials or secret headers
     * so secrets never enter `%settings` sync payloads or plaintext config files.
     */
    fun strippedForSync(): McpServerConfig = copy(
        bearerToken = "",
        headers = emptyMap(),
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

    /** Fingerprint of connection-affecting fields for cache invalidation. */
    internal fun connectionKey(secrets: McpServerSecrets = McpServerSecrets.Empty): String =
        listOf(
            id,
            transport.name,
            url,
            command,
            args.joinToString("\u0000"),
            env.entries.sortedBy { it.key }.joinToString(),
            bearerToken,
            headers.entries.sortedBy { it.key }.joinToString(),
            secrets.fingerprint(),
        ).joinToString("|")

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

/**
 * Prepare local MCP server definitions for cross-device `%settings` sync:
 *  - Excludes Desktop-local [McpTransportKind.Stdio] entries so phones never see broken commands.
 *  - Scrubs all credentials (`bearerToken`, `headers`, `env`) via [McpServerConfig.strippedForSync].
 */
fun List<McpServerConfig>.forCrossDeviceSync(): List<McpServerConfig> =
    filter { it.transport != McpTransportKind.Stdio }
        .map { it.strippedForSync().copy(env = emptyMap()) }

/**
 * Merge pulled remote MCP server definitions from `%settings` with this device's
 * local servers:
 *  - Remote non-Stdio definitions are scrubbed (never trusting wire data) and applied.
 *  - Local Desktop [McpTransportKind.Stdio] entries are always preserved untouched.
 *  - Local credentials in [McpSecretStore] (keyed by server id) remain untouched.
 */
fun mergeRemoteMcpServers(
    local: List<McpServerConfig>,
    remote: List<McpServerConfig>,
): List<McpServerConfig> {
    val cleanRemote = remote
        .filter { it.transport != McpTransportKind.Stdio }
        .map { it.strippedForSync().copy(env = emptyMap()) }
    val remoteIds = cleanRemote.mapTo(HashSet()) { it.id }
    val localStdio = local.filter { it.transport == McpTransportKind.Stdio && it.id !in remoteIds }
    return cleanRemote + localStdio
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
        val secrets = resolveFreshSecrets(cfg, bareHttp, secretStore, nowMsProvider)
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
            ConnectedMcpServer(cfg, null, error = problemOf("${cfg.name} unavailable", e).line)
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
            )
        }
        McpTransportKind.Stdio -> {
            val cmd = cfg.command.trim()
            require(cmd.isNotBlank()) { "MCP stdio command cannot be blank" }
            createStdioMcpConnection(cmd, cfg.args, cfg.env)
        }
    }
}
