package io.nisfeb.talon.ai

import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import io.nisfeb.talon.urbit.asText
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.createAppHttpClient
import io.nisfeb.talon.util.ioDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * What one assistant turn may write, its thinking included. At 1,024 a
 * model that thinks first ran out before answering on a request for
 * several events, came back empty twice, and the owner saw EmptyAnswer
 * (2026-10-09 and 2026-10-12). Only what is written is paid for, though
 * OpenRouter asks that the key could pay for all of it.
 */
const val AGENT_MAX_OUTPUT = 16_384

/**
 * Tool-use sibling of [AiClient]: one round-trip of an agentic
 * conversation. Given the running [AgentMessage] history and the
 * advertised [ToolSpec]s, returns the model's [AgentTurn] — either a
 * final answer or a batch of tool calls to run.
 *
 * Supports both non-streaming ([completeWithTools]) and end-to-end SSE
 * streaming ([streamWithTools]) for both the Anthropic and OpenAI/Armillary
 * wire dialects, with Anthropic prompt caching breakpoints and thinking
 * block/signature preservation.
 */
class AgentClient(
    /** The feature whose month spend a call adds to, or none. */
    private val feature: AiFeature? = null,
    /** Its own by default; a test hands in one that answers for the providers. */
    private val http: io.ktor.client.HttpClient = createAppHttpClient(),
    private val settingsProvider: () -> AiSettings.Config,
) {

    suspend fun completeWithTools(
        system: String,
        messages: List<AgentMessage>,
        tools: List<ToolSpec>,
        maxOutputTokens: Int = AGENT_MAX_OUTPUT,
        modelOverride: String? = null,
    ): AgentTurn {
        val cfg = settingsProvider()
        return dispatch(cfg, system, messages, tools, maxOutputTokens, modelOverride, stream = false, {}, {})
    }

    /**
     * Stream one round-trip over SSE when the provider responds with
     * `text/event-stream`, emitting incremental [onTextDelta] and
     * [onThinkingDelta] chunks as tokens arrive. Falls back transparently
     * to normal JSON parsing if the server responds with `application/json`.
     * Armillary's proxy is not asked to stream, since it refuses to: its whole
     * answer comes as one delta.
     */
    suspend fun streamWithTools(
        system: String,
        messages: List<AgentMessage>,
        tools: List<ToolSpec>,
        maxOutputTokens: Int = AGENT_MAX_OUTPUT,
        modelOverride: String? = null,
        onTextDelta: (String) -> Unit = {},
        onThinkingDelta: (String) -> Unit = {},
    ): AgentTurn {
        val cfg = settingsProvider()
        return dispatch(cfg, system, messages, tools, maxOutputTokens, modelOverride, stream = true, onTextDelta, onThinkingDelta)
    }

    private suspend fun dispatch(
        cfg: AiSettings.Config,
        system: String,
        messages: List<AgentMessage>,
        tools: List<ToolSpec>,
        maxOutputTokens: Int,
        modelOverride: String?,
        stream: Boolean,
        onTextDelta: (String) -> Unit,
        onThinkingDelta: (String) -> Unit,
    ): AgentTurn {
        val override = modelOverride?.takeIf { it.isNotBlank() }
        return when (cfg.provider) {
            AiSettings.Provider.Anthropic -> {
                val model = override ?: cfg.model ?: "claude-sonnet-4-5-20250929"
                var payload = buildAnthropicRequest(model, system, messages, tools, maxOutputTokens)
                if (stream) payload = JsonObject(payload + ("stream" to JsonPrimitive(true)))
                val url = "https://api.anthropic.com/v1/messages"
                val headers: HttpRequestBuilder.() -> Unit = {
                    header("x-api-key", cfg.apiKey)
                    header("anthropic-version", "2023-06-01")
                    if (stream) header("Accept", "text/event-stream")
                }
                if (stream) {
                    executeStream(cfg, model, url, payload.toString(), headers, isAnthropic = true, onTextDelta, onThinkingDelta)
                } else {
                    execute(cfg, model, url, payload.toString(), headers) { parseAnthropicTurn(it, extractUsage(cfg.provider, model, it)) }
                }
            }
            AiSettings.Provider.OpenRouter -> openai(
                cfg, system, messages, tools, maxOutputTokens,
                "https://openrouter.ai/api/v1/chat/completions",
                override ?: cfg.model ?: "anthropic/claude-sonnet-4",
                stream, onTextDelta, onThinkingDelta,
            )
            AiSettings.Provider.OpenAi -> openai(
                cfg, system, messages, tools, maxOutputTokens,
                "https://api.openai.com/v1/chat/completions",
                override ?: cfg.model ?: "gpt-4o-mini",
                stream, onTextDelta, onThinkingDelta,
            )
            AiSettings.Provider.Custom -> {
                val base = cfg.baseUrl?.trimEnd('/')
                    ?: error("Custom provider requires a base URL")
                val endpoint =
                    if (base.endsWith("/chat/completions")) base
                    else "$base/chat/completions"
                openai(
                    cfg, system, messages, tools, maxOutputTokens, endpoint,
                    override ?: cfg.model ?: error("Custom provider requires a model name"),
                    stream, onTextDelta, onThinkingDelta,
                )
            }
        }
    }

    private suspend fun openai(
        cfg: AiSettings.Config,
        system: String,
        messages: List<AgentMessage>,
        tools: List<ToolSpec>,
        maxTokens: Int,
        endpoint: String,
        model: String,
        stream: Boolean,
        onTextDelta: (String) -> Unit,
        onThinkingDelta: (String) -> Unit,
    ): AgentTurn {
        val useCacheControl = (cfg.provider == AiSettings.Provider.OpenRouter || cfg.usageInclude) &&
            model.contains("claude", ignoreCase = true)
        var payload = buildOpenAiRequest(model, system, messages, tools, maxTokens, endpoint, cacheControl = useCacheControl)
        if (cfg.provider == AiSettings.Provider.OpenRouter || cfg.usageInclude) {
            payload = JsonObject(payload + ("usage" to buildJsonObject { put("include", true) }))
        }
        if (cfg.zdrOnly) payload = JsonObject(payload + ("provider" to buildJsonObject { put("zdr", true) }))
        val askStream = stream && !cfg.throughArmillaryProxy
        if (askStream) {
            payload = JsonObject(
                payload +
                    ("stream" to JsonPrimitive(true)) +
                    ("stream_options" to buildJsonObject { put("include_usage", true) }),
            )
        }
        val headers: HttpRequestBuilder.() -> Unit = {
            header("Authorization", "Bearer ${cfg.apiKey}")
            if (askStream) header("Accept", "text/event-stream")
        }
        return if (stream) {
            executeStream(cfg, model, endpoint, payload.toString(), headers, isAnthropic = false, onTextDelta, onThinkingDelta)
        } else {
            execute(cfg, model, endpoint, payload.toString(), headers) { parseOpenAiTurn(it, extractUsage(cfg.provider, model, it)) }
        }
    }

    private suspend fun execute(
        cfg: AiSettings.Config,
        model: String,
        url: String,
        payload: String,
        headers: HttpRequestBuilder.() -> Unit,
        parse: (JsonObject) -> AgentTurn,
    ): AgentTurn = withContext(ioDispatcher) {
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val resp = http.post(url) {
            contentType(ContentType.Application.Json)
            headers()
            setBody(payload)
            timeout {
                val wait = maxOf(120_000L, cfg.upstreamTimeoutMs)
                requestTimeoutMillis = wait
                socketTimeoutMillis = wait
                connectTimeoutMillis = 15_000
            }
        }
        val body = resp.bodyAsText()
        val ms = started.elapsedNow().inWholeMilliseconds
        val host = Url(url).host
        if (!resp.status.isSuccess()) {
            Log.w(TAG, "$model: ${resp.status.value} after ${ms}ms, ${payload.length} chars sent")
            throw apiFailure(host, resp.status.value, body)
        }
        val obj = runCatching { JSON.parseToJsonElement(body).jsonObject }
            .getOrElse { error("$host bad JSON: ${body.take(300)}") }
        feature?.let { AiSpend.add(it.name, usageCost(cfg.provider, model, obj)) }
        val turn = parse(obj)
        logTurn(cfg.provider, model, obj, turn, ms, payload.length, body)
        turn
    }

    private suspend fun executeStream(
        cfg: AiSettings.Config,
        model: String,
        url: String,
        payload: String,
        headers: HttpRequestBuilder.() -> Unit,
        isAnthropic: Boolean,
        onTextDelta: (String) -> Unit,
        onThinkingDelta: (String) -> Unit,
    ): AgentTurn = withContext(ioDispatcher) {
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val host = Url(url).host
        http.preparePost(url) {
            contentType(ContentType.Application.Json)
            headers()
            setBody(payload)
            timeout {
                val wait = maxOf(120_000L, cfg.upstreamTimeoutMs)
                requestTimeoutMillis = wait
                socketTimeoutMillis = wait
                connectTimeoutMillis = 15_000
            }
        }.execute { resp ->
            val ct = resp.headers["Content-Type"].orEmpty()
            if (!resp.status.isSuccess()) {
                val body = resp.bodyAsText()
                val ms = started.elapsedNow().inWholeMilliseconds
                Log.w(TAG, "$model: ${resp.status.value} after ${ms}ms, ${payload.length} chars sent")
                throw apiFailure(host, resp.status.value, body)
            }
            // Graceful fallback when an endpoint/mock returns plain JSON instead of SSE.
            if (!ct.contains("text/event-stream", ignoreCase = true)) {
                val body = resp.bodyAsText()
                val ms = started.elapsedNow().inWholeMilliseconds
                val obj = runCatching { JSON.parseToJsonElement(body).jsonObject }
                    .getOrElse { error("$host bad JSON: ${body.take(300)}") }
                feature?.let { AiSpend.add(it.name, usageCost(cfg.provider, model, obj)) }
                val usage = extractUsage(cfg.provider, model, obj)
                val turn = if (isAnthropic) parseAnthropicTurn(obj, usage) else parseOpenAiTurn(obj, usage)
                turn.thinking?.takeIf { it.isNotBlank() }?.let(onThinkingDelta)
                when (turn) {
                    is AgentTurn.Final -> if (turn.text.isNotEmpty()) onTextDelta(turn.text)
                    is AgentTurn.Calls -> turn.text?.takeIf { it.isNotEmpty() }?.let(onTextDelta)
                }
                logTurn(cfg.provider, model, obj, turn, ms, payload.length, body)
                return@execute turn
            }

            val channel = resp.bodyAsChannel()
            val turn: AgentTurn
            val usageObj: JsonObject?
            val streamErr: String?
            if (isAnthropic) {
                val asm = AnthropicSseAssembler(cfg.provider, model, onTextDelta, onThinkingDelta)
                while (!channel.isClosedForRead) {
                    val line = channel.readUTF8Line() ?: break
                    asm.onLine(line)
                }
                streamErr = asm.streamError
                usageObj = asm.usageBody()
                turn = asm.finish()
            } else {
                val asm = OpenAiSseAssembler(cfg.provider, model, onTextDelta, onThinkingDelta)
                while (!channel.isClosedForRead) {
                    val line = channel.readUTF8Line() ?: break
                    asm.onLine(line)
                }
                streamErr = asm.streamError
                usageObj = asm.usageBody()
                turn = asm.finish()
            }
            if (streamErr != null) {
                throw IllegalStateException("$host stream error: $streamErr")
            }
            val ms = started.elapsedNow().inWholeMilliseconds
            usageObj?.let { uObj -> feature?.let { AiSpend.add(it.name, usageCost(cfg.provider, model, uObj)) } }
            val empty = turn is AgentTurn.Final && turn.text.isBlank()
            Log.i(
                TAG,
                "${usageObj?.let { usageLine(cfg.provider, model, it) } ?: "model $model (stream)"}, ${ms}ms, ${payload.length} chars sent" +
                    when (turn) {
                        is AgentTurn.Calls -> ", ${turn.calls.size} tool call(s)"
                        is AgentTurn.Final -> if (empty) ", EMPTY" else ", ${turn.text.length} chars"
                    },
            )
            turn
        }
    }

    private fun logTurn(
        provider: AiSettings.Provider,
        model: String,
        obj: JsonObject,
        turn: AgentTurn,
        ms: Long,
        sentChars: Int,
        rawBody: String,
    ) {
        val empty = turn is AgentTurn.Final && turn.text.isBlank()
        Log.i(
            TAG,
            "${usageLine(provider, model, obj) ?: "model $model"}, ${ms}ms, $sentChars chars sent, finish=${finishReason(obj) ?: "?"}" +
                when (turn) {
                    is AgentTurn.Calls -> ", ${turn.calls.size} tool call(s)"
                    is AgentTurn.Final -> if (empty) ", EMPTY" else ", ${turn.text.length} chars"
                },
        )
        if (empty) Log.w(TAG, "$model returned nothing; raw body: ${rawBody.take(4000)}")
    }

    companion object {
        private const val TAG = "AgentClient"
        internal val JSON = Json { ignoreUnknownKeys = true }
    }
}

