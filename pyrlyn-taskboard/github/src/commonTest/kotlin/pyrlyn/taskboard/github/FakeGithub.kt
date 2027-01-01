package pyrlyn.taskboard.github

import http.HttpBody
import http.HttpClient
import http.HttpHead
import http.HttpRequest
import http.HttpResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import pyrlyn.taskboard.testing.FakeClock

internal const val API = "https://api.example"
internal const val REPO = "owner/name"

/** The part of GitHub's REST API the tracker uses, in memory, with the habits that matter to it. */
internal class FakeGithub(
    private val clock: FakeClock,
) : HttpClient {
    class Row(
        val number: Long,
        var title: String,
        var body: String?,
        var labels: List<String>,
        var updated: String,
        var closed: Boolean = false,
        var reason: String? = null,
        val pull: Boolean = false,
        val comments: MutableList<String> = mutableListOf(),
    )

    val rows = mutableListOf<Row>()

    /** Every request as `METHOD /path`. */
    val calls = mutableListOf<String>()
    val requests = mutableListOf<HttpRequest>()
    var page = 100

    /** Without it GitHub takes an issue and drops its labels. */
    var push = true
    var dropLabels = false

    /** Issues that moved to another repository, by number. */
    val moved = mutableMapOf<Long, String>()

    /** An answer to give instead; null lets the request through. */
    var refuse: (String) -> HttpResponse? = { null }

    /** Where the `Link` header points; the tracker must stay on the API's host. */
    var linkBase = API

    /** A person opens an issue on the site. */
    fun open(
        title: String,
        vararg labels: String,
        body: String? = null,
        pull: Boolean = false,
    ) = Row(rows.size + 1L, title, body, labels.toList(), now(), pull = pull).also { rows += it }

    private fun now() = clock.now().toString()

    private fun json(row: Row) =
        buildJsonObject {
            put("number", row.number)
            put("node_id", "node-${row.number}")
            put("html_url", "https://github.example/${moved[row.number] ?: REPO}/issues/${row.number}")
            put("title", row.title)
            put("body", row.body?.let(::JsonPrimitive) ?: JsonNull)
            put("state", if (row.closed) "closed" else "open")
            put("state_reason", row.reason?.let(::JsonPrimitive) ?: JsonNull)
            put("updated_at", row.updated)
            put("labels", JsonArray(row.labels.map { buildJsonObject { put("name", it) } }))
            if (row.pull) put("pull_request", buildJsonObject { put("url", "x") })
        }

    private fun answer(
        status: Int,
        body: Any,
    ) = HttpResponse(status, body.toString().encodeToByteArray())

    private val missing get() = answer(404, """{"message":"Not Found"}""")

    private fun log(
        method: String,
        req: HttpRequest,
    ): Pair<String, HttpResponse?> {
        check(req.url.startsWith(API)) { "the token went to ${req.url}" }
        check("authorization" to "Bearer secret" in req.headers)
        val path = req.url.removePrefix(API)
        requests += req
        calls += "$method $path"
        return path to refuse("$method $path")
    }

    override suspend fun <T> stream(
        req: HttpRequest,
        handle: suspend (HttpHead, HttpBody) -> T,
    ): T {
        val (path, refused) = log("GET", req)
        var link: String? = null
        val response =
            refused ?: when {
                path == "/repos/$REPO" -> {
                    answer(200, """{"permissions":{"push":$push}}""")
                }

                "?" in path -> {
                    val query = path.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
                    check(query["state"] == "all" && query["per_page"] == "100")
                    val found = rows.filter { row -> row.labels.any { it.equals(query["labels"], ignoreCase = true) } && row.number !in moved }.chunked(page)
                    val n = query["page"]?.toInt() ?: 1
                    if (n < found.size) link = "<$linkBase${path.substringBefore("&page")}&page=${n + 1}>; rel=\"next\", <$API/x>; rel=\"last\""
                    answer(200, JsonArray(found.getOrNull(n - 1).orEmpty().map(::json)))
                }

                else -> {
                    row(path)?.let { answer(200, json(it)) } ?: missing
                }
            }
        val bytes = response.body
        var at = 0
        val body =
            HttpBody { buffer ->
                // In small pieces, as a network gives it.
                val n = minOf(buffer.size, bytes.size - at, 7)
                bytes.copyInto(buffer, 0, at, at + n)
                at += n
                if (n == 0) -1 else n
            }
        return handle(HttpHead(response.status, listOfNotNull(link?.let { "Link" to it })), body)
    }

    private fun row(path: String) =
        path
            .removePrefix("/repos/$REPO/issues/")
            .substringBefore('/')
            .toLongOrNull()
            ?.let { n -> rows.find { it.number == n } }

    private fun body(req: HttpRequest) = Json.parseToJsonElement(req.body.decodeToString()).jsonObject

    private fun labels(body: JsonObject) = body["labels"]?.jsonArray?.map { it.jsonPrimitive.content }

    override suspend fun post(req: HttpRequest): HttpResponse {
        val (path, refused) = log("POST", req)
        if (refused != null) return refused
        val body = body(req)
        if (path.endsWith("/comments")) {
            val row = row(path) ?: return missing
            row.comments += body.getValue("body").jsonPrimitive.content
            return answer(201, "{}")
        }
        val labels = labels(body).orEmpty().takeIf { push && !dropLabels }.orEmpty()
        return answer(201, json(open(body.getValue("title").jsonPrimitive.content, *labels.toTypedArray(), body = body["body"]?.jsonPrimitive?.content?.ifEmpty { null })))
    }

    override suspend fun patch(req: HttpRequest): HttpResponse {
        val (path, refused) = log("PATCH", req)
        if (refused != null) return refused
        val row = row(path) ?: return missing
        val body = body(req)
        body["title"]?.let { row.title = it.jsonPrimitive.content }
        body["body"]?.let { row.body = it.jsonPrimitive.content }
        labels(body)?.let { row.labels = it }
        body["state"]?.let { row.closed = it.jsonPrimitive.content == "closed" }
        body["state_reason"]?.let { row.reason = it.jsonPrimitive.content }
        row.updated = now()
        return answer(200, json(row))
    }

    override fun close() = Unit
}
