package pyrlyn.taskboard.rpc

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.yield
import pyrlyn.taskboard.BoardError
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.Change
import pyrlyn.taskboard.Filter
import pyrlyn.taskboard.NewTask
import pyrlyn.taskboard.Op
import pyrlyn.taskboard.Patch
import pyrlyn.taskboard.Ref
import pyrlyn.taskboard.Rev
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.Write
import pyrlyn.taskboard.testing.Invariants
import pyrlyn.taskboard.testing.MemoryStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

private const val CLIENTS = 6
private const val ROUNDS = 40

/** What a board does is tested on the board; these tests hold the far end against the near one, call by call. */
class BoardClientTest {
    private val store = MemoryStore()
    private val board = boardOn(store)

    @Test
    fun everyCallDoesWhatTheBoardDoes() =
        linked(board) { client ->
            val parent = client.create(NewTask("parent", "a \"quoted\"\nline — ünïcode", priority = 0), Write(actor = "u")).task
            val first = client.create(NewTask("first", parent = parent.value.id, parallel = true, remote = "https://example.com/1"))
            val second = client.create(NewTask("second", blockedBy = listOf(first.task.value.id), conflictsWith = listOf(parent.value.id)))
            assertEquals(listOf("T1", "T1.1", "T2"), listOf(parent, first.task, second.task).map { it.value.id.toString() })
            assertEquals(3, second.seq)
            for (t in listOf(parent, first.task, second.task)) assertEquals(board.get(t.value.id), t)

            val updated = client.update(id("T2"), Patch(title = "2nd", parent = id("T1"), removeBlockedBy = setOf(id("T1.1"))), Write(ifRev = second.task.rev))
            assertEquals(board.get(id("T2")), updated.task)
            assertEquals(id("T1"), updated.task.value.parent)
            assertNull(
                client
                    .update(id("T2"), Patch(clearParent = true))
                    .task.value.parent,
            )
            assertEquals(false, client.update(id("T2"), Patch(title = "2nd")).result.changed)

            val claimed = assertNotNull(client.claim(id("T1.1"), "a1", 5.minutes))
            assertEquals(board.show(id("T1.1")).lease, claimed.lease)
            assertEquals(5.minutes, claimed.lease.expires - claimed.lease.acquired)
            assertEquals(board.show(id("T1.1")), client.show(id("T1.1")))
            assertEquals(board.show(id("T1")), client.show(id("T1")))
            assertEquals(board.get(id("T1")), client.get(id("T1")))
            assertEquals(
                Status.Todo,
                client
                    .release(id("T1.1"), "a1")
                    .task.value.status,
            )
            assertEquals(
                "done it",
                client
                    .move(id("T1.1"), Status.Done, "done it", force = true)
                    .task.value.report,
            )

            for (filter in listOf(Filter(), Filter(all = true), Filter(statuses = setOf(Status.Done, Status.Todo)), Filter(parent = id("T1")), Filter(mine = "a1"), Filter(ready = true))) {
                assertEquals(board.snapshot(filter), client.snapshot(filter), "$filter")
            }
            assertEquals(board.changes(0), client.changes(0))
            assertEquals(board.changes(2, limit = 3), client.changes(2, limit = 3))
            assertEquals(board.changes(99), client.changes(99))
            Invariants.check(store)
        }

    @Test
    fun claimNextAnswersNullWhenNothingIsReady() =
        linked(board) { client ->
            board.create(NewTask("only"))
            assertEquals(
                id("T1"),
                client
                    .claim(null, "a1")
                    ?.task
                    ?.value
                    ?.id,
            )
            assertNull(client.claim(null, "a2"))
        }

    @Test
    fun aBatchKeepsItsReferences() =
        linked(board) { client ->
            val ops =
                listOf(
                    Op.Create(NewTask("parent"), ref = "p"),
                    Op.Create(NewTask("child", parent = Ref("p")), ref = "c"),
                    Op.Update(Ref("p"), Patch(description = "two", remote = "")),
                    Op.Claim(Ref("c"), "a1", 1.minutes),
                    Op.Release(Ref("c"), "a1"),
                    Op.Move(Ref("c"), Status.Closed, "not needed", force = true),
                )
            val written = client.batch(ops, Write(key = "k", actor = "u"))
            assertEquals(
                listOf("T1", "T1.1", "T1", "T1.1", "T1.1", "T1.1"),
                written.results.map {
                    it.task.value.id
                        .toString()
                },
            )
            assertEquals("two", board.get(id("T1")).value.description)
            assertEquals(Status.Closed, board.get(id("T1.1")).value.status)
            val again = client.batch(ops, Write(key = "k", actor = "u"))
            assertTrue(again.replayed)
            assertEquals(written.results.map { it.task }, again.results.map { it.task })
        }

