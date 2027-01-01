package pyrlyn.taskboard.rpc

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import pyrlyn.taskboard.Board
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.BoardView
import pyrlyn.taskboard.ChangePage
import pyrlyn.taskboard.ClaimResult
import pyrlyn.taskboard.Codec
import pyrlyn.taskboard.Filter
import pyrlyn.taskboard.NewTask
import pyrlyn.taskboard.Op
import pyrlyn.taskboard.Patch
import pyrlyn.taskboard.Shown
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.Task
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.Versioned
import pyrlyn.taskboard.WatchEvent
import pyrlyn.taskboard.Write
import pyrlyn.taskboard.Written
import kotlin.time.Duration

/**
 * A [Board] on the other end of a JSON-RPC connection, with the same calls as suspend functions. It moves no bytes: the
 * host writes what [send] gets, hands every message it reads to [receive] in order, and calls [close] when the
 * connection ends. A call fails with the [BoardException] the board threw, or with an [RpcException].
 *
 * [repo] is the project directory whose board is meant; null leaves the choice to the server.
 */
class BoardClient(
    private val repo: String? = null,
    private val send: suspend (String) -> Unit,
) {
    /** A call in flight. [arrived] runs before the next message is read, so a subscription is known before its first change. */
    private class Pending(
        val answer: CompletableDeferred<JsonElement>,
        val arrived: (JsonElement) -> Unit,
    )

    private val guard = Mutex()
    private val writing = Mutex()
    private val pending = mutableMapOf<Long, Pending>()
    private val watchers = mutableMapOf<String, Channel<WatchEvent>>()
    private var last = 0L
    private var closed: RpcException? = null

    suspend fun snapshot(filter: Filter = Filter()): BoardView = Codec.viewFromJson(call("board.snapshot", filterToJson(filter)).asObject())

    suspend fun get(id: TaskId): Versioned<Task> = show(id).task

    suspend fun show(id: TaskId): Shown = shownFromJson(call("task.get", mapOf("id" to JsonPrimitive(id.toString()))).asObject())

    suspend fun create(
        task: NewTask,
        write: Write = Write(),
    ): Written = write("task.create", Op.Create(task), write)

    suspend fun update(
        id: TaskId,
        patch: Patch,
        write: Write = Write(),
    ): Written = write("task.update", Op.Update(id, patch), write)

    suspend fun move(
        id: TaskId,
        status: Status,
        report: String? = null,
        force: Boolean = false,
        write: Write = Write(),
    ): Written = write("task.move", Op.Move(id, status, report, force), write)

    /** Claims [id], or the next ready task when it is null (the answer is then null if none is ready). */
    suspend fun claim(
        id: TaskId?,
        agent: String,
        lease: Duration? = null,
        write: Write = Write(),
    ): ClaimResult? = call("task.claim", params(Op.Claim(id, agent, lease), write)).takeIf { it !is JsonNull }?.let { claimOf(Codec.writtenFromJson(it.asObject())) }

    suspend fun release(
        id: TaskId,
        agent: String,
        force: Boolean = false,
        write: Write = Write(),
    ): Written = write("task.release", Op.Release(id, agent, force), write)

    /** All of [ops] or none. [write] contributes `key` and `actor` only, as on [Board.batch]. */
    suspend fun batch(
        ops: List<Op>,
        write: Write = Write(),
    ): Written {
        val steps = JsonArray(ops.map(::opToParams))
        return Codec.writtenFromJson(call("task.batch", writeToParams(write) + ("ops" to steps)).asObject())
    }

    /** The journal after [since]. With [wait] the server holds an empty answer back until a change comes, for whole seconds up to [MAX_WAIT_S]. */
    suspend fun changes(
        since: Long,
        limit: Int = Board.DEFAULT_CHANGE_LIMIT,
        wait: Duration = Duration.ZERO,
    ): ChangePage {
        val params = mapOf("since" to JsonPrimitive(since), "limit" to JsonPrimitive(limit), "wait_s" to JsonPrimitive(wait.inWholeSeconds))
        return Codec.pageFromJson(call("board.changes", params).asObject())
    }

    /** [Board.watch] over a subscription, which ends with the collection. Fails when the board fails or the connection ends. */
    fun watch(since: Long): Flow<WatchEvent> =
        flow {
            val events = Channel<WatchEvent>(Channel.UNLIMITED)
            var name: String? = null
            try {
                call("board.subscribe", mapOf("since" to JsonPrimitive(since))) { answer ->
                    val subscription = answer.asObject().text("subscription")
                    name = subscription
                    watchers[subscription] = events
                }
                for (event in events) emit(event)
            } finally {
                name?.let { withContext(NonCancellable) { unsubscribe(it) } }
            }
        }

    /** The server's OpenRPC document. */
    suspend fun discover(): JsonObject = request("rpc.discover", JsonObject(emptyMap())) {}.asObject()

    /** Takes one message from the server. Answers nobody waits for any more are dropped. */
    suspend fun receive(message: String) {
        val o = Codec.parse(message) as? JsonObject ?: throw malformed("a message that is not an object")
        if (o.textOrNull("method") == CHANGED) {
            changed(o["params"] as? JsonObject ?: throw malformed("a notification without parameters"))
            return
        }
        val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: throw malformed("an answer without the id of a call")
        guard.withLock {
            val waiting = pending.remove(id) ?: return
            // An answer that cannot be read fails its call, which would otherwise wait for ever.
            runCatching { resultOf(o).also { waiting.arrived(it) } }.fold(waiting.answer::complete, waiting.answer::completeExceptionally)
        }
    }

    /** Ends every call in flight and every [watch] with an [RpcException]; later calls fail the same way. */
    suspend fun close(reason: String = "the connection is closed") {
        val e = RpcException(null, reason)
        guard.withLock {
            closed = e
            pending.values.forEach { it.answer.completeExceptionally(e) }
            pending.clear()
            watchers.values.forEach { it.close(e) }
            watchers.clear()
        }
    }

    private fun resultOf(answer: JsonObject): JsonElement {
        (answer["error"] as? JsonObject)?.let { throw exceptionOf(it) }
        return answer["result"] ?: throw malformed("an answer without a result")
    }

    private suspend fun changed(params: JsonObject) {
        val name = params.text("subscription")
        val error = params["error"] as? JsonObject
        guard.withLock {
            val events = watchers[name] ?: return
            if (error == null) {
                events.trySend(eventFromJson(params))
            } else {
                watchers.remove(name)
                events.close(exceptionOf(error))
            }
        }
    }

    private suspend fun unsubscribe(name: String) {
        val live = guard.withLock { watchers.remove(name) != null }
        // Not waited for: the collector is leaving, and the answer changes nothing for it.
        val params = JsonObject(mapOf("subscription" to JsonPrimitive(name)))
        if (live) runCatching { post(message(guard.withLock { ++last }, "board.unsubscribe", params)) }
    }

    private suspend fun write(
        method: String,
        op: Op,
        write: Write,
    ) = Codec.writtenFromJson(call(method, params(op, write)).asObject())

    private fun params(
        op: Op,
        write: Write,
    ) = opToParams(op) - "op" + writeToParams(write)

    private suspend fun call(
        method: String,
        params: Map<String, JsonElement>,
        arrived: (JsonElement) -> Unit = {},
    ) = request(method, JsonObject(if (repo == null) params else params + ("repo" to JsonPrimitive(repo))), arrived)

    private suspend fun request(
        method: String,
        params: JsonObject,
        arrived: (JsonElement) -> Unit,
    ): JsonElement {
        val answer = CompletableDeferred<JsonElement>()
        val id =
            guard.withLock {
                closed?.let { throw it }
                (++last).also { pending[it] = Pending(answer, arrived) }
            }
        try {
            post(message(id, method, params))
            return answer.await()
        } finally {
            withContext(NonCancellable) { guard.withLock { pending.remove(id) } }
        }
    }

    private suspend fun post(message: JsonObject) = writing.withLock { send(message.toString()) }

    private fun message(
        id: Long,
        method: String,
        params: JsonObject,
    ) = buildJsonObject {
        put("jsonrpc", VERSION)
        put("id", id)
        put("method", method)
        put("params", params)
    }

    private fun JsonElement.asObject() = this as? JsonObject ?: throw malformed("a result that is not an object")
}
