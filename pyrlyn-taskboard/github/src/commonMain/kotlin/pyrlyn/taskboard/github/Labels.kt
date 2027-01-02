// How a task is written into an issue's title and labels. rtok's board writes the same, so both read each other's issues.
package pyrlyn.taskboard.github

import pyrlyn.taskboard.BoardError
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.DEFAULT_PRIORITY
import pyrlyn.taskboard.PRIORITY_MAX
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.sync.Content
import pyrlyn.taskboard.sync.Field

/** GitHub refuses a longer label name. */
private const val LABEL_MAX = 50

/**
 * The labels below [root], `rtok` unless the host says otherwise. Labels of other names are somebody else's. GitHub takes
 * names that differ in case for the same label, so they are compared that way.
 */
internal class Labels(
    val root: String,
) {
    private val owner = "$root:owner:"
    private val needs = "$root:needs:"
    private val conflicts = "$root:conflicts:"
    private val priority = "$root:p:"
    private val parallel = "$root:parallel"
    private val inProgress = "$root:in-progress"

    /** Whether the issue is one of the board's. */
    fun marks(labels: List<String>) = labels.any { it.equals(root, ignoreCase = true) }

    fun of(id: TaskId) = "$root:$id"

    /** The task a label names; null for any other label. */
    private fun id(label: String): TaskId? = after(label, "$root:")?.let(TaskId::parseOrNull)

    fun id(labels: List<String>): TaskId? = labels.firstNotNullOfOrNull(::id)

    fun status(
        labels: List<String>,
        closed: Boolean,
        reason: String?,
    ): Status =
        when {
            closed && reason in NOT_DONE -> Status.Closed
            closed -> Status.Done
            labels.any { it.equals(inProgress, ignoreCase = true) } -> Status.InProgress
            else -> Status.Todo
        }

    /** What the labels say. A value that does not parse counts as not there. */
    fun read(
        labels: List<String>,
        into: Content,
    ): Content =
        into.copy(
            priority = labels.firstNotNullOfOrNull { after(it, priority)?.toIntOrNull()?.takeIf { p -> p in PRIORITIES } } ?: DEFAULT_PRIORITY,
            assignee = labels.firstNotNullOfOrNull { after(it, owner)?.ifEmpty { null } },
            blockedBy = labels.mapNotNull { after(it, needs)?.let(TaskId::parseOrNull) }.distinct().sorted(),
            conflictsWith = labels.mapNotNull { after(it, conflicts)?.let(TaskId::parseOrNull) }.distinct().sorted(),
            parallel = labels.any { it.equals(parallel, ignoreCase = true) },
        )

    /** [existing] as the issue of [id], with the labels of the [changed] fields taken from [content] and all others kept. */
    fun write(
        existing: List<String>,
        id: TaskId,
        content: Content,
        changed: Set<Field>,
    ): List<String> {
        val kept = existing.filter { !it.equals(root, ignoreCase = true) && id(it) == null && changed.none { field -> owns(field, it) } }
        val labels = listOf(root, of(id)) + kept + changed.flatMap { labels(it, content) }
        labels.firstOrNull { it.length > LABEL_MAX }?.let {
            throw BoardException(BoardError.Remote("github: the label \"$it\" is longer than $LABEL_MAX characters"))
        }
        return labels
    }

    fun move(
        existing: List<String>,
        status: Status,
    ) = existing.filterNot { it.equals(inProgress, ignoreCase = true) } + listOfNotNull(inProgress.takeIf { status == Status.InProgress })

    private fun owns(
        field: Field,
        label: String,
    ) = when (field) {
        Field.Priority -> label.startsWith(priority, ignoreCase = true)
        Field.Assignee -> label.startsWith(owner, ignoreCase = true)
        Field.BlockedBy -> label.startsWith(needs, ignoreCase = true)
        Field.ConflictsWith -> label.startsWith(conflicts, ignoreCase = true)
        Field.Parallel -> label.equals(parallel, ignoreCase = true)
        else -> false
    }

    private fun labels(
        field: Field,
        content: Content,
    ): List<String> =
        when (field) {
            Field.Priority -> listOfNotNull("$priority${content.priority}".takeIf { content.priority != DEFAULT_PRIORITY })
            Field.Assignee -> listOfNotNull(content.assignee?.let { owner + it })
            Field.BlockedBy -> content.blockedBy.map { "$needs$it" }
            Field.ConflictsWith -> content.conflictsWith.map { "$conflicts$it" }
            Field.Parallel -> listOfNotNull(parallel.takeIf { content.parallel })
            else -> emptyList()
        }

    private fun after(
        label: String,
        prefix: String,
    ) = if (label.startsWith(prefix, ignoreCase = true)) label.substring(prefix.length) else null

    private companion object {
        val PRIORITIES = 0..PRIORITY_MAX
        val NOT_DONE = setOf("not_planned", "duplicate")
    }
}

/** `R12. Ship it`. A title that already starts with the id is not given a second one. */
internal fun issueTitle(
    id: TaskId,
    title: String,
) = "$id. ${taskTitle(id, title)}"

/** The task's title in an issue's. One that somebody rewrote is taken as it is. */
internal fun taskTitle(
    id: TaskId,
    title: String,
): String {
    val text = title.trim()
    val lead = "$id. "
    return if (text.startsWith(lead, ignoreCase = true)) text.substring(lead.length).trim() else text
}