    @Test
    fun aFailureArrivesWithEverythingItCarries() =
        linked(board) { client ->
            val a = board.create(NewTask("a")).task
            board.update(id("T1"), Patch(title = "b"))

            val conflict = failure { client.update(id("T1"), Patch(title = "c"), Write(baseRev = a.rev)) }.error as BoardError.Conflict
            val local = assertFailsWith<BoardException> { board.update(id("T1"), Patch(title = "c"), Write(baseRev = a.rev)) }
            assertEquals((local.error as BoardError.Conflict).fields, conflict.fields)
            assertEquals(board.get(id("T1")), conflict.current)
            assertEquals(local.error.message, conflict.message)
            assertEquals(emptyList(), (failure { client.move(id("T1"), Status.Done, write = Write(ifRev = a.rev)) }.error as BoardError.Conflict).fields)

            val lease = assertNotNull(board.claim(id("T1"), "a1")).lease
            val claimed = failure { client.claim(id("T1"), "a2") }.error as BoardError.Claimed
            assertEquals(Triple(id("T1"), "a1", lease.expires), Triple(claimed.id, claimed.holder, claimed.until))

            assertEquals("T9", (failure { client.get(id("T9")) }.error as BoardError.NotFound).what)
            assertEquals("invalid", failure { client.create(NewTask(" ")) }.code)
            client.create(NewTask("x"), Write(key = "k"))
            assertEquals("k", (failure { client.create(NewTask("y"), Write(key = "k")) }.error as BoardError.KeyReused).key)
        }

    @Test
    fun aFailedBatchNamesItsStepAndWritesNothing() =
        linked(board) { client ->
            val e = failure { client.batch(listOf(Op.Create(NewTask("x")), Op.Update(id("T9"), Patch(title = "y")))) }
            assertEquals("not_found" to 1, e.code to e.opIndex)
            assertEquals(0, store.commitCount)
        }

    @Test
    fun theClientNamesItsProject() =
        test {
            val boards = mapOf("/a" to boardOn(), "/b" to boardOn())
            val links = boards.keys.map { repo -> Link(this, repo) { boards.getValue(it ?: error("no repo")) } }
            links.forEachIndexed { i, link -> link.client.create(NewTask("board $i")) }
            assertEquals(listOf("board 0", "board 1"), boards.values.map { it.get(id("T1")).value.title })
            links.forEach { it.close() }
        }

    @Test
    fun clientsRacingOverTheirOwnConnectionsLoseNothing() =
        test {
            val links = List(CLIENTS) { Link(this) { board } }
            repeat(ROUNDS) { round ->
                val task = board.create(NewTask("round $round")).task
                val claims = links.mapIndexed { c, link -> async { runCatching { link.client.claim(task.value.id, "a$c") } } }.awaitAll()
                assertEquals(1, claims.count { it.isSuccess }, "round $round")
                assertTrue(claims.mapNotNull { it.exceptionOrNull() }.all { (it as BoardException).code == "claimed" })
                val base = board.get(task.value.id).rev
                listOf(
                    async { links[0].client.update(task.value.id, Patch(title = "title $round"), Write(baseRev = base)) },
                    async { links[1].client.update(task.value.id, Patch(description = "text $round"), Write(baseRev = base)) },
                ).awaitAll()
                assertEquals("title $round" to "text $round", board.get(task.value.id).value.let { it.title to it.description })
                val created = links.map { async { it.client.create(NewTask("once"), Write(key = "key-$round")) } }.awaitAll()
                assertEquals(1, created.count { !it.replayed })
                assertEquals(1, created.map { it.task.value.id }.toSet().size)
            }
            links.forEach { it.close() }
            Invariants.check(store)
        }

    @Test
    fun oneConnectionCarriesManyCallsAtOnce() =
        linked(board) { client ->
            val made = List(CLIENTS * 10) { n -> async { client.create(NewTask("t$n")).task.value } }.awaitAll()
            assertEquals(made.size, made.map { it.id }.toSet().size)
            for (task in made) assertEquals(task, board.get(task.id).value)
        }

    @Test
    fun callsFailOnceTheConnectionIsClosed() =
        test {
            val client = BoardClient {}
            val waiting = async { runCatching { client.get(id("T1")) } }
            while (!waiting.isCompleted) {
                client.close("the server went away")
                yield()
            }
            assertEquals("the server went away", waiting.await().exceptionOrNull()?.message)
            assertNull(assertFailsWith<RpcException> { client.snapshot() }.code)
        }

    @Test
    fun anAnswerThatCannotBeReadFailsItsCall() =
        test {
            lateinit var client: BoardClient
            val answers = mutableListOf("""{"jsonrpc":"2.0","id":1}""", """{"jsonrpc":"2.0","id":2,"result":[]}""", """{"jsonrpc":"2.0","id":3,"error":{"code":-32601,"message":"no"}}""")
            client = BoardClient { client.receive(answers.removeAt(0)) }
            assertEquals(RpcCode.INTERNAL_ERROR, assertFailsWith<RpcException> { client.snapshot() }.code)
            assertEquals(RpcCode.INTERNAL_ERROR, assertFailsWith<RpcException> { client.snapshot() }.code)
            assertEquals(RpcCode.METHOD_NOT_FOUND, assertFailsWith<RpcException> { client.snapshot() }.code)
            client.receive("""{"jsonrpc":"2.0","id":77,"result":{}}""")
        }

    @Test
    fun aRevNobodyKnowsIsAConflictNotACrash() =
        linked(board) { client ->
            board.create(NewTask("a"))
            val stale = Rev("0".repeat(Rev.REV_LENGTH))
            assertEquals("conflict", failure { client.update(id("T1"), Patch(title = "b"), Write(ifRev = stale)) }.code)
            val seen = mutableListOf<Change>()
            seen += client.changes(0).changes
            assertEquals(listOf("create"), seen.map { it.op })
        }
}