internal fun extractUsage(provider: AiSettings.Provider, model: String, body: JsonObject): TurnUsage? {
    val u = body["usage"] as? JsonObject ?: return null
    fun n(k: String) = u[k]?.jsonPrimitive?.longOrNull ?: 0L
    val cost = usageCost(provider, model, body)
    return if (provider == AiSettings.Provider.Anthropic) {
        val inp = n("input_tokens") + n("cache_creation_input_tokens") + n("cache_read_input_tokens")
        val out = n("output_tokens")
        if (inp == 0L && out == 0L && cost == null) null
        else TurnUsage(inputTokens = inp, outputTokens = out, cacheReadTokens = n("cache_read_input_tokens"), costUsd = cost)
    } else {
        val inp = n("prompt_tokens")
        val out = n("completion_tokens")
        val cached = (u["prompt_tokens_details"] as? JsonObject)?.get("cached_tokens")?.jsonPrimitive?.longOrNull ?: 0L
        if (inp == 0L && out == 0L && cost == null) null
        else TurnUsage(inputTokens = inp, outputTokens = out, cacheReadTokens = cached, costUsd = cost)
    }
}

private val EPHEMERAL_CACHE = buildJsonObject { put("type", "ephemeral") }

/**
 * Splits a system prompt into `(staticPrefix, dynamicTimeSuffix)` when callers
 * append `nowHere(...)` (`"NOW: ..."`). Keeping the per-minute clock in a
 * separate uncached block prevents busting the prompt cache every minute.
 */
