package io.nisfeb.talon.ai

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.nisfeb.talon.util.ioDispatcher
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Text plus any inline images returned by an MCP `tools/call` invocation. */
data class McpToolCallOutput(
    val text: String,
    val images: List<AgentImage> = emptyList(),
)

/**
 * Spec-compliant Model Context Protocol (MCP 2025-11-25) connection contract
 * shared by both Streamable HTTP ([McpClient]) and Desktop local `stdio`
 * ([createStdioMcpConnection]) transports.
 */
interface McpConnection {
    val toolsChanged: Boolean get() = false
    suspend fun initialize()
    suspend fun listTools(): List<McpToolDef>
    suspend fun callTool(name: String, arguments: JsonObject): String
    suspend fun callToolOutput(name: String, arguments: JsonObject): McpToolCallOutput =
        McpToolCallOutput(callTool(name, arguments))
    suspend fun listResources(): List<McpResourceDef> = emptyList()
    suspend fun readResource(uri: String): String = ""
    suspend fun listPrompts(): List<McpPromptDef> = emptyList()
    suspend fun getPrompt(name: String, arguments: Map<String, String> = emptyMap()): String = ""
    suspend fun close() {}
}

class McpException(val code: Int, message: String) : RuntimeException(message)

/** Optional MCP tool behavior hints (MCP 2025-11-25 `ToolAnnotations`). */
data class McpToolAnnotations(
    val title: String? = null,
    val readOnlyHint: Boolean? = null,
    val destructiveHint: Boolean? = null,
    val idempotentHint: Boolean? = null,
    val openWorldHint: Boolean? = null,
)

data class McpToolDef(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val annotations: McpToolAnnotations? = null,
)

data class McpResourceDef(
    val uri: String,
    val name: String,
    val description: String = "",
    val mimeType: String? = null,
)

data class McpPromptArg(
    val name: String,
    val description: String = "",
    val required: Boolean = false,
)

data class McpPromptDef(
    val name: String,
    val description: String = "",
    val arguments: List<McpPromptArg> = emptyList(),
)

/**
 * Session-lifetime cache of the ship's built-in MCP handshake (kept for backward
 * compatibility; multi-server caching & explicit refresh live in [McpHub]).
 */
object McpSessions {
    private var key: Pair<HttpClient, String>? = null
    private var entry: Pair<McpClient, List<McpToolDef>>? = null

    fun cached(http: HttpClient, baseUrl: String): Pair<McpClient, List<McpToolDef>>? =
        entry.takeIf { key == http to baseUrl }

    fun put(http: HttpClient, baseUrl: String, client: McpClient, defs: List<McpToolDef>) {
        key = http to baseUrl
        entry = client to defs
    }

    fun clear() {
        key = null
        entry = null
    }
}

/**
 * Streamable HTTP (MCP 2025-11-25) client supporting both:
 *  - the ship's Eyre `/mcp` endpoint (reusing the session cookie jar), which the
 *    %mcp desk serves, or Grubbery's own `/grubbery/mcp` on a ship without it, and
 *  - arbitrary external HTTPS MCP servers with Bearer / API-key / custom headers.
 *
 * Implements `Mcp-Session-Id` lifecycle + `DELETE` teardown, `application/json`
 * and `text/event-stream` (SSE) responses, `nextCursor` pagination, Grubbery
 * `/mcp/api/tools` registry expansion, `resources` (list/read), and `prompts` (list/get).
 */
