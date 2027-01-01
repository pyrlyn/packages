package pyrlyn.taskboard.sync

import pyrlyn.taskboard.Status
import pyrlyn.taskboard.Task
import pyrlyn.taskboard.TaskId
import kotlin.time.Instant

/** A tracker's own names for an issue. [url] identifies it; it is what a task keeps in `remote`. */
data class IssueRef(
    val url: String,
    val number: Long? = null,
    val nodeId: String? = null,
)

/** What a task says, without its id and times: the part both sides can hold. */
data class Content(
    val title: String,
    val description: String = "",
    val status: Status = Status.Todo,
    val priority: Int = pyrlyn.taskboard.DEFAULT_PRIORITY,
    val assignee: String? = null,
    val parent: TaskId? = null,
    val blockedBy: List<TaskId> = emptyList(),
    val conflictsWith: List<TaskId> = emptyList(),
    val parallel: Boolean = false,
    val report: String? = null,
)

/** One issue of the board on the tracker. */
data class Issue(
    val ref: IssueRef,
    /** The task the issue says it is; null for a stray, an issue somebody marked for the board without an id. */
    val id: TaskId?,
    val content: Content,
    /** When the tracker last saw it change. */
    val updated: Instant,
)

/**
 * One project on one tracker. An implementation maps [Content] to what the tracker has and keeps what it does not own,
 * such as foreign labels. A call that fails throws `BoardException(BoardError.Remote)`.
 */
interface Remote {
    /** The tracker's kind, such as `github`; the journal names `sync:<kind>` as the writer. */
    val kind: String

    /** The project, such as `owner/name`. */
    val target: String

    /** The fields the tracker can hold. The others stay on the board and are reported as not synced. */
    val stores: Set<Field>

    /** Every issue that belongs to the board, open and closed, strays included. */
    fun list(): List<Issue>

    /** The issue, or null when it is gone. */
    fun get(ref: IssueRef): Issue?

    /** Creates the issue of [id] with everything in [content], its status too. */
    fun create(
        id: TaskId,
        content: Content,
    ): Issue

    /** Writes the [changed] fields of [content], never the status or the report, and marks the issue as [id]. */
    fun update(
        ref: IssueRef,
        id: TaskId,
        content: Content,
        changed: Set<Field>,
    )

    /** Puts the issue into [status]; [report] closes it with a word about why. */
    fun move(
        ref: IssueRef,
        status: Status,
        report: String?,
    )
}

internal fun Task.content() = Content(title, description, status, priority, assignee, parent, blockedBy, conflictsWith, parallel, report)
