package io.nisfeb.talon.reins

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.nisfeb.talon.ai.ModelInfo
import io.nisfeb.talon.urbit.asBool
import io.nisfeb.talon.urbit.asLong
import io.nisfeb.talon.urbit.asText
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.random.Random

/**
 * Availability of the `%reins` agent on the active Urbit ship.
 */
enum class ReinsAvailability {
    /** Not probed yet, or the last probe failed transiently. */
    UNKNOWN,

    /** `%reins` answered on `/~/scry/reins/dispatch.json`. */
    PRESENT,

    /** `%reins` returned HTTP 404 (not installed on this ship). */
    ABSENT,

    /** Eyre returned HTTP 401/403 (session cookie lapsed — preserve the user's Reins choice). */
    SIGNED_OUT,
}

/** An agent advertised by a `%reins` harness (`/~/scry/reins/inventory*.json`). */
data class ReinsAgentDesc(
    val id: String,
    val type: String,
    val name: String,
    val meta: String,
)

/** One ship's harness state and advertised agents. */
data class ReinsInventory(
    val harness: String,
    val agents: List<ReinsAgentDesc>,
) {
    val isUp: Boolean get() = harness == "up"
}

/** Ranked online machine from `/~/scry/reins/dispatch.json`. */
data class ReinsMachineRank(
    val ship: String,
    val path: String = "",
    val branch: String = "",
    val dirty: Boolean = false,
)

/** Ranked Claude account from `/~/scry/reins/dispatch.json`. */
data class ReinsAccountRank(
    val account: String,
    val worst: Long = 0,
    val limited: Boolean = false,
)

/** Host offering the Hermes agent from `/~/scry/reins/dispatch.json`. */
data class ReinsHermesHost(
    val ship: String,
    val todayCents: Long? = null,
    val capCents: Long? = null,
    val remainingCents: Long? = null,
)

/** Last-used session defaults for a project (or `""` for general sessions). */
data class ReinsProjectDefaults(
    val host: String,
    val agent: String = "",
    val account: String = "",
    val model: String = "",
    val mode: String = "",
)

/** Parsed `/~/scry/reins/dispatch.json` snapshot. */
data class ReinsDispatch(
    val machines: List<ReinsMachineRank> = emptyList(),
    val accounts: List<ReinsAccountRank> = emptyList(),
    val hermes: List<ReinsHermesHost> = emptyList(),
    val defaults: Map<String, ReinsProjectDefaults> = emptyMap(),
    /** Hosts listed under any project's `held` array (paused or draining). */
    val heldHosts: Set<String> = emptySet(),
)

/** Parsed `/~/scry/reins/devices.json` snapshot (desk protocol and per-host state). */
data class ReinsDevices(
    val protocol: Int? = null,
    val hostStates: Map<String, String> = emptyMap(),
) {
    /** Hosts currently paused or draining (any explicit state other than `"active"`). */
    val heldHosts: Set<String>
        get() = hostStates.filterValues { it.isNotBlank() && it != "active" }.keys
}

/** Resolved execution target on `%reins` for a selected model. */
data class ReinsTarget(
    val host: String,
    val agentId: String,
    /** Model id sent to the harness (`""` or `"default"` omits model so the harness uses its own default). */
    val model: String,
    val account: String? = null,
)

/** Session identifier minted by the controller (`~ship` + canonical `@uv` key). */
data class ReinsSid(
    val controller: String,
    val key: String,
)

/** Image attachment forwarded in a `%reins` `send-turn` poke. */
data class ReinsImage(
    val mime: String,
    val bytes: ByteArray,
)

