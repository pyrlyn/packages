package llm.openai

import http.HttpBody
import http.HttpClient
import http.HttpException
import http.HttpRequest
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import llm.wire.ChatEvent
import llm.wire.ChatProvider
import llm.wire.ChatRequest
import llm.wire.LlmException
import llm.wire.SseParser

private const val READ_BUFFER = 16 * 1024
private const val MAX_ERROR_BODY = 64 * 1024

/**
 * One endpoint that speaks Chat Completions: OpenAI, or a server compatible with it. Not a data class, so that printing
 * it never prints [apiKey].
 */
class OpenAiSettings(
    val baseUrl: String = "https://api.openai.com/v1",
    /** Sent as a bearer token; null for a local server that asks for none. */
    val apiKey: String? = null,
    /** The field that carries the output limit. OpenAI's newer models take only this one, many other servers only `max_tokens`. */
    val maxTokensField: String = "max_completion_tokens",
    /** Extra headers, such as a router's attribution. */
    val headers: List<Pair<String, String>> = emptyList(),
)

/**
 * The Chat Completions wire over [http]. It does not retry; wrap it in `retrying`. The time limits are those of [http]:
 * its request limit covers the whole answer, so a client for long answers needs a long one.
 */
class OpenAiChat(
    private val http: HttpClient,
    private val settings: OpenAiSettings,
) : ChatProvider {
    private val url = settings.baseUrl.trimEnd('/') + "/chat/completions"

    // A channel rather than a plain flow: an HTTP engine may hand over the body in another coroutine, and what the
    // collector throws must not pass through the engine and come back as a network error.
    override fun stream(request: ChatRequest): Flow<ChatEvent> =
        channelFlow {
            try {
                http.streamPost(httpRequest(request)) { head, body ->
                    if (!head.isSuccess) throw httpError(head, body.readText(MAX_ERROR_BODY), settings.apiKey)
                    val reader = ChatStreamReader(settings.apiKey)
                    val parser = SseParser()
                    body.forEachPiece { bytes, count ->
                        for (event in parser.feed(bytes, count)) reader.read(event.data).forEach { send(it) }
                        !reader.done
                    }
                    reader.finish().forEach { send(it) }
                }
            } catch (e: HttpException) {
                throw LlmException(LlmException.Kind.Network, "no complete answer from the model server: ${e.kind}", cause = e)
            }
        }.buffer(Channel.RENDEZVOUS)

    private fun httpRequest(request: ChatRequest): HttpRequest {
        val headers =
            buildList {
                add("Content-Type" to "application/json")
                add("Accept" to "text/event-stream")
                settings.apiKey?.let { add("Authorization" to "Bearer $it") }
                addAll(settings.headers)
            }
        return HttpRequest(url, headers, chatBody(request, settings.maxTokensField).toString().encodeToByteArray())
    }
}

/** Read to the end, or until [take] returns false. */
private suspend fun HttpBody.forEachPiece(take: suspend (ByteArray, Int) -> Boolean) {
    val buffer = ByteArray(READ_BUFFER)
    while (true) {
        val count = read(buffer)
        if (count < 0 || !take(buffer, count)) return
    }
}

/** The body as text, cut at [limit] bytes: an error page is for reading, not worth the memory of a large one. */
private suspend fun HttpBody.readText(limit: Int): String {
    var text = ByteArray(0)
    forEachPiece { bytes, count ->
        text += bytes.copyOf(minOf(count, limit - text.size))
        text.size < limit
    }
    return text.decodeToString()
}
