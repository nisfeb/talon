package io.nisfeb.talon.ai

import io.nisfeb.talon.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/**
 * Drives the agentic conversation (docs/assistant.md):
 *
 *   question → model (streaming or batch) → parallel read / sequential write tool calls → feed results → repeat
 *
 * until the model returns a final answer. Includes intra-loop tool-result
 * truncation and history compaction so 20–50 step loops stay within the
 * model's context window.
 */
class AgentLoop(
    private val completer: Completer,
    private val tools: List<Tool>,
    private val systemPrompt: String = AgentPrompt.system,
    private val maxSteps: Int = MAX_STEPS,
    /** Optional streaming completer; when provided, emits live [Event.TextDelta] and [Event.ThinkingDelta] chunks. */
    private val streamingCompleter: StreamingCompleter? = null,
) {
    private val byName = tools.associateBy { it.spec.name }
    private val specs = tools.map { it.spec }

    /** One model round-trip. Injected (rather than a concrete
     *  [AgentClient]) so the loop is testable with a scripted model. */
    fun interface Completer {
        suspend fun complete(
            system: String,
            messages: List<AgentMessage>,
            tools: List<ToolSpec>,
        ): AgentTurn
    }

    /** Streaming sibling of [Completer] that emits live token deltas. */
    fun interface StreamingCompleter {
        suspend fun stream(
            system: String,
            messages: List<AgentMessage>,
            tools: List<ToolSpec>,
            onTextDelta: (String) -> Unit,
            onThinkingDelta: (String) -> Unit,
        ): AgentTurn
    }

    /** The model answered with nothing, twice. */
    class EmptyAnswer : IllegalStateException("the model returned nothing, twice. Try again, or ask for less at once.")

    /** Emitted as the loop runs so the UI can show progress. */
    sealed interface Event {
        data class Thinking(val text: String) : Event
        data class ThinkingDelta(val delta: String) : Event
        data class TextDelta(val delta: String) : Event
        data class ToolStarted(val call: ToolCall, val write: Boolean) : Event
        /** [ms] the tool took; [result] its whole text. */
        data class ToolFinished(val call: ToolCall, val result: String, val ms: Long = 0) : Event
        data class Declined(val call: ToolCall) : Event
        data class Usage(val usage: TurnUsage) : Event
        data class Answer(val text: String) : Event
    }

    suspend fun run(
        question: String,
        priorTurns: List<AgentMessage> = emptyList(),
        confirm: suspend (ToolCall, Tool) -> Boolean,
        onEvent: (Event) -> Unit = {},
        finish: (List<Pair<ToolCall, ToolResult>>) -> String? = { null },
        /** Optional image attachments for the current user turn (gallery, paste/drop, or Meta glasses). */
        images: List<AgentImage> = emptyList(),
    ): String {
        val eventLock = Mutex()
        suspend fun emit(ev: Event) = eventLock.withLock { onEvent(ev) }
        val history = mutableListOf<AgentMessage>()
        history.addAll(priorTurns)
        history.add(AgentMessage.User(question, images))
        var step = 0
        var nudged = false

        suspend fun askModel(offeredSpecs: List<ToolSpec>): AgentTurn {
            val compacted = compactHistory(history)
            val s = streamingCompleter
            return if (s != null) {
                // Deltas arrive sequentially on the stream reader coroutine.
                s.stream(
                    systemPrompt,
                    compacted,
                    offeredSpecs,
                    onTextDelta = { d -> onEvent(Event.TextDelta(d)) },
                    onThinkingDelta = { d -> onEvent(Event.ThinkingDelta(d)) },
                )
            } else {
                completer.complete(systemPrompt, compacted, offeredSpecs)
            }
        }

        while (step < maxSteps) {
            step++
            val started = TimeSource.Monotonic.markNow()
            val turn = askModel(specs)
            val ms = started.elapsedNow().inWholeMilliseconds
            turn.usage?.let { emit(Event.Usage(it)) }
            when (turn) {
                is AgentTurn.Final -> {
                    if (turn.text.isBlank()) {
                        Log.w(TAG, "step $step: the model returned nothing (${ms}ms)" + if (nudged) ", after a nudge" else "")
                        if (nudged) throw EmptyAnswer()
                        nudged = true
                        emit(Event.Thinking("The model returned nothing; asking it once more."))
                        history.add(AgentMessage.User(NUDGE))
                        continue
                    }
                    if (streamingCompleter == null && !turn.thinking.isNullOrBlank()) {
                        emit(Event.Thinking(turn.thinking))
                    }
                    Log.i(TAG, "step $step: answer, ${turn.text.length} chars (${ms}ms)")
                    val text = turn.cutOff?.let { "${turn.text}\n\n$it" } ?: turn.text
                    emit(Event.Answer(text))
                    return text
                }
                is AgentTurn.Calls -> {
                    Log.i(TAG, "step $step: ${turn.calls.size} tool call(s) ${turn.calls.joinToString { it.name }} (${ms}ms)")
                    if (streamingCompleter == null && !turn.thinking.isNullOrBlank()) {
                        emit(Event.Thinking(turn.thinking))
                    }
                    turn.text?.let { emit(Event.Thinking(it)) }
                    history.add(AgentMessage.Assistant(turn.text, turn.calls, turn.thinking, turn.thinkingSignature))
                    val results = executeTurn(turn.calls, confirm, ::emit)
                    history.add(AgentMessage.ToolResults(results))
                    finish(turn.calls.zip(results))?.let {
                        Log.i(TAG, "step $step: finished from the results, no model call")
                        emit(Event.Answer(it))
                        return it
                    }
                }
            }
        }
        Log.w(TAG, "out of steps ($maxSteps); asking for a wrap-up")
        history.add(AgentMessage.User(WRAP_UP))
        val last = runCatching { askModel(emptyList()) }
            .getOrElse { if (it is CancellationException) throw it; null }
        last?.usage?.let { emit(Event.Usage(it)) }
        val msg = when (last) {
            is AgentTurn.Final -> last.text.takeIf { it.isNotBlank() }
            is AgentTurn.Calls -> last.text?.takeIf { it.isNotBlank() }
            null -> null
        } ?: "I ran out of steps ($maxSteps) before finishing. Ask me to carry on and I will pick up from here."
        emit(Event.Answer(msg))
        return msg
    }

    /**
     * Execute one model turn's tool calls in order, running contiguous batches
     * of read-only tools concurrently while keeping write tools as sequential
     * barriers so confirmation dialogs never race and causal order is kept.
     */
    private suspend fun executeTurn(
        calls: List<ToolCall>,
        confirm: suspend (ToolCall, Tool) -> Boolean,
        emit: suspend (Event) -> Unit,
    ): List<ToolResult> {
        if (calls.size <= 1) return calls.map { runOne(it, confirm, emit) }
        val out = mutableListOf<ToolResult>()
        var i = 0
        while (i < calls.size) {
            val call = calls[i]
            val tool = byName[call.name]
            val isParallelRead = tool != null && !tool.write && call.name !in LatticeMemory.WRITES && call.argError == null
            if (isParallelRead) {
                val batch = mutableListOf<ToolCall>()
                while (i < calls.size) {
                    val next = calls[i]
                    val nextTool = byName[next.name]
                    if (nextTool != null && !nextTool.write && next.name !in LatticeMemory.WRITES && next.argError == null) {
                        batch += next
                        i++
                    } else break
                }
                if (batch.size == 1) {
                    out += runOne(batch.single(), confirm, emit)
                } else {
                    out += coroutineScope {
                        batch.map { c -> async { runOne(c, confirm, emit) } }.awaitAll()
                    }
                }
            } else {
                out += runOne(call, confirm, emit)
                i++
            }
        }
        return out
    }

    private suspend fun runOne(
        call: ToolCall,
        confirm: suspend (ToolCall, Tool) -> Boolean,
        emit: suspend (Event) -> Unit,
    ): ToolResult {
        val tool = byName[call.name]
            ?: return ToolResult(call.id, call.name, "Error: unknown tool '${call.name}'.").also {
                Log.w(TAG, "tool ${call.name}: unknown")
            }
        call.argError?.let { err ->
            val msg = "Error: $err. Please fix the JSON arguments and retry '${call.name}'."
            Log.w(TAG, "tool ${call.name}: invalid args — $err")
            emit(Event.ToolStarted(call, tool.write))
            emit(Event.ToolFinished(call, msg, 0))
            return ToolResult(call.id, call.name, msg)
        }
        emit(Event.ToolStarted(call, tool.write))
        if (tool.write && !confirm(call, tool)) {
            Log.i(TAG, "tool ${call.name}: declined")
            emit(Event.Declined(call))
            return ToolResult(call.id, call.name, "The user declined this action.")
        }
        val started = TimeSource.Monotonic.markNow()
        val rawContent = runCatching { tool.execute(call.args) }
            .getOrElse {
                if (it is CancellationException) throw it
                "Error: ${it.message ?: it::class.simpleName}"
            }
        val content = truncateToolResult(rawContent)
        val ms = started.elapsedNow().inWholeMilliseconds
        Log.i(
            TAG,
            "tool ${call.name}: args ${call.args.toString().length} chars, result ${rawContent.length} chars, ${ms}ms" +
                if (content.startsWith("Error:")) " — ${content.take(200)}" else "",
        )
        emit(Event.ToolFinished(call, rawContent, ms))
        return ToolResult(call.id, call.name, content)
    }

    companion object {
        private const val TAG = "AgentLoop"
        const val MAX_STEPS = 50
        internal const val MAX_TOOL_RESULT_CHARS = 24_000
        internal const val MAX_HISTORY_CHARS = 160_000
        private const val COMPACT_RESULT_CHARS = 400

        private const val WRAP_UP =
            "You have used every step this run allows, so no more tools can be called. " +
                "Answer now: say what you did, what you found, and what is left undone, " +
                "so the owner can ask you to carry on from here."

        internal const val NUDGE =
            "You returned an empty message. Answer the owner now: say what you did, " +
                "what you found, and what stopped you if something did."

        /** Truncate an oversized single tool result while preserving head and tail. */
        internal fun truncateToolResult(content: String, maxChars: Int = MAX_TOOL_RESULT_CHARS): String {
            if (content.length <= maxChars) return content
            val head = (maxChars * 0.65).toInt()
            val tail = (maxChars * 0.25).toInt()
            val omitted = content.length - head - tail
            return content.take(head) + "\n\n[… truncated $omitted chars …]\n\n" + content.takeLast(tail)
        }

        /**
         * Compact older [AgentMessage.ToolResults] entries when total prompt
         * history exceeds [maxChars], keeping the two most recent tool result
         * turns intact so multi-step loops don't overflow the context window.
         */
        internal fun compactHistory(
            history: List<AgentMessage>,
            maxChars: Int = MAX_HISTORY_CHARS,
        ): List<AgentMessage> {
            fun approxChars(list: List<AgentMessage>): Int = list.sumOf { m ->
                when (m) {
                    is AgentMessage.User -> m.text.length + m.images.size * 1_500
                    is AgentMessage.Assistant -> (m.text?.length ?: 0) + (m.thinking?.length ?: 0) + m.toolCalls.sumOf { it.args.toString().length + 40 }
                    is AgentMessage.ToolResults -> m.results.sumOf { it.content.length + 30 }
                }
            }
            if (approxChars(history) <= maxChars) return history
            val toolIndices = history.indices.filter { history[it] is AgentMessage.ToolResults }
            // Keep the newest 2 tool-result turns verbatim so the model has fresh context.
            val compactable = toolIndices.dropLast(2).toSet()
            if (compactable.isEmpty()) return history
            val out = history.toMutableList()
            for (idx in compactable) {
                val tr = out[idx] as AgentMessage.ToolResults
                out[idx] = AgentMessage.ToolResults(
                    tr.results.map { r ->
                        if (r.content.length <= COMPACT_RESULT_CHARS) r
                        else r.copy(
                            content = r.content.take(COMPACT_RESULT_CHARS) +
                                "\n[… compacted earlier ${r.name} output (${r.content.length} chars) …]",
                        )
                    },
                )
                if (approxChars(out) <= maxChars) break
            }
            return out
        }
    }
}