/** Parsed inner JSON payload of a `%reins` `output` event's `content` string. */
sealed interface ReinsOutputContent {
    data class Text(val text: String) : ReinsOutputContent
    data class Tool(val id: String, val name: String, val input: String) : ReinsOutputContent
    data class ToolUse(val name: String, val input: String) : ReinsOutputContent
    data class ToolResult(val id: String, val ok: Boolean, val text: String) : ReinsOutputContent
    data class Usage(
        val inputTokens: Long,
        val outputTokens: Long,
        val cacheRead: Long,
        val costUsd: Double?,
    ) : ReinsOutputContent
    data class Turn(val working: Boolean?) : ReinsOutputContent
    data class Note(val text: String, val action: String? = null) : ReinsOutputContent
    data class Model(val model: String) : ReinsOutputContent
    data class Raw(val content: String) : ReinsOutputContent
}

/** One event inside a `reins-update` fact. */
sealed interface ReinsSessionEvent {
    data class Output(val content: ReinsOutputContent) : ReinsSessionEvent
    data class PermissionRequest(val reqId: String, val tool: String, val input: String) : ReinsSessionEvent
    data class Status(val status: String, val detail: String) : ReinsSessionEvent
    data class Unknown(val raw: JsonElement) : ReinsSessionEvent
}

/** One sequenced `reins-update` fact from `/session/<controller>/<key>`. */
data class ReinsSessionUpdate(
    val sid: ReinsSid,
    val seq: Long,
    val event: ReinsSessionEvent,
)

/**
 * Mints session keys as canonical Urbit `@uv` atoms (`0vX.YYYYY.ZZZZZ`) that
 * unconditionally pass Hoon's `slaw %uv`.
 */
object ReinsUvKey {
    private const val ALPHABET = "0123456789abcdefghijklmnopqrstuv"

    fun random(rng: Random = Random.Default): String {
        val first = ALPHABET[1 + rng.nextInt(ALPHABET.length - 1)]
        return "0v$first.${group(rng)}.${group(rng)}"
    }

    private fun group(rng: Random): String = buildString(5) {
        repeat(5) { append(ALPHABET[rng.nextInt(ALPHABET.length)]) }
    }
}

/**
 * HTTP scry client for `%reins` on the active ship.
 *
 * Uses the owner's authenticated Ktor [HttpClient] (`session.http`) against
 * `/~/scry/reins/...json`. Pokes and live session subscriptions ride
 * [io.nisfeb.talon.urbit.UrbitChannel] in [ReinsInferenceClient].
 */
