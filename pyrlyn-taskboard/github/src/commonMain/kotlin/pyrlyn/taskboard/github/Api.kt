// The REST calls the tracker needs, blocking, because the sync run is. Every failure is a BoardException.
package pyrlyn.taskboard.github

import http.HttpClient
import http.HttpException
import http.HttpRequest
import http.HttpResponse
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pyrlyn.taskboard.BoardError
import pyrlyn.taskboard.BoardException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val FORBIDDEN = 403
private const val NOT_FOUND = 404
private const val GONE = 410
private const val TOO_MANY = 429
private const val CHUNK = 16 * 1024
private const val MESSAGE_MAX = 300

/** GitHub asks to stay away for at least this long after it refused a call for its rate. */
private val QUIET = 1.minutes

internal fun fail(message: String): Nothing = throw BoardException(BoardError.Remote("github: $message"))

internal class Api(
    private val http: HttpClient,
    base: String,
    token: String,
    private val writeGap: Duration,
    private val time: TimeSource,
) {
    private val base = base.trimEnd('/')
    private val headers =
        listOf(
            "authorization" to "Bearer $token",
            "accept" to "application/vnd.github+json",
            "x-github-api-version" to "2022-11-28",
            "user-agent" to "pyrlyn-taskboard",
        )
    private var lastWrite: TimeMark? = null
    private var limited: TimeMark? = null

    /** Every item of a list, page after page. */
    fun all(path: String): List<JsonElement> {
        val items = mutableListOf<JsonElement>()
        var next: String? = path
        while (next != null) {
            val at = next
            val page = call("GET", at) { read(it) }
            items.addAll(parse("GET", at, page.response) as? JsonArray ?: fail("GET $at: not a list"))
            // The token goes with every request, so a link to anywhere else is not followed.
            next = page.next?.takeIf { it.startsWith("$base/") }?.removePrefix(base)
        }
        return items
    }

    /** One item, or null when GitHub says it is not there. */
    fun one(path: String): JsonObject? {
        val response = call("GET", path, setOf(NOT_FOUND, GONE)) { read(it) }.response
        return if (response.isSuccess) item("GET", path, response) else null
    }

    fun post(
        path: String,
        body: JsonObject,
    ) = item("POST", path, write { call("POST", path) { Page(http.post(request(it, body)), null) } })

    fun patch(
        path: String,
        body: JsonObject,
    ) = item("PATCH", path, write { call("PATCH", path) { Page(http.patch(request(it, body)), null) } })

    private class Page(
        val response: HttpResponse,
        val next: String?,
    )

    private suspend fun read(url: String): Page =
        http.stream(HttpRequest(url, headers)) { head, body ->
            val buffer = ByteArray(CHUNK)
            val parts = mutableListOf<ByteArray>()
            while (true) {
                val n = body.read(buffer)
                if (n < 0) break
                parts += buffer.copyOf(n)
            }
            val bytes = ByteArray(parts.sumOf { it.size })
            var at = 0
            for (part in parts) {
                part.copyInto(bytes, at)
                at += part.size
            }
            Page(HttpResponse(head.status, bytes), nextLink(head.header("link")))
        }

    private fun request(
        url: String,
        body: JsonObject,
    ) = HttpRequest(url, headers + ("content-type" to "application/json"), body.toString().encodeToByteArray())

    /** Keeps [writeGap] between two writes, as GitHub asks for requests that create content. */
    private fun write(call: () -> Page): HttpResponse {
        val wait = lastWrite?.let { writeGap - it.elapsedNow() } ?: Duration.ZERO
        if (wait.isPositive()) runBlocking { delay(wait) }
        try {
            return call().response
        } finally {
            lastWrite = time.markNow()
        }
    }

    private fun call(
        method: String,
        path: String,
        allowed: Set<Int> = emptySet(),
        send: suspend (String) -> Page,
    ): Page {
        // The other tasks of the run would only make the limit last longer.
        if (limited?.let { it.elapsedNow() < QUIET } == true) fail("$method $path: not sent, GitHub's rate limit was reached; try again later")
        val page =
            try {
                runBlocking { send(base + path) }
            } catch (e: HttpException) {
                fail("$method $path: ${e.message}")
            }
        val response = page.response
        if (response.isSuccess || response.status in allowed) return page
        val message = message(response)
        if (response.status == TOO_MANY || response.status == FORBIDDEN && "rate limit" in message.lowercase()) limited = time.markNow()
        fail("$method $path: ${response.status}: $message")
    }

    private fun message(response: HttpResponse): String {
        val text = response.text()
        val json =
            try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (_: SerializationException) {
                null
            }
        return json?.text("message") ?: text.take(MESSAGE_MAX)
    }

    private fun parse(
        method: String,
        path: String,
        response: HttpResponse,
    ): JsonElement =
        try {
            Json.parseToJsonElement(response.text())
        } catch (_: SerializationException) {
            fail("$method $path: the answer is not JSON")
        }

    private fun item(
        method: String,
        path: String,
        response: HttpResponse,
    ) = parse(method, path, response) as? JsonObject ?: fail("$method $path: not an object")
}

/** The `rel="next"` address of a `Link` header. */
internal fun nextLink(link: String?): String? =
    link
        ?.split(',')
        ?.firstOrNull { "rel=\"next\"" in it.substringAfter(';', "") }
        ?.substringBefore(';')
        ?.trim()
        ?.removeSurrounding("<", ">")

internal fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
