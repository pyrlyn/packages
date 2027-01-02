package pyrlyn.taskboard.sync

import kotlinx.serialization.json.JsonElement
import pyrlyn.taskboard.Board
import pyrlyn.taskboard.BoardException
import pyrlyn.taskboard.BoardOptions
import pyrlyn.taskboard.Boards
import pyrlyn.taskboard.NewTask
import pyrlyn.taskboard.Op
import pyrlyn.taskboard.Patch
import pyrlyn.taskboard.Status
import pyrlyn.taskboard.Store
import pyrlyn.taskboard.Task
import pyrlyn.taskboard.TaskId
import pyrlyn.taskboard.Versioned
import pyrlyn.taskboard.Write

data class SyncOptions(
    val direction: Direction = Direction.Both,
    val prefer: Prefer = Prefer.Newer,
    /** Create issues for done and closed tasks too. */
    val all: Boolean = false,
    /** Say what would happen and write nothing, on either side. */
    val dryRun: Boolean = false,
)

/** One thing a run did, or would do in a dry run. */
data class SyncAction(
    val kind: Kind,
    /** Null for a stray in a dry run, which has no id yet. */
    val id: TaskId?,
    val url: String?,
    val fields: Set<Field> = emptySet(),
) {
    enum class Kind {
        IssueCreated,
        IssueUpdated,

        /** The task was deleted from the board. */
        IssueClosed,
        TaskCreated,
        TaskUpdated,

        /** The issue is gone; the task stays, without its link. */
        TaskUnlinked,
    }
}

/** A task or issue the run left alone, and why. Nothing of it was agreed on, so the next run tries again. */
data class SyncProblem(
    val id: TaskId?,
    val url: String?,
    val message: String,
)

data class SyncReport(
    val actions: List<SyncAction>,
    val conflicts: Map<TaskId, List<FieldConflict>>,
    val problems: List<SyncProblem>,
    /** Fields the tracker cannot hold; they stay on the board. */
    val notSynced: Set<Field>,
)

/**
 * Keeps the board in [store] and the issues of [remote] the same. [state] remembers what both sides agreed on last, so a
 * change is told from a difference. The board's lock is not held while the tracker is asked: every local write names the
 * rev it was decided on, and a task that changed in between waits for the next run.
 */
class Sync(
    private val store: Store,
    private val remote: Remote,
    private val state: SyncStore,
    private val board: BoardOptions = BoardOptions(),
) {
    /** One run. Fails when the board, the state or the list of issues cannot be read; what fails for one task is in the report. */
    fun run(options: SyncOptions = SyncOptions()): SyncReport = state.locked { file -> SyncRun(store, Boards.open(store, board), remote, file, options).run() }
}

