package pyrlyn.taskboard.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import pyrlyn.taskboard.DEFAULT_PRIORITY
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.TaskId

/** A field that is merged on its own. [wire] is its name in the journal and in the sync state. */
enum class Field(
    val wire: String,
    internal val read: (Content) -> JsonElement,
    /** The value of a task that never set it; null where there is none. */
    internal val default: JsonElement? = JsonNull,
) {
    Title("title", { JsonPrimitive(it.title) }, null),
    Description("description", { JsonPrimitive(it.description) }, JsonPrimitive("")),
    Status("status", { JsonPrimitive(it.status.word) }, JsonPrimitive(pyrlyn.taskboard.Status.Todo.word)),
    Priority("priority", { JsonPrimitive(it.priority) }, JsonPrimitive(DEFAULT_PRIORITY)),
    Assignee("assignee", { textOrNull(it.assignee) }),
    Parent("parent", { textOrNull(it.parent?.toString()) }),
    BlockedBy("blocked_by", { ids(it.blockedBy) }, JsonArray(emptyList())),
    ConflictsWith("conflicts_with", { ids(it.conflictsWith) }, JsonArray(emptyList())),
    Parallel("parallel", { JsonPrimitive(it.parallel) }, JsonPrimitive(false)),
    Report("report", { textOrNull(it.report) }),
}

private fun textOrNull(text: String?): JsonElement = text?.let(::JsonPrimitive) ?: JsonNull

private fun ids(list: List<TaskId>) = JsonArray(list.distinct().sorted().map { JsonPrimitive(it.toString()) })

internal typealias Values = Map<Field, JsonElement>

/** The values of [fields]; a tracker's answer about a field it does not hold means nothing and is left out. */
internal fun Content.values(fields: Set<Field>): Values = fields.associateWith { it.read(this) }

/** This content with the fields [from] holds replaced. */
internal fun Content.with(from: Values): Content =
    Content(
        title = from.text(Field.Title) ?: title,
        description = from.text(Field.Description) ?: description,
        status = from.text(Field.Status)?.let(Status::parse) ?: status,
        priority = (from[Field.Priority] as? JsonPrimitive)?.content?.toIntOrNull() ?: priority,
        assignee = if (Field.Assignee in from) from.text(Field.Assignee) else assignee,
        parent = if (Field.Parent in from) from.text(Field.Parent)?.let(TaskId::parse) else parent,
        blockedBy = from.ids(Field.BlockedBy) ?: blockedBy,
        conflictsWith = from.ids(Field.ConflictsWith) ?: conflictsWith,
        parallel = (from[Field.Parallel] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: parallel,
        report = if (Field.Report in from) from.text(Field.Report) else report,
    )

private fun Values.text(field: Field): String? = (this[field] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

private fun Values.ids(field: Field): List<TaskId>? = (this[field] as? JsonArray)?.map { TaskId.parse((it as JsonPrimitive).content) }
