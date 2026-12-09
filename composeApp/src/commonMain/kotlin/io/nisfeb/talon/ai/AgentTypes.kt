package io.nisfeb.talon.ai

import kotlinx.serialization.json.JsonObject

/**
 * Provider-agnostic conversation + tool types for the agentic assistant
 * (Phase 2, docs/assistant.md). [AgentClient] translates these to/from
 * the Anthropic and OpenAI tool-use wire formats; [AgentLoop] drives the
 * turn-by-turn loop.
 */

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

    /** What the model produced: optional prose plus zero or more tool
     *  calls. Echoed back verbatim so the provider sees its own turn. */
    data class Assistant(
        val text: String?,
        val toolCalls: List<ToolCall>,
    ) : AgentMessage

    /** Results for the tool calls in the immediately-preceding
     *  [Assistant] turn. */
    data class ToolResults(val results: List<ToolResult>) : AgentMessage
}

/** A tool invocation the model requested. [args] is the decoded
 *  arguments object (already JSON for both dialects). [argError] is
 *  non-null when the model emitted malformed or non-object JSON so the
 *  loop can feed the parse error back instead of silently passing `{}`. */
data class ToolCall(
    val id: String,
    val name: String,
    val args: JsonObject,
    val argError: String? = null,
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
    data class Final(val text: String) : AgentTurn
    data class Calls(val text: String?, val calls: List<ToolCall>) : AgentTurn
}