class McpClient(
    private val http: HttpClient,
    baseUrl: String,
    /** When true, [baseUrl] is already the full MCP endpoint URL (external server); otherwise `/mcp` is appended (ship). */
    private val fullEndpointUrl: Boolean = false,
    /** Extra HTTP headers (e.g. `Authorization: Bearer ...`, API keys). */
    private val extraHeaders: Map<String, String> = emptyMap(),
    /** Optional dynamic header resolver invoked before each request (e.g. proactive OAuth token refresh). */
    private val resolveHeaders: (suspend () -> Map<String, String>)? = null,
    /**
     * Optional HTTP 401 handler invoked at most once per request to force-refresh
     * OAuth tokens and return updated headers for a single retry.
     */
    private val onUnauthorized: (suspend () -> Map<String, String>?)? = null,
) : McpConnection {
    private val base = baseUrl.trimEnd('/')
    private val chosen = atomic(if (fullEndpointUrl) base else "$base/mcp")
    private val endpoint: String get() = chosen.value
    private val endpointUrl: Url = Url(endpoint)
    private val nextId = atomic(1)
    private val initialized = atomic(false)
    private val sessionId = atomic<String?>(null)
    private val listChanged = atomic(false)

    override val toolsChanged: Boolean get() = listChanged.value

    internal val currentSessionId: String? get() = sessionId.value

    private suspend fun currentHeaders(): Map<String, String> =
        resolveHeaders?.invoke() ?: extraHeaders

    private fun HttpRequestBuilder.mcpHeaders(hdrs: Map<String, String>) {
        header("Accept", "application/json, text/event-stream")
        header("MCP-Protocol-Version", MCP_PROTOCOL_VERSION)
        sessionId.value?.let { header("Mcp-Session-Id", it) }
        hdrs.forEach { (k, v) -> if (k.isNotBlank()) header(k, v) }
    }

    private fun HttpRequestBuilder.mcpPost(payload: JsonObject, hdrs: Map<String, String>) {
        mcpHeaders(hdrs)
        contentType(ContentType.Application.Json)
        setBody(payload.toString())
        timeout {
            requestTimeoutMillis = 120_000
            socketTimeoutMillis = 120_000
        }
    }

    /** Issue one JSON-RPC call and return its `result`, throwing [McpException] on JSON-RPC errors. */
    private suspend fun rpc(method: String, params: JsonObject): JsonElement =
        withContext(ioDispatcher) {
            val id = nextId.getAndIncrement()
            val payload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }
            val hdrs = currentHeaders()
            var resp = http.post(endpoint) { mcpPost(payload, hdrs) }
            if (resp.status.value == 401) {
                val retried = onUnauthorized?.invoke()
                if (retried != null) {
                    resp = http.post(endpoint) { mcpPost(payload, retried) }
                }
                if (resp.status.value == 401) {
                    error("mcp $method: HTTP 401 — authentication failed. Sign in again.")
                }
            }
            resp.headers["Mcp-Session-Id"]?.takeIf { it.isNotBlank() }?.let { sessionId.value = it }
            val body = resp.bodyAsText()
            val isSse = resp.headers["Content-Type"]?.contains("text/event-stream", ignoreCase = true) == true
            val obj = if (isSse) {
                val parsed = parseSseJsonRpc(body, expectedId = id)
                if (parsed.toolsListChanged) listChanged.value = true
                parsed.response
            } else {
                runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            }
            if (obj == null || ("result" !in obj && obj["error"] !is JsonObject)) {
                throw NotMcp(diagnoseFailure(method, resp.status.value, body))
            }
            obj["error"]?.jsonObject?.let { err ->
                throw McpException(
                    err["code"]?.jsonPrimitive?.intOrNull ?: -1,
                    err["message"]?.jsonPrimitive?.contentOrNull ?: "MCP error",
                )
            }
            obj["result"] ?: JsonObject(emptyMap())
        }

    /** Whatever answered was not an MCP server: no JSON-RPC reply came back. */
    private class NotMcp(message: String) : IllegalStateException(message)

    private fun diagnoseFailure(method: String, code: Int, body: String): String {
        val detail = body.trim().take(200)
        if (code == 400 && detail.isEmpty()) {
            val hint = if (endpointUrl.protocol.name == "http" && !isLoopbackHost(endpointUrl.host)) {
                "Groundwire is on http to ${endpointUrl.host} — reconnect using your node's https:// URL."
            } else {
                "Your node treated the request as insecure. If it's behind a reverse proxy " +
                    "(nginx), the proxy must send X-Forwarded-Proto and the MCP server must trust it."
            }
            return "mcp $method: HTTP 400 — the ship's MCP server rejected the request before " +
                "processing it. $hint"
        }
        return "mcp $method: HTTP $code — ${detail.ifBlank { "(empty response body)" }}"
    }

    private suspend fun notify(method: String) {
        withContext(ioDispatcher) {
            val payload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", method)
            }
            val hdrs = runCatching { currentHeaders() }.getOrDefault(extraHeaders)
            runCatching { http.post(endpoint) { mcpPost(payload, hdrs) } }
        }
    }

    override suspend fun initialize() {
        if (initialized.value) return
        try {
            handshake()
        } catch (e: NotMcp) {
            if (fullEndpointUrl) throw e
            val first = endpoint
            chosen.value = "$base/grubbery/mcp"
            try {
                handshake()
            } catch (c: CancellationException) {
                chosen.value = first
                throw c
            } catch (_: Exception) {
                // Neither answers: /mcp's own trouble is the one to say.
                chosen.value = first
                throw e
            }
        }
        notify("notifications/initialized")
        initialized.value = true
    }

    private suspend fun handshake() {
        // A session from an address that failed means nothing to the next one.
        sessionId.value = null
        rpc(
            "initialize",
            buildJsonObject {
                put("protocolVersion", MCP_PROTOCOL_VERSION)
                put("capabilities", buildJsonObject {})
                put(
                    "clientInfo",
                    buildJsonObject {
                        put("name", "talon")
                        put("version", "1.0.0")
                    },
                )
            },
        )
    }

    /**
     * List all advertised tools, following `nextCursor` pagination. When a
     * server returns only Grubbery's dispatcher meta-tools (`call_tool`,
     * `list_tools`, `echo`), automatically expand via [registry] so the model
     * sees the full tool schemas directly.
     */
    override suspend fun listTools(): List<McpToolDef> {
        listChanged.value = false
        val all = mutableListOf<McpToolDef>()
        var cursor: String? = null
        val seen = mutableSetOf<String>()
        do {
            val params = if (cursor == null) buildJsonObject {} else buildJsonObject { put("cursor", cursor) }
            val result = rpc("tools/list", params).jsonObject
            all += toolDefs(result)
            val next = result["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            cursor = if (next != null && seen.add(next)) next else null
        } while (cursor != null)
        if (isGrubberyDispatcher(all)) {
            val expanded = runCatching { registry() }.getOrNull()
            if (!expanded.isNullOrEmpty()) return expanded
        }
        return all
    }

    suspend fun registry(): List<McpToolDef> = withContext(ioDispatcher) {
        val hdrs = currentHeaders()
        var resp = http.get("$endpoint/api/tools") {
            header("Accept", "application/json")
            hdrs.forEach { (k, v) -> if (k.isNotBlank()) header(k, v) }
            timeout { requestTimeoutMillis = 30_000 }
        }
        if (resp.status.value == 401) {
            val retried = onUnauthorized?.invoke()
            if (retried != null) {
                resp = http.get("$endpoint/api/tools") {
                    header("Accept", "application/json")
                    retried.forEach { (k, v) -> if (k.isNotBlank()) header(k, v) }
                    timeout { requestTimeoutMillis = 30_000 }
                }
            }
            if (resp.status.value == 401) {
                error("mcp registry: HTTP 401 — authentication failed. Sign in again.")
            }
        }
        if (!resp.status.isSuccess()) error("mcp registry: HTTP ${resp.status.value}")
        val body = resp.bodyAsText()
        toolDefs(Json.parseToJsonElement(body).jsonObject["result"] as? JsonObject ?: JsonObject(emptyMap()))
    }

    override suspend fun callTool(name: String, arguments: JsonObject): String =
        callToolOutput(name, arguments).text

    override suspend fun callToolOutput(name: String, arguments: JsonObject): McpToolCallOutput {
        val result = rpc(
            "tools/call",
            buildJsonObject {
                put("name", name)
                put("arguments", arguments)
            },
        ).jsonObject
        return extractToolOutput(result)
    }

    override suspend fun listResources(): List<McpResourceDef> {
        val all = mutableListOf<McpResourceDef>()
        var cursor: String? = null
        val seen = mutableSetOf<String>()
        do {
            val params = if (cursor == null) buildJsonObject {} else buildJsonObject { put("cursor", cursor) }
            val result = runCatching { rpc("resources/list", params).jsonObject }.getOrNull() ?: return all
            all += resourceDefs(result)
            val next = result["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            cursor = if (next != null && seen.add(next)) next else null
        } while (cursor != null)
        return all
    }

    override suspend fun readResource(uri: String): String {
        val result = rpc("resources/read", buildJsonObject { put("uri", uri) }).jsonObject
        return extractResourceText(result)
    }

    override suspend fun listPrompts(): List<McpPromptDef> {
        val all = mutableListOf<McpPromptDef>()
        var cursor: String? = null
        val seen = mutableSetOf<String>()
        do {
            val params = if (cursor == null) buildJsonObject {} else buildJsonObject { put("cursor", cursor) }
            val result = runCatching { rpc("prompts/list", params).jsonObject }.getOrNull() ?: return all
            all += promptDefs(result)
            val next = result["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            cursor = if (next != null && seen.add(next)) next else null
        } while (cursor != null)
        return all
    }

    override suspend fun getPrompt(name: String, arguments: Map<String, String>): String {
        val result = rpc(
            "prompts/get",
            buildJsonObject {
                put("name", name)
                if (arguments.isNotEmpty()) {
                    put("arguments", buildJsonObject { arguments.forEach { (k, v) -> put(k, v) } })
                }
            },
        ).jsonObject
        return extractPromptText(result)
    }

    override suspend fun close() {
        val sid = sessionId.getAndSet(null) ?: return
        initialized.value = false
        withContext(ioDispatcher) {
            val hdrs = runCatching { currentHeaders() }.getOrDefault(extraHeaders)
            runCatching {
                http.delete(endpoint) {
                    header("MCP-Protocol-Version", MCP_PROTOCOL_VERSION)
                    header("Mcp-Session-Id", sid)
                    hdrs.forEach { (k, v) -> if (k.isNotBlank()) header(k, v) }
                    timeout { requestTimeoutMillis = 5_000 }
                }
            }
        }
    }

    internal data class SseParseResult(val response: JsonObject?, val toolsListChanged: Boolean)

    companion object {
        const val MCP_PROTOCOL_VERSION = "2025-11-25"

        private val GRUBBERY_DISPATCHER = setOf("call_tool", "list_tools", "echo")

        internal fun isGrubberyDispatcher(defs: List<McpToolDef>): Boolean =
            defs.isNotEmpty() && defs.any { it.name == "call_tool" } && defs.all { it.name in GRUBBERY_DISPATCHER }

        internal fun isLoopbackHost(host: String): Boolean {
            val h = host.removePrefix("[").removeSuffix("]")
            return h == "localhost" || h == "::1" || h.startsWith("127.")
        }

        /**
         * Parse an SSE (`text/event-stream`) HTTP body returned by a Streamable
         * HTTP MCP server, extracting the JSON-RPC response frame matching
         * [expectedId] (or the final response frame with `result`/`error`) and
         * recording any `notifications/tools/list_changed` frames seen along the way.
         */
        internal fun parseSseJsonRpc(body: String, expectedId: Int? = null): SseParseResult {
            var matched: JsonObject? = null
            var fallback: JsonObject? = null
            var changed = false
            val dataLines = StringBuilder()

            fun flushEvent() {
                val raw = dataLines.toString().trim()
                dataLines.setLength(0)
                if (raw.isEmpty()) return
                val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
                val method = obj["method"]?.jsonPrimitive?.contentOrNull
                if (method == "notifications/tools/list_changed") {
                    changed = true
                    return
                }
                if ("result" in obj || "error" in obj) {
                    val respId = obj["id"]?.jsonPrimitive?.intOrNull
                    if (expectedId != null && respId == expectedId) matched = obj
                    fallback = obj
                }
            }

            for (line in body.replace("\r\n", "\n").split('\n')) {
                when {
                    line.isEmpty() -> flushEvent()
                    line.startsWith("data:") -> {
                        if (dataLines.isNotEmpty()) dataLines.append('\n')
                        dataLines.append(line.removePrefix("data:").removePrefix(" "))
                    }
                }
            }
            flushEvent()
            return SseParseResult(matched ?: fallback, changed)
        }

        internal fun parseAnnotations(obj: JsonObject?): McpToolAnnotations? {
            if (obj == null) return null
            val ann = McpToolAnnotations(
                title = obj["title"]?.jsonPrimitive?.contentOrNull,
                readOnlyHint = obj["readOnlyHint"]?.jsonPrimitive?.booleanOrNull,
                destructiveHint = obj["destructiveHint"]?.jsonPrimitive?.booleanOrNull,
                idempotentHint = obj["idempotentHint"]?.jsonPrimitive?.booleanOrNull,
                openWorldHint = obj["openWorldHint"]?.jsonPrimitive?.booleanOrNull,
            )
            return if (ann == McpToolAnnotations()) null else ann
        }

        /** A tools/list result's tool entries (including optional MCP annotations). */
        internal fun toolDefs(result: JsonObject): List<McpToolDef> =
            (result["tools"] as? JsonArray).orEmpty().mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                McpToolDef(
                    name = name,
                    description = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    inputSchema = o["inputSchema"] as? JsonObject ?: JsonObject(emptyMap()),
                    annotations = parseAnnotations(o["annotations"] as? JsonObject),
                )
            }

        internal fun resourceDefs(result: JsonObject): List<McpResourceDef> =
            (result["resources"] as? JsonArray).orEmpty().mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val uri = o["uri"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                McpResourceDef(
                    uri = uri,
                    name = o["name"]?.jsonPrimitive?.contentOrNull ?: uri,
                    description = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    mimeType = o["mimeType"]?.jsonPrimitive?.contentOrNull,
                )
            }

        internal fun promptDefs(result: JsonObject): List<McpPromptDef> =
            (result["prompts"] as? JsonArray).orEmpty().mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val args = (o["arguments"] as? JsonArray).orEmpty().mapNotNull { a ->
                    val ao = a as? JsonObject ?: return@mapNotNull null
                    val aName = ao["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    McpPromptArg(
                        name = aName,
                        description = ao["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        required = ao["required"]?.jsonPrimitive?.booleanOrNull == true,
                    )
                }
                McpPromptDef(
                    name = name,
                    description = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    arguments = args,
                )
            }

        internal fun extractResourceText(result: JsonObject): String {
            val contents = (result["contents"] as? JsonArray).orEmpty()
            val text = contents.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                o["text"]?.jsonPrimitive?.contentOrNull
                    ?: o["blob"]?.jsonPrimitive?.contentOrNull?.let { "[binary ${o["mimeType"]?.jsonPrimitive?.contentOrNull ?: "data"}, ${it.length} base64 chars]" }
            }.joinToString("\n\n")
            return text.ifBlank { "(empty resource)" }
        }

        internal fun extractPromptText(result: JsonObject): String {
            val messages = (result["messages"] as? JsonArray).orEmpty()
            return messages.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val content = o["content"]
                when (content) {
                    is JsonObject -> content["text"]?.jsonPrimitive?.contentOrNull
                        ?: (content["resource"] as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                    else -> content?.jsonPrimitive?.contentOrNull
                }
            }.joinToString("\n\n").trim()
        }

        internal fun extractToolText(result: JsonObject): String =
            extractToolOutput(result).text

        private const val MAX_MCP_TOOL_IMAGES = 4
        private const val MAX_MCP_IMAGE_BYTES = 4 * 1024 * 1024

        @OptIn(ExperimentalEncodingApi::class)
        internal fun extractToolOutput(result: JsonObject): McpToolCallOutput {
            val blocks = (result["content"] as? JsonArray) ?: JsonArray(emptyList())
            val images = mutableListOf<AgentImage>()
            val text = blocks
                .mapNotNull { block ->
                    val o = block as? JsonObject ?: return@mapNotNull null
                    if (o["type"]?.jsonPrimitive?.contentOrNull == "image" && images.size < MAX_MCP_TOOL_IMAGES) {
                        val b64 = o["data"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val mime = o["mimeType"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("image/") } ?: "image/png"
                        if (b64.isNotEmpty() && b64.length <= MAX_MCP_IMAGE_BYTES * 2) {
                            runCatching { Base64.decode(b64) }.getOrNull()
                                ?.takeIf { it.isNotEmpty() && it.size <= MAX_MCP_IMAGE_BYTES }
                                ?.let { bytes ->
                                    images += AgentImage(
                                        mimeType = mime,
                                        bytes = bytes,
                                        name = "mcp-image-${images.size + 1}.${mime.substringAfter('/').substringBefore(';')}",
                                    )
                                }
                        }
                        return@mapNotNull null
                    }
                    o["text"]?.jsonPrimitive?.contentOrNull
                        ?: (o["resource"] as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                }
                .joinToString("\n")
            val structured = result["structuredContent"]
                ?.takeUnless { it is JsonNull }
                ?.toString()
            val combined = listOfNotNull(
                text.takeIf { it.isNotBlank() },
                structured?.takeIf { it.isNotBlank() && it != text },
            ).joinToString("\n")
            val isError = result["isError"]?.jsonPrimitive?.booleanOrNull == true
            val finalText = when {
                isError -> "Error: ${combined.ifBlank { "the tool reported a failure" }}"
                combined.isNotBlank() -> combined
                images.isNotEmpty() -> "[Returned ${images.size} image${if (images.size == 1) "" else "s"}]"
                else -> "(no output)"
            }
            return McpToolCallOutput(text = finalText, images = images)
        }
    }
}
