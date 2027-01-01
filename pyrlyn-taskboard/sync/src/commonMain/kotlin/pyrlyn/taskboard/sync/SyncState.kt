package pyrlyn.taskboard.sync

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import pyrlyn.taskboard.BoardError
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.Codec
import pyrlyn.taskboard.TaskId
import kotlin.time.Instant

private const val VERSION = 1

/** Where one remote's sync state is kept: `.sync/<remote>.json` next to a board in a folder. */
interface SyncStore {
    /** Runs [body] while no other sync of this remote runs, across processes. Throws `BoardException(Busy)` when one does. */
    fun <T> locked(body: (SyncFile) -> T): T
}

/** The state's text. */
interface SyncFile {
    /** Null when it was never written. */
    fun read(): String?

    /** Replaces the text in one step: a crash leaves the old text or the new one. */
    fun write(text: String)
}

/** What the last sync left: the issue of a task and the values both sides agreed on. */
internal data class Link(
    val ref: IssueRef,
    val base: Values,
    val remoteUpdated: Instant,
    /** The task was deleted from the board. Kept so that its closed issue is not taken for a new task. */
    val deleted: Boolean = false,
)

internal object SyncState {
    fun encode(
        remote: Remote,
        links: Map<TaskId, Link>,
    ): String =
        buildJsonObject {
            put("version", VERSION)
            put("remote", names(remote))
            put("tasks", JsonObject(links.entries.sortedBy { it.key }.associate { (id, link) -> id.toString() to linkToJson(link) }))
        }.toString()

    /** Throws `invalid` when the state is another project's or a newer version's: merging against it would undo work. */
    fun decode(
        remote: Remote,
        text: String,
    ): Map<TaskId, Link> {
        val o = Codec.parseObject(text)
        if (o["version"] != JsonPrimitive(VERSION)) refuse("the sync state has version ${o["version"]}, this library reads $VERSION")
        if (o["remote"] != names(remote)) refuse("the sync state belongs to ${o["remote"]}, not to ${names(remote)}")
        return o.child("tasks").entries.associate { (id, link) -> TaskId.parse(id) to linkFromJson(link as? JsonObject ?: refuse("the sync state of $id is not an object")) }
    }

    private fun names(remote: Remote) =
        buildJsonObject {
            put("kind", remote.kind)
            put("target", remote.target)
        }

    private fun linkToJson(link: Link) =
        buildJsonObject {
            put(
                "ref",
                buildJsonObject {
                    link.ref.number?.let { put("number", it) }
                    put("url", link.ref.url)
                    link.ref.nodeId?.let { put("node_id", it) }
                },
            )
            put("base", JsonObject(link.base.mapKeys { it.key.wire }))
            put("remote_updated", link.remoteUpdated.toString())
            if (link.deleted) put("deleted", true)
        }

    private fun linkFromJson(o: JsonObject): Link {
        val ref = o.child("ref")
        val base: Map<String, JsonElement> = o.child("base")
        return Link(
            ref = IssueRef(ref.text("url") ?: refuse("the sync state names an issue without a url"), (ref["number"] as? JsonPrimitive)?.longOrNull, ref.text("node_id")),
            base = Field.entries.mapNotNull { f -> base[f.wire]?.let { f to it } }.toMap(),
            remoteUpdated = o.text("remote_updated")?.let(Instant::parseOrNull) ?: refuse("the sync state has a link without its time"),
            deleted = o["deleted"] == JsonPrimitive(true),
        )
    }

    private fun JsonObject.child(name: String) = this[name] as? JsonObject ?: refuse("the sync state has no \"$name\"")

    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
}

internal fun refuse(message: String): Nothing = throw BoardException(BoardError.Invalid(message))
