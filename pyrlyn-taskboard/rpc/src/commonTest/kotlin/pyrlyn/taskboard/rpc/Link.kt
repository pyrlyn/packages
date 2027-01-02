package pyrlyn.taskboard.rpc

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import pyrlyn.taskboard.Board
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.BoardOptions
import pyrlyn.taskboard.Boards
import pyrlyn.taskboard.Codec
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.testing.FakeClock
import pyrlyn.taskboard.testing.MemoryStore
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal val POLL = 5.milliseconds

internal fun boardOn(
    store: MemoryStore = MemoryStore(),
    journalKeep: Int = 10_000,
): Board = Boards.open(store, BoardOptions(clock = FakeClock(), journalKeep = journalKeep))

internal fun id(raw: String) = TaskId.parse(raw)

/** Runs [body] on real threads and gives up rather than hang when an answer never comes. */
internal fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(60.seconds) { body() } }

internal suspend fun failure(block: suspend () -> Unit): BoardException = assertFailsWith<BoardException> { block() }

/** A client and a server joined in memory. Every message either of them sends is kept and held against the OpenRPC document. */
internal class Link(
    scope: CoroutineScope,
    repo: String? = null,
    boards: (String?) -> Board,
) {
    private val up = Channel<String>(Channel.UNLIMITED)
    private val down = Channel<String>(Channel.UNLIMITED)
    private val requests = mutableListOf<String>()
    private val answers = mutableListOf<String>()

    val client =
        BoardClient(repo) {
            requests += it
            up.send(it)
        }
    private val connection =
        RpcServer(boards, POLL).connect(scope) {
            answers += it
            down.send(it)
        }
    private val readers =
        listOf(
            scope.launch { for (message in up) connection.receive(message) },
            scope.launch { for (message in down) client.receive(message) },
        )

    suspend fun close() {
        readers.forEach { it.cancelAndJoin() }
        connection.close()
        client.close()
        Document.checkTraffic(requests.map(Codec::parseObject), answers.map(Codec::parseObject))
    }
}

/** Runs [body] with a client of [board]. */
internal fun linked(
    board: Board = boardOn(),
    body: suspend CoroutineScope.(client: BoardClient) -> Unit,
) = test {
    val link = Link(this) { board }
    body(link.client)
    link.close()
}

/** A server on its own, for messages no client of ours would send. */
internal class Raw(
    scope: CoroutineScope,
    board: Board = boardOn(),
) {
    val sent = Channel<String>(Channel.UNLIMITED)
    val connection = RpcServer({ board }, POLL).connect(scope) { sent.send(it) }

    /** What the server says to [message] before it takes the next one; null when it says nothing. */
    suspend fun ask(message: String): String? {
        connection.receive(message)
        return sent.tryReceive().getOrNull()
    }

    /** Waits for the answer, which may come later than the end of `receive`. */
    suspend fun error(message: String): JsonObject {
        connection.receive(message)
        return Codec.parseObject(sent.receive())["error"] as JsonObject
    }

    suspend fun batch(message: String): JsonArray = Codec.parse(checkNotNull(ask(message))) as JsonArray
}

/** Runs [body] with a [Raw] server and ends its connection afterwards. */
internal fun raw(
    board: Board = boardOn(),
    body: suspend CoroutineScope.(Raw) -> Unit,
) = test {
    val raw = Raw(this, board)
    body(raw)
    raw.connection.close()
}

internal suspend fun CompletableDeferred<Unit>.signalled() = withTimeout(30.seconds) { await() }
