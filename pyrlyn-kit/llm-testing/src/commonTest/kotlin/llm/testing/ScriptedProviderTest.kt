package llm.testing

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import llm.wire.ChatEvent
import llm.wire.ChatRequest
import llm.wire.Content
import llm.wire.LlmException
import llm.wire.Message
import llm.wire.Role
import llm.wire.StopReason
import llm.wire.Usage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ScriptedProviderTest {
    private fun request(text: String) = ChatRequest("m", listOf(Message(Role.User, text)))

    @Test fun answersComeInOrderAndTheRequestsAreKept() =
        runBlocking {
            val provider = ScriptedProvider(Answer.tool("c1", "clock"), Answer.text("no", "on", usage = Usage(5, 2)))
            assertEquals(
                listOf(ChatEvent.ToolCall(Content.ToolUse("c1", "clock", "{}")), ChatEvent.Finished(StopReason.ToolUse, Usage())),
                provider.stream(request("time?")).toList(),
            )
            assertEquals(
                listOf(ChatEvent.TextDelta("no"), ChatEvent.TextDelta("on"), ChatEvent.Finished(StopReason.EndTurn, Usage(5, 2))),
                provider.stream(request("and now?")).toList(),
            )
            assertEquals(listOf(request("time?"), request("and now?")), provider.requests)
            assertFailsWith<AssertionError> { provider.stream(request("more")).toList() }
            Unit
        }

    @Test fun aFailureComesAfterTheEventsBeforeIt() =
        runBlocking {
            val seen = mutableListOf<ChatEvent>()
            val error = LlmException(LlmException.Kind.Network, "gone")
            val provider = ScriptedProvider(Answer(listOf(ChatEvent.TextDelta("half")), error))
            assertEquals(error, assertFailsWith<LlmException> { provider.stream(request("hi")).collect { seen += it } })
            assertEquals(listOf<ChatEvent>(ChatEvent.TextDelta("half")), seen)
        }
}
