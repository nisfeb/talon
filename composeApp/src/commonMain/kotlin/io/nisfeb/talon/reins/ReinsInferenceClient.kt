package io.nisfeb.talon.reins

import io.nisfeb.talon.ai.AgentMessage
import io.nisfeb.talon.ai.AgentTurn
import io.nisfeb.talon.ai.NoAnswer
import io.nisfeb.talon.ai.ToolSpec
import io.nisfeb.talon.ai.TurnUsage
import io.nisfeb.talon.urbit.UrbitChannel
import io.nisfeb.talon.urbit.UrbitEvent
import io.nisfeb.talon.urbit.UrbitSession
import io.nisfeb.talon.urbit.ackInBatches
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.ioDispatcher
import io.nisfeb.talon.util.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * `/v1/chat/completions` proxy. Each Talon turn uses an ephemeral session that:
 * 1. Subscribes to `/session/<ourShip>/<key>` on `%reins` (subscribe-before-poke).
 * 2. Pokes `reins-do` `start-session` (`general: true`, `permissionMode: "default"`,
 *    omitting `account` so the target host's harness chooses its own default).
 * 3. Pokes `reins-do` `send-turn` with the formatted prompt and validated images.
 * 4. Streams `reins-update` facts (`{"text":...}`, `{"tool":...}`, `{"usage":...}`)
 *    with batched Eyre acks (`ackInBatches`) until `{"turn":"idle"}` or a terminal
 *    session status (`done`, `failed`, `killed`). Any host permission request is
 *    denied immediately so untrusted content cannot execute mutating host tools.
 * 5. While the SSE collector is still live (avoiding `UrbitChannel.awaitStream` /
 *    ack-timeout stalls), ends the session if still running, waits briefly for a
 *    terminal status, pokes `forget-session` so no orphaned entry or `defaults[""]`
 *    pollution remains in the Reins app, then cancels the collector and deletes the
 *    ephemeral Eyre channel (`channel.delete()` tears down every subscription).
 *
 * Ephemeral turns are intentionally used across Catch-up, Loops, and
 * Assistant rather than holding a long-lived `sid` open between Assistant turns:
 * keeping a harness process alive across idle mobile/desktop turns risks leaking
 * host processes on Android/iOS background kills and desyncing on conversation
 * rewind, switch, or model changes.
 *
 * Tool-use bridge limitation: `%reins` harnesses do not take external Talon
 * function-call tool schemas over the wire. Reins models advertise `tools = false`
 * and callers strip Talon tool instructions from the system prompt.
 */
class ReinsInferenceClient(
    private val ourShip: () -> String,
    private val channelFactory: ReinsChannelFactory,
    private val targetResolver: suspend (modelId: String) -> ReinsTarget,
    private val keyGenerator: () -> String = { ReinsUvKey.random() },
    private val defaultTimeoutMs: Long = REINS_WAIT_MS,
    private val terminalWaitMs: Long = DEFAULT_TERMINAL_WAIT_MS,
    private val cleanupPokeTimeoutMs: Long = DEFAULT_CLEANUP_POKE_TIMEOUT_MS,
    private val deleteTimeoutMs: Long = DEFAULT_DELETE_TIMEOUT_MS,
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
            timeoutMs = timeoutMs,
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
        val rawImages = (messages.lastOrNull() as? AgentMessage.User)?.images.orEmpty()
        val unsupported = rawImages
            .map { it.mimeType.trim().lowercase() }
            .filter { it !in REINS_SUPPORTED_IMAGE_MIMES }
            .distinct()
        if (unsupported.isNotEmpty()) {
            throw IllegalArgumentException(
                "Reins only supports JPEG, PNG, WebP, and GIF images (unsupported: ${unsupported.joinToString()}).",
            )
        }
        val latestImages = rawImages.map { img ->
            ReinsImage(mime = img.mimeType.trim().lowercase(), bytes = img.bytes)
        }
        val prompt = buildReinsConversationPrompt(system, messages)
        return runTurn(
            modelId = modelId,
            prompt = prompt,
            images = latestImages,
            timeoutMs = timeoutMs,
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
        var started = false
        // Dedicated child scope for the SSE collector and batched acker so that
        // caller cancellation mid-turn does NOT tear down the SSE stream before
        // NonCancellable teardown pokes `end-session` and `forget-session` settle.
        val turnScope = CoroutineScope(ioDispatcher + SupervisorJob())

        try {
            val sessionPath = "/session/${sid.controller}/${sid.key}"
            // Subscribe-before-poke: creates the Eyre channel and ensures no
            // early facts from start-session are missed.
            val sidSub = channel.subscribe("reins", sessionPath)

            val finished = CompletableDeferred<AgentTurn>()
            val terminalStatus = CompletableDeferred<Unit>()
            val textBuf = StringBuilder()
            val thinkingBuf = StringBuilder()
            var usage: TurnUsage? = null
            val seenSeq = mutableSetOf<Long>()
            val flags = TurnFlags()
            var sawWorking = false
            var sawOutput = false
            val sidePokesLock = Mutex()
            val sidePokes = mutableListOf<Job>()

            // Batch Eyre acks so short turns avoid per-fact PUTs while long
            // multi-step turns stay safely below Eyre's clog limit.
            val ackIds = Channel<Long>(Channel.UNLIMITED)
            val acker = turnScope.launch {
                ackInBatches(ackIds) { eid ->
                    runSuspendCatching { channel.ack(eid) }
                }
            }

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

            val collector = turnScope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    channel.events().collect { ev ->
                        ev.id?.let { eid -> ackIds.trySend(eid) }
                        val body = ev.body as? JsonObject ?: return@collect
                        val frameId = (body["id"] as? JsonPrimitive)?.longOrNull
                        if (frameId != sidSub) return@collect

                        when ((body["response"] as? JsonPrimitive)?.contentOrNull) {
                            "quit" -> {
                                terminalStatus.complete(Unit)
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
                                if (err != null) {
                                    // Refused watch will never emit status facts.
                                    terminalStatus.complete(Unit)
                                    if (!finished.isCompleted) {
                                        finished.completeExceptionally(
                                            IllegalStateException("Reins refused session subscription: $err"),
                                        )
                                    }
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
                                    } else if (content.working == false && flags.turnSent && (sawWorking || sawOutput || usage != null)) {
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
                                // rather than hanging indefinitely or allowing host mutations.
                                appendThinking("Denied permission request for ${event.tool} in headless turn.")
                                sidePokesLock.withLock {
                                    if (!flags.tearingDown) {
                                        sidePokes += turnScope.launch {
                                            runSuspendCatching {
                                                withTimeoutOrNull(cleanupPokeTimeoutMs) {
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
                                    }
                                }
                            }
                            is ReinsSessionEvent.Status -> when (event.status) {
                                "done" -> {
                                    terminalStatus.complete(Unit)
                                    finishSuccess()
                                }
                                "failed", "killed" -> {
                                    terminalStatus.complete(Unit)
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
                    flags.streamEndedUnexpectedly = true
                    if (!finished.isCompleted) {
                        if (textBuf.isNotBlank()) finishSuccess()
                        else finished.completeExceptionally(
                            IllegalStateException("Reins event stream closed before the turn completed."),
                        )
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    flags.streamEndedUnexpectedly = true
                    if (!finished.isCompleted) finished.completeExceptionally(t)
                }
            }

            try {
                if (finished.isCompleted) return@withContext finished.await()
                val opts = reinsStartOpts(
                    account = target.account,
                    model = target.model,
                    permissionMode = "default",
                    general = true,
                )
                channel.poke(
                    app = "reins",
                    mark = "reins-do",
                    payload = reinsDo(target.host, reinsStartSession(sid, target.agentId, cwd = "", opts = opts)),
                    confirm = true,
                )
                started = true

                if (finished.isCompleted) return@withContext finished.await()
                flags.turnSent = true
                channel.poke(
                    app = "reins",
                    mark = "reins-do",
                    payload = reinsDo(target.host, reinsSendTurn(sid, prompt, images)),
                    confirm = true,
                )

                val result = withTimeoutOrNull(timeoutMs) { finished.await() }
                    ?: throw IllegalStateException(
                        "Reins turn timed out after " +
                            if (timeoutMs >= 1_000L) "${timeoutMs / 1000}s." else "${timeoutMs}ms.",
                    )
                result
            } finally {
                // Run end-session and forget-session BEFORE cancelling collector so
                // the SSE stream stays live to settle Eyre poke acks immediately
                // (avoiding awaitStream + POKE_ACK_TIMEOUT_MS stalls).
                withContext(NonCancellable) {
                    val toCancel = sidePokesLock.withLock {
                        flags.tearingDown = true
                        sidePokes.toList().also { sidePokes.clear() }
                    }
                    toCancel.forEach { it.cancel() }
                    if (started && !flags.streamEndedUnexpectedly) {
                        if (!terminalStatus.isCompleted) {
                            runSuspendCatching {
                                withTimeoutOrNull(cleanupPokeTimeoutMs) {
                                    channel.poke(
                                        app = "reins",
                                        mark = "reins-do",
                                        payload = reinsDo(target.host, reinsEndSession(sid)),
                                        confirm = false,
                                    )
                                }
                            }.onFailure { Log.i(TAG, "end-session cleanup skipped: ${it.message}") }
                            // Wait briefly for terminal status so a local `forget-session`
                            // succeeds rather than nacking with %session-live.
                            withTimeoutOrNull(terminalWaitMs) { terminalStatus.await() }
                        }
                        runSuspendCatching {
                            withTimeoutOrNull(cleanupPokeTimeoutMs) {
                                channel.poke(
                                    app = "reins",
                                    mark = "reins-do",
                                    payload = reinsDo(target.host, reinsForgetSession(sid)),
                                    confirm = false,
                                )
                            }
                        }.onFailure { Log.i(TAG, "forget-session cleanup skipped: ${it.message}") }
                    }
                    acker.cancel()
                    ackIds.close()
                    collector.cancel()
                }
            }
        } finally {
            // Cancel turnScope and delete channel (hold = false; ends every subscription on Eyre).
            withContext(NonCancellable) {
                turnScope.cancel()
                runSuspendCatching {
                    withTimeoutOrNull(deleteTimeoutMs) { channel.delete() }
                }
            }
        }
    }

    private class TurnFlags {
        @kotlin.concurrent.Volatile var turnSent: Boolean = false
        @kotlin.concurrent.Volatile var tearingDown: Boolean = false
        @kotlin.concurrent.Volatile var streamEndedUnexpectedly: Boolean = false
    }

    companion object {
        private const val TAG = "ReinsInference"

        /** Default wait for a `%reins` harness turn (10 minutes). */
        const val REINS_WAIT_MS = 10 * 60_000L

        /** Brief wait after `end-session` for terminal status before `forget-session`. */
        const val DEFAULT_TERMINAL_WAIT_MS = 2_500L

        /** Per-poke cap on best-effort teardown pokes (`end-session`, `forget-session`). */
        const val DEFAULT_CLEANUP_POKE_TIMEOUT_MS = 3_000L

        /** Cap on ephemeral Eyre channel deletion so a wedged server cannot stall teardown. */
        const val DEFAULT_DELETE_TIMEOUT_MS = 5_000L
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
