package io.nisfeb.talon.ai

import kotlinx.serialization.json.JsonObject

/**
 * Provider-agnostic conversation + tool types for the agentic assistant
 * (docs/assistant.md). [AgentClient] translates these to/from the
 * Anthropic and OpenAI tool-use wire formats (streaming and batch);
 * [AgentLoop] drives the turn-by-turn loop.
 */

/** Token & cost accounting for one model call (or summed across a turn). */
data class TurnUsage(
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val costUsd: Double? = null,
) {
    val totalTokens: Long get() = inputTokens + outputTokens

    operator fun plus(other: TurnUsage): TurnUsage = TurnUsage(
        inputTokens = inputTokens + other.inputTokens,
        outputTokens = outputTokens + other.outputTokens,
        cacheReadTokens = cacheReadTokens + other.cacheReadTokens,
        costUsd = when {
            costUsd != null && other.costUsd != null -> costUsd + other.costUsd
            costUsd != null -> costUsd
            else -> other.costUsd
        },
    )
}

/** An image attached to a user turn (gallery, camera, desktop drop/paste, or Meta glasses). */
data class AgentImage(
    val mimeType: String,
    val bytes: ByteArray,
    val name: String = "image.jpg",
) {
    override fun equals(other: Any?): Boolean =
        other is AgentImage && mimeType == other.mimeType && name == other.name && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int {
        var result = mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + name.hashCode()
        return result
    }
}

/** One message in the running agent conversation, replayed to the model
 *  on each turn so it keeps full context. */
sealed interface AgentMessage {
    data class User(
        val text: String,
        val images: List<AgentImage> = emptyList(),
    ) : AgentMessage

    /** What the model produced: optional prose, optional thinking/reasoning
     *  (with signature for Anthropic multi-step tool replay), plus zero or
     *  more tool calls. Echoed back verbatim so the provider sees its own turn. */
    data class Assistant(
        val text: String?,
        val toolCalls: List<ToolCall>,
        val thinking: String? = null,
        val thinkingSignature: String? = null,
    ) : AgentMessage

    /** Results for the tool calls in the immediately-preceding
     *  [Assistant] turn. */
    data class ToolResults(val results: List<ToolResult>) : AgentMessage
}

/** A tool invocation the model requested. [args] is the decoded
 *  arguments object (already JSON for both dialects). [argError] is
 *  non-null when the model emitted malformed or non-object JSON so the
 *  loop can feed the parse error back instead of silently passing `{}`.
 *  [extraContent] is the call's `extra_content` as the provider sent it,
 *  sent back unread: Gemini's OpenAI route keeps its thought signature
 *  there and refuses the next request without it. */
data class ToolCall(
    val id: String,
    val name: String,
    val args: JsonObject,
    val argError: String? = null,
    val extraContent: JsonObject? = null,
)

data class ToolResult(
    val id: String,
    val name: String,
    val content: String,
)

/** Tool advertised to the model: name, human description, and a JSON
 *  Schema object for its arguments. */
data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonObject,
)

/** The model's response for one turn: either it's done ([Final]) or it
 *  wants tools run ([Calls]). */
sealed interface AgentTurn {
    val thinking: String?
    val thinkingSignature: String?
    val usage: TurnUsage?

    data class Final(
        val text: String,
        override val thinking: String? = null,
        override val thinkingSignature: String? = null,
        override val usage: TurnUsage? = null,
        /** Why [text] is not the whole answer, said to the reader; null when it is. */
        val cutOff: String? = null,
    ) : AgentTurn

    data class Calls(
        val text: String?,
        val calls: List<ToolCall>,
        override val thinking: String? = null,
        override val thinkingSignature: String? = null,
        override val usage: TurnUsage? = null,
    ) : AgentTurn
}