internal fun splitSystemPromptForCache(system: String): Pair<String, String?> {
    val idx = system.lastIndexOf("\n\nNOW:").takeIf { it >= 0 }
        ?: system.lastIndexOf("\nNOW:").takeIf { it >= 0 }
        ?: return system to null
    val staticPart = system.substring(0, idx).trimEnd()
    val dynamicPart = system.substring(idx).trimStart()
    return if (staticPart.isBlank() || dynamicPart.isBlank()) system to null else staticPart to dynamicPart
}

// ───────── pure wire translation (testable) ─────────

@OptIn(ExperimentalEncodingApi::class)
internal fun buildAnthropicRequest(
    model: String,
    system: String,
    messages: List<AgentMessage>,
    tools: List<ToolSpec>,
    maxTokens: Int,
): JsonObject = buildJsonObject {
    put("model", model)
    put("max_tokens", maxTokens)
    if (system.isNotBlank()) {
        // Ephemeral prompt-cache breakpoint on the static system prompt + Lattice index;
        // any per-minute `NOW:` suffix goes into a separate uncached block.
        val (staticSys, dynamicSys) = splitSystemPromptForCache(system)
        putJsonArray("system") {
            add(buildJsonObject {
                put("type", "text")
                put("text", staticSys)
                put("cache_control", EPHEMERAL_CACHE)
            })
            if (dynamicSys != null) {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", dynamicSys)
                })
            }
        }
    }
    if (tools.isNotEmpty()) {
        putJsonArray("tools") {
            tools.forEachIndexed { idx, t ->
                add(buildJsonObject {
                    put("name", t.name)
                    put("description", t.description)
                    put("input_schema", t.parameters)
                    if (idx == tools.lastIndex) put("cache_control", EPHEMERAL_CACHE)
                })
            }
        }
    }
    val lastToolResultIdx = messages.indexOfLast { it is AgentMessage.ToolResults }
    putJsonArray("messages") {
        messages.forEachIndexed { msgIdx, m ->
            when (m) {
                is AgentMessage.User -> add(buildJsonObject {
                    put("role", "user")
                    if (m.images.isEmpty()) {
                        put("content", m.text)
                    } else {
                        putJsonArray("content") {
                            m.images.forEach { img ->
                                add(buildJsonObject {
                                    put("type", "image")
                                    put("source", buildJsonObject {
                                        put("type", "base64")
                                        put("media_type", img.mimeType)
                                        put("data", Base64.encode(img.bytes))
                                    })
                                })
                            }
                            if (m.text.isNotBlank()) add(buildJsonObject {
                                put("type", "text")
                                put("text", m.text)
                            })
                        }
                    }
                })
                is AgentMessage.Assistant -> add(buildJsonObject {
                    put("role", "assistant")
                    putJsonArray("content") {
                        // Preserve signed thinking block ahead of text/tool_use on multi-step runs.
                        if (!m.thinking.isNullOrBlank() && !m.thinkingSignature.isNullOrBlank()) {
                            add(buildJsonObject {
                                put("type", "thinking")
                                put("thinking", m.thinking)
                                put("signature", m.thinkingSignature)
                            })
                        }
                        if (!m.text.isNullOrBlank()) add(buildJsonObject {
                            put("type", "text"); put("text", m.text)
                        })
                        m.toolCalls.forEach { c ->
                            add(buildJsonObject {
                                put("type", "tool_use")
                                put("id", c.id)
                                put("name", c.name)
                                put("input", c.args)
                            })
                        }
                    }
                })
                is AgentMessage.ToolResults -> add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        m.results.forEachIndexed { rIdx, r ->
                            add(buildJsonObject {
                                put("type", "tool_result")
                                put("tool_use_id", r.id)
                                put("content", r.content)
                                if (msgIdx == lastToolResultIdx && rIdx == m.results.lastIndex) {
                                    put("cache_control", EPHEMERAL_CACHE)
                                }
                            })
                        }
                    }
                })
            }
        }
    }
}

