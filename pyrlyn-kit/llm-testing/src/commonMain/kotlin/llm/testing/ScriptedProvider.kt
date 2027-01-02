package llm.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import llm.wire.ChatEvent
import llm.wire.ChatProvider
import llm.wire.ChatRequest
import llm.wire.Content
import llm.wire.LlmException
import llm.wire.StopReason
import llm.wire.Usage

/** One scripted answer: [events], then [failure] when there is one. */
data class Answer(
    val events: List<ChatEvent>,
    val failure: LlmException? = null,
) {
    companion object {
        /** The model says [pieces] and ends its turn. */
        fun text(
            vararg pieces: String,
            usage: Usage = Usage(),
        ) = Answer(pieces.map { ChatEvent.TextDelta(it) } + ChatEvent.Finished(StopReason.EndTurn, usage))

        /** The model calls a tool and waits for the result. */
        fun tool(
            id: String,
            name: String,
            arguments: String = "{}",
            usage: Usage = Usage(),
        ) = Answer(listOf(ChatEvent.ToolCall(Content.ToolUse(id, name, arguments)), ChatEvent.Finished(StopReason.ToolUse, usage)))
    }
}

/** A provider that gives [answers] in order, one a request, and keeps every request. A request too many fails the test. */
class ScriptedProvider(
    vararg answers: Answer,
) : ChatProvider {
    private val left = ArrayDeque(answers.toList())
    private val seen = mutableListOf<ChatRequest>()

    /** The requests so far, in order. */
    val requests: List<ChatRequest> get() = seen.toList()

    override fun stream(request: ChatRequest): Flow<ChatEvent> =
        flow {
            seen += request
            val answer = left.removeFirstOrNull() ?: throw AssertionError("request ${seen.size} has no scripted answer")
            answer.events.forEach { emit(it) }
            answer.failure?.let { throw it }
        }
}
