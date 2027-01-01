package pyrlyn.taskboard.sync

import pyrlyn.taskboard.BoardError
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.testing.FakeClock

/** The process died: nothing after this call happens, and nothing catches it but the test. */
internal class Crash(
    message: String,
) : Error(message)

/** A tracker in memory. Its issues are what a person there sees and edits; [calls] is every write the sync made. */
internal class FakeRemote(
    private val clock: FakeClock,
    override val stores: Set<Field> = Field.entries.toSet(),
) : Remote {
    override val kind = "fake"
    override val target = "owner/name"

    val issues = mutableMapOf<String, Issue>()
    val calls = mutableListOf<String>()
    private var number = 0L

    /** Called with the name of a write before and after it happens; throws to fail it. */
    var before: (String) -> Unit = {}
    var after: (String) -> Unit = {}

    /** Issues the tracker still has but no longer lists for the board. */
    val unlisted = mutableSetOf<String>()

    fun failOn(call: String) {
        before = { if (it == call) throw BoardException(BoardError.Remote("$call failed")) }
    }

    /** A person on the tracker opens an issue. */
    fun open(
        content: Content,
        id: TaskId? = null,
    ): Issue {
        val n = ++number
        val issue = Issue(IssueRef("https://tracker.example/$n", n, "node-$n"), id, content, clock.now())
        issues[issue.ref.url] = issue
        return issue
    }

    /** A person on the tracker edits an issue. */
    fun edit(
        url: String,
        change: (Content) -> Content,
    ) {
        val issue = issues.getValue(url)
        issues[url] = issue.copy(content = change(issue.content), updated = clock.now())
    }

    fun of(id: TaskId): Issue = issues.values.single { it.id == id }

    private fun <T> write(
        call: String,
        body: () -> T,
    ): T {
        before(call)
        calls += call
        return body().also { after(call) }
    }

    override fun list() = issues.values.filter { it.ref.url !in unlisted }

    override fun get(ref: IssueRef) = issues[ref.url]

    override fun create(
        id: TaskId,
        content: Content,
    ) = write("create $id") { open(Content("").with(content.values(stores)), id) }

    override fun update(
        ref: IssueRef,
        id: TaskId,
        content: Content,
        changed: Set<Field>,
    ) = write("update $id ${changed.sorted().map { it.wire }}") {
        check(Field.Status !in changed && Field.Report !in changed)
        edit(ref.url) { it.with(content.values(changed)) }
        issues[ref.url] = issues.getValue(ref.url).copy(id = id)
    }

    override fun move(
        ref: IssueRef,
        status: Status,
        report: String?,
    ) = write("move ${ref.number} $status") { edit(ref.url) { it.copy(status = status, report = report) } }
}

internal class MemorySyncStore : SyncStore {
    var text: String? = null
    var writes = 0
    private var busy = false

    override fun <T> locked(body: (SyncFile) -> T): T {
        if (busy) throw BoardException(BoardError.Busy())
        busy = true
        try {
            return body(
                object : SyncFile {
                    override fun read() = text

                    override fun write(text: String) {
                        writes++
                        this@MemorySyncStore.text = text
                    }
                },
            )
        } finally {
            busy = false
        }
    }
}
