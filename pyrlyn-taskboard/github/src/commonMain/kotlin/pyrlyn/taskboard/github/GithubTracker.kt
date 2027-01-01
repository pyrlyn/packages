package pyrlyn.taskboard.github

import http.HttpClient
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import pyrlyn.taskboard.BoardError
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.sync.Content
import pyrlyn.taskboard.sync.Field
import pyrlyn.taskboard.sync.Issue
import pyrlyn.taskboard.sync.IssueRef
import pyrlyn.taskboard.sync.Remote
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

data class GithubOptions(
    /** The REST API; GitHub Enterprise Server has it under `https://<host>/api/v3`. */
    val api: String = "https://api.github.com",
    /** The label every issue of the board carries; the others start with it and a colon. */
    val label: String = "rtok",
    /** The pause between two writes; GitHub asks for a second. */
    val writeGap: Duration = 1.seconds,
)

/**
 * The issues of the repository [target], `owner/name`, as a board's [Remote]. An issue belongs to the board when it
 * carries the label; `label:R12` names its task. The token needs write access, or GitHub drops the labels without a word.
 *
 * The parent of a task is not synced, and its report becomes a comment when the issue is closed, which is not read back.
 */
class GithubTracker(
    http: HttpClient,
    override val target: String,
    token: String,
    options: GithubOptions = GithubOptions(),
    time: TimeSource = TimeSource.Monotonic,
) : Remote {
    override val kind = "github"
    override val stores = Field.entries.toSet() - Field.Parent - Field.Report

    private val api = Api(http, options.api, token, options.writeGap, time)
    private val labels = Labels(options.label)
    private val issues = "/repos/$target/issues"

    /** Asked once: an issue that lost its labels on the way would be created again on every run. */
    private val mayLabel by lazy {
        val repo = api.one("/repos/$target") ?: fail("there is no repository $target, or the token cannot see it")
        ((repo["permissions"] as? JsonObject)?.get("push") as? JsonPrimitive)?.booleanOrNull == true
    }

    init {
        if (!REPO.matches(target) || target.substringAfter('/') in setOf(".", "..")) invalid("the GitHub repository \"$target\" is not owner/name")
        if (!LABEL.matches(options.label)) invalid("the label \"${options.label}\" must be 1 to $ROOT_MAX letters, digits or dashes")
        if (token.isBlank()) invalid("GitHub needs a token")
    }

    override fun list(): List<Issue> =
        api
            .all("$issues?labels=${labels.root}&state=all&per_page=$PAGE")
            .map(::json)
            .filterNot(::isPull)
            .map(::issue)

    override fun get(ref: IssueRef): Issue? {
        val found = api.one("$issues/${number(ref)}")?.takeUnless(::isPull)?.let(::issue)
        // A transferred issue answers from the repository it went to.
        return found?.takeIf { it.ref.url.contains("/$target/issues/", ignoreCase = true) }
    }

    override fun create(
        id: TaskId,
        content: Content,
    ): Issue {
        if (!mayLabel) fail("the token may not set labels in $target, which needs write access; no issue was created for $id")
        val body =
            buildJsonObject {
                put("title", issueTitle(id, content.title))
                put("body", content.description)
                put("labels", labels.write(emptyList(), id, content, stores).let { array(labels.move(it, content.status)) })
            }
        val created = issue(api.post(issues, body))
        if (created.id != id) fail("${created.ref.url} was created without its labels; add \"${labels.root}\" and \"${labels.of(id)}\" to it, or close it")
        if (content.status.isActive) return created
        move(created.ref, content.status, content.report)
        return get(created.ref) ?: fail("${created.ref.url} is gone")
    }

    override fun update(
        ref: IssueRef,
        id: TaskId,
        content: Content,
        changed: Set<Field>,
    ) {
        // The labels are written as a whole, so the ones of other people have to be read first.
        val names = names(current(ref))
        val body =
            buildJsonObject {
                // The id is in the title too, so a new mark rewrites it.
                if (Field.Title in changed || labels.id(names) != id) put("title", issueTitle(id, content.title))
                if (Field.Description in changed) put("body", content.description)
                put("labels", array(labels.write(names, id, content, changed)))
            }
        api.patch("$issues/${number(ref)}", body)
    }

    override fun move(
        ref: IssueRef,
        status: Status,
        report: String?,
    ) {
        val issue = current(ref)
        val reason =
            when {
                status == Status.Done -> "completed"
                status == Status.Closed -> "not_planned"
                issue.text("state") == CLOSED -> "reopened"
                else -> null
            }
        val body =
            buildJsonObject {
                put("state", if (status.isActive) "open" else CLOSED)
                reason?.let { put("state_reason", it) }
                put("labels", array(labels.move(names(issue), status)))
            }
        api.patch("$issues/${number(ref)}", body)
        // Last, so a run that fails before it does not say the same thing twice when it is repeated.
        if (!status.isActive && !report.isNullOrBlank()) api.post("$issues/${number(ref)}/comments", buildJsonObject { put("body", report) })
    }

    private fun current(ref: IssueRef) = api.one("$issues/${number(ref)}") ?: fail("${ref.url} is gone")

    private fun number(ref: IssueRef): Long = ref.number ?: ref.url.substringAfterLast('/').toLongOrNull() ?: fail("${ref.url} is not an issue")

    private fun json(element: JsonElement) = element as? JsonObject ?: fail("an issue is not an object")

    /** Pull requests share the list and the numbers of issues. */
    private fun isPull(issue: JsonObject) = issue["pull_request"].let { it != null && it !is JsonNull }

    private fun names(issue: JsonObject): List<String> = (issue["labels"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.text("name") }

    private fun array(names: List<String>) = JsonArray(names.map(::JsonPrimitive))

    private fun issue(json: JsonObject): Issue {
        fun need(name: String) = json.text(name) ?: fail("an issue has no $name")
        val names = names(json)
        val id = labels.id(names)
        val title = need("title")
        val content =
            Content(
                title = if (id == null) title.trim() else taskTitle(id, title),
                // The web editor writes CRLF.
                description =
                    json
                        .text("body")
                        .orEmpty()
                        .replace("\r\n", "\n")
                        .trim(),
                status = labels.status(names, need("state") == CLOSED, json.text("state_reason")),
            )
        return Issue(
            ref = IssueRef(need("html_url"), (json["number"] as? JsonPrimitive)?.longOrNull ?: fail("an issue has no number"), json.text("node_id")),
            // Without the board's label it would not be listed next time, so it has to be marked again.
            id = id.takeIf { labels.marks(names) },
            content = labels.read(names, content),
            updated = Instant.parseOrNull(need("updated_at")) ?: fail("an issue's updated_at is not a time"),
        )
    }

    private fun invalid(message: String): Nothing = throw BoardException(BoardError.Invalid(message))

    private companion object {
        const val PAGE = 100
        const val CLOSED = "closed"

        /** Leaves room for `:conflicts:` and a task id in GitHub's 50 characters. */
        const val ROOT_MAX = 20
        val REPO = Regex("[A-Za-z0-9-]+/[A-Za-z0-9._-]+")
        val LABEL = Regex("[A-Za-z0-9-]{1,$ROOT_MAX}")
    }
}