internal fun parseAnthropicTurn(body: JsonObject, usage: TurnUsage? = null): AgentTurn {
    val content = body["content"] as? JsonArray ?: JsonArray(emptyList())
    val text = StringBuilder()
    val thinking = StringBuilder()
    var signature: String? = null
    val calls = mutableListOf<ToolCall>()
    for (block in content) {
        val obj = block as? JsonObject ?: continue
        when (obj["type"].asText()) {
            "text" -> text.append(obj["text"].asText().orEmpty())
            "thinking" -> {
                val t = obj["thinking"].asText().orEmpty()
                if (t.isNotEmpty()) thinking.append(t)
                obj["signature"].asText()?.takeIf { it.isNotBlank() }?.let { signature = it }
            }
            "tool_use" -> {
                val rawInput = obj["input"]
                val (args, argError) = when (rawInput) {
                    null, JsonNull -> JsonObject(emptyMap()) to null
                    is JsonObject -> rawInput to null
                    else -> JsonObject(emptyMap()) to "tool input must be a JSON object"
                }
                calls.add(
                    ToolCall(
                        id = obj["id"].asText().orEmpty(),
                        name = obj["name"].asText().orEmpty(),
                        args = args,
                        argError = argError,
                    ),
                )
            }
        }
    }
    val thinkStr = thinking.toString().ifBlank { null }
    return if (calls.isEmpty()) AgentTurn.Final(text.toString(), thinkStr, signature, usage, cutOffOf(finishReason(body)))
    else AgentTurn.Calls(text.toString().ifBlank { null }, calls, thinkStr, signature, usage)
}