private class SyncRun(
    private val store: Store,
    private val board: Board,
    private val remote: Remote,
    private val file: SyncFile,
    private val options: SyncOptions,
) {
    private val actor = "sync:${remote.kind}"
    private val fields = remote.stores
    private val links =
        file
            .read()
            ?.let { SyncState.decode(remote, it) }
            .orEmpty()
            .toMutableMap()
    private val actions = mutableListOf<SyncAction>()
    private val conflicts = mutableMapOf<TaskId, List<FieldConflict>>()
    private val problems = mutableListOf<SyncProblem>()

    /** Tasks this run made from strays; they are not in the tasks it read before. */
    private val adopted = mutableSetOf<TaskId>()

    private fun tasks() =
        store
            .snapshot()
            .tasks()
            .associateBy { it.value.id }

    fun run(): SyncReport {
        // The slow side first, so the board is as fresh as it can be when the two are compared.
        val listed = remote.list()
        val before = tasks()
        val issues = match(listed, before)
        if (options.direction.pull) {
            for ((id, issue) in issues.entries.sortedBy { it.key }) if (id !in before && id !in adopted && isNew(id, issue)) attempt(id, issue.ref.url) { import(id, issue) }
        }
        val now = if (options.dryRun) before else tasks()
        for (id in (now.keys + links.keys).sorted()) {
            val issue = issues[id]
            attempt(id, issue?.ref?.url ?: links[id]?.ref?.url) { one(id, now[id], issue) }
        }
        return SyncReport(actions, conflicts, problems, Field.entries.toSet() - fields)
    }

    /** Runs [body]; a failure is this task's alone, and its base stays where it was. */
    private fun attempt(
        id: TaskId?,
        url: String?,
        body: () -> Unit,
    ) {
        try {
            body()
        } catch (e: BoardException) {
            problems += SyncProblem(id, url, e.error.message)
        }
    }

    /** Finds the task of each issue: by the last sync, by the task's link, then by what the issue says. Strays get a task. */
    private fun match(
        listed: List<Issue>,
        tasks: Map<TaskId, Versioned<Task>>,
    ): Map<TaskId, Issue> {
        val linked = tasks.values.mapNotNull { t -> t.value.remote?.let { it to t.value.id } }.toMap() + links.map { (id, link) -> link.ref.url to id }
        val found = mutableMapOf<TaskId, Issue>()
        val (known, others) = listed.partition { it.ref.url in linked }
        for (issue in known) found[linked.getValue(issue.ref.url)] = issue
        for (issue in others) {
            val id = issue.id
            when {
                id == null -> attempt(null, issue.ref.url) { adopt(issue)?.let { found[it] = issue } }
                id in found || tasks[id]?.value?.remote != null || id in links -> problems += SyncProblem(id, issue.ref.url, "another issue already belongs to $id")
                else -> found[id] = issue
            }
        }
        return found
    }

    /** A stray becomes a task under the next free id. The merge that follows gives it the rest and marks the issue. */
    private fun adopt(issue: Issue): TaskId? {
        if (options.direction != Direction.Both) return null
        val id = if (options.dryRun) null else create(issue, null).also { adopted += it }
        actions += SyncAction(SyncAction.Kind.TaskCreated, id, issue.ref.url)
        return id
    }

    /** A deleted task's issue is new again only once somebody reopened it. */
    private fun isNew(
        id: TaskId,
        issue: Issue,
    ): Boolean {
        val link = links[id] ?: return true
        return link.deleted && issue.content.status.isActive
    }

    private fun import(
        id: TaskId,
        issue: Issue,
    ) {
        if (!options.dryRun) {
            create(issue, id)
            forget(id)
        }
        actions += SyncAction(SyncAction.Kind.TaskCreated, id, issue.ref.url)
    }

    /** Only what needs no other task; parents and blockers may be imported later in the same run. */
    private fun create(
        issue: Issue,
        id: TaskId?,
    ) = board
        .create(NewTask(issue.content.title, issue.content.description, remote = issue.ref.url, id = id), Write(actor = actor))
        .task.value.id

    private fun one(
        id: TaskId,
        task: Versioned<Task>?,
        listed: Issue?,
    ) {
        val link = links[id]
        // An issue that is not listed may have lost its mark; only the tracker's own word makes it gone.
        val issue = listed ?: link?.takeIf { !it.deleted }?.let { remote.get(it.ref) }
        when {
            task == null -> if (link != null && !link.deleted) deleted(id, link, issue)
            issue != null -> both(task, issue, link)
            link != null -> if (options.direction.pull) unlink(task, link)
            task.value.remote != null -> problems += SyncProblem(id, task.value.remote, "the linked issue is not one of ${remote.target}'s; clear the link to get a new issue")
            options.direction.push && (options.all || task.value.status.isActive) -> publish(task)
        }
    }

    private fun publish(task: Versioned<Task>) {
        val id = task.value.id
        if (options.dryRun) {
            actions += SyncAction(SyncAction.Kind.IssueCreated, id, null)
            return
        }
        val content = task.value.content()
        val issue = remote.create(id, content)
        // The link first: with it, or with the id on the issue, a run that dies here leaves nothing to create twice.
        board.update(id, Patch(remote = issue.ref.url), Write(actor = actor))
        actions += SyncAction(SyncAction.Kind.IssueCreated, id, issue.ref.url)
        remember(id, Link(issue.ref, content.values(fields), issue.updated))
    }

    private fun both(
        task: Versioned<Task>,
        issue: Issue,
        link: Link?,
    ) {
        val id = task.value.id
        val local = task.value.content()
        val localWins =
            when (options.prefer) {
                Prefer.Local -> true
                Prefer.Remote -> false
                Prefer.Newer -> task.value.updated >= issue.updated
            }
        val merged = merge(local.values(fields), issue.content.asBoardValues(fields), link?.base.orEmpty(), localWins, options.direction)
        if (merged.conflicts.isNotEmpty()) conflicts[id] = merged.conflicts
        val relink = task.value.remote != issue.ref.url && options.direction.pull
        val remark = issue.id != id && options.direction.push
        if (!options.dryRun) {
            // The board first: when it refuses, the tracker must not hear of a merge that did not happen.
            if (merged.toLocal.isNotEmpty() || relink) board.batch(localOps(task, merged.toLocal, issue.ref.url.takeIf { relink }), Write(actor = actor))
            if (merged.toRemote.isNotEmpty() || remark) writeRemote(id, issue.ref, local.with(merged.toLocal), merged.toRemote, remark)
            remember(id, Link(issue.ref, merged.base, issue.updated))
        }
        if (merged.toLocal.isNotEmpty() || relink) actions += SyncAction(SyncAction.Kind.TaskUpdated, id, issue.ref.url, merged.toLocal.keys)
        if (merged.toRemote.isNotEmpty() || remark) actions += SyncAction(SyncAction.Kind.IssueUpdated, id, issue.ref.url, merged.toRemote.keys)
    }

    private fun writeRemote(
        id: TaskId,
        ref: IssueRef,
        content: Content,
        changes: Values,
        remark: Boolean,
    ) {
        val moved = Field.Status in changes || Field.Report in changes
        val edited = changes.keys - setOf(Field.Status, Field.Report)
        if (edited.isNotEmpty() || remark) remote.update(ref, id, content, edited)
        if (moved) remote.move(ref, content.status, content.report)
    }

    /** One batch, so a task takes all of its changes or none. Its first step carries the rev the merge was decided on. */
    private fun localOps(
        task: Versioned<Task>,
        changes: Map<Field, JsonElement>,
        url: String?,
    ): List<Op> {
        val old = task.value.content()
        val new = old.with(changes)
        val id = task.value.id
        val patch =
            Patch(
                title = new.title.takeIf { it != old.title },
                description = new.description.takeIf { it != old.description },
                priority = new.priority.takeIf { it != old.priority },
                parent = new.parent.takeIf { it != old.parent },
                clearParent = new.parent == null && old.parent != null,
                parallel = new.parallel.takeIf { it != old.parallel },
                remote = url,
                addBlockedBy = new.blockedBy.toSet() - old.blockedBy.toSet(),
                removeBlockedBy = old.blockedBy.toSet() - new.blockedBy.toSet(),
                addConflictsWith = new.conflictsWith.toSet() - old.conflictsWith.toSet(),
                removeConflictsWith = old.conflictsWith.toSet() - new.conflictsWith.toSet(),
            )
        return listOfNotNull(Op.Update(id, patch, ifRev = task.rev), status(id, old, new))
    }

    /** The board's own operation for a new status or holder. It refuses to take a task from an agent whose lease is live. */
    private fun status(
        id: TaskId,
        old: Content,
        new: Content,
    ): Op? {
        val holder = new.assignee
        return when {
            new.status == Status.InProgress && holder != null && holder != old.assignee -> Op.Claim(id, holder)
            new.status != old.status || new.report != old.report -> Op.Move(id, new.status, new.report.takeIf { !new.status.isActive })
            else -> null
        }
    }

    private fun deleted(
        id: TaskId,
        link: Link,
        issue: Issue?,
    ) {
        if (!options.direction.push) return
        // A file the store could not read looks like a deleted task, and closing its issue would be wrong.
        store
            .snapshot()
            .warnings()
            .firstOrNull()
            ?.let { refuse("$id is not on the board, but the board has files it cannot read ($it); its issue stays open") }
        val open = issue != null && issue.content.status.isActive
        if (open) actions += SyncAction(SyncAction.Kind.IssueClosed, id, link.ref.url)
        if (options.dryRun) return
        if (open) remote.move(link.ref, Status.Closed, "deleted locally")
        if (issue == null) forget(id) else remember(id, link.copy(deleted = true))
    }

    private fun unlink(
        task: Versioned<Task>,
        link: Link,
    ) {
        val id = task.value.id
        if (!options.dryRun) {
            if (task.value.remote != null) board.update(id, Patch(remote = ""), Write(actor = actor))
            forget(id)
        }
        actions += SyncAction(SyncAction.Kind.TaskUnlinked, id, link.ref.url)
    }

    private fun remember(
        id: TaskId,
        link: Link,
    ) {
        if (links[id] == link) return
        links[id] = link
        save()
    }

    private fun forget(id: TaskId) {
        if (links.remove(id) != null) save()
    }

    /** After every task, so a run that dies has lost nothing it finished. */
    private fun save() = file.write(SyncState.encode(remote, links))
}
