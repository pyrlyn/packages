package llm.testing

import http.HttpBody
import http.HttpClient
import http.HttpException
import http.HttpHead
import http.HttpRequest
import http.HttpResponse

/**
 * One scripted HTTP answer. The body arrives [pieceSize] bytes at a time, one by default, so a reader meets every place a
 * network may cut it; with [breaks] the connection fails after the last byte.
 */
class Reply(
    val status: Int,
    val body: ByteArray,
    val headers: List<Pair<String, String>> = emptyList(),
    val pieceSize: Int = 1,
    val breaks: Boolean = false,
) {
    companion object {
        /** A stream of server-sent events, one for each of [data]. */
        fun sse(
            vararg data: String,
            pieceSize: Int = 1,
            breaks: Boolean = false,
        ) = Reply(
            status = 200,
            body = data.joinToString("") { "data: $it\n\n" }.encodeToByteArray(),
            headers = listOf("Content-Type" to "text/event-stream"),
            pieceSize = pieceSize,
            breaks = breaks,
        )

        /** A plain JSON answer, such as an error. */
        fun json(
            status: Int,
            body: String,
            vararg headers: Pair<String, String>,
        ) = Reply(status, body.encodeToByteArray(), listOf("Content-Type" to "application/json") + headers)
    }
}

/**
 * A model server behind the [HttpClient] interface: gives [replies] in order, one a request, and keeps every request. No
 * socket is opened. A request too many fails the test.
 */
class FakeModelServer(
    vararg replies: Reply,
) : HttpClient {
    private val left = ArrayDeque(replies.toList())
    private val seen = mutableListOf<HttpRequest>()

    /** The requests so far, in order. */
    val requests: List<HttpRequest> get() = seen.toList()

    /** Answers whose reader has returned, was cancelled or failed: a real client has released their connections. */
    var released = 0
        private set

    override suspend fun post(req: HttpRequest): HttpResponse = next(req).let { HttpResponse(it.status, it.body) }

    override suspend fun <T> streamPost(
        req: HttpRequest,
        handle: suspend (HttpHead, HttpBody) -> T,
    ): T {
        val reply = next(req)
        try {
            return handle(HttpHead(reply.status, reply.headers), body(reply))
        } finally {
            released++
        }
    }

    override fun close() = Unit

    private fun next(req: HttpRequest): Reply {
        seen += req
        return left.removeFirstOrNull() ?: throw AssertionError("request ${seen.size} has no scripted reply")
    }

    private fun body(reply: Reply): HttpBody {
        var at = 0
        return HttpBody { buffer ->
            val count = minOf(reply.pieceSize, buffer.size, reply.body.size - at)
            if (count == 0 && reply.breaks) throw HttpException(HttpException.Kind.Io, "connection reset")
            reply.body.copyInto(buffer, 0, at, at + count)
            at += count
            if (count == 0) -1 else count
        }
    }
}
