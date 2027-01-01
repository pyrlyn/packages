package pyrlyn.taskboard.rpc

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pyrlyn.taskboard.BoardError
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.Codec
import pyrlyn.taskboard.NewTask
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RpcServerTest {
    private val board = boardOn()

    private fun code(error: JsonObject) = (error["code"] as JsonPrimitive).content.toInt()

    private fun name(error: JsonObject) = (error["data"] as JsonObject).text("code")

    private fun request(
        method: String,
        params: String = "{}",
    ) = """{"jsonrpc":"2.0","id":1,"method":"$method","params":$params}"""

    @Test
    fun anAnswerHasTheIdOfItsRequest() =
        raw(board) { server ->
            for (id in listOf("7", "\"seven\"", "1.5", "null")) {
                val answer = Codec.parseObject(checkNotNull(server.ask("""{"jsonrpc":"2.0","id":$id,"method":"board.snapshot"}""")))
                assertEquals(Codec.parse(id), answer["id"])
                assertEquals(JsonPrimitive("2.0"), answer["jsonrpc"])
                assertTrue("result" in answer && "error" !in answer)
            }
        }

    @Test
    fun aNotificationIsServedButNotAnswered() =
        raw(board) { server ->
            assertNull(server.ask("""{"jsonrpc":"2.0","method":"task.create","params":{"title":"quiet"}}"""))
            assertEquals("quiet", board.get(id("T1")).value.title)
            assertNull(server.ask("""{"jsonrpc":"2.0","method":"no.such"}"""))
        }

    @Test
    fun aMessageThatIsNoRequestIsRefused() =
        raw(board) { server ->
            assertEquals(RpcCode.PARSE_ERROR, code(server.error("{\"jsonrpc\":")))
            val invalid =
                listOf(
                    "1",
                    "[]",
                    "{}",
                    """{"jsonrpc":"1.0","id":1,"method":"board.snapshot"}""",
                    """{"jsonrpc":"2.0","id":1}""",
                    """{"jsonrpc":"2.0","id":1,"method":5}""",
                    """{"jsonrpc":"2.0","id":{},"method":"board.snapshot"}""",
                    """{"jsonrpc":"2.0","id":true,"method":"board.snapshot"}""",
                )
            for (message in invalid) {
                val answer = Codec.parseObject(server.ask(message) ?: error("no answer to $message"))
                assertEquals(RpcCode.INVALID_REQUEST, code(answer["error"] as JsonObject), message)
                assertTrue("id" in answer)
            }
            assertEquals(RpcCode.METHOD_NOT_FOUND, code(server.error(request("task.delete"))))
        }

    @Test
    fun parametersMustBeTheOnesOfTheMethod() =
        raw(board) { server ->
            board.create(NewTask("a"))
            val wrong =
                mapOf(
                    request("task.get") to "\"id\" is required",
                    request("task.get", """{"id":null}""") to "\"id\" is required",
                    request("task.get", """{"id":1}""") to "\"id\" must be a task id",
                    request("task.update", """{"id":"T1","title":"b","ifrev":"x"}""") to "no parameter \"ifrev\"",
                    request("task.update", """{"id":"T1","priority":"1"}""") to "\"priority\" must be an integer",
                    request("task.update", """{"id":"T1","add_blocked_by":"T1"}""") to "must be a list of task ids",
                    request("board.snapshot", """{"all":"true"}""") to "must be true or false",
                    request("board.snapshot", """{"status":["nope"]}""") to "nope",
                    request("board.changes", """{"since":0,"wait_s":31}""") to "must be from 0 to 30",
                    request("board.changes", """{"since":0,"limit":0}""") to "must be from 1",
                    request("task.batch", """{"ops":[1]}""") to "must be a list of operations",
                    request("task.get", """["T1"]""") to "must be an object",
                )
            for ((message, reason) in wrong) {
                val error = server.error(message)
                assertEquals(RpcCode.INVALID_PARAMS, code(error), message)
                assertTrue(reason in error.text("message"), "${error.text("message")} should say: $reason")
            }
            assertEquals("a", board.get(id("T1")).value.title)
            assertEquals(1, board.snapshot().seq)
        }

    @Test
    fun aStepThatCannotBeReadIsNamed() =
        raw(board) { server ->
            val error = server.error(request("task.batch", """{"ops":[{"op":"create","title":"a"},{"op":"explode"}]}"""))
            assertEquals("invalid", name(error))
            assertEquals(JsonPrimitive(1), (error["data"] as JsonObject)["op"])
            assertEquals(0, board.snapshot().seq)
        }

    @Test
    fun everyBoardFailureHasItsOwnNumber() =
        raw(board) { server ->
            assertEquals(
                RpcCode.board.size,
                RpcCode.board.values
                    .toSet()
                    .size,
            )
            val missing = server.error(request("task.get", """{"id":"T9"}"""))
            assertEquals(RpcCode.board["not_found"] to "not_found", code(missing) to name(missing))
            for (failure in listOf(BoardError.Busy(), BoardError.Remote("down"))) {
                val error = boardError(BoardException(failure))
                assertEquals(RpcCode.board[failure.code] to failure.code, code(error) to name(error))
                assertEquals(failure.code, (exceptionOf(error) as BoardException).code)
            }
        }

    @Test
    fun aHostThatHasNoBoardSaysSo() =
        test {
            val sent = mutableListOf<String>()
            val none = RpcServer({ throw BoardException(BoardError.Invalid("no board in $it")) }, POLL).connect(this) { sent += it }
            none.receive(request("board.snapshot", """{"repo":"/x"}"""))
            none.receive(request("board.subscribe", """{"repo":"/x","since":0}"""))
            val broken = RpcServer({ error("disk on fire") }, POLL).connect(this) { sent += it }
            broken.receive(request("board.snapshot"))
            val errors = sent.map { Codec.parseObject(it)["error"] as JsonObject }
            assertEquals(listOf("no board in /x", "no board in /x", "board.snapshot failed: disk on fire"), errors.map { it.text("message") })
            assertEquals(RpcCode.INTERNAL_ERROR, code(errors.last()))
            listOf(none, broken).forEach { it.close() }
        }

    @Test
    fun aBatchOfMessagesIsAnsweredInOneArray() =
        raw(board) { server ->
            val answers =
                server.batch(
                    """[{"jsonrpc":"2.0","id":1,"method":"task.create","params":{"title":"a"}},
                       {"jsonrpc":"2.0","method":"task.create","params":{"title":"b"}},
                       5,
                       {"jsonrpc":"2.0","id":2,"method":"task.get","params":{"id":"T2"}}]""",
                )
            assertEquals(listOf(JsonPrimitive(1), JsonNull, JsonPrimitive(2)), answers.map { (it as JsonObject).getValue("id") })
            assertEquals("b", ((answers[2] as JsonObject)["result"] as JsonObject).text("title"))
            assertNull(server.ask("""[{"jsonrpc":"2.0","method":"task.create","params":{"title":"c"}}]"""))
            assertEquals(3, board.snapshot().seq)
        }

    @Test
    fun aResultIsWhatTheCodecWrites() =
        raw(board) { server ->
            val written = Codec.parseObject(checkNotNull(server.ask(request("task.create", """{"title":"a","key":"k"}"""))))["result"] as JsonObject
            val task = (written["results"] as JsonArray).single() as JsonObject
            val stored = board.get(id("T1"))
            assertEquals(Codec.versionedToJson(stored, null), JsonObject(task - "changed"))
        }
}
