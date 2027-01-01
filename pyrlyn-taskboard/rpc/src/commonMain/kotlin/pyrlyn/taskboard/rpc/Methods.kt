package pyrlyn.taskboard.rpc

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import pyrlyn.taskboard.Board
import pyrlyn.taskboard.BoardError
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.ChangePage
import pyrlyn.taskboard.Codec
import pyrlyn.taskboard.Op
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.Write
import pyrlyn.taskboard.Written
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Longest `wait_s` of `board.changes`. */
const val MAX_WAIT_S = 30

/** What a parameter may hold. [schema] is its JSON Schema, [accepts] the same rule in code; ids and revs are parsed later. */
internal enum class Type(
    val schema: JsonObject,
    val expected: String,
    val accepts: (JsonElement) -> Boolean,
) {
    Text(schemaOf("string"), "a string", ::isString),
    Id(ref("TaskId"), "a task id", ::isString),
    Rev(ref("Rev"), "a rev", ::isString),
    State(ref("Status"), "a status", ::isString),
    States(listOfSchema(ref("Status")), "a list of statuses", { it is JsonArray && it.all(::isString) }),
    Ids(listOfSchema(ref("TaskId")), "a list of task ids", { it is JsonArray && it.all(::isString) }),
    Flag(schemaOf("boolean"), "true or false", { it is JsonPrimitive && !it.isString && it.booleanOrNull != null }),
    Whole(schemaOf("integer"), "an integer", { it is JsonPrimitive && !it.isString && it.longOrNull != null }),
    Ops(listOfSchema(ref("Op")), "a list of operations", { it is JsonArray && it.all { op -> op is JsonObject } }),
}

private fun isString(e: JsonElement) = e is JsonPrimitive && e.isString

/** One named parameter. JSON null means "not given", except where [nullable] gives it a meaning. */
internal class Param(
    val name: String,
    val type: Type,
    val summary: String,
    val required: Boolean = false,
    val nullable: Boolean = false,
    val range: LongRange? = null,
) {
    fun check(value: JsonElement) {
        if (value is JsonNull) {
            if (required) invalidParams("\"$name\" is required")
            return
        }
        if (!type.accepts(value)) invalidParams("\"$name\" must be ${type.expected}")
        if (range != null && (value as JsonPrimitive).longOrNull !in range) {
            invalidParams("\"$name\" must be from ${range.first}" + if (range.last == Long.MAX_VALUE) "" else " to ${range.last}")
        }
    }
}

/** One method of the table. The server calls [run]; the rest describes it in the OpenRPC document. */
internal class Method(
    val name: String,
    val summary: String,
    val params: List<Param>,
    val result: JsonObject,
    val run: suspend Call.() -> JsonElement,
) {
    /** Refuses what the table does not list: a misspelt `if_rev` must not turn a guarded write into a plain one. */
    fun check(given: JsonObject) {
        for ((name, value) in given) {
            val param = params.firstOrNull { it.name == name } ?: invalidParams("${this.name} has no parameter \"$name\"")
            param.check(value)
        }
        params.firstOrNull { it.required && it.name !in given }?.let { invalidParams("\"${it.name}\" is required") }
    }
}

internal fun invalidParams(message: String): Nothing = throw BoardException(BoardError.Invalid(message))

