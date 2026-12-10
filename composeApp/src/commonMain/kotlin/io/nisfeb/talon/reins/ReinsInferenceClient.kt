package io.nisfeb.talon.reins

import io.nisfeb.talon.ai.AgentMessage
import io.nisfeb.talon.ai.AgentTurn
import io.nisfeb.talon.ai.NoAnswer
import io.nisfeb.talon.ai.ToolSpec
import io.nisfeb.talon.ai.TurnUsage
import io.nisfeb.talon.urbit.UrbitChannel
import io.nisfeb.talon.urbit.UrbitEvent
import io.nisfeb.talon.urbit.UrbitSession
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.ioDispatcher
import io.nisfeb.talon.util.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Minimal Eyre channel contract needed by [ReinsInferenceClient].
 * Backed by [UrbitReinsChannelTransport] in production and fakes in tests.
 */
interface ReinsChannelTransport {
    suspend fun subscribe(app: String, path: String): Long
    suspend fun unsubscribe(subscriptionId: Long)
    suspend fun poke(app: String, mark: String, payload: JsonElement, confirm: Boolean = true)
    fun events(): Flow<UrbitEvent>
    suspend fun ack(eventId: Long)
    suspend fun delete()
}

/** Opens a fresh Eyre channel transport for a `%reins` turn. */
fun interface ReinsChannelFactory {
    fun open(): ReinsChannelTransport
}

/** Production [ReinsChannelTransport] wrapping Talon's KMP [UrbitChannel]. */
class UrbitReinsChannelTransport(
    private val channel: UrbitChannel,
) : ReinsChannelTransport {
    override suspend fun subscribe(app: String, path: String): Long = channel.subscribe(app, path)
    override suspend fun unsubscribe(subscriptionId: Long) = channel.unsubscribe(subscriptionId)
    override suspend fun poke(app: String, mark: String, payload: JsonElement, confirm: Boolean) {
        channel.poke(app, mark, payload, confirm = confirm)
    }
    override fun events(): Flow<UrbitEvent> = channel.events()
    override suspend fun ack(eventId: Long) = channel.ack(eventId)
    override suspend fun delete() = channel.delete()
}

/**
 * Executes Talon AI turns through the ship's `%reins` agent over Eyre pokes
 * and SSE facts.
 *
 * Architecture note: `%reins` is an agent-harness dispatcher (running Claude
 * Code, Antigravity, Hermes, etc. on fleet machines), not a stateless OpenAI
 * `/v1/chat/completions` proxy. Each Talon turn therefore:
 * 1. Subscribes to `/session/<ourShip>/<key>` on `%reins` (subscribe-before-poke).
 * 2. Pokes `reins-do` `start-session` (`general: true`, `permissionMode: "auto"`).
 * 3. Pokes `reins-do` `send-turn` with the formatted prompt and any images.
 * 4. Streams `reins-update` facts (`{"text":...}`, `{"tool":...}`, `{"usage":...}`)
 *    until the harness reports `{"turn":"idle"}` or a terminal session `status`.
 * 5. Ends the temporary session (`end-session`) and deletes the Eyre channel.
 *
 * Tool-use bridge limitation: `%reins` harnesses execute their own host tools
 * (including any MCP servers configured on the host) and do not take external
 * OpenAI/Anthropic function-call tool schemas over the wire. Turns through
 * [AgentClient] therefore complete as [AgentTurn.Final] with streamed text,
 * harness tool activity surfaced via [onThinkingDelta], and token/cost usage.
 */
