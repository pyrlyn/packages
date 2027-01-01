package pyrlyn.taskboard.rpc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import pyrlyn.taskboard.Board
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.Codec
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Serves boards over JSON-RPC 2.0. It moves no bytes: the host opens a [connect]ion per client, hands it every message
 * it reads and writes what the connection sends, one JSON document per message.
 *
 * [boards] finds the board of the project directory a request names in `repo` (null when it names none) and throws a
 * [BoardException] when there is none.
 */
class RpcServer(
    private val boards: (repo: String?) -> Board,
    /** How often waiting requests and subscriptions look at the journal. */
    private val pollInterval: Duration = 1.seconds,
) {
    /** A client's connection. Waits and subscriptions run in [scope] until [RpcConnection.close]. */
    fun connect(
        scope: CoroutineScope,
        send: suspend (String) -> Unit,
    ) = RpcConnection(boards, pollInterval, scope, send)
}

/** The server's end of one connection; see [RpcServer]. */
class RpcConnection internal constructor(
    private val boards: (repo: String?) -> Board,
    internal val pollInterval: Duration,
    scope: CoroutineScope,
    private val send: suspend (String) -> Unit,
) {
    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val scope = CoroutineScope(scope.coroutineContext + job)
    private val writing = Mutex()
    private val guard = Mutex()
    private val subscriptions = mutableMapOf<String, Job>()
    private var subscribed = 0

    /**
     * Serves one message and returns when it is answered, so requests take effect in the order they came. Only a
     * `board.changes` that waits is served on the side, and does not hold up what follows it. Throws what the host's
     * `send` throws, nothing else.
     */
    suspend fun receive(message: String) {
        val request =
            try {
                Codec.parse(message)
            } catch (e: BoardException) {
                write(failure(JsonNull, rpcError(RpcCode.PARSE_ERROR, e.error.message)))
                return
            }
        if (requests(request).any(::waits)) onTheSide { answer(request) } else answer(request)
    }

    /** Ends the waits and subscriptions. The host calls it when the client is gone. */
    fun close() = job.cancel()

    internal fun board(repo: String?): Board = boards(repo)

    internal suspend fun <T> onBoard(
        repo: String?,
        body: Board.() -> T,
    ): T = withContext(Dispatchers.IO) { board(repo).body() }

    /** Registers a subscription. Its notifications start once the answer that names it is sent, see [answer]. */
    internal suspend fun subscribe(
        board: Board,
        since: Long,
    ): String =
        guard.withLock {
            val name = "s${++subscribed}"
            subscriptions[name] = onTheSide(CoroutineStart.LAZY) { follow(name, board, since) }
            name
        }

    internal suspend fun unsubscribe(name: String): Boolean {
        val found = guard.withLock { subscriptions.remove(name) } ?: return false
        found.cancel()
        return true
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun follow(
        name: String,
        board: Board,
        since: Long,
    ) {
        try {
            board.watch(since, pollInterval).collect { notify(eventToJson(name, it)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A subscription that cannot go on says so; a client would take silence for a quiet board.
            guard.withLock { subscriptions.remove(name) }
            notify(JsonObject(subscriptionToJson(name) + ("error" to errorOf(e, "board.subscribe"))))
        }
    }

    private suspend fun notify(params: JsonObject) =
        write(
            buildJsonObject {
                put("jsonrpc", VERSION)
                put("method", CHANGED)
                put("params", params)
            },
        )

    private suspend fun write(message: JsonElement) = writing.withLock { send(message.toString()) }

    /** Runs [body] next to the requests. Only `send` can fail in it, and then the host's reader notices the broken connection. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun onTheSide(
        start: CoroutineStart = CoroutineStart.DEFAULT,
        body: suspend () -> Unit,
    ): Job =
        scope.launch(start = start) {
            try {
                body()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Nobody is left to tell.
            }
        }

    private fun requests(message: JsonElement) = (message as? JsonArray ?: listOf(message)).filterIsInstance<JsonObject>()

    private fun waits(request: JsonObject): Boolean {
        val wait = (request["params"] as? JsonObject)?.get("wait_s") as? JsonPrimitive
        return request.textOrNull("method") == "board.changes" && (wait?.longOrNull ?: 0) > 0
    }

    private suspend fun answer(message: JsonElement) {
        val reply =
            when {
                message !is JsonArray -> serve(message)
                message.isEmpty() -> invalidRequest(JsonNull, "a batch needs at least one request")
                else -> message.mapNotNull { serve(it) }.ifEmpty { null }?.let(::JsonArray)
            }
        if (reply != null) write(reply)
        // A client learns a subscription's name from the answer, so the notifications come after it.
        guard.withLock { subscriptions.values.toList() }.forEach { it.start() }
    }

    /** The response to one request, or null for a notification, which gets none even when it fails. */
    // Whatever a store throws must reach the client as an error, not end the connection.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun serve(request: JsonElement): JsonObject? {
        if (request !is JsonObject) return invalidRequest(JsonNull, "a request is an object")
        val id = request["id"] ?: JsonNull
        if (!isId(id)) return invalidRequest(JsonNull, "\"id\" must be a string or a number")
        val name = request.textOrNull("method")
        if (name == null || request.textOrNull("jsonrpc") != VERSION) return invalidRequest(id, "\"jsonrpc\" must be \"$VERSION\" and \"method\" a string")
        val response =
            try {
                response(id, call(name, request["params"]))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(id, errorOf(e, name))
            }
        return response.takeIf { "id" in request }
    }

    private suspend fun call(
        name: String,
        params: JsonElement?,
    ): JsonElement {
        val method = Methods[name] ?: throw RpcException(RpcCode.METHOD_NOT_FOUND, "no method \"$name\"")
        val given =
            when (params) {
                null -> JsonObject(emptyMap())
                is JsonObject -> params
                else -> throw RpcException(RpcCode.INVALID_PARAMS, "\"params\" must be an object: parameters go by name")
            }
        method.check(given)
        return method.run(Call(this, given))
    }

    private fun errorOf(
        e: Exception,
        method: String,
    ): JsonObject =
        when (e) {
            is BoardException -> boardError(e)
            is RpcException -> rpcError(e.code ?: RpcCode.INTERNAL_ERROR, e.message.orEmpty())
            else -> rpcError(RpcCode.INTERNAL_ERROR, "$method failed: ${e.message ?: e::class.simpleName}")
        }

    private fun isId(id: JsonElement) = id is JsonPrimitive && (id is JsonNull || id.isString || id.doubleOrNull != null)

    private fun invalidRequest(
        id: JsonElement,
        message: String,
    ) = failure(id, rpcError(RpcCode.INVALID_REQUEST, message))
}
