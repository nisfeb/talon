package io.nisfeb.talon.ai
import io.nisfeb.talon.util.ioDispatcher

import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.nisfeb.talon.urbit.asText
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.createAppHttpClient
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
 * ponytail: the most every model offered takes (GPT-4o-mini stops at
 * 16,384); a cap per model from its list if a server of your own
 * refuses it.
 */
const val AGENT_MAX_OUTPUT = 16_384

/**
 * Tool-use sibling of [AiClient]: one round-trip of an agentic
 * conversation. Given the running [AgentMessage] history and the
 * advertised [ToolSpec]s, returns the model's [AgentTurn] — either a
 * final answer or a batch of tool calls to run.
 *
 * The request-building and response-parsing are pure top-level functions
 * (`build*Request` / `parse*Turn`) so the wire translation for both the
 * Anthropic and OpenAI dialects is unit-tested without a live API.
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
    ): AgentTurn {
        val cfg = settingsProvider()
        return when (cfg.provider) {
            AiSettings.Provider.Anthropic -> {
                val payload = buildAnthropicRequest(
                    cfg.model ?: "claude-sonnet-4-5-20250929",
                    system, messages, tools, maxOutputTokens,
                )
                execute(
                    cfg, cfg.model ?: "claude-sonnet-4-5-20250929",
                    url = "https://api.anthropic.com/v1/messages",
                    payload = payload.toString(),
                    headers = {
                        header("x-api-key", cfg.apiKey)
                        header("anthropic-version", "2023-06-01")
                    },
                ) { parseAnthropicTurn(it) }
            }
            AiSettings.Provider.OpenRouter -> openai(
                cfg, system, messages, tools, maxOutputTokens,
                "https://openrouter.ai/api/v1/chat/completions",
                cfg.model ?: "anthropic/claude-sonnet-4",
            )
            AiSettings.Provider.OpenAi -> openai(
                cfg, system, messages, tools, maxOutputTokens,
                "https://api.openai.com/v1/chat/completions",
                cfg.model ?: "gpt-4o-mini",
            )
            AiSettings.Provider.Custom -> {
                val base = cfg.baseUrl?.trimEnd('/')
                    ?: error("Custom provider requires a base URL")
                val endpoint =
                    if (base.endsWith("/chat/completions")) base
                    else "$base/chat/completions"
                openai(
                    cfg, system, messages, tools, maxOutputTokens, endpoint,
                    cfg.model ?: error("Custom provider requires a model name"),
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
    ): AgentTurn {
        var payload = buildOpenAiRequest(model, system, messages, tools, maxTokens, endpoint)
        // OpenRouter says what a call cost only when asked, and so does
        // an Armillary base, which is OpenRouter under a lease and the
        // vendor's own proxy otherwise.
        if (cfg.provider == AiSettings.Provider.OpenRouter || cfg.usageInclude) {
            payload = JsonObject(payload + ("usage" to buildJsonObject { put("include", true) }))
        }
        // The vendor's ZDR tier: OpenRouter routes only to endpoints that
        // keep nothing, or refuses.
        if (cfg.zdrOnly) payload = JsonObject(payload + ("provider" to buildJsonObject { put("zdr", true) }))
        return execute(
            cfg, model,
            url = endpoint,
            payload = payload.toString(),
            headers = { header("Authorization", "Bearer ${cfg.apiKey}") },
        ) { parseOpenAiTurn(it) }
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
                // Longer through Armillary, whose proxy may wait minutes on a slow upstream.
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
        // One line per call, so a turn that went wrong can be read back from
        // the log instead of reconstructed: what it cost, how it ended, and
        // whether anything came back. The raw body is kept only when nothing
        // did — that is the case the fields above cannot explain.
        val empty = turn is AgentTurn.Final && turn.text.isBlank()
        Log.i(TAG, "${usageLine(cfg.provider, model, obj) ?: "model $model"}, ${ms}ms, ${payload.length} chars sent, finish=${finishReason(obj) ?: "?"}" +
            when (turn) {
                is AgentTurn.Calls -> ", ${turn.calls.size} tool call(s)"
                is AgentTurn.Final -> if (empty) ", EMPTY" else ", ${turn.text.length} chars"
            })
        if (empty) Log.w(TAG, "$model returned nothing; raw body: ${body.take(4000)}")
        turn
    }

    companion object {
        private const val TAG = "AgentClient"
        internal val JSON = Json { ignoreUnknownKeys = true }
    }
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
    put("system", system)
    if (tools.isNotEmpty()) {
        putJsonArray("tools") {
            tools.forEach { t ->
                add(buildJsonObject {
                    put("name", t.name)
                    put("description", t.description)
                    put("input_schema", t.parameters)
                })
            }
        }
    }
    putJsonArray("messages") {
        messages.forEach { m ->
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
                        m.results.forEach { r ->
                            add(buildJsonObject {
                                put("type", "tool_result")
                                put("tool_use_id", r.id)
                                put("content", r.content)
                            })
                        }
                    }
                })
            }
        }
    }
}

internal fun parseAnthropicTurn(body: JsonObject): AgentTurn {
    val content = body["content"] as? JsonArray ?: JsonArray(emptyList())
    val text = StringBuilder()
    val calls = mutableListOf<ToolCall>()
    for (block in content) {
        val obj = block as? JsonObject ?: continue
        // asText() degrades a non-primitive "type"/"text"/id to null
        // instead of throwing the way .jsonPrimitive does — a provider
        // sending one garbled block must not fail the whole turn (the
        // OpenAI dialect parser already tolerates this).
        when (obj["type"].asText()) {
            "text" -> text.append(obj["text"].asText().orEmpty())
            "tool_use" -> {
                val rawInput = obj["input"]
                val (args, argError) = when (rawInput) {
                    null, kotlinx.serialization.json.JsonNull -> JsonObject(emptyMap()) to null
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
    return if (calls.isEmpty()) AgentTurn.Final(text.toString())
    else AgentTurn.Calls(text.toString().ifBlank { null }, calls)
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
        add(buildJsonObject { put("role", "system"); put("content", system) })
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
                    if (m.toolCalls.isNotEmpty()) putJsonArray("tool_calls") {
                        m.toolCalls.forEach { c ->
                            add(buildJsonObject {
                                put("id", c.id)
                                put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", c.name)
                                    put("arguments", c.args.toString())
                                })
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

internal fun parseOpenAiTurn(body: JsonObject): AgentTurn {
    val msg = (body["choices"] as? JsonArray)?.firstOrNull()
        ?.jsonObject?.get("message")?.jsonObject
        ?: return AgentTurn.Final("")
    // "content" is null on the common tool-call turn, a string on a plain
    // answer, and — from OpenRouter and some OpenAI-compatible providers —
    // an array of typed parts. asText() degrades the first two to null/text
    // instead of throwing; the array we join like parseAnthropicTurn does.
    val text = when (val c = msg["content"]) {
        is JsonArray -> c.mapNotNull { (it as? JsonObject)?.get("text").asText() }
            .joinToString("")
            .ifEmpty { null }
        else -> c.asText()
    }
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
        )
    }.orEmpty()
    return if (calls.isEmpty()) AgentTurn.Final(text.orEmpty())
    else AgentTurn.Calls(text?.ifBlank { null }, calls)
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
