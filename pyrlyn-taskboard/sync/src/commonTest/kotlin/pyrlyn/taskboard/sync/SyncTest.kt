package pyrlyn.taskboard.sync

import kotlinx.serialization.json.JsonPrimitive
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.BoardOptions
import pyrlyn.taskboard.Boards
import pyrlyn.taskboard.Change
import pyrlyn.taskboard.Filter
import pyrlyn.taskboard.NewTask
import pyrlyn.taskboard.Patch
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.Task
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.Write
import pyrlyn.taskboard.sync.SyncAction.Kind
import pyrlyn.taskboard.testing.FakeClock
import pyrlyn.taskboard.testing.Invariants
import pyrlyn.taskboard.testing.MemoryStore
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class SyncTest {
    private val clock = FakeClock()
    private val store = MemoryStore()
    private val options = BoardOptions(clock = clock)
    private val board = Boards.open(store, options)
    private val remote = FakeRemote(clock)
    private val state = MemorySyncStore()
    private val t1 = id("T1")

    private fun id(raw: String) = TaskId.parse(raw)

    private fun sync(
        options: SyncOptions = SyncOptions(),
        with: Remote = remote,
    ) = Sync(store, with, state, this.options).run(options)

    private fun task(id: TaskId = t1): Task = board.get(id).value

    private fun later() = clock.advance(1.minutes)

    /** One task on both sides, synced, with the calls that took forgotten. */
    private fun linked(task: NewTask = NewTask("a", "text")): Issue {
        val id =
            board
                .create(task)
                .task.value.id
        assertEquals(emptyList(), sync().problems)
        remote.calls.clear()
        later()
        return remote.of(id)
    }

    private fun assertQuiet() {
        remote.calls.clear()
        val seq = board.snapshot().seq
        val report = sync()
        assertEquals(emptyList(), report.actions + report.problems + report.conflicts.keys, "a second sync has nothing to do")
        assertEquals(emptyList(), remote.calls)
        assertEquals(seq, board.snapshot().seq)
    }

    @AfterTest
    fun theBoardIsSound() {
        // Journals what a test deleted by hand.
        board.changes(0)
        Invariants.check(store)
    }

    // ---- one side changed

    @Test
    fun anActiveTaskGetsAnIssueWithEverythingItSays() {
        board.create(NewTask("parent"))
        val child =
            board
                .create(NewTask("child", "text", parent = t1, priority = 0, blockedBy = listOf(t1), conflictsWith = listOf(t1), parallel = true))
                .task.value.id
        board.claim(t1, "a1")
        val report = sync()
        assertEquals(listOf(Kind.IssueCreated, Kind.IssueCreated), report.actions.map { it.kind })
        assertEquals(task(child).content(), remote.of(child).content)
        assertEquals(Status.InProgress to "a1", remote.of(t1).content.let { it.status to it.assignee })
        assertEquals(remote.of(t1).ref.url, task().remote)
        assertEquals(
            "sync:fake",
            board
                .changes(0)
                .changes
                .last()
                .actor,
        )
        assertQuiet()
    }

    @Test
    fun finishedTasksGetAnIssueOnlyWhenAskedFor() {
        board.create(NewTask("a"))
        board.move(t1, Status.Done, "done it")
        assertEquals(emptyList(), sync().actions)
        sync(SyncOptions(all = true))
        assertEquals(Status.Done to "done it", remote.of(t1).content.let { it.status to it.report })
        assertQuiet()
    }

    @Test
    fun onlyWhatChangedOnTheBoardIsWritten() {
        linked()
        board.update(t1, Patch(title = "b", priority = 1))
        sync()
        assertEquals(listOf("update T1 [title, priority]"), remote.calls)
        board.move(t1, Status.Done, "done it")
        remote.calls.clear()
        sync()
        assertEquals(listOf("move 1 done"), remote.calls)
        assertEquals("done it", remote.of(t1).content.report)
        assertQuiet()
    }

    @Test
    fun whatChangedOnTheTrackerReachesTheBoardInOneWrite() {
        val issue = linked(NewTask("a", blockedBy = listOf(id("T8")), remote = null))
        board.create(NewTask("parent"))
        remote.edit(issue.ref.url) { it.copy(title = "b", description = "more", priority = 0, parent = id("T2"), blockedBy = listOf(id("T9")), parallel = true, status = Status.Done, report = "merged") }
        val commits = store.commitCount
        val report = sync(SyncOptions(direction = Direction.Pull))
        assertEquals(1, store.commitCount - commits)
        assertEquals(listOf(Kind.TaskUpdated), report.actions.map { it.kind })
        assertEquals(remote.of(t1).content, task().content())
        assertEquals(emptyList(), remote.calls)
        remote.edit(issue.ref.url) { it.copy(parent = null, blockedBy = emptyList()) }
        sync()
        assertEquals(null to emptyList(), task().let { it.parent to it.blockedBy })
        assertQuiet()
    }

    @Test
    fun aHolderOnTheTrackerClaimsAndReleasesTheTask() {
        val issue = linked()
        remote.edit(issue.ref.url) { it.copy(status = Status.InProgress, assignee = "bob") }
        sync()
        assertEquals(Status.InProgress to "bob", task().let { it.status to it.assignee })
        assertQuiet()
        remote.edit(issue.ref.url) { it.copy(status = Status.Todo, assignee = null) }
        clock.advance(1.hours)
        sync()
        assertEquals(Status.Todo to null, task().let { it.status to it.assignee })
        assertQuiet()
    }

    @Test
    fun anIssueAssignedButNotStartedIsNotAClaim() {
        val issue = linked()
        remote.edit(issue.ref.url) { it.copy(assignee = "bob") }
        assertQuiet()
        assertEquals("bob", remote.of(t1).content.assignee)
    }

    @Test
    fun aTaskIsNotTakenFromAnAgentThatHoldsIt() {
        val issue = linked()
        board.claim(t1, "a1")
        sync()
        later()
        remote.edit(issue.ref.url) { it.copy(title = "b", assignee = "bob") }
        val problem = sync().problems.single()
        assertEquals(t1, problem.id)
        assertTrue("claimed by a1" in problem.message)
        assertEquals("a" to "a1", task().let { it.title to it.assignee })
        clock.advance(1.hours)
        sync()
        assertEquals("b" to "bob", task().let { it.title to it.assignee })
        assertQuiet()
    }

    // ---- both sides changed

    @Test
    fun editsOfDifferentFieldsBothSurvive() {
        val issue = linked()
        board.update(t1, Patch(title = "local"))
        remote.edit(issue.ref.url) { it.copy(description = "remote") }
        val report = sync()
        assertEquals(emptyMap(), report.conflicts)
        assertEquals("local" to "remote", task().let { it.title to it.description })
        assertEquals("local" to "remote", remote.of(t1).content.let { it.title to it.description })
        assertQuiet()
    }

    private fun clash(
        prefer: Prefer,
        localLast: Boolean,
    ): FieldConflict {
        val issue = linked()
        val edits = listOf({ remote.edit(issue.ref.url) { it.copy(title = "remote") } }, { board.update(t1, Patch(title = "local")) })
        for (edit in if (localLast) edits else edits.reversed()) {
            later()
            edit()
        }
        val conflict = sync(SyncOptions(prefer = prefer)).conflicts.getValue(t1).single()
        assertEquals(JsonPrimitive("local") to JsonPrimitive("remote"), conflict.local to conflict.remote)
        assertEquals(task().title, remote.of(t1).content.title)
        assertEquals(if (conflict.tookLocal) "local" else "remote", task().title)
        assertQuiet()
        return conflict
    }

    @Test
    fun theNewerEditWinsWhenTheBoardWasLast() = assertTrue(clash(Prefer.Newer, localLast = true).tookLocal)

    @Test
    fun theNewerEditWinsWhenTheTrackerWasLast() = assertTrue(!clash(Prefer.Newer, localLast = false).tookLocal)

    @Test
    fun preferLocalBeatsANewerRemoteEdit() = assertTrue(clash(Prefer.Local, localLast = false).tookLocal)

    @Test
    fun preferRemoteBeatsANewerLocalEdit() = assertTrue(!clash(Prefer.Remote, localLast = true).tookLocal)

    @Test
    fun theSameEditOnBothSidesIsNoConflict() {
        val issue = linked()
        board.update(t1, Patch(title = "same"))
        remote.edit(issue.ref.url) { it.copy(title = "same") }
        val report = sync()
        assertEquals(emptyList(), report.actions)
        assertEquals(emptyMap(), report.conflicts)
        assertQuiet()
    }

    @Test
    fun pushAndPullCarryOneDirectionAndLeaveTheRestForLater() {
        val issue = linked()
        board.update(t1, Patch(title = "local"))
        remote.edit(issue.ref.url) { it.copy(description = "remote") }
        sync(SyncOptions(direction = Direction.Push))
        assertEquals("local" to "remote", remote.of(t1).content.let { it.title to it.description })
        assertEquals("text", task().description)
        board.update(t1, Patch(priority = 0))
        remote.calls.clear()
        sync(SyncOptions(direction = Direction.Pull))
        assertEquals("remote", task().description)
        assertEquals(emptyList(), remote.calls)
        sync()
        assertEquals(0, remote.of(t1).content.priority)
        assertQuiet()
    }

    // ---- reopening

    @Test
    fun anIssueClosedOnTheTrackerIsNotReopenedByAnEdit() {
        val issue = linked()
        remote.edit(issue.ref.url) { it.copy(status = Status.Closed) }
        later()
        board.move(t1, Status.InProgress)
        sync(SyncOptions(prefer = Prefer.Local))
        assertEquals(Status.Closed to Status.Closed, task().status to remote.of(t1).content.status)
        board.claim(
            board
                .create(NewTask("x"))
                .task.value.id,
            "a1",
        )
        sync()
        assertQuiet()
    }

    @Test
    fun aTaskReopenedOnTheBoardReopensItsIssue() {
        linked()
        board.move(t1, Status.Done, "done it")
        sync()
        later()
        board.move(t1, Status.Todo)
        sync()
        assertEquals(Status.Todo to null, remote.of(t1).content.let { it.status to it.report })
        assertQuiet()
    }

    // ---- issues without a task

    @Test
    fun anIssueWithAnIdBecomesThatTaskAndItsNumberIsNotUsedAgain() {
        remote.open(Content("child", parent = id("T7"), status = Status.Done, report = "ok"), id("T7.2"))
        remote.open(Content("parent", "text", status = Status.InProgress, assignee = "bob", priority = 1), id("T7"))
        val report = sync()
        assertEquals(emptyList(), report.problems)
        assertEquals(2, report.actions.count { it.kind == Kind.TaskCreated })
        for (t in listOf("T7", "T7.2")) assertEquals(remote.of(id(t)).content, task(id(t)).content(), t)
        assertEquals(emptyList(), remote.calls)
        assertQuiet()
        assertEquals(
            listOf("T8", "T7.3"),
            listOf(NewTask("next"), NewTask("next", parent = id("T7"))).map {
                board
                    .create(it)
                    .task.value.id
                    .toString()
            },
        )
    }

    @Test
    fun aStrayGetsTheNextIdAndIsMarkedWithIt() {
        board.create(NewTask("a"))
        val stray = remote.open(Content("stray", "text", priority = 1))
        assertEquals(emptyList(), sync(SyncOptions(direction = Direction.Pull)).actions.filter { it.kind == Kind.TaskCreated })
        assertEquals(emptyList(), sync().problems)
        assertEquals(id("T2"), remote.issues.getValue(stray.ref.url).id)
        assertEquals(stray.content, task(id("T2")).content())
        assertQuiet()
    }

    @Test
    fun twoIssuesOfOneTaskAreReportedNotMixed() {
        linked()
        val copy = remote.open(Content("copy"), t1)
        val problem = sync().problems.single()
        assertEquals(copy.ref.url, problem.url)
        assertEquals(
            "a" to "copy",
            task().title to
                remote.issues
                    .getValue(copy.ref.url)
                    .content.title,
        )
    }

    // ---- deletions

    private fun delete(id: TaskId) = store.handRemove(id)

    @Test
    fun aTaskDeletedFromTheBoardClosesItsIssueAndStaysDeleted() {
        val issue = linked()
        delete(t1)
        assertEquals(listOf(Kind.IssueClosed), sync().actions.map { it.kind })
        assertEquals(
            Status.Closed to "deleted locally",
            remote.issues
                .getValue(issue.ref.url)
                .content
                .let { it.status to it.report },
        )
        assertQuiet()
        assertTrue(board.snapshot(Filter(all = true)).columns.all { it.cards.isEmpty() })
        remote.edit(issue.ref.url) { it.copy(status = Status.Todo, report = null) }
        assertEquals(listOf(Kind.TaskCreated), sync().actions.map { it.kind })
        assertEquals("a", task().title)
        assertQuiet()
    }

    @Test
    fun aTaskTheStoreCannotReadIsNotADeletedOne() {
        val issue = linked()
        delete(t1)
        store.warnings = listOf("T1-a.md: no id")
        assertTrue("T1-a.md" in sync().problems.single().message)
        assertEquals(
            Status.Todo,
            remote.issues
                .getValue(issue.ref.url)
                .content.status,
        )
    }

    @Test
    fun anIssueThatIsGoneLeavesTheTaskWithoutItsLink() {
        val issue = linked()
        remote.issues.remove(issue.ref.url)
        assertEquals(listOf(Kind.TaskUnlinked), sync(SyncOptions(direction = Direction.Pull)).actions.map { it.kind })
        assertEquals("a" to null, task().let { it.title to it.remote })
    }

    @Test
    fun anIssueThatIsOnlyNotListedIsNotGone() {
        val issue = linked()
        remote.unlisted += issue.ref.url
        board.update(t1, Patch(title = "b"))
        sync()
        assertEquals(
            "b" to issue.ref.url,
            remote.issues
                .getValue(issue.ref.url)
                .content.title to task().remote,
        )
        assertQuiet()
    }

    @Test
    fun aLinkToSomewhereElseIsLeftAlone() {
        board.create(NewTask("a", remote = "https://elsewhere.example/5"))
        assertEquals("https://elsewhere.example/5", sync().problems.single().url)
        assertEquals(emptyMap(), remote.issues)
    }

    // ---- failures

    @Test
    fun aRunThatDiesAfterCreatingAnIssueDoesNotCreateASecond() {
        board.create(NewTask("a"))
        remote.after = { if (it == "create T1") throw Crash("the process died") }
        assertFailsWith<Crash> { sync() }
        assertNull(task().remote)
        remote.after = {}
        sync()
        assertEquals(1, remote.issues.size)
        assertEquals(remote.of(t1).ref.url, task().remote)
        assertQuiet()
    }

    @Test
    fun aRunThatDiesWhileAdoptingAStrayDoesNotAdoptItTwice() {
        remote.open(Content("stray"))
        remote.before = { throw Crash("the process died") }
        assertFailsWith<Crash> { sync() }
        remote.before = {}
        sync()
        assertEquals(1, remote.issues.size)
        assertEquals(
            t1,
            remote.issues.values
                .single()
                .id,
        )
        assertEquals(1, board.snapshot().columns.sumOf { it.cards.size })
        assertQuiet()
    }

    @Test
    fun aFailedCallIsReportedAndTriedAgain() {
        linked()
        board.create(NewTask("other"))
        board.update(t1, Patch(title = "b"))
        remote.failOn("update T1 [title]")
        val report = sync()
        assertEquals(listOf(t1 to "update T1 [title] failed"), report.problems.map { it.id to it.message })
        assertNotNull(task(id("T2")).remote, "the other task is synced all the same")
        remote.before = {}
        sync()
        assertEquals("b", remote.of(t1).content.title)
        assertQuiet()
    }

    @Test
    fun aTaskThatChangesDuringTheRunWaitsForTheNext() {
        val issue = linked()
        remote.edit(issue.ref.url) { it.copy(title = "remote") }
        board.create(NewTask("first", priority = 0))
        val racing =
            object : Remote by remote {
                // T1 is merged after the board was read, and somebody writes it in between.
                override fun get(ref: IssueRef): Issue? {
                    board.update(t1, Patch(description = "meanwhile"))
                    return remote.get(ref)
                }
            }
        remote.unlisted += issue.ref.url
        val report = sync(with = racing)
        assertTrue("T1 changed" in report.problems.single().message)
        assertEquals("a" to "meanwhile", task().let { it.title to it.description })
        sync()
        assertEquals("remote" to "meanwhile", remote.of(t1).content.let { it.title to it.description })
        assertQuiet()
    }

    @Test
    fun aDryRunSaysWhatTheRunDoesAndWritesNothing() {
        linked()
        board.update(t1, Patch(title = "b"))
        board.create(NewTask("new"))
        remote.open(Content("stray"))
        remote.open(Content("known"), id("T9"))
        remote.edit(remote.of(t1).ref.url) { it.copy(description = "remote") }
        val before = Triple(store.commitCount, state.text, remote.issues.toMap())
        val plan = sync(SyncOptions(dryRun = true))
        assertEquals(before, Triple(store.commitCount, state.text, remote.issues.toMap()))
        assertEquals(emptyList(), remote.calls)
        val done = sync()
        assertEquals(
            plan.actions.map { it.kind to it.fields }.toSet(),
            done.actions
                .filter { it.id in setOf(t1, id("T2")) || it.kind == Kind.TaskCreated }
                .map { it.kind to it.fields }
                .toSet(),
        )
    }

    // ---- the state

    @Test
    fun aFieldTheTrackerCannotHoldStaysOnTheBoard() {
        val small = FakeRemote(clock, Field.entries.toSet() - Field.Priority - Field.Parallel)
        board.create(NewTask("a", priority = 0, parallel = true))
        assertEquals(setOf(Field.Priority, Field.Parallel), sync(with = small).notSynced)
        small.edit(small.of(t1).ref.url) { it.copy(title = "b", priority = 4) }
        sync(with = small)
        assertEquals(Triple("b", 0, true), task().let { Triple(it.title, it.priority, it.parallel) })
        // Once the tracker can hold it, the board's value is the one that was set.
        val full = FakeRemote(clock).also { it.issues += small.issues.mapValues { (_, i) -> i.copy(content = i.content.copy(priority = 2)) } }
        sync(with = full)
        assertEquals(0 to 0, task().priority to full.of(t1).content.priority)
    }

    @Test
    fun aLostStateMergesWithoutUndoingWork() {
        val issue = linked()
        remote.edit(issue.ref.url) { it.copy(status = Status.Done, report = "merged") }
        board.update(t1, Patch(priority = 0))
        state.text = null
        sync()
        assertEquals(Triple(Status.Done, "merged", 0), task().let { Triple(it.status, it.report, it.priority) })
        assertEquals(task().content(), remote.of(t1).content)
        assertQuiet()
    }

    @Test
    fun theStateOfAnotherProjectIsRefused() {
        linked()
        val other =
            object : Remote by remote {
                override val target = "other/name"
            }
        assertEquals("invalid", assertFailsWith<BoardException> { sync(with = other) }.code)
        state.text = state.text?.replace("\"version\":1", "\"version\":2")
        assertEquals("invalid", assertFailsWith<BoardException> { sync() }.code)
        for (broken in listOf("", "{", "[]", """{"version":1}""", """{"version":1,"remote":{"kind":"fake","target":"owner/name"},"tasks":{"T1":{}}}""")) {
            state.text = broken
            assertEquals("invalid", assertFailsWith<BoardException>(broken) { sync() }.code)
        }
        assertEquals(1, remote.issues.size)
    }

    @Test
    fun theJournalNamesTheSyncAsTheWriter() {
        val issue = linked()
        val from = board.snapshot().seq
        remote.edit(issue.ref.url) { it.copy(title = "b", status = Status.InProgress, assignee = "bob") }
        sync()
        val changes: List<Change> = board.changes(from).changes
        assertEquals(listOf("update" to "sync:fake", "claim" to "sync:fake"), changes.map { it.op to it.actor })
        board.update(t1, Patch(title = "c"), Write(actor = "me"))
        assertEquals(
            "me",
            board
                .changes(0)
                .changes
                .last()
                .actor,
        )
    }
}