/** One request being served: its checked parameters and the connection it came in on. */
internal class Call(
    val connection: RpcConnection,
    val params: JsonObject,
) {
    /** Runs [body] on the board the request names, off the connection's thread: a board call blocks on the board lock. */
    suspend fun <T> onBoard(body: Board.() -> T): T = connection.onBoard(text("repo"), body)

    fun text(name: String): String? = (params[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun taskId(): TaskId = TaskId.parse(text("id").orEmpty())

    fun whole(name: String): Long? = (params[name] as? JsonPrimitive)?.longOrNull

    /** The parameters of a single write are the codec's batch step without its `op`, so both have one reader. */
    fun op(kind: String): Op = Codec.opFromJson(JsonObject(params + ("op" to JsonPrimitive(kind))))

    fun write(): Write = Codec.writeFromJson(params).copy(actor = text("actor"))
}

/** The method table: what the server answers, and what the OpenRPC document says. */
internal object Methods {
    private val repo = Param("repo", Type.Text, "The project directory whose board is meant; the host may have a default.")
    private val id = Param("id", Type.Id, "The task.", required = true)
    private val guards =
        listOf(
            Param("if_rev", Type.Rev, "Fail with `conflict` unless the task still has this rev."),
            Param("base_rev", Type.Rev, "Merge by field: fail with `conflict` only when a field this write sets changed since this rev."),
        )
    private val trace =
        listOf(
            Param("key", Type.Text, "Idempotency key: a repeat returns the first result with `replayed`."),
            Param("actor", Type.Text, "Who writes, for the journal and the holder checks."),
        )
    private val since = Param("since", Type.Whole, "A `seq` from an earlier answer; 0 for the whole journal.", required = true)
    private val force = Param("force", Type.Flag, "Do it although the task has active subtasks or another holder.")
    private val agent = Param("agent", Type.Text, "The agent that holds the task.", required = true)

    val all: List<Method> =
        listOf(
            Method(
                "board.snapshot",
                "The board's columns with a card per task; the active tasks unless a filter says otherwise.",
                listOf(
                    repo,
                    Param("status", Type.States, "Only these columns."),
                    Param("all", Type.Flag, "Done and closed tasks too."),
                    Param("parent", Type.Id, "Only the subtasks of this task."),
                    Param("mine", Type.Text, "Only the tasks this agent holds."),
                    Param("ready", Type.Flag, "Only the tasks that can be claimed now."),
                ),
                ref("BoardView"),
            ) {
                val filter = filterFromJson(params)
                Codec.viewToJson(onBoard { snapshot(filter) })
            },
            Method("task.get", "One task with its lease and subtasks.", listOf(repo, id), ref("Shown")) {
                val task = taskId()
                shownToJson(onBoard { show(task) })
            },
            Method(
                "task.create",
                "Creates a task; the board gives it its id.",
                listOf(
                    repo,
                    Param("title", Type.Text, "The title.", required = true),
                    Param("description", Type.Text, "The description, Markdown."),
                    Param("parent", Type.Id, "Make it a subtask of this task."),
                    Param("priority", Type.Whole, "0 is the highest, 4 the lowest, 2 the default."),
                    Param("blocked_by", Type.Ids, "Tasks that must be finished first."),
                    Param("conflicts_with", Type.Ids, "Tasks that must not be in progress at the same time."),
                    Param("parallel", Type.Flag, "May run next to its siblings."),
                    Param("remote", Type.Text, "The URL of the linked issue."),
                ) + trace,
                ref("Written"),
            ) {
                val op = op("create") as Op.Create
                written { create(op.task, it) }
            },
            Method(
                "task.update",
                "Sets the given fields and leaves the others alone.",
                listOf(
                    repo,
                    id,
                    Param("title", Type.Text, "The title."),
                    Param("description", Type.Text, "The description, Markdown."),
                    Param("priority", Type.Whole, "0 is the highest, 4 the lowest."),
                    Param("parent", Type.Id, "Move it under this task; null detaches it.", nullable = true),
                    Param("parallel", Type.Flag, "May run next to its siblings."),
                    Param("remote", Type.Text, "The URL of the linked issue; an empty string unlinks."),
                    Param("add_blocked_by", Type.Ids, "Tasks that must be finished first."),
                    Param("remove_blocked_by", Type.Ids, "Tasks it no longer waits for."),
                    Param("add_conflicts", Type.Ids, "Tasks that must not be in progress at the same time."),
                    Param("remove_conflicts", Type.Ids, "Tasks it no longer conflicts with."),
                ) + guards + trace,
                ref("Written"),
            ) {
                val op = op("update") as Op.Update
                val task = taskId()
                written { update(task, op.patch, it) }
            },
            Method(
                "task.move",
                "Moves a task to another column.",
                listOf(
                    repo,
                    id,
                    Param("status", Type.State, "The column.", required = true),
                    Param("report", Type.Text, "The closing report, with done or closed."),
                    force,
                ) + guards + trace,
                ref("Written"),
            ) {
                val op = op("move") as Op.Move
                val task = taskId()
                written { move(task, op.status, op.report, op.force, it) }
            },
            Method(
                "task.claim",
                "Claims a task for an agent, or renews its lease; without an id the next ready task. Null when nothing is ready.",
                listOf(
                    repo,
                    Param("id", Type.Id, "The task; the next ready one when left out."),
                    agent,
                    Param("lease_s", Type.Whole, "How long the claim holds, in seconds."),
                ) + guards + trace,
                nullable(ref("Written")),
            ) {
                val op = op("claim") as Op.Claim
                val task = text("id")?.let { taskId() }
                val write = write()
                onBoard { claim(task, op.agent, op.lease, write) }?.let { Codec.writtenToJson(writtenOf(it)) } ?: JsonNull
            },
            Method("task.release", "Gives a claimed task back.", listOf(repo, id, agent, force) + guards + trace, ref("Written")) {
                val op = op("release") as Op.Release
                val task = taskId()
                written { release(task, op.agent, op.force, it) }
            },
            Method(
                "task.batch",
                "Applies every operation or none; a failure names the operation in `data.op`.",
                listOf(repo, Param("ops", Type.Ops, "The operations, in order.", required = true)) + trace,
                ref("Written"),
            ) {
                val ops = opsFromJson(params["ops"] as JsonArray)
                written { batch(ops, it) }
            },
            Method(
                "board.changes",
                "The journal after `since`. With `wait_s` an empty answer is held back until a change comes or the time is up.",
                listOf(
                    repo,
                    since,
                    Param("limit", Type.Whole, "At most this many entries; ${Board.DEFAULT_CHANGE_LIMIT} by default.", range = 1L..Int.MAX_VALUE),
                    Param("wait_s", Type.Whole, "How long to wait for a change, in seconds.", range = 0L..MAX_WAIT_S),
                ),
                ref("ChangePage"),
            ) { Codec.pageToJson(changes()) },
            Method(
                "board.subscribe",
                "Sends every change after `since` as a `$CHANGED` notification, until `board.unsubscribe` or the end of the connection.",
                listOf(repo, since),
                ref("Subscription"),
            ) {
                val from = whole("since") ?: 0
                val board = connection.board(text("repo"))
                subscriptionToJson(connection.subscribe(board, from))
            },
            Method(
                "board.unsubscribe",
                "Ends a subscription. False when there is none of that name.",
                listOf(Param("subscription", Type.Text, "The name `board.subscribe` returned.", required = true)),
                schemaOf("boolean"),
            ) { JsonPrimitive(connection.unsubscribe(text("subscription").orEmpty())) },
            Method("rpc.discover", "This document.", emptyList(), schemaOf("object")) { OpenRpc.document },
        )

    private val byName = all.associateBy { it.name }

    operator fun get(name: String): Method? = byName[name]

    private suspend fun Call.written(body: Board.(Write) -> Written): JsonElement {
        val write = write()
        return Codec.writtenToJson(onBoard { body(write) })
    }

    private suspend fun Call.changes(): ChangePage {
        val from = whole("since") ?: 0
        val limit = whole("limit")?.toInt() ?: Board.DEFAULT_CHANGE_LIMIT
        val wait = (whole("wait_s") ?: 0).seconds
        val started = TimeSource.Monotonic.markNow()
        while (true) {
            val page = onBoard { changes(from, limit) }
            val left = wait - started.elapsedNow()
            if (page.reset || page.changes.isNotEmpty() || left <= Duration.ZERO) return page
            delay(minOf(left, connection.pollInterval))
        }
    }
}