class ReinsInferenceClient(
    private val ourShip: () -> String,
    private val channelFactory: ReinsChannelFactory,
    private val targetResolver: suspend (modelId: String) -> ReinsTarget,
    private val keyGenerator: () -> String = { ReinsUvKey.random() },
    private val defaultTimeoutMs: Long = REINS_WAIT_MS,
) {
    constructor(
        session: UrbitSession,
        targetResolver: suspend (modelId: String) -> ReinsTarget,
    ) : this(
        ourShip = { session.ourPatp },
        channelFactory = ReinsChannelFactory { UrbitReinsChannelTransport(session.openChannel()) },
        targetResolver = targetResolver,
    )

    /** One-shot text completion (used by [io.nisfeb.talon.ai.AiClient]). */
    suspend fun complete(
        modelId: String,
        systemPrompt: String?,
        userPrompt: String,
        timeoutMs: Long = defaultTimeoutMs,
    ): ReinsCompletionResult {
        val prompt = buildReinsOneShotPrompt(systemPrompt, userPrompt)
        val turn = runTurn(
            modelId = modelId,
            prompt = prompt,
            images = emptyList(),
            timeoutMs = maxOf(timeoutMs, 10_000L),
            onTextDelta = {},
            onThinkingDelta = {},
        )
        val text = when (turn) {
            is AgentTurn.Final -> turn.text
            is AgentTurn.Calls -> turn.text.orEmpty()
        }
        if (text.isBlank()) throw NoAnswer(outOfRoom = false)
        return ReinsCompletionResult(text = text, usage = turn.usage)
    }

    /** Conversational turn (used by [io.nisfeb.talon.ai.AgentClient] for batch & streaming). */
    suspend fun runAgentTurn(
        modelId: String,
        system: String,
        messages: List<AgentMessage>,
        @Suppress("UNUSED_PARAMETER") tools: List<ToolSpec>,
        timeoutMs: Long = defaultTimeoutMs,
        onTextDelta: (String) -> Unit = {},
        onThinkingDelta: (String) -> Unit = {},
    ): AgentTurn {
        val prompt = buildReinsConversationPrompt(system, messages)
        val latestImages = (messages.lastOrNull() as? AgentMessage.User)?.images.orEmpty().map { img ->
            ReinsImage(mime = img.mimeType, bytes = img.bytes)
        }
        return runTurn(
            modelId = modelId,
            prompt = prompt,
            images = latestImages,
            timeoutMs = maxOf(timeoutMs, 10_000L),
            onTextDelta = onTextDelta,
            onThinkingDelta = onThinkingDelta,
        )
    }

    private suspend fun runTurn(
        modelId: String,
        prompt: String,
        images: List<ReinsImage>,
        timeoutMs: Long,
        onTextDelta: (String) -> Unit,
        onThinkingDelta: (String) -> Unit,
    ): AgentTurn = withContext(ioDispatcher) {
        val controller = ourShip().let { if (it.startsWith("~")) it else "~$it" }
        val target = targetResolver(modelId)
        val sid = ReinsSid(controller = controller, key = keyGenerator())
        val channel = channelFactory.open()
        var subId: Long? = null
        var started = false

        try {
            coroutineScope {
                val sessionPath = "/session/${sid.controller}/${sid.key}"
                // Subscribe-before-poke: creates the Eyre channel and ensures no
                // early facts from start-session are missed.
                val sidSub = channel.subscribe("reins", sessionPath)
                subId = sidSub

                val finished = CompletableDeferred<AgentTurn>()
                val textBuf = StringBuilder()
                val thinkingBuf = StringBuilder()
                var usage: TurnUsage? = null
                val seenSeq = mutableSetOf<Long>()
                var turnSent = false
                var sawWorking = false
                var sawOutput = false

                fun appendText(chunk: String) {
                    if (chunk.isEmpty()) return
                    val sep = if (textBuf.isNotEmpty() && !textBuf.endsWith("\n") && !chunk.startsWith("\n")) "\n\n" else ""
                    val delta = sep + chunk
                    textBuf.append(delta)
                    onTextDelta(delta)
                }

                fun appendThinking(note: String) {
                    if (note.isBlank()) return
                    val line = if (note.endsWith("\n")) note else "$note\n"
                    thinkingBuf.append(line)
                    onThinkingDelta(line)
                }

                fun finishSuccess() {
                    if (!finished.isCompleted) {
                        finished.complete(
                            AgentTurn.Final(
                                text = textBuf.toString(),
                                thinking = thinkingBuf.toString().takeIf { it.isNotBlank() },
                                usage = usage,
                            ),
                        )
                    }
                }

                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        channel.events().collect { ev ->
                            ev.id?.let { eid -> runSuspendCatching { channel.ack(eid) } }
                            val body = ev.body as? JsonObject ?: return@collect
                            val frameId = (body["id"] as? JsonPrimitive)?.longOrNull
                            if (frameId != sidSub) return@collect

                            when ((body["response"] as? JsonPrimitive)?.contentOrNull) {
                                "quit" -> {
                                    if (!finished.isCompleted) {
                                        if (textBuf.isNotBlank()) finishSuccess()
                                        else finished.completeExceptionally(
                                            IllegalStateException("Reins session subscription ended unexpectedly."),
                                        )
                                    }
                                    return@collect
                                }
                                "subscribe" -> {
                                    val err = (body["err"] as? JsonPrimitive)?.contentOrNull
                                    if (err != null && !finished.isCompleted) {
                                        finished.completeExceptionally(
                                            IllegalStateException("Reins refused session subscription: $err"),
                                        )
                                    }
                                    return@collect
                                }
                            }

                            val payload = body["json"] ?: return@collect
                            val update = parseReinsUpdate(payload) ?: return@collect
                            if (update.sid != sid) return@collect
                            if (!seenSeq.add(update.seq)) return@collect

                            when (val event = update.event) {
                                is ReinsSessionEvent.Output -> when (val content = event.content) {
                                    is ReinsOutputContent.Text -> {
                                        sawOutput = true
                                        appendText(content.text)
                                    }
                                    is ReinsOutputContent.Tool -> {
                                        sawWorking = true
                                        appendThinking("Using ${content.name}…")
                                    }
                                    is ReinsOutputContent.ToolUse -> {
                                        sawWorking = true
                                        appendThinking("Using ${content.name}…")
                                    }
                                    is ReinsOutputContent.ToolResult -> Unit
                                    is ReinsOutputContent.Usage -> {
                                        val next = TurnUsage(
                                            inputTokens = content.inputTokens,
                                            outputTokens = content.outputTokens,
                                            cacheReadTokens = content.cacheRead,
                                            costUsd = content.costUsd,
                                        )
                                        usage = usage?.let { it + next } ?: next
                                    }
                                    is ReinsOutputContent.Turn -> {
                                        if (content.working == true) {
                                            sawWorking = true
                                        } else if (content.working == false && turnSent && (sawWorking || sawOutput || usage != null)) {
                                            finishSuccess()
                                        }
                                    }
                                    is ReinsOutputContent.Note -> {
                                        appendThinking(content.text)
                                    }
                                    is ReinsOutputContent.Model,
                                    is ReinsOutputContent.Raw,
                                    -> Unit
                                }
                                is ReinsSessionEvent.PermissionRequest -> {
                                    // Deny unprompted host permission requests in headless Talon turns
                                    // rather than hanging indefinitely or silently allowing host mutations.
                                    appendThinking("Denied permission request for ${event.tool} in headless turn.")
                                    launch {
                                        runSuspendCatching {
                                            channel.poke(
                                                app = "reins",
                                                mark = "reins-do",
                                                payload = reinsDo(
                                                    target.host,
                                                    reinsAnswerPermission(sid, event.reqId, allow = false),
                                                ),
                                                confirm = false,
                                            )
                                        }
                                    }
                                }
                                is ReinsSessionEvent.Status -> when (event.status) {
                                    "done" -> finishSuccess()
                                    "failed", "killed", "error" -> {
                                        if (!finished.isCompleted) {
                                            if (textBuf.isNotBlank()) {
                                                finishSuccess()
                                            } else {
                                                val detail = event.detail.ifBlank { "no detail" }
                                                finished.completeExceptionally(
                                                    IllegalStateException("Reins session ${event.status}: $detail"),
                                                )
                                            }
                                        }
                                    }
                                    else -> Unit
                                }
                                is ReinsSessionEvent.Unknown -> Unit
                            }
                        }
                        if (!finished.isCompleted) {
                            if (textBuf.isNotBlank()) finishSuccess()
                            else finished.completeExceptionally(
                                IllegalStateException("Reins event stream closed before the turn completed."),
                            )
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        if (!finished.isCompleted) finished.completeExceptionally(t)
                    }
                }

                try {
                    val opts = reinsStartOpts(
                        account = target.account,
                        model = target.model,
                        permissionMode = "auto",
                        general = true,
                    )
                    channel.poke(
                        app = "reins",
                        mark = "reins-do",
                        payload = reinsDo(target.host, reinsStartSession(sid, target.agentId, cwd = "", opts = opts)),
                        confirm = true,
                    )
                    started = true

                    turnSent = true
                    channel.poke(
                        app = "reins",
                        mark = "reins-do",
                        payload = reinsDo(target.host, reinsSendTurn(sid, prompt, images)),
                        confirm = true,
                    )

                    val result = withTimeoutOrNull(timeoutMs) { finished.await() }
                        ?: throw IllegalStateException("Reins turn timed out after ${timeoutMs / 1000}s.")
                    result
                } finally {
                    collector.cancel()
                }
            }
        } finally {
            withContext(NonCancellable) {
                if (started) {
                    runSuspendCatching {
                        channel.poke(
                            app = "reins",
                            mark = "reins-do",
                            payload = reinsDo(target.host, reinsEndSession(sid)),
                            confirm = false,
                        )
                    }.onFailure { Log.i(TAG, "end-session cleanup skipped: ${it.message}") }
                }
                subId?.let { id -> runSuspendCatching { channel.unsubscribe(id) } }
                runSuspendCatching { channel.delete() }
            }
        }
    }

    companion object {
        private const val TAG = "ReinsInference"

        /** Default wait for a `%reins` harness turn (10 minutes). */
        const val REINS_WAIT_MS = 10 * 60_000L
    }
}