class ReinsApi(
    private val http: HttpClient,
    baseUrl: String,
) {
    private val root = baseUrl.trimEnd('/')

    /**
     * Probe `%reins` by scrying `/~/scry/reins/dispatch.json`.
     * Returns `(PRESENT, dispatch)` on HTTP 200, `(ABSENT, null)` ONLY on HTTP 404,
     * `(SIGNED_OUT, null)` on HTTP 401/403 (preserving the user's saved Reins choice),
     * and throws on transport or 5xx errors so callers treat them as [ReinsAvailability.UNKNOWN].
     */
    suspend fun probeDispatch(): Pair<ReinsAvailability, ReinsDispatch?> {
        val resp = try {
            http.get("$root/~/scry/reins/dispatch.json") {
                timeout { requestTimeoutMillis = SCRY_TIMEOUT_MS }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw ReinsError.Unreachable(t)
        }
        return when {
            resp.status.isSuccess() -> {
                val body = resp.bodyAsText()
                val el = runCatching { REINS_JSON.parseToJsonElement(body) }
                    .getOrElse { throw ReinsError.Garbled(it) }
                ReinsAvailability.PRESENT to parseReinsDispatch(el)
            }
            resp.status.value == 404 -> ReinsAvailability.ABSENT to null
            resp.status.value == 401 || resp.status.value == 403 -> ReinsAvailability.SIGNED_OUT to null
            else -> throw ReinsError.Refused(resp.status.value, resp.bodyAsText().take(200))
        }
    }

    /**
     * Scry `/~/scry/reins/devices.json` for desk protocol version and per-host
     * `active` / `paused` / `draining` state. Returns null on non-2xx or garbled JSON
     * so callers degrade gracefully on older desks.
     */
    suspend fun devices(): ReinsDevices? {
        val resp = try {
            http.get("$root/~/scry/reins/devices.json") {
                timeout { requestTimeoutMillis = SCRY_TIMEOUT_MS }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw ReinsError.Unreachable(t)
        }
        if (!resp.status.isSuccess()) return null
        val body = resp.bodyAsText()
        val el = runCatching { REINS_JSON.parseToJsonElement(body) }.getOrNull() ?: return null
        return parseReinsDevices(el)
    }

    /**
     * Scry `/~/scry/reins/inventory.json` (local ship) or
     * `/~/scry/reins/inventory/<ship>.json` (remote device).
     */
    suspend fun inventory(ship: String? = null): ReinsInventory? {
        val path = if (ship.isNullOrBlank()) "/~/scry/reins/inventory.json" else "/~/scry/reins/inventory/$ship.json"
        val resp = try {
            http.get("$root$path") {
                timeout { requestTimeoutMillis = SCRY_TIMEOUT_MS }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw ReinsError.Unreachable(t)
        }
        if (!resp.status.isSuccess()) return null
        val body = resp.bodyAsText()
        val el = runCatching { REINS_JSON.parseToJsonElement(body) }.getOrNull() ?: return null
        return parseReinsInventory(el)
    }

    companion object {
        private const val SCRY_TIMEOUT_MS = 15_000L
    }
}

sealed class ReinsError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Refused(val status: Int, val reason: String) : ReinsError("HTTP $status: $reason")
    class Unreachable(cause: Throwable) : ReinsError("no answer from your Groundwire node", cause)
    class Garbled(cause: Throwable) : ReinsError("your Groundwire node's %reins answer could not be read", cause)
}

internal val REINS_JSON = Json { ignoreUnknownKeys = true }

// ---------------------------------------------------------------------------
// Wire builders — match desk/lib/reins.hoon `de-do` / `de-command` exactly
// ---------------------------------------------------------------------------

/** Wraps a command in the `reins-do` poke envelope: `{"host":...,"command":{...}}`. */
fun reinsDo(host: String, command: JsonObject): JsonObject = buildJsonObject {
    put("host", host)
    put("command", command)
}

private fun reinsSidObject(sid: ReinsSid): JsonObject = buildJsonObject {
    put("controller", sid.controller)
    put("key", sid.key)
}

fun reinsStartSession(
    sid: ReinsSid,
    agentId: String,
    cwd: String = "",
    opts: String = "{}",
): JsonObject = buildJsonObject {
    put("action", "start-session")
    put("sid", reinsSidObject(sid))
    put("agentId", agentId)
    put("cwd", cwd)
    put("opts", opts)
}

@OptIn(ExperimentalEncodingApi::class)
fun reinsSendTurn(
    sid: ReinsSid,
    text: String,
    images: List<ReinsImage> = emptyList(),
): JsonObject = buildJsonObject {
    put("action", "send-turn")
    put("sid", reinsSidObject(sid))
    put("text", text)
    if (images.isNotEmpty()) {
        put(
            "images",
            JsonArray(
                images.map { img ->
                    buildJsonObject {
                        put("mime", img.mime)
                        put("data", Base64.encode(img.bytes))
                    }
                },
            ),
        )
    }
}

fun reinsAnswerPermission(sid: ReinsSid, reqId: String, allow: Boolean): JsonObject = buildJsonObject {
    put("action", "answer-permission")
    put("sid", reinsSidObject(sid))
    put("reqId", reqId)
    put("verdict", if (allow) "allow" else "deny")
}

fun reinsEndSession(sid: ReinsSid): JsonObject = buildJsonObject {
    put("action", "end-session")
    put("sid", reinsSidObject(sid))
}

fun reinsForgetSession(sid: ReinsSid): JsonObject = buildJsonObject {
    put("action", "forget-session")
    put("sid", reinsSidObject(sid))
}

/**
 * Serializes `start-session` `opts` JSON for a general-purpose session
 * (`general: true`, optional `account`, `model`, `permissionMode`).
 * Defaults to `permissionMode = "default"` so unattended turns cannot invoke
 * mutating host tools without hitting Talon's permission-deny handler.
 */
fun reinsStartOpts(
    account: String? = null,
    model: String? = null,
    permissionMode: String? = "default",
    general: Boolean = true,
): String = buildJsonObject {
    if (general) put("general", true)
    account?.takeIf { it.isNotBlank() }?.let { put("account", it) }
    model?.takeIf { it.isNotBlank() && it != "default" }?.let { put("model", it) }
    permissionMode?.takeIf { it.isNotBlank() }?.let { put("permissionMode", it) }
}.toString()

// ---------------------------------------------------------------------------
// Wire parsers — total, never throw on foreign JSON
// ---------------------------------------------------------------------------

private fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
private fun JsonElement?.asArr(): JsonArray? = this as? JsonArray

private fun parseReinsSid(el: JsonElement?): ReinsSid? {
    val o = el.asObj() ?: return null
    val controller = o["controller"].asText() ?: return null
    val key = o["key"].asText() ?: return null
    return ReinsSid(controller, key)
}

/** Parse `/~/scry/reins/dispatch.json`. */
fun parseReinsDispatch(el: JsonElement?): ReinsDispatch {
    val o = el.asObj() ?: return ReinsDispatch()
    val machines = o["machines"].asArr().orEmpty().mapNotNull { item ->
        val mo = item.asObj() ?: return@mapNotNull null
        val ship = mo["ship"].asText() ?: return@mapNotNull null
        ReinsMachineRank(
            ship = ship,
            path = mo["path"].asText().orEmpty(),
            branch = mo["branch"].asText().orEmpty(),
            dirty = mo["dirty"].asBool() == true,
        )
    }
    val accounts = o["accounts"].asArr().orEmpty().mapNotNull { item ->
        val ao = item.asObj() ?: return@mapNotNull null
        val account = ao["account"].asText() ?: return@mapNotNull null
        ReinsAccountRank(
            account = account,
            worst = ao["worst"].asLong() ?: 0L,
            limited = ao["limited"].asBool() == true,
        )
    }
    val hermes = o["hermes"].asArr().orEmpty().mapNotNull { item ->
        val ho = item.asObj() ?: return@mapNotNull null
        val ship = ho["ship"].asText() ?: return@mapNotNull null
        ReinsHermesHost(
            ship = ship,
            todayCents = ho["todayCents"].asLong(),
            capCents = ho["capCents"].asLong(),
            remainingCents = ho["remainingCents"].asLong(),
        )
    }
    val defaults = o["defaults"].asObj().orEmpty().mapNotNull { (project, value) ->
        val d = value.asObj() ?: return@mapNotNull null
        val host = d["host"].asText() ?: return@mapNotNull null
        project to ReinsProjectDefaults(
            host = host,
            agent = d["agent"].asText().orEmpty(),
            account = d["account"].asText().orEmpty(),
            model = d["model"].asText().orEmpty(),
            mode = d["mode"].asText().orEmpty(),
        )
    }.toMap()
    val heldHosts = linkedSetOf<String>()
    for (proj in o["projects"].asArr().orEmpty()) {
        val po = proj.asObj() ?: continue
        for (held in po["held"].asArr().orEmpty()) {
            val ship = held.asObj()?.get("ship").asText()
            if (!ship.isNullOrBlank()) heldHosts += ship
        }
    }
    return ReinsDispatch(
        machines = machines,
        accounts = accounts,
        hermes = hermes,
        defaults = defaults,
        heldHosts = heldHosts,
    )
}

/** Parse `/~/scry/reins/devices.json` (`protocol`, `self.state`, `devices[].state`). */
fun parseReinsDevices(el: JsonElement?): ReinsDevices? {
    val o = el.asObj() ?: return null
    val protocol = o["protocol"].asLong()?.toInt()
    val states = linkedMapOf<String, String>()
    o["self"].asObj()?.let { self ->
        val ship = self["ship"].asText()
        val state = self["state"].asText()
        if (!ship.isNullOrBlank() && !state.isNullOrBlank()) states[ship] = state
    }
    for (item in o["devices"].asArr().orEmpty()) {
        val dev = item.asObj() ?: continue
        val ship = dev["ship"].asText()
        val state = dev["state"].asText()
        if (!ship.isNullOrBlank() && !state.isNullOrBlank()) states[ship] = state
    }
    return ReinsDevices(protocol = protocol, hostStates = states)
}

/** Parse `/~/scry/reins/inventory*.json`: `{"harness":"up"|"down","agents":[...]}`. */
fun parseReinsInventory(el: JsonElement?): ReinsInventory? {
    val o = el.asObj() ?: return null
    val harness = o["harness"].asText() ?: return null
    val agents = o["agents"].asArr().orEmpty().mapNotNull { item ->
        val a = item.asObj() ?: return@mapNotNull null
        val id = a["id"].asText() ?: return@mapNotNull null
        ReinsAgentDesc(
            id = id,
            type = a["type"].asText().orEmpty(),
            name = a["name"].asText().orEmpty(),
            meta = a["meta"].asText().orEmpty(),
        )
    }
    return ReinsInventory(harness = harness, agents = agents)
}

/** Parse a `reins-update` fact payload (`{"sid":...,"seq":N,"event":{...}}`). */
fun parseReinsUpdate(el: JsonElement?): ReinsSessionUpdate? {
    val o = el.asObj() ?: return null
    val sid = parseReinsSid(o["sid"]) ?: return null
    val seq = o["seq"].asLong() ?: return null
    val event = parseReinsEvent(o["event"] ?: return null)
    return ReinsSessionUpdate(sid = sid, seq = seq, event = event)
}

/** Parse a session event object (`output`, `permission-request`, `status`). */
fun parseReinsEvent(el: JsonElement): ReinsSessionEvent {
    val o = el.asObj() ?: return ReinsSessionEvent.Unknown(el)
    return when (o["type"].asText()) {
        "output" -> {
            val content = o["content"].asText() ?: return ReinsSessionEvent.Unknown(el)
            ReinsSessionEvent.Output(parseReinsOutputContent(content))
        }
        "permission-request" -> {
            val reqId = o["reqId"].asText() ?: return ReinsSessionEvent.Unknown(el)
            val tool = o["tool"].asText() ?: return ReinsSessionEvent.Unknown(el)
            val input = o["input"].asText() ?: return ReinsSessionEvent.Unknown(el)
            ReinsSessionEvent.PermissionRequest(reqId = reqId, tool = tool, input = input)
        }
        "status" -> {
            val status = o["status"].asText() ?: return ReinsSessionEvent.Unknown(el)
            val detail = o["detail"].asText().orEmpty()
            ReinsSessionEvent.Status(status = status, detail = detail)
        }
        else -> ReinsSessionEvent.Unknown(el)
    }
}

/** Parse the inner JSON string of an `%output` event's `content` field. */
fun parseReinsOutputContent(content: String): ReinsOutputContent {
    val parsed = runCatching { REINS_JSON.parseToJsonElement(content) }.getOrNull()
    val o = parsed as? JsonObject ?: return ReinsOutputContent.Raw(content)
    o["text"].asText()?.let { return ReinsOutputContent.Text(it) }
    if (o.size == 1) {
        o["model"].asText()?.let { return ReinsOutputContent.Model(it) }
        when (o["turn"].asText()) {
            "working" -> return ReinsOutputContent.Turn(true)
            "idle" -> return ReinsOutputContent.Turn(false)
            "unknown" -> return ReinsOutputContent.Turn(null)
        }
    }
    if (o.size == 1 || (o.size == 2 && "action" in o)) {
        o["note"].asText()?.let { return ReinsOutputContent.Note(it, o["action"].asText()) }
    }
    (o["toolUse"] as? JsonObject)?.let { tu ->
        val name = tu["name"].asText()
        val input = tu["input"].asText()
        if (name != null && input != null) return ReinsOutputContent.ToolUse(name, input)
    }
    (o["tool"] as? JsonObject)?.let { t ->
        val id = t["id"].asText()
        val name = t["name"].asText()
        if (id != null && name != null) {
            return ReinsOutputContent.Tool(id, name, (t["input"] ?: JsonObject(emptyMap())).toString())
        }
    }
    (o["toolResult"] as? JsonObject)?.let { r ->
        val id = r["id"].asText()
        val ok = r["ok"].asBool()
        if (id != null && ok != null) {
            return ReinsOutputContent.ToolResult(id, ok, r["text"].asText().orEmpty())
        }
    }
    (o["usage"] as? JsonObject)?.let { u ->
        val input = u["inputTokens"].asLong()
        val output = u["outputTokens"].asLong()
        if (input != null && output != null) {
            val cost = (u["costUsd"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
            return ReinsOutputContent.Usage(
                inputTokens = input,
                outputTokens = output,
                cacheRead = u["cacheRead"].asLong() ?: 0L,
                costUsd = cost,
            )
        }
    }
    return ReinsOutputContent.Raw(content)
}

// ---------------------------------------------------------------------------
// Harness model catalog discovery
// ---------------------------------------------------------------------------

/** Minimum `%reins` desk protocol required for general sessions and image turns (reins protocol 16). */
const val MIN_REINS_DESK_PROTOCOL = 16

/** Image MIME types accepted by `%reins` (`desk/lib/reins.hoon` `++image-mimes`). */
val REINS_SUPPORTED_IMAGE_MIMES: Set<String> = setOf(
    "image/jpeg",
    "image/png",
    "image/webp",
    "image/gif",
)

/** Explicit allowlist of interactive chat harness agents offered in Talon's model picker. */
val REINS_CHAT_AGENTS: Set<String> = setOf(
    "claude-code",
    "antigravity",
    "hermes",
)

/**
 * Built-in Claude Code model list fallback for older harnesses that omit `meta.models`.
 * Copied from reins `client/composeApp/src/commonMain/kotlin/io/nisfeb/reins/reins/Models.kt` (`BUILTIN_MODELS`).
 */
val REINS_BUILTIN_CLAUDE_MODELS: List<Pair<String, String>> = listOf(
    "default" to "Default (latest)",
    "claude-fable-5-2" to "Fable 5.2",
    "claude-opus-5-5" to "Opus 5.5",
    "claude-fable-5-1" to "Fable 5.1",
    "claude-sonnet-5-5" to "Sonnet 5.5",
    "claude-haiku-5-5" to "Haiku 5.5",
    "claude-opus-5" to "Opus 5",
    "claude-sonnet-5" to "Sonnet 5",
    "claude-fable-5" to "Fable 5",
    "claude-opus-4-8" to "Opus 4.8",
    "claude-haiku-4-5" to "Haiku 4.5",
)

/**
 * Antigravity models offered by `%reins` harnesses advertising the `antigravity` agent.
 * Copied from reins `client/composeApp/src/commonMain/kotlin/io/nisfeb/reins/reins/Models.kt` (`GEMINI_MODELS`).
 */
val REINS_GEMINI_MODELS: List<Pair<String, String>> = listOf(
    "gemini-4-neon-high" to "Gemini 4 Neon (high)",
    "gemini-4-neon-xhigh" to "Gemini 4 Neon (extra high)",
    "gemini-4-neon-medium" to "Gemini 4 Neon (medium)",
    "gemini-4-neon-low" to "Gemini 4 Neon (low)",
)

/**
 * Extract advertised `{"models":[{"id","label"}]}` from a `claude-code` agent's `meta` string,
 * or null if none is present.
 */
fun parseClaudeModelsFromMeta(meta: String): List<Pair<String, String>>? {
    if (meta.isBlank()) return null
    val arr = runCatching {
        (REINS_JSON.parseToJsonElement(meta) as? JsonObject)?.get("models") as? JsonArray
    }.getOrNull() ?: return null
    val out = arr.mapNotNull { entry ->
        val obj = entry as? JsonObject ?: return@mapNotNull null
        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val label = (obj["label"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (id.isNullOrBlank() || label.isNullOrBlank()) null else id to label
    }
    return out.ifEmpty { null }
}

/**
 * Discover Talon [ModelInfo] entries from active, online `%reins` host inventories (ordered
 * by preference) and the `/dispatch` response.
 *
 * Only agents in [REINS_CHAT_AGENTS] (`claude-code`, `antigravity`, `hermes`) are exposed;
 * maintenance/helper agents (`harness-config`, `reclaim`, `drain-scan`, etc.) are never listed.
 * Talon's in-app tools are not forwarded over `%reins`, so every entry reports `tools = false`.
 *
 * Model IDs are encoded as `<agentId>/<modelId>` (e.g. `claude-code/claude-sonnet-5-5`,
 * `antigravity/gemini-4-neon-high`, `hermes/default`) so inference routing knows both the
 * harness agent and the model to request.
 */
fun discoverReinsModels(
    inventoriesByHost: Map<String, ReinsInventory>,
    dispatch: ReinsDispatch = ReinsDispatch(),
    heldHosts: Set<String> = dispatch.heldHosts,
): List<ModelInfo> {
    val models = LinkedHashMap<String, ModelInfo>()
    val upInventories = inventoriesByHost
        .filterKeys { it !in heldHosts }
        .values
        .filter { it.isUp }

    // 1. Claude Code agents — merge advertised models across all active online hosts (preserving order).
    val claudeAgents = upInventories.flatMap { it.agents }.filter { it.id == "claude-code" }
    if (claudeAgents.isNotEmpty()) {
        val merged = LinkedHashMap<String, String>()
        for (agent in claudeAgents) {
            parseClaudeModelsFromMeta(agent.meta)?.forEach { (id, label) ->
                if (id !in merged) merged[id] = label
            }
        }
        val entries = if (merged.isNotEmpty()) {
            val defLabel = merged.remove("default") ?: REINS_BUILTIN_CLAUDE_MODELS.first().second
            listOf("default" to defLabel) + merged.toList()
        } else {
            REINS_BUILTIN_CLAUDE_MODELS
        }
        for ((id, label) in entries) {
            val modelId = "claude-code/$id"
            models[modelId] = ModelInfo(id = modelId, name = "Claude Code · $label", tools = false)
        }
    }

    // 2. Antigravity (Gemini) agents.
    val agAgents = upInventories.flatMap { it.agents }.filter { it.id == "antigravity" }
    if (agAgents.isNotEmpty()) {
        for ((id, label) in REINS_GEMINI_MODELS) {
            val modelId = "antigravity/$id"
            models[modelId] = ModelInfo(id = modelId, name = "Antigravity · $label", tools = false)
        }
    }

    // 3. Hermes (OpenRouter) agents — from active online inventory or non-held dispatch.hermes.
    val hasHermes = upInventories.any { inv -> inv.agents.any { it.id == "hermes" } } ||
        dispatch.hermes.any { it.ship !in heldHosts }
    if (hasHermes) {
        val modelId = "hermes/default"
        models[modelId] = ModelInfo(id = modelId, name = "Hermes (OpenRouter)", tools = false)
    }

    return models.values.toList()
}

/**
 * Split a Reins model ID (`"<agentId>/<model>"`) into `(agentId, model)`.
 * Bare model IDs without a slash default to `claude-code`.
 */
fun parseReinsModelRef(modelId: String): Pair<String, String> {
    val trimmed = modelId.trim()
    if (trimmed.isBlank()) return "claude-code" to "default"
    val slash = trimmed.indexOf('/')
    if (slash <= 0) return "claude-code" to trimmed
    val agent = trimmed.substring(0, slash)
    val model = trimmed.substring(slash + 1).ifBlank { "default" }
    return agent to model
}
