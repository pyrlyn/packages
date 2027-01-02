// A conversation in no vendor's words: what the program sends and what comes back, piece by piece.
package llm.wire

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

enum class Role { User, Assistant }

/** One part of a message. */
sealed interface Content {
    data class Text(
        val text: String,
    ) : Content

    /**
     * A tool call the model made. [arguments] is the text as the model wrote it, kept unparsed so that sending the
     * conversation again repeats it byte for byte and a provider's prompt cache still matches.
     */
    data class ToolUse(
        val id: String,
        val name: String,
        val arguments: String,
    ) : Content {
        /** The arguments as an object, or null when the model wrote something else: answer that as a failed call. */
        fun input(): JsonObject? =
            try {
                Json.parseToJsonElement(arguments) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
    }

    /** The answer to the [ToolUse] of the same [id]. */
    data class ToolResult(
        val id: String,
        val text: String,
        val isError: Boolean = false,
    ) : Content
}

data class Message(
    val role: Role,
    val content: List<Content>,
) {
    constructor(role: Role, text: String) : this(role, listOf(Content.Text(text)))
}

/** A tool the model may call; [schema] is the JSON Schema of its input. */
data class ToolSpec(
    val name: String,
    val description: String,
    val schema: JsonObject,
)

data class ChatRequest(
    val model: String,
    val messages: List<Message>,
    val system: String? = null,
    val tools: List<ToolSpec> = emptyList(),
    val maxOutputTokens: Int? = null,
    val temperature: Double? = null,
)

/** Tokens of one answer. [inputTokens] includes [cachedInputTokens]; a provider that reports nothing leaves zeros. */
data class Usage(
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cachedInputTokens: Long = 0,
)

enum class StopReason {
    /** The model finished its turn. */
    EndTurn,

    /** The model waits for the results of its tool calls. */
    ToolUse,

    /** The answer was cut at the token limit; a tool call it was writing is not reported. */
    MaxTokens,

    /** The provider withheld the answer. */
    Refused,

    /** A reason this library does not know. */
    Other,
}

sealed interface ChatEvent {
    data class TextDelta(
        val text: String,
    ) : ChatEvent

    /** Reasoning a provider shows beside the answer; it is not part of the answer and is not sent back. */
    data class ThinkingDelta(
        val text: String,
    ) : ChatEvent

    /** A complete tool call; the pieces it arrived in are not reported. */
    data class ToolCall(
        val call: Content.ToolUse,
    ) : ChatEvent

    /** Always the last event, and always there when the stream did not fail. */
    data class Finished(
        val reason: StopReason,
        val usage: Usage,
    ) : ChatEvent
}

/** One configured endpoint. */
fun interface ChatProvider {
    /**
     * Ask the model. Nothing is sent until the flow is collected, each collection is a new request, and cancelling the
     * collector closes the connection. Fails with [LlmException].
     */
    fun stream(request: ChatRequest): Flow<ChatEvent>
}
