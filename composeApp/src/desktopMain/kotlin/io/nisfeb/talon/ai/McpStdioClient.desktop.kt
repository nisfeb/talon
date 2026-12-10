package io.nisfeb.talon.ai

import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.ioDispatcher
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

actual fun createStdioMcpConnection(
    command: String,
    args: List<String>,
    env: Map<String, String>,
): McpConnection? = McpStdioClient(command, args, env)

/**
 * Desktop local `stdio` MCP client (newline-delimited JSON-RPC 2.0 over
 * child-process stdin/stdout). Spawns lazily on [initialize], correlates
 * concurrent responses by JSON-RPC `id`, watches `notifications/tools/list_changed`,
 * and cleanly tears down the subprocess on [close].
 */
internal class McpStdioClient(
    private val command: String,
    private val args: List<String> = emptyList(),
    private val env: Map<String, String> = emptyMap(),
) : McpConnection {
    private val nextId = atomic(1)
    private val initialized = atomic(false)
    private val listChanged = atomic(false)
    private val writeLock = Mutex()
    private val startLock = Mutex()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()

    @Volatile private var process: Process? = null
    @Volatile private var writer: BufferedWriter? = null

    override val toolsChanged: Boolean get() = listChanged.value

    private suspend fun ensureStarted() = startLock.withLock {
        if (process?.isAlive == true) return@withLock
        val cmd = buildList {
            add(command)
            addAll(args)
        }
        val pb = ProcessBuilder(cmd).apply {
            environment().putAll(env)
            redirectErrorStream(false)
        }
        val p = withContext(ioDispatcher) { pb.start() }
        process = p
        writer = BufferedWriter(OutputStreamWriter(p.outputStream, Charsets.UTF_8))
        thread(name = "talon-mcp-stdio-out", isDaemon = true) { readStdout(p) }
        thread(name = "talon-mcp-stdio-err", isDaemon = true) { drainStderr(p) }
    }

    private fun readStdout(p: Process) {
        try {
            BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
                    val obj = runCatching { Json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: continue
                    val method = obj["method"]?.jsonPrimitive?.contentOrNull
                    if (method == "notifications/tools/list_changed") {
                        listChanged.value = true
                        continue
                    }
                    val id = obj["id"]?.jsonPrimitive?.intOrNull ?: continue
                    pending.remove(id)?.complete(obj)
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "stdio reader ended for $command: ${e.message ?: e}")
        } finally {
            val err = IllegalStateException("MCP stdio server '$command' closed unexpectedly")
            pending.keys.toList().forEach { id -> pending.remove(id)?.completeExceptionally(err) }
        }
    }

    private fun drainStderr(p: Process) {
        runCatching {
            BufferedReader(InputStreamReader(p.errorStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isNotBlank()) Log.i(TAG, "[$command stderr] ${line.take(200)}")
                }
            }
        }
    }

    private suspend fun writeLine(payload: JsonObject) = writeLock.withLock {
        val w = writer ?: error("MCP stdio process not started")
        withContext(ioDispatcher) {
            w.write(payload.toString())
            w.newLine()
            w.flush()
        }
    }

    private suspend fun rpc(method: String, params: JsonObject, timeoutMs: Long = 60_000L): JsonElement {
        ensureStarted()
        val id = nextId.getAndIncrement()
        val waiter = CompletableDeferred<JsonObject>()
        pending[id] = waiter
        try {
            writeLine(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("method", method)
                    put("params", params)
                },
            )
            val obj = withTimeout(timeoutMs) { waiter.await() }
            obj["error"]?.jsonObject?.let { err ->
                throw McpException(
                    err["code"]?.jsonPrimitive?.intOrNull ?: -1,
                    err["message"]?.jsonPrimitive?.contentOrNull ?: "MCP error",
                )
            }
            return obj["result"] ?: JsonObject(emptyMap())
        } finally {
            pending.remove(id)
        }
    }

    private suspend fun notify(method: String) {
        runCatching {
            writeLine(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("method", method)
                },
            )
        }
    }

    override suspend fun initialize() {
        if (initialized.value && process?.isAlive == true) return
        ensureStarted()
        rpc(
            "initialize",
            buildJsonObject {
                put("protocolVersion", McpClient.MCP_PROTOCOL_VERSION)
                put("capabilities", buildJsonObject {})
                put(
                    "clientInfo",
                    buildJsonObject {
                        put("name", "talon")
                        put("version", "1.0.0")
                    },
                )
            },
            timeoutMs = 30_000L,
        )
        notify("notifications/initialized")
        initialized.value = true
    }

    override suspend fun listTools(): List<McpToolDef> {
        listChanged.value = false
        val all = mutableListOf<McpToolDef>()
        var cursor: String? = null
        val seen = mutableSetOf<String>()
        do {
            val params = if (cursor == null) buildJsonObject {} else buildJsonObject { put("cursor", cursor) }
            val result = rpc("tools/list", params).jsonObject
            all += McpClient.toolDefs(result)
            val next = result["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            cursor = if (next != null && seen.add(next)) next else null
        } while (cursor != null)
        return all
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
            timeoutMs = 120_000L,
        ).jsonObject
        return McpClient.extractToolOutput(result)
    }

    override suspend fun listResources(): List<McpResourceDef> {
        val all = mutableListOf<McpResourceDef>()
        var cursor: String? = null
        val seen = mutableSetOf<String>()
        do {
            val params = if (cursor == null) buildJsonObject {} else buildJsonObject { put("cursor", cursor) }
            val result = runCatching { rpc("resources/list", params).jsonObject }.getOrNull() ?: return all
            all += McpClient.resourceDefs(result)
            val next = result["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            cursor = if (next != null && seen.add(next)) next else null
        } while (cursor != null)
        return all
    }

    override suspend fun readResource(uri: String): String {
        val result = rpc("resources/read", buildJsonObject { put("uri", uri) }).jsonObject
        return McpClient.extractResourceText(result)
    }

    override suspend fun listPrompts(): List<McpPromptDef> {
        val all = mutableListOf<McpPromptDef>()
        var cursor: String? = null
        val seen = mutableSetOf<String>()
        do {
            val params = if (cursor == null) buildJsonObject {} else buildJsonObject { put("cursor", cursor) }
            val result = runCatching { rpc("prompts/list", params).jsonObject }.getOrNull() ?: return all
            all += McpClient.promptDefs(result)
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
        return McpClient.extractPromptText(result)
    }

    override suspend fun close() {
        initialized.value = false
        val p = process
        process = null
        writer = null
        withContext(ioDispatcher) {
            runCatching { p?.outputStream?.close() }
            runCatching { p?.destroy() }
        }
    }

    private companion object {
        const val TAG = "McpStdioClient"
    }
}
