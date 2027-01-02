package pyrlyn.taskboard.rpc

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pyrlyn.taskboard.Board
import pyrlyn.taskboard.Codec
import pyrlyn.taskboard.NewTask
import pyrlyn.taskboard.Patch
import pyrlyn.taskboard.WatchEvent
import pyrlyn.taskboard.testing.Invariants
import pyrlyn.taskboard.testing.Race
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val WRITERS = 4
private const val WRITES = 25

class WatchTest {
    private val board = boardOn()

    private fun changes(
        id: Int,
        wait: Int,
    ) = """{"jsonrpc":"2.0","id":$id,"method":"board.changes","params":{"since":0,"wait_s":$wait}}"""

    @Test
    fun aWaitEndsWithTheFirstChange() =
        linked(board) { client ->
            val waiting = async { client.changes(0, wait = 30.seconds) }
            delay(50.milliseconds)
            assertTrue(waiting.isActive)
            client.create(NewTask("a"))
            assertEquals(listOf("create"), waiting.await().changes.map { it.op })
        }

    @Test
    fun aWaitWithoutAChangeEndsEmpty() =
        linked(board) { client ->
            val started = TimeSource.Monotonic.markNow()
            val page = client.changes(0, wait = 1.seconds)
            assertTrue(page.changes.isEmpty() && !page.reset)
            assertTrue(started.elapsedNow() >= 1.seconds)
        }

    @Test
    fun aWaitDoesNotHoldUpTheRequestsBehindIt() =
        raw(board) { server ->
            server.connection.receive(changes(1, wait = 30))
            server.connection.receive("""{"jsonrpc":"2.0","id":2,"method":"board.snapshot"}""")
            assertEquals(JsonPrimitive(2), Codec.parseObject(server.sent.receive())["id"])
            board.create(NewTask("a"))
            assertEquals(JsonPrimitive(1), Codec.parseObject(server.sent.receive())["id"])
        }

    @Test
    fun aClosedConnectionStopsWaiting() =
        test {
            val server = Raw(this, board)
            server.connection.receive(changes(1, wait = 30))
            server.connection.receive("""{"jsonrpc":"2.0","id":2,"method":"board.subscribe","params":{"since":0}}""")
            server.sent.receive()
            server.connection.close()
            board.create(NewTask("a"))
            delay(POLL * 10)
            assertNull(server.sent.tryReceive().getOrNull())
        }

    @Test
    fun aWatcherSeesEveryChangeOnceAndInOrder() =
        linked(board) { client ->
            val total = WRITERS * WRITES
            val seen = async { client.watch(0).take(total).toList() }
            val writers = async { Race.run(WRITERS) { c -> repeat(WRITES) { board.create(NewTask("$c-$it")) } } }
            val changes = seen.await().map { (it as WatchEvent.Changed).change }
            writers.await().forEach { it.getOrThrow() }
            assertEquals((1L..total).toList(), changes.map { it.seq })
            assertEquals(board.changes(0).changes, changes)
        }

    @Test
    fun theNameOfASubscriptionComesBeforeItsChanges() =
        raw(board) { server ->
            board.create(NewTask("a"))
            server.connection.receive("""{"jsonrpc":"2.0","id":1,"method":"board.subscribe","params":{"since":0}}""")
            val name = (Codec.parseObject(server.sent.receive())["result"] as JsonObject).text("subscription")
            val change = Codec.parseObject(server.sent.receive())
            assertEquals(CHANGED, change.text("method"))
            assertEquals(name, (change["params"] as JsonObject).text("subscription"))

            fun unsubscribe(id: Int) = """{"jsonrpc":"2.0","id":$id,"method":"board.unsubscribe","params":{"subscription":"$name"}}"""
            assertEquals("""{"jsonrpc":"2.0","id":2,"result":true}""", server.ask(unsubscribe(2)))
            assertEquals("""{"jsonrpc":"2.0","id":3,"result":false}""", server.ask(unsubscribe(3)))
            board.create(NewTask("b"))
            delay(POLL * 10)
            assertNull(server.sent.tryReceive().getOrNull())
        }

    @Test
    fun aWatcherTooFarBehindIsToldToReadTheBoardAgain() {
        val small = boardOn(journalKeep = 5)
        val task =
            small
                .create(NewTask("a"))
                .task.value.id
        repeat(20) { small.update(task, Patch(description = "d$it")) }
        linked(small) { client ->
            val reset = CompletableDeferred<Unit>()
            val events =
                async {
                    client
                        .watch(1)
                        .onEach { if (it is WatchEvent.Reset) reset.complete(Unit) }
                        .take(2)
                        .toList()
                }
            reset.signalled()
            small.update(task, Patch(title = "b"))
            val (first, second) = events.await()
            assertEquals(WatchEvent.Reset(21), first)
            assertEquals(22, (second as WatchEvent.Changed).change.seq)
        }
    }

    @Test
    fun aCollectorThatStopsEndsItsSubscriptionAlone() =
        linked(board) { client ->
            val all =
                async {
                    client
                        .watch(0)
                        .transformWhile {
                            emit(it)
                            (it as WatchEvent.Changed).change.seq < 3
                        }.toList()
                }
            assertEquals(
                1,
                async {
                    client.create(NewTask("a"))
                    client.watch(0).take(1).toList()
                }.await().size,
            )
            repeat(2) { client.create(NewTask("b")) }
            assertEquals(3, all.await().size)
        }

    @Test
    fun aWatchFailsWhenTheBoardDoesAndWhenTheConnectionEnds() =
        test {
            val subscribed = CompletableDeferred<Unit>()
            val failing = FailingWatch(board)
            val link = Link(this) { failing }
            assertEquals("the watch broke", assertFailsWith<RpcException> { link.client.watch(0).toList() }.message?.substringAfter("failed: "))
            failing.broken = false
            board.create(NewTask("a"))
            val watching =
                launch {
                    assertFailsWith<RpcException> {
                        link.client
                            .watch(0)
                            .onEach { subscribed.complete(Unit) }
                            .toList()
                    }
                }
            subscribed.signalled()
            link.close()
            watching.join()
            Invariants.assertSequential(board.changes(0).changes)
        }

    /** A board whose journal cannot be followed while [broken]. */
    private class FailingWatch(
        private val board: Board,
        var broken: Boolean = true,
    ) : Board by board {
        override fun watch(
            since: Long,
            pollInterval: kotlin.time.Duration,
        ) = if (broken) error("the watch broke") else board.watch(since, pollInterval)
    }
}