@OptIn(ExperimentalEncodingApi::class)
internal fun buildOpenAiRequest(
    model: String,
    system: String,
    messages: List<AgentMessage>,
    tools: List<ToolSpec>,
    maxTokens: Int,
    /** Where it goes, which decides the cap's field: see [outputCapKey]. */
    endpoint: String = "",
    /** When true (OpenRouter/Armillary + Claude), attach ephemeral cache_control on system prompt. */
    cacheControl: Boolean = false,
): JsonObject = buildJsonObject {
    put("model", model)
    put(outputCapKey(endpoint), maxTokens)
    if (tools.isNotEmpty()) {
        putJsonArray("tools") {
            tools.forEach { t ->
                add(buildJsonObject {
                    put("type", "function")
                    put("function", buildJsonObject {
                        put("name", t.name)
                        put("description", t.description)
                        put("parameters", t.parameters)
                    })
                })
            }
        }
    }
    putJsonArray("messages") {
        add(buildJsonObject {
            put("role", "system")
            if (cacheControl && system.isNotBlank()) {
                val (staticSys, dynamicSys) = splitSystemPromptForCache(system)
                putJsonArray("content") {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", staticSys)
                        put("cache_control", EPHEMERAL_CACHE)
                    })
                    if (dynamicSys != null) {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", dynamicSys)
                        })
                    }
                }
            } else {
                put("content", system)
            }
        })
        messages.forEach { m ->
            when (m) {
                is AgentMessage.User -> add(buildJsonObject {
                    put("role", "user")
                    if (m.images.isEmpty()) {
                        put("content", m.text)
                    } else {
                        putJsonArray("content") {
                            if (m.text.isNotBlank()) add(buildJsonObject {
                                put("type", "text")
                                put("text", m.text)
                            })
                            m.images.forEach { img ->
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject {
                                        put("url", "data:${img.mimeType};base64,${Base64.encode(img.bytes)}")
                                    })
                                })
                            }
                        }
                    }
                })
                is AgentMessage.Assistant -> add(buildJsonObject {
                    put("role", "assistant")
                    put("content", m.text ?: "")
                    if (!m.thinking.isNullOrBlank()) put("reasoning_content", m.thinking)
                    if (m.toolCalls.isNotEmpty()) putJsonArray("tool_calls") {
                        m.toolCalls.forEach { c ->
                            add(buildJsonObject {
                                put("id", c.id)
                                put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", c.name)
                                    put("arguments", c.args.toString())
                                })
                                c.extraContent?.let { put("extra_content", it) }
                            })
                        }
                    }
                })
                is AgentMessage.ToolResults -> m.results.forEach { r ->
                    add(buildJsonObject {
                        put("role", "tool")
                        put("tool_call_id", r.id)
                        put("content", r.content)
                    })
                }
            }
        }
    }
}

/** Why the model stopped, in either dialect: OpenAI's `finish_reason`
 *  on the first choice, Anthropic's `stop_reason`. */
internal fun finishReason(body: JsonObject): String? =
    (body["choices"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonObject)?.get("finish_reason").asText() }
        ?: body["stop_reason"].asText()

internal const val CUT_BY_LENGTH = "The answer stops here: it reached the model's length limit."
internal const val CUT_BY_DROP = "The answer stops here: the connection closed before the model had finished."

/** What [reason], OpenAI's or Anthropic's word for why a reply ended, means for the reader. */
internal fun cutOffOf(reason: String?): String? =
    if (reason == "length" || reason == "max_tokens") CUT_BY_LENGTH else null

