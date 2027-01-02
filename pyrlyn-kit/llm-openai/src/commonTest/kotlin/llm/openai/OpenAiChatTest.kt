package llm.openai

import http.HttpBody
import http.HttpClient
import http.HttpException
import http.HttpHead
import http.HttpRequest
import http.HttpResponse
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import llm.testing.FakeModelServer
import llm.testing.Reply
import llm.wire.ChatEvent
import llm.wire.ChatRequest
import llm.wire.Content
import llm.wire.LlmException
import llm.wire.LlmException.Kind
import llm.wire.Message
import llm.wire.RetryPolicy
import llm.wire.Role
import llm.wire.StopReason
import llm.wire.ToolSpec
import llm.wire.Usage
import llm.wire.retrying
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val KEY = "sk-test-1234"

private fun delta(
    json: String,
    finish: String? = null,
) = """{"id":"x","choices":[{"index":0,"delta":$json,"finish_reason":${finish?.let { "\"$it\"" }}}]}"""

private val hello = ChatRequest("m-1", listOf(Message(Role.User, "hi")))

class OpenAiChatTest {
    private val settings = OpenAiSettings("http://127.0.0.1:1/v1/", KEY)

    private fun ask(
        reply: Reply,
        request: ChatRequest = hello,
    ): List<ChatEvent> = runBlocking { OpenAiChat(FakeModelServer(reply), settings).stream(request).toList() }

    private fun failure(reply: Reply): LlmException = assertFailsWith { ask(reply) }

    @Test fun textAndUsageArriveThroughEveryCutOfTheStream() {
        val chunks =
            arrayOf(
                delta("""{"role":"assistant","content":""}"""),
                delta("""{"content":"Привет, "}"""),
                delta("""{"content":"🙂"}"""),
                delta("{}", "stop"),
                """{"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":5,"prompt_tokens_details":{"cached_tokens":8}}}""",
                "[DONE]",
            )
        for (size in listOf(1, 2, 3, 7, 64, 100_000)) {
            assertEquals(
                listOf(
                    ChatEvent.TextDelta("Привет, "),
                    ChatEvent.TextDelta("🙂"),
                    ChatEvent.Finished(StopReason.EndTurn, Usage(12, 5, 8)),
                ),
                ask(Reply.sse(*chunks, pieceSize = size)),
                "pieces of $size",
            )
        }
    }

    @Test fun theRequestCarriesTheWholeConversation() {
        val server = FakeModelServer(Reply.sse(delta("{}", "stop"), "[DONE]"))
        val request =
            ChatRequest(
                model = "m-1",
                system = "Be brief.",
                messages =
                    listOf(
                        Message(Role.User, "time?"),
                        Message(Role.Assistant, listOf(Content.ToolUse("c1", "clock", """{ "zone":"UTC"}"""), Content.ToolUse("c2", "clock", "{}"))),
                        Message(Role.User, listOf(Content.Text("quick"), Content.ToolResult("c1", "10:00"), Content.ToolResult("c2", "no zone", isError = true))),
                        Message(Role.Assistant, emptyList()),
                    ),
                tools = listOf(ToolSpec("clock", "Tells the time", buildJsonObject { put("type", "object") })),
                maxOutputTokens = 64,
                temperature = 0.5,
            )
        runBlocking { OpenAiChat(server, settings).stream(request).toList() }
        val sent = server.requests.single()
        assertEquals("http://127.0.0.1:1/v1/chat/completions", sent.url)
        assertTrue("Authorization" to "Bearer $KEY" in sent.headers)
        assertEquals(
            Json.parseToJsonElement(
                """
                {"model":"m-1","messages":[
                  {"role":"system","content":"Be brief."},
                  {"role":"user","content":"time?"},
                  {"role":"assistant","content":null,"tool_calls":[
                    {"id":"c1","type":"function","function":{"name":"clock","arguments":"{ \"zone\":\"UTC\"}"}},
                    {"id":"c2","type":"function","function":{"name":"clock","arguments":"{}"}}]},
                  {"role":"tool","tool_call_id":"c1","content":"10:00"},
                  {"role":"tool","tool_call_id":"c2","content":"Error: no zone"},
                  {"role":"user","content":"quick"}],
                 "tools":[{"type":"function","function":{"name":"clock","description":"Tells the time","parameters":{"type":"object"}}}],
                 "max_completion_tokens":64,"temperature":0.5,"stream":true,"stream_options":{"include_usage":true}}
                """,
            ),
            Json.parseToJsonElement(sent.body.decodeToString()),
        )
    }

