package pyrlyn.taskboard.rpc

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.ClaimResult
import pyrlyn.taskboard.Codec
import pyrlyn.taskboard.Filter
import pyrlyn.taskboard.Op
import pyrlyn.taskboard.OpResult
import pyrlyn.taskboard.Rev
import pyrlyn.taskboard.Shown
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.Versioned
import pyrlyn.taskboard.WatchEvent
import pyrlyn.taskboard.Write
import pyrlyn.taskboard.Written

// The shapes only JSON-RPC has; everything a task, a card or a change looks like comes from the codec.

internal fun filterFromJson(o: JsonObject) =
    Filter(
        statuses = o.texts("status").map(Status::parse).toSet(),
        all = o.flag("all"),
        parent = o.textOrNull("parent")?.let(TaskId::parse),
        mine = o.textOrNull("mine"),
        ready = o.flag("ready"),
    )

internal fun filterToJson(f: Filter) =
    buildJsonObject {
        if (f.statuses.isNotEmpty()) put("status", JsonArray(f.statuses.sorted().map { JsonPrimitive(it.word) }))
        if (f.all) put("all", true)
        f.parent?.let { put("parent", it.toString()) }
        f.mine?.let { put("mine", it) }
        if (f.ready) put("ready", true)
    }

internal fun shownToJson(s: Shown): JsonObject =
    JsonObject(
        Codec.versionedToJson(s.task, s.lease) +
            mapOf("stale" to JsonPrimitive(s.stale), "subtasks" to JsonArray(s.subtasks.map { JsonPrimitive(it.toString()) })),
    )

internal fun shownFromJson(o: JsonObject) =
    Shown(
        task = Versioned(Codec.taskFromJson(o, setOf("rev", "lease", "stale", "subtasks")), Rev(o.text("rev"))),
        lease = (o["lease"] as? JsonObject)?.let(Codec::leaseFromJson),
        stale = o.flag("stale"),
        subtasks = o.texts("subtasks").map(TaskId::parse),
    )

/** A claim is one write like any other on the wire. */
internal fun writtenOf(c: ClaimResult) = Written(listOf(OpResult(c.task, c.changed, c.lease, c.tookOverFrom, c.conflictsInProgress)), c.seq, c.replayed)

internal fun claimOf(w: Written): ClaimResult {
    val r = w.result
    return ClaimResult(r.task, r.lease ?: throw malformed("a claim without a lease"), r.changed, r.tookOverFrom, r.conflictsInProgress, w.seq, w.replayed)
}

/** Reads the steps of a batch; one that cannot be read is named like one that fails. */
// The new exception carries the whole error of the old one.
@Suppress("SwallowedException")
internal fun opsFromJson(ops: JsonArray): List<Op> =
    ops.mapIndexed { i, op ->
        try {
            Codec.opFromJson(op as JsonObject)
        } catch (e: BoardException) {
            throw BoardException(e.error, i)
        }
    }

/** An operation as parameters. Nulls mean "not given" and are left out, but `parent: null` of an update detaches the task. */
internal fun opToParams(op: Op): JsonObject = JsonObject(Codec.opToJson(op).filter { (name, value) -> value !is JsonNull || (op is Op.Update && name == "parent") })

internal fun writeToParams(w: Write): Map<String, JsonElement> =
    buildMap {
        w.ifRev?.let { put("if_rev", JsonPrimitive(it.value)) }
        w.baseRev?.let { put("base_rev", JsonPrimitive(it.value)) }
        w.key?.let { put("key", JsonPrimitive(it)) }
        w.actor?.let { put("actor", JsonPrimitive(it)) }
    }

internal fun subscriptionToJson(name: String) = buildJsonObject { put("subscription", name) }

/** The parameters of one `board.changed` notification: a change, or the seq to go on from after re-reading the board. */
internal fun eventToJson(
    subscription: String,
    event: WatchEvent,
) = buildJsonObject {
    put("subscription", subscription)
    when (event) {
        is WatchEvent.Changed -> put("change", Codec.changeToJson(event.change))
        is WatchEvent.Reset -> put("reset", event.seq)
    }
}

internal fun eventFromJson(o: JsonObject): WatchEvent =
    when (val change = o["change"]) {
        is JsonObject -> WatchEvent.Changed(Codec.changeFromJson(change))
        else -> WatchEvent.Reset((o["reset"] as? JsonPrimitive)?.longOrNull ?: throw malformed("a notification without a change"))
    }

internal fun malformed(what: String) = RpcException(RpcCode.INTERNAL_ERROR, "the server sent $what")

internal fun JsonObject.textOrNull(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.text(name: String): String = textOrNull(name) ?: throw malformed("no \"$name\"")

private fun JsonObject.flag(name: String) = (this[name] as? JsonPrimitive)?.booleanOrNull ?: false

private fun JsonObject.texts(name: String) = (this[name] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