internal fun parseOpenAiTurn(body: JsonObject, usage: TurnUsage? = null): AgentTurn {
    val msg = (body["choices"] as? JsonArray)?.firstOrNull()
        ?.jsonObject?.get("message")?.jsonObject
        ?: return AgentTurn.Final("", usage = usage)
    val text = when (val c = msg["content"]) {
        is JsonArray -> c.mapNotNull { (it as? JsonObject)?.get("text").asText() }
            .joinToString("")
            .ifEmpty { null }
        else -> c.asText()
    }
    val reasoning = (msg["reasoning_content"].asText() ?: msg["reasoning"].asText())?.ifBlank { null }
    val calls = (msg["tool_calls"] as? JsonArray)?.mapNotNull { tc ->
        val o = tc as? JsonObject ?: return@mapNotNull null
        val fn = o["function"]?.jsonObject ?: return@mapNotNull null
        val argStr = fn["arguments"]?.jsonPrimitive?.content.orEmpty()
        val (args, argError) = parseArgs(argStr)
        ToolCall(
            id = o["id"]?.jsonPrimitive?.content.orEmpty(),
            name = fn["name"]?.jsonPrimitive?.content.orEmpty(),
            args = args,
            argError = argError,
            extraContent = o["extra_content"] as? JsonObject,
        )
    }.orEmpty()
    return if (calls.isEmpty()) AgentTurn.Final(text.orEmpty(), thinking = reasoning, usage = usage, cutOff = cutOffOf(finishReason(body)))
    else AgentTurn.Calls(text?.ifBlank { null }, calls, thinking = reasoning, usage = usage)
}

// ───────── pure SSE assemblers (testable) ─────────

/**
 * Incrementally assembles an OpenAI / OpenRouter / Armillary `chat/completions`
 * SSE stream (`data: {...}`) into a final [AgentTurn], firing [onTextDelta] and
 * [onThinkingDelta] as each delta arrives.
 */