    @Test fun aServerWithoutAKeyGetsNoAuthorizationAndNoEmptyLists() {
        val server = FakeModelServer(Reply.sse(delta("{}", "stop"), "[DONE]"))
        runBlocking { OpenAiChat(server, OpenAiSettings("http://127.0.0.1:1/v1", maxTokensField = "max_tokens")).stream(hello.copy(maxOutputTokens = 9)).toList() }
        val sent = server.requests.single()
        assertFalse(sent.headers.any { it.first == "Authorization" })
        val body = sent.body.decodeToString()
        assertTrue("\"max_tokens\":9" in body)
        assertFalse("tools" in body)
    }

    @Test fun toolCallsAreJoinedFromTheirPieces() {
        val events =
            ask(
                Reply.sse(
                    delta("""{"tool_calls":[{"index":0,"id":"a","type":"function","function":{"name":"read","arguments":""}}]}"""),
                    delta("""{"tool_calls":[{"index":1,"id":"b","type":"function","function":{"name":"list"}}]}"""),
                    delta("""{"tool_calls":[{"index":0,"function":{"arguments":"{\"path\":"}}]}"""),
                    delta("""{"tool_calls":[{"index":0,"function":{"arguments":"\"x\"}"}}]}"""),
                    delta("{}", "tool_calls"),
                    "[DONE]",
                ),
            )
        assertEquals(
            listOf(
                ChatEvent.ToolCall(Content.ToolUse("a", "read", """{"path":"x"}""")),
                ChatEvent.ToolCall(Content.ToolUse("b", "list", "{}")),
                ChatEvent.Finished(StopReason.ToolUse, Usage()),
            ),
            events,
        )
    }

    @Test fun toolCallsOfLooserServersAreKeptApart() {
        fun whole(
            index: String,
            id: String,
        ) = delta("""{"tool_calls":[{$index"id":"$id","function":{"name":"read","arguments":"{}"}}]}""")
        for (index in listOf("\"index\":0,", "")) {
            val calls = ask(Reply.sse(whole(index, "a"), whole(index, "b"), delta("{}", "stop"), "[DONE]")).filterIsInstance<ChatEvent.ToolCall>()
            assertEquals(listOf("a", "b"), calls.map { it.call.id }, "index field: '$index'")
        }
        val noId = ask(Reply.sse(delta("""{"tool_calls":[{"function":{"name":"read","arguments":"{}"}}]}""", "stop"), "[DONE]"))
        assertEquals(ChatEvent.ToolCall(Content.ToolUse("call_0", "read", "{}")), noId.first())
    }

    @Test fun aCallCutAtTheTokenLimitIsNotReported() {
        val events = ask(Reply.sse(delta("""{"tool_calls":[{"index":0,"id":"a","function":{"name":"rm","arguments":"{\"path\":\"/tm"}}]}"""), delta("{}", "length"), "[DONE]"))
        assertEquals(listOf<ChatEvent>(ChatEvent.Finished(StopReason.MaxTokens, Usage())), events)
    }

    @Test fun thinkingAndRefusalsAreToldFromTheAnswer() {
        assertEquals(
            listOf(ChatEvent.ThinkingDelta("hm"), ChatEvent.ThinkingDelta("so"), ChatEvent.TextDelta("4"), ChatEvent.Finished(StopReason.EndTurn, Usage())),
            ask(Reply.sse(delta("""{"reasoning_content":"hm"}"""), delta("""{"reasoning":"so"}"""), delta("""{"content":"4"}"""), delta("{}", "stop"), "[DONE]")),
        )
        assertEquals(
            listOf(ChatEvent.TextDelta("I can't."), ChatEvent.Finished(StopReason.Refused, Usage())),
            ask(Reply.sse(delta("""{"refusal":"I can't."}"""), delta("{}", "stop"), "[DONE]")),
        )
    }

    @Test fun anAnswerThatStopsInTheMiddleFails() {
        val half = delta("""{"content":"half"}""")
        assertEquals(Kind.Network, failure(Reply.sse(half)).kind)
        assertEquals(Kind.Network, failure(Reply.sse(half, breaks = true)).kind)
        // Without [DONE] the answer is still whole once the model has said why it stopped.
        assertEquals(ChatEvent.Finished(StopReason.EndTurn, Usage()), ask(Reply.sse(half, delta("{}", "stop"))).last())
    }

    @Test fun whatTheServerSendsAfterTheEndIsNotRead() {
        assertEquals(2, ask(Reply.sse(delta("""{"content":"a"}""", "stop"), "[DONE]", "not json", breaks = true)).size)
    }

