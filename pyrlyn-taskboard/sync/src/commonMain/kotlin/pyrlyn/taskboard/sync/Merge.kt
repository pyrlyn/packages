package pyrlyn.taskboard.sync

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import pyrlyn.taskboard.Status

/** Who wins when both sides changed one field: the side that changed last (the board on a tie), or always the same one. */
enum class Prefer { Newer, Local, Remote }

/** Which changes a run carries. */
enum class Direction(
    internal val push: Boolean,
    internal val pull: Boolean,
) {
    Both(true, true),

    /** Board to tracker. */
    Push(true, false),

    /** Tracker to board. */
    Pull(false, true),
}

/** One field both sides changed: the values they had and which one was taken. */
data class FieldConflict(
    val field: Field,
    val local: JsonElement,
    val remote: JsonElement,
    val tookLocal: Boolean,
)

/** What one task's merge came to: the values each side must take, and the base once it has them. */
internal class Merged(
    val toLocal: Values,
    val toRemote: Values,
    val base: Values,
    val conflicts: List<FieldConflict>,
)

/**
 * What a tracker may claim about the holder and the report, in the board's terms. Only a task in progress has a holder,
 * and the board can neither take the holder off one nor delete a report; such a value is dropped, as if not stored.
 */
internal fun Content.asBoardValues(fields: Set<Field>): Values {
    val values = values(fields).toMutableMap()
    when {
        status == Status.Todo -> if (Field.Assignee in values) values[Field.Assignee] = JsonNull
        status != Status.InProgress || assignee == null -> values.remove(Field.Assignee)
    }
    if (status.isActive) {
        if (Field.Report in values) values[Field.Report] = JsonNull
    } else if (report == null) {
        values.remove(Field.Report)
    }
    return values
}

/** Merges field by field against what both sides agreed on last; a field missing in [base] was never agreed on. */
internal fun merge(
    local: Values,
    remote: Values,
    base: Values,
    localWins: Boolean,
    direction: Direction,
): Merged {
    val toLocal = mutableMapOf<Field, JsonElement>()
    val toRemote = mutableMapOf<Field, JsonElement>()
    val agreed = base.toMutableMap()
    val conflicts = mutableListOf<FieldConflict>()
    val (same, different) = remote.entries.partition { local.getValue(it.key) == it.value }
    for ((field, value) in same) agreed[field] = value
    for ((field, theirs) in different) {
        val ours = local.getValue(field)
        val changed = winner(field, ours, theirs, base[field])
        val takeLocal = changed ?: localWins
        if (takeLocal && !direction.push || !takeLocal && !direction.pull) continue
        if (changed == null) conflicts += FieldConflict(field, ours, theirs, takeLocal)
        (if (takeLocal) toRemote else toLocal)[field] = if (takeLocal) ours else theirs
        agreed[field] = if (takeLocal) ours else theirs
    }
    return Merged(toLocal, toRemote, agreed, conflicts)
}

/** True when the board's value stands, false when the tracker's does, null when both sides changed the field. */
private fun winner(
    field: Field,
    ours: JsonElement,
    theirs: JsonElement,
    base: JsonElement?,
): Boolean? =
    when {
        // An issue the tracker closed stays closed, unless it was closed before and the board has reopened the task since.
        field == Field.Status && active(ours) && !active(theirs) && (base == null || active(base)) -> false

        base == null && ours == field.default -> false

        base == null && theirs == field.default -> true

        theirs == base -> true

        ours == base -> false

        else -> null
    }

private fun active(status: JsonElement) = Status.parse((status as JsonPrimitive).content).isActive
