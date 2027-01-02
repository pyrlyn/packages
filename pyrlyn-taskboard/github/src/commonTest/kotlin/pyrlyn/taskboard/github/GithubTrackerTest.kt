package pyrlyn.taskboard.github

import http.HttpException
import http.HttpResponse
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.BoardOptions
import pyrlyn.taskboard.Boards
import pyrlyn.taskboard.NewTask
import pyrlyn.taskboard.Patch
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.sync.Content
import pyrlyn.taskboard.sync.Field
import pyrlyn.taskboard.sync.IssueRef
import pyrlyn.taskboard.sync.Sync
import pyrlyn.taskboard.sync.SyncFile
import pyrlyn.taskboard.sync.SyncOptions
import pyrlyn.taskboard.sync.SyncStore
import pyrlyn.taskboard.testing.FakeClock
import pyrlyn.taskboard.testing.MemoryStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class GithubTrackerTest {
    private val clock = FakeClock()
    private val github = FakeGithub(clock)
    private val time = TestTimeSource()
    private val r1 = id("R1")
    private val full =
        Content(
            "Ship it",
            "text",
            Status.InProgress,
            priority = 0,
            assignee = "agent-7",
            blockedBy = listOf(id("R2"), id("R3.1")),
            conflictsWith = listOf(id("R4")),
            parallel = true,
        )

    private fun id(raw: String) = TaskId.parse(raw)

    private fun tracker(repo: String = REPO) = GithubTracker(github, repo, "secret", GithubOptions(API, writeGap = Duration.ZERO), time)

    private fun failure(body: () -> Unit): String {
        val error = assertFailsWith<BoardException> { body() }.error
        assertEquals("remote", error.code)
        assertFalse("secret" in error.message, error.message)
        return error.message
    }

    @Test
    fun aTaskGoesThereAndBack() {
        val tracker = tracker()
        val created = tracker.create(r1, full)
        val row = github.rows.single()
        assertEquals("R1. Ship it", row.title)
        assertEquals(
            setOf("rtok", "rtok:R1", "rtok:p:0", "rtok:owner:agent-7", "rtok:needs:R2", "rtok:needs:R3.1", "rtok:conflicts:R4", "rtok:parallel", "rtok:in-progress"),
            row.labels.toSet(),
        )
        assertEquals(full, created.content)
        assertEquals(r1, created.id)
        assertEquals(IssueRef("https://github.example/$REPO/issues/1", 1, "node-1"), created.ref)
        assertEquals(clock.now(), created.updated)
        assertEquals(listOf(created), tracker.list())
        assertEquals(created, tracker.get(created.ref))
    }

    @Test
    fun aPlainTaskNeedsNoExtraLabels() {
        val created = tracker().create(r1, Content("a"))
        assertEquals(listOf("rtok", "rtok:R1"), github.rows.single().labels)
        assertEquals(Content("a"), created.content)
    }

    @Test
    fun aFinishedTaskIsCreatedClosed() {
        assertEquals(Status.Done, tracker().create(r1, Content("a", status = Status.Done)).content.status)
        assertEquals("completed", github.rows.single().reason)
        assertEquals(Status.Closed, tracker().create(id("R2"), Content("b", status = Status.Closed, report = "no need")).content.status)
        assertEquals("not_planned" to listOf("no need"), github.rows.last().let { it.reason to it.comments.toList() })
    }

    @Test
    fun theListHasEveryPageAndNoPullRequests() {
        github.page = 2
        repeat(5) { github.open("R${it + 1}. t$it", "rtok", "rtok:R${it + 1}") }
        github.open("R9. a pull request", "rtok", "rtok:R9", pull = true)
        github.open("not the board's", "bug")
        assertEquals((1..5).map { id("R$it") }, tracker().list().map { it.id })
        assertEquals(3, github.calls.size)
    }

    @Test
    fun theTokenStaysOnTheApiHost() {
        github.page = 1
        github.linkBase = "https://elsewhere.example"
        repeat(2) { github.open("t$it", "rtok") }
        // FakeGithub fails on a request to another host.
        assertEquals(1, tracker().list().size)
    }

    @Test
    fun whatPeopleWriteIsRead() {
        val stray = github.open("  V2. Plan  ", "RTOK", "bug", body = "one\r\ntwo\r\n")
        val odd = github.open("R5. x", "rtok", "rtok:R5", "rtok:p:9", "rtok:needs:?", "rtok:owner:", "rtok:other")
        val renamed = github.open("Something else", "rtok", "rtok:R6")
        val duplicate =
            github.open("r7. lower", "rtok", "rtok:r7").apply {
                closed = true
                reason = "duplicate"
            }
        val issues = tracker().list().associateBy { it.ref.number }
        assertEquals(null to Content("V2. Plan", "one\ntwo"), issues.getValue(stray.number).let { it.id to it.content })
        assertEquals(Content("x"), issues.getValue(odd.number).content, "values that do not parse count as not there")
        assertEquals("Something else", issues.getValue(renamed.number).content.title)
        assertEquals(Content("lower", status = Status.Closed), issues.getValue(duplicate.number).content)
    }

    @Test
    fun anUpdateWritesOnlyWhatChanged() {
        val tracker = tracker()
        val ref = tracker.create(r1, full).ref
        val row = github.rows.single()
        row.labels += listOf("bug", "rtok:owner:person")
        row.title = "R1. edited meanwhile"
        row.body = "edited too"
        tracker.update(ref, r1, full.copy(priority = 3, blockedBy = emptyList()), setOf(Field.Priority, Field.BlockedBy))
        assertEquals("R1. edited meanwhile" to "edited too", row.title to row.body)
        assertEquals(
            setOf("rtok", "rtok:R1", "bug", "rtok:p:3", "rtok:owner:agent-7", "rtok:owner:person", "rtok:conflicts:R4", "rtok:parallel", "rtok:in-progress"),
            row.labels.toSet(),
        )
        tracker.update(ref, r1, full.copy(title = "R1. New", description = ""), setOf(Field.Title, Field.Description))
        assertEquals("R1. New" to "", row.title to row.body)
    }

    @Test
    fun aStrayGetsItsMark() {
        val row = github.open("Plan", "rtok", "bug", "rtok:R9x")
        val tracker = tracker()
        tracker.update(tracker.list().single().ref, r1, Content("Plan"), emptySet())
        assertEquals("R1. Plan" to setOf("rtok", "rtok:R1", "bug", "rtok:R9x"), row.title to row.labels.toSet())
        // An issue that lost the board's label is known by its link, and is marked again.
        row.labels = listOf("rtok:R1")
        val issue = tracker.get(IssueRef("https://github.example/$REPO/issues/1"))!!
        assertNull(issue.id)
        assertEquals("Plan", issue.content.title)
    }

    @Test
    fun aMoveKeepsTheOtherLabelsAndSaysWhy() {
        val tracker = tracker()
        val ref = tracker.create(r1, Content("a", priority = 1)).ref
        val row = github.rows.single()
        tracker.move(ref, Status.InProgress, null)
        assertEquals(listOf("rtok", "rtok:R1", "rtok:p:1", "rtok:in-progress"), row.labels)
        tracker.move(ref, Status.Done, "it works")
        assertEquals(Triple(true, "completed", listOf("it works")), Triple(row.closed, row.reason, row.comments.toList()))
        assertEquals(listOf("rtok", "rtok:R1", "rtok:p:1"), row.labels)
        tracker.move(ref, Status.Todo, "it works")
        assertEquals(Triple(false, "reopened", 1), Triple(row.closed, row.reason, row.comments.size))
    }

    @Test
    fun withoutWriteAccessNothingIsCreated() {
        github.push = false
        val tracker = tracker()
        repeat(2) { assertTrue("write access" in failure { tracker.create(r1, Content("a")) }) }
        assertEquals(listOf("GET /repos/$REPO"), github.calls, "asked once")
        assertEquals(0, github.rows.size)

        github.push = true
        github.dropLabels = true
        assertTrue("issues/1 was created without its labels" in failure { tracker().create(r1, Content("a")) })
    }

    @Test
    fun aLabelThatIsTooLongIsRefusedBeforeTheWrite() {
        assertTrue("longer than 50" in failure { tracker().create(r1, Content("a", assignee = "x".repeat(40))) })
        assertEquals(0, github.rows.size)
    }

    @Test
    fun goneAndTransferredIssues() {
        val tracker = tracker()
        val gone = IssueRef("https://github.example/$REPO/issues/8", 8)
        assertNull(tracker.get(gone))
        assertTrue("is gone" in failure { tracker.move(gone, Status.Done, null) })
        val ref = tracker.create(r1, Content("a")).ref
        github.moved[1] = "other/place"
        assertNull(tracker.get(ref))
    }

    @Test
    fun aRateLimitStopsTheCallsForAMinute() {
        val tracker = tracker()
        val limits = listOf(HttpResponse(403, """{"message":"You have exceeded a secondary rate limit."}""".encodeToByteArray()), HttpResponse(429, ByteArray(0)))
        for (limit in limits) {
            github.calls.clear()
            github.refuse = { limit }
            failure { tracker.list() }
            github.refuse = { null }
            time += 59.seconds
            assertTrue("rate limit" in failure { tracker.list() })
            assertEquals(1, github.calls.size)
            time += 1.seconds
            tracker.list()
        }
        // A missing permission is no limit.
        github.refuse = { HttpResponse(403, """{"message":"Resource not accessible"}""".encodeToByteArray()) }
        assertTrue("403: Resource not accessible" in failure { tracker.list() })
        github.refuse = { null }
        tracker.list()
    }

    @Test
    fun brokenAnswersAreFailures() {
        fun answer(text: String) {
            github.refuse = { HttpResponse(200, text.encodeToByteArray()) }
            failure { tracker().list() }
        }
        listOf("<html>", "{}", "[1]", "[{}]", """[{"title":"a","state":"open","html_url":"u","number":1,"updated_at":"soon"}]""").forEach(::answer)
        github.refuse = { throw HttpException(HttpException.Kind.Connect, "no route") }
        assertTrue("no route" in failure { tracker().list() })
    }

    @Test
    fun theTargetIsChecked() {
        for (repo in listOf("", "name", "a/b/c", "a/..", "a b/c", "a/b?x")) {
            assertEquals("invalid", assertFailsWith<BoardException>(repo) { tracker(repo) }.error.code)
        }
        assertEquals("invalid", assertFailsWith<BoardException> { GithubTracker(github, REPO, " ") }.error.code)
        assertEquals("invalid", assertFailsWith<BoardException> { GithubTracker(github, REPO, "x", GithubOptions(label = "a,b")) }.error.code)
    }

    /** The whole way: a board, the sync run and the fake server. */
    @Test
    fun aBoardSyncsBothWays() {
        val store = MemoryStore()
        val options = BoardOptions(idPrefix = "R", clock = clock)
        val board = Boards.open(store, options)
        val state = MemoryState()

        fun sync() = Sync(store, tracker(), state, options).run(SyncOptions())
        board.create(NewTask("one", "text"))
        github.open("from a person", "rtok")
        sync().let { assertEquals(emptyList(), it.problems) }
        assertEquals(setOf("R1. one", "R2. from a person"), github.rows.map { it.title }.toSet())
        assertEquals("from a person", board.get(id("R2")).value.title)

        clock.advance(1.minutes)
        github.rows.first { "one" in it.title }.apply {
            body = "new text"
            updated = clock.now().toString()
        }
        board.update(id("R2"), Patch(priority = 1))
        assertEquals(setOf(Field.Parent, Field.Report), sync().also { assertEquals(emptyList(), it.problems) }.notSynced)
        assertEquals("new text", board.get(r1).value.description)
        assertTrue("rtok:p:1" in github.rows.first { "person" in it.title }.labels)

        github.calls.clear()
        assertEquals(emptyList(), sync().actions, "both sides agree")
        assertTrue(github.calls.all { it.startsWith("GET") })

        clock.advance(1.minutes)
        board.move(r1, Status.Done, "works")
        sync().let { assertEquals(emptyList(), it.problems) }
        assertEquals(listOf("works"), github.rows.first { "one" in it.title }.comments)
        assertEquals(emptyList(), sync().actions, "the report is not seen as a difference")
    }

    private class MemoryState : SyncStore {
        private var text: String? = null

        override fun <T> locked(body: (SyncFile) -> T) =
            body(
                object : SyncFile {
                    override fun read() = text

                    override fun write(text: String) {
                        this@MemoryState.text = text
                    }
                },
            )
    }
}