    @Test fun anErrorInsideTheStreamFails() {
        val error = failure(Reply.sse(delta("""{"content":"a"}"""), """{"error":{"message":"overloaded, key $KEY"}}"""))
        assertEquals(Kind.Server, error.kind)
        assertEquals("the model server failed during the answer: overloaded, key ***", error.message)
        assertEquals(Kind.Protocol, failure(Reply.sse("<html>")).kind)
    }

    @Test fun httpFailuresAreTold() {
        fun body(code: String) = """{"error":{"message":"no: $KEY","type":"t","code":"$code"}}"""
        val cases =
            listOf(
                Triple(401, body("invalid_api_key"), Kind.Auth),
                Triple(403, "<html>", Kind.Auth),
                Triple(429, body("rate_limit_exceeded"), Kind.RateLimit),
                Triple(429, body("insufficient_quota"), Kind.Quota),
                Triple(402, "", Kind.Quota),
                Triple(400, body("context_length_exceeded"), Kind.ContextTooLong),
                Triple(404, """{"error":"model not found"}""", Kind.BadRequest),
                Triple(503, "", Kind.Server),
            )
        for ((status, text, kind) in cases) {
            val error = failure(Reply.json(status, text))
            assertEquals(kind, error.kind, "$status $text")
            assertEquals(status, error.status)
            assertFalse(KEY in error.message.orEmpty(), "the key is in the message")
        }
        assertEquals("the model server answered HTTP 404: model not found", failure(Reply.json(404, """{"error":"model not found"}""")).message)
        assertEquals(7000, failure(Reply.json(429, "", "retry-after" to "7")).retryAfterMs)
        assertEquals(null, failure(Reply.json(429, "", "retry-after" to "Fri, 01 Jan 2027 00:00:00 GMT")).retryAfterMs)
    }

    @Test fun aLongErrorPageIsCut() {
        val error = failure(Reply(400, ("{\"error\":\"" + "x".repeat(200_000)).encodeToByteArray(), pieceSize = 9_999))
        assertEquals("the model server answered HTTP 400", error.message)
        assertTrue(failure(Reply.json(400, "{\"error\":\"" + "x".repeat(5_000) + "\"}")).message!!.length < 600)
    }

    @Test fun leavingEarlyReleasesTheConnection() =
        runBlocking {
            val server = FakeModelServer(Reply.sse(delta("""{"content":"a"}"""), delta("""{"content":"b"}"""), delta("{}", "stop")))
            assertEquals(ChatEvent.TextDelta("a"), OpenAiChat(server, settings).stream(hello).first())
            assertEquals(1, server.released)
        }

    @Test fun whatTheCollectorThrowsIsNotTakenForANetworkError() {
        val own = HttpException(HttpException.Kind.Io, "the collector's own request failed")
        val server = FakeModelServer(Reply.sse(delta("""{"content":"a"}"""), delta("{}", "stop")))
        val thrown = assertFailsWith<HttpException> { runBlocking { OpenAiChat(server, settings).stream(hello).collect { throw own } } }
        assertEquals(own.message, thrown.message)
    }

    @Test fun aServerThatCannotBeReachedIsANetworkFailure() {
        val down =
            object : HttpClient {
                override suspend fun post(req: HttpRequest): HttpResponse = error("not used")

                override suspend fun <T> streamPost(
                    req: HttpRequest,
                    handle: suspend (HttpHead, HttpBody) -> T,
                ): T = throw HttpException(HttpException.Kind.Connect, "connect failed: ${req.url}")

                override fun close() = Unit
            }
        val error = assertFailsWith<LlmException> { runBlocking { OpenAiChat(down, settings).stream(hello).toList() } }
        assertEquals(Kind.Network, error.kind)
        assertEquals("no complete answer from the model server: Connect", error.message)
    }

    @Test fun aBusyServerIsAskedAgain() {
        val server = FakeModelServer(Reply.json(503, ""), Reply.json(429, "", "retry-after" to "2"), Reply.sse(delta("""{"content":"ok"}""", "stop"), "[DONE]"))
        val waits = mutableListOf<Long>()
        val provider = OpenAiChat(server, settings).retrying(RetryPolicy(firstDelayMs = 0)) { waits += it }
        assertEquals(ChatEvent.TextDelta("ok"), runBlocking { provider.stream(hello).toList() }.first())
        assertEquals(listOf(0L, 2000L), waits)
        assertEquals(3, server.requests.size)
        assertEquals(3, server.released)
    }
}