/** Result of a one-shot completion through [ReinsInferenceClient.complete]. */
data class ReinsCompletionResult(
    val text: String,
    val usage: TurnUsage? = null,
)

/** Format a one-shot `(systemPrompt, userPrompt)` pair for a `%reins` turn. */
internal fun buildReinsOneShotPrompt(systemPrompt: String?, userPrompt: String): String = buildString {
    if (!systemPrompt.isNullOrBlank()) {
        append(systemPrompt.trim())
        append("\n\n---\n\n")
    }
    append(userPrompt.trim())
}

/**
 * Format a Talon Assistant system prompt and conversation history for a `%reins`
 * harness turn. Single-turn prompts stay concise; multi-turn conversations replay
 * prior user/assistant exchanges in chronological order.
 */
internal fun buildReinsConversationPrompt(
    system: String,
    messages: List<AgentMessage>,
): String = buildString {
    if (system.isNotBlank()) {
        append("[System instructions]\n")
        append(system.trim())
        append("\n\n")
    }
    val nonEmpty = messages.filter { msg ->
        when (msg) {
            is AgentMessage.User -> msg.text.isNotBlank() || msg.images.isNotEmpty()
            is AgentMessage.Assistant -> !msg.text.isNullOrBlank() || msg.toolCalls.isNotEmpty()
            is AgentMessage.ToolResults -> msg.results.isNotEmpty()
        }
    }
    if (nonEmpty.size == 1 && nonEmpty.first() is AgentMessage.User) {
        append((nonEmpty.first() as AgentMessage.User).text.trim())
        return@buildString
    }
    append("[Conversation]\n")
    for (msg in nonEmpty) {
        when (msg) {
            is AgentMessage.User -> {
                append("User: ")
                append(msg.text.trim())
                if (msg.images.isNotEmpty()) append(" [${msg.images.size} image(s) attached]")
                append("\n\n")
            }
            is AgentMessage.Assistant -> {
                val text = msg.text?.trim().orEmpty()
                if (text.isNotBlank()) {
                    append("Assistant: ")
                    append(text)
                    append("\n\n")
                }
            }
            is AgentMessage.ToolResults -> {
                for (r in msg.results) {
                    append("Tool (${r.name}): ")
                    append(r.content.trim())
                    append("\n\n")
                }
            }
        }
    }
    append("Respond to the latest User message above.")
}