internal class OpenAiSseAssembler(
    private val provider: AiSettings.Provider = AiSettings.Provider.OpenRouter,
    private val model: String = "",
    private val onTextDelta: (String) -> Unit = {},
    private val onThinkingDelta: (String) -> Unit = {},
) {
    private val text = StringBuilder()
    private val thinking = StringBuilder()
    private class PendingCall(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder(), var extra: JsonObject? = null)
    private val calls = LinkedHashMap<Int, PendingCall>()
    private var lastUsage: JsonObject? = null
    var streamError: String? = null
        private set
    private var ended = false
    private var reason: String? = null

    fun onLine(rawLine: String) {
        val line = rawLine.trimEnd('\r')
        if (!line.startsWith("data:")) return
        val data = line.removePrefix("data:").trim()
        if (data == "[DONE]") ended = true
        if (data.isEmpty() || data == "[DONE]") return
        val obj = runCatching { AgentClient.JSON.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
        obj["error"]?.let { errEl ->
            val msg = (errEl as? JsonObject)?.get("message").asText()
                ?: errEl.asText()
                ?: errEl.toString()
            if (msg.isNotBlank()) streamError = msg
            return
        }
        (obj["usage"] as? JsonObject)?.let { lastUsage = obj }
        finishReason(obj)?.let { reason = it; ended = true }
        val delta = (obj["choices"] as? JsonArray)?.firstOrNull()
            ?.let { it as? JsonObject }?.get("delta") as? JsonObject ?: return
        val r = delta["reasoning_content"].asText() ?: delta["reasoning"].asText()
        if (!r.isNullOrEmpty()) {
            thinking.append(r)
            onThinkingDelta(r)
        }
        val c = delta["content"].asText()
        if (!c.isNullOrEmpty()) {
            text.append(c)
            onTextDelta(c)
        }
        val tcArr = delta["tool_calls"] as? JsonArray ?: return
        for (el in tcArr) {
            val tc = el as? JsonObject ?: continue
            val idx = tc["index"]?.jsonPrimitive?.intOrNull ?: calls.size
            val slot = calls.getOrPut(idx) { PendingCall() }
            tc["id"].asText()?.takeIf { it.isNotEmpty() }?.let { slot.id = it }
            (tc["extra_content"] as? JsonObject)?.let { slot.extra = it }
            val fn = tc["function"] as? JsonObject
            fn?.get("name").asText()?.takeIf { it.isNotEmpty() }?.let { slot.name = it }
            fn?.get("arguments").asText()?.let { slot.args.append(it) }
        }
    }

    fun usageBody(): JsonObject? = lastUsage

    fun finish(): AgentTurn {
        val usage = lastUsage?.let { extractUsage(provider, model, it) }
        val thinkStr = thinking.toString().trim().ifBlank { null }
        if (calls.isEmpty()) {
            return AgentTurn.Final(text.toString(), thinking = thinkStr, usage = usage, cutOff = if (ended) cutOffOf(reason) else CUT_BY_DROP)
        }
        val builtCalls = calls.entries.sortedBy { it.key }.map { (_, c) ->
            val (args, argError) = parseArgs(c.args.toString())
            ToolCall(id = c.id, name = c.name, args = args, argError = argError, extraContent = c.extra)
        }
        return AgentTurn.Calls(text.toString().ifBlank { null }, builtCalls, thinking = thinkStr, usage = usage)
    }
}

/**
 * Incrementally assembles an Anthropic `/v1/messages` SSE stream into a final
 * [AgentTurn], preserving thinking blocks + signatures and streaming text &
 * thinking deltas live.
 */
internal class AnthropicSseAssembler(
    private val provider: AiSettings.Provider = AiSettings.Provider.Anthropic,
    private val model: String = "",
    private val onTextDelta: (String) -> Unit = {},
    private val onThinkingDelta: (String) -> Unit = {},
) {
    private val text = StringBuilder()
    private val thinking = StringBuilder()
    private val signature = StringBuilder()
    private class PendingBlock(val type: String, val id: String = "", val name: String = "", val json: StringBuilder = StringBuilder())
    private val blocks = LinkedHashMap<Int, PendingBlock>()
    private var inputTokens: Long = 0
    private var outputTokens: Long = 0
    private var cacheRead: Long = 0
    private var cacheWrite: Long = 0
    private var sawUsage = false
    var streamError: String? = null
        private set
    private var ended = false
    private var reason: String? = null

    fun onLine(rawLine: String) {
        val line = rawLine.trimEnd('\r')
        if (!line.startsWith("data:")) return
        val data = line.removePrefix("data:").trim()
        if (data == "[DONE]") ended = true
        if (data.isEmpty() || data == "[DONE]") return
        val obj = runCatching { AgentClient.JSON.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
        when (obj["type"].asText()) {
            "error" -> {
                val errEl = obj["error"]
                val msg = (errEl as? JsonObject)?.get("message").asText()
                    ?: errEl.asText()
                    ?: errEl?.toString()
                    ?: "Stream error"
                if (msg.isNotBlank()) streamError = msg
            }
            "message_start" -> {
                val u = (obj["message"] as? JsonObject)?.get("usage") as? JsonObject ?: return
                sawUsage = true
                inputTokens = u["input_tokens"]?.jsonPrimitive?.longOrNull ?: inputTokens
                cacheRead = u["cache_read_input_tokens"]?.jsonPrimitive?.longOrNull ?: cacheRead
                cacheWrite = u["cache_creation_input_tokens"]?.jsonPrimitive?.longOrNull ?: cacheWrite
                outputTokens = u["output_tokens"]?.jsonPrimitive?.longOrNull ?: outputTokens
            }
            "message_stop" -> ended = true
            "message_delta" -> {
                (obj["delta"] as? JsonObject)?.let(::finishReason)?.let { reason = it; ended = true }
                val u = obj["usage"] as? JsonObject ?: return
                sawUsage = true
                u["output_tokens"]?.jsonPrimitive?.longOrNull?.let { outputTokens = it }
            }
            "content_block_start" -> {
                val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: blocks.size
                val cb = obj["content_block"] as? JsonObject ?: return
                val type = cb["type"].asText().orEmpty()
                blocks[idx] = PendingBlock(
                    type = type,
                    id = cb["id"].asText().orEmpty(),
                    name = cb["name"].asText().orEmpty(),
                )
            }
            "content_block_delta" -> {
                val idx = obj["index"]?.jsonPrimitive?.intOrNull ?: return
                val delta = obj["delta"] as? JsonObject ?: return
                when (delta["type"].asText()) {
                    "text_delta" -> {
                        val t = delta["text"].asText().orEmpty()
                        if (t.isNotEmpty()) {
                            text.append(t)
                            onTextDelta(t)
                        }
                    }
                    "thinking_delta" -> {
                        val t = delta["thinking"].asText().orEmpty()
                        if (t.isNotEmpty()) {
                            thinking.append(t)
                            onThinkingDelta(t)
                        }
                    }
                    "signature_delta" -> {
                        signature.append(delta["signature"].asText().orEmpty())
                    }
                    "input_json_delta" -> {
                        blocks[idx]?.json?.append(delta["partial_json"].asText().orEmpty())
                    }
                }
            }
        }
    }

    fun usageBody(): JsonObject? {
        if (!sawUsage) return null
        return buildJsonObject {
            put("usage", buildJsonObject {
                put("input_tokens", inputTokens)
                put("output_tokens", outputTokens)
                put("cache_read_input_tokens", cacheRead)
                put("cache_creation_input_tokens", cacheWrite)
            })
        }
    }

    fun finish(): AgentTurn {
        val usage = usageBody()?.let { extractUsage(provider, model, it) }
        // Preserve exact whitespace — Anthropic verifies the cryptographic signature against the raw thinking text.
        val thinkStr = thinking.toString().ifBlank { null }
        val sigStr = signature.toString().ifBlank { null }
        val calls = blocks.entries.sortedBy { it.key }
            .map { it.value }
            .filter { it.type == "tool_use" }
            .map { b ->
                val (args, argError) = parseArgs(b.json.toString())
                ToolCall(id = b.id, name = b.name, args = args, argError = argError)
            }
        return if (calls.isEmpty()) AgentTurn.Final(text.toString(), thinkStr, sigStr, usage, if (ended) cutOffOf(reason) else CUT_BY_DROP)
        else AgentTurn.Calls(text.toString().ifBlank { null }, calls, thinkStr, sigStr, usage)
    }
}

/** OpenAI ships tool arguments as a JSON-encoded string; decode to an
 *  object. Blank payloads are normal for zero-argument tools; malformed
 *  or non-object JSON returns an error message so [AgentLoop] can ask
 *  the model to fix its arguments instead of silently running with `{}`. */
private fun parseArgs(raw: String): Pair<JsonObject, String?> {
    if (raw.isBlank()) return JsonObject(emptyMap()) to null
    val el = try {
        AgentClient.JSON.parseToJsonElement(raw)
    } catch (e: Throwable) {
        return JsonObject(emptyMap()) to "malformed JSON in tool arguments: ${(e.message ?: e::class.simpleName).orEmpty().take(200)}"
    }
    return if (el is JsonObject) el to null
    else JsonObject(emptyMap()) to "tool arguments must be a JSON object"
}

/**
 * Build a diagnosable message from an error response. OpenRouter wraps an
 * upstream provider failure as a generic `error.message` ("Provider
 * returned error") and stashes the real reason in `error.metadata`
 * (`provider_name` + `raw`, the raw being the provider's own JSON-or-
 * string error). Surface that so a 400 is actionable instead of opaque.
 * Pure + internal so it's unit-tested without a live API.
 */
internal fun extractApiError(host: String, code: Int, body: String): String {
    val parsed = runCatching {
        val obj = AgentClient.JSON.parseToJsonElement(body).jsonObject
        val err = obj["error"] as? JsonObject
        val msg = err?.get("message")?.jsonPrimitive?.contentOrNull
            ?: obj["message"]?.jsonPrimitive?.contentOrNull
        val meta = err?.get("metadata") as? JsonObject
        val provider = meta?.get("provider_name")?.jsonPrimitive?.contentOrNull
        val upstream = meta?.get("raw")?.let { upstreamMessage(it) }
        buildString {
            append(msg.orEmpty())
            if (!provider.isNullOrBlank()) append(" (provider: $provider)")
            if (!upstream.isNullOrBlank() && upstream != msg) {
                if (isNotEmpty()) append(" — ")
                append(upstream)
            }
        }.trim().ifBlank { null }
    }.getOrNull()
    return "$host $code: ${(parsed ?: body.take(300)).take(600)}"
}

/**
 * A refusal as AiClient throws one: its status kept, so Top up and the
 * calm busy and failing lines reach the assistant, dictation, Archie and
 * loops; a 402 as the empty balance. A plain error lost the status.
 */
internal fun apiFailure(host: String, code: Int, body: String): ModelHttpError {
    val line = extractApiError(host, code, body)
    return if (code == 402) ModelHttpError(402, outOfCredit(host, line.removePrefix("$host $code: "))) else ModelHttpError(code, line)
}

/** `error.metadata.raw` is either the upstream provider's error object, or
 *  a JSON-encoded string of one, or an opaque string. Dig out its nested
 *  message when present; otherwise return the raw text. */
private fun upstreamMessage(raw: JsonElement): String? {
    val asObj = raw as? JsonObject
        ?: (raw as? JsonPrimitive)?.contentOrNull?.let { s ->
            runCatching { AgentClient.JSON.parseToJsonElement(s).jsonObject }.getOrNull()
        }
    val nested = (asObj?.get("error") as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
        ?: asObj?.get("message")?.jsonPrimitive?.contentOrNull
    return nested ?: (raw as? JsonPrimitive)?.contentOrNull
}

/**
 * The field a chat completion caps its answer with. OpenAI's own API
 * takes `max_completion_tokens` on every chat model and refuses
 * `max_tokens` on its newer ones (its reasoning models, gpt-6-luna among
 * them), so a key that worked everywhere failed in Talon. OpenRouter and
 * servers of the owner's own read `max_tokens`. Decided by where the
 * request goes rather than the provider picked, so a custom base pointed
 * at OpenAI, or Azure's OpenAI, gets it too.
 */
internal fun outputCapKey(endpoint: String): String {
    val host = runCatching { io.ktor.http.Url(endpoint).host }.getOrDefault("")
    return if (host == "api.openai.com" || host.endsWith(".openai.azure.com")) "max_completion_tokens" else "max_tokens"
}
