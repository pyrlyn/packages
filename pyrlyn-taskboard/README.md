# pyrlyn-taskboard

The engine of rtok's task board: a Kotlin Multiplatform library whose `Board` lets many clients (threads, processes,
agents) read and write one board in parallel without losing each other's work.

- **Revisions.** Every task read carries a `rev`, a short hash of what the store holds for it. `Write(ifRev = rev)` is a
  strict compare-and-set; `Write(baseRev = rev)` merges: it applies unless a field it sets changed since that revision.
  Without either, a patch applies field by field.
- **Atomic operations.** `create`, `update`, `move`, `claim`, `release` each run under one lock hold. `claim(null, agent)`
  picks the next ready task and claims it in the same hold.
- **Batches.** `batch(ops)` validates and applies all operations or none; steps refer to earlier creates by `Ref`.
- **Idempotency keys.** A retried write with the same `key` returns the first result (`replayed = true`).
- **Leases.** A claim is a lease with a TTL; claiming again renews it, an expired lease can be taken over, and a
  `liveness` hook keeps a lease whose holder is still running.
- **Journal.** Every change is journaled; `changes(since)` and `watch(since)` feed clients, and hand edits of the store
  are noticed and journaled as `external`.

Nothing is published. Include the build from a checkout of [pyrlyn/packages](https://github.com/pyrlyn/packages) found
in a `packages/` directory above yours, as `pyrlyn-kit` is:

```kotlin
// settings.gradle.kts, in pluginManagement { } next to the other sharedBuild() calls
includeBuild(sharedBuild("pyrlyn-taskboard", "KOTLIN_TASKBOARD_DIR"))
```

```kotlin
// build.gradle.kts
sourceSets.commonMain.dependencies { implementation("pyrlyn.taskboard:core") }
sourceSets.commonTest.dependencies { implementation("pyrlyn.taskboard:testing") }
```

```kotlin
val board = Boards.open(store, BoardOptions(idPrefix = "R"))

val a = board.create(NewTask("Port the parser"), Write(key = "req-42")).task      // Versioned<Task>: task + rev
board.update(a.value.id, Patch(title = "Port the TOML parser"), Write(baseRev = a.rev))
val mine = board.claim(null, agent = "a1")                                         // next ready task, or null
board.move(a.value.id, Status.Done, report = "ported", write = Write(actor = "a1"))
board.batch(listOf(Op.Create(NewTask("parent"), ref = "p"), Op.Create(NewTask("child", parent = Ref("p")))))
val page = board.changes(since = 0)                                                // ChangePage(seq, changes, reset)
```

A `Store` only reads, locks and writes; the engine owns every rule. `MemoryStore` in `:testing` is a real in-memory
store (its lock is a real mutex, so threads race for real) and `Race.run` starts N clients at once.

### State blobs

The engine keeps its state in blobs a store holds by name (`StateNames`). A host may read them, and may seed `ids`
through `store.locked { it.commit(Commit(state = mapOf(StateNames.IDS to text))) }`.

- **`ids`**: the last number handed out per parent, `{"": 41, "R12": 3}` (`""` is the top level, counted across every
  prefix). A new id is one past the larger of the counter and the highest number on the board, so the counter only
  remembers ids of deleted tasks. A host moving a board from another numbering seeds it once, before the first create,
  and only when `state("ids")` is null.
- **`leases`**, **`keys`**, **`index`**, **`journal`**: the engine's own; their formats may change between versions.

A blob that does not parse is reported (through `BoardOptions.warn` and the call's warnings) and rebuilt on the next
write.

## `:files`: a board in a folder

`FileStore(dir)` keeps a board as Markdown files, in the layout rtok's board writes, so `Boards.open(FileStore(dir),
options)` reads and replaces it. Native targets only (it needs pyrlyn-kit's `fs` and `yaml-aot`).

```
<dir>/todo/R12-port-the-parser.md       one folder per status: todo, in-progress, done, closed
<dir>/.gitignore                        ".lock\n.state/\n.sync/\n", written only when missing
<dir>/.lock                             the lock file
<dir>/.state/ids.json, leases.json, keys.json, index.json, journal.jsonl, txn.json
```

- **A file** is `<ID>-<slug>.md` (the old `<ID> - <slug>.md` is read too): front matter `id`, `title`, `created`,
  `updated` (ISO 8601 UTC; unix seconds are read too, a missing time is the file's mtime), then only when set `parent`,
  `priority` (not when 2), `assignee`, `blocked_by`, `conflicts_with`, `parallel`, `remote`, then the task's unknown keys.
  The body is the description, then the closing report under a final `## Report` heading. There is no `status` key: the
  folder is the status, and a `status:` key in a file is ignored (with a warning when it disagrees).
  The id in the front matter is the truth; a file whose name says another id is skipped with a warning.
- **Limits of the format.** A description or report with a line that is exactly `## Report` cannot be told from the
  heading, so a write refuses it (`invalid`) before touching anything. Leading and trailing whitespace of the description
  and report is not kept. Unknown front matter keys are kept as values, rewritten in flow style (`labels: ["a","b"]`),
  so **comments inside them are lost** when the board rewrites the file; comments elsewhere in a file are lost as well,
  because the whole file is regenerated.
- **Reads take no lock and create nothing.** A missing folder is an empty board. Unknown folders, loose task files
  outside a column, unparseable files and mismatched names are skipped and listed in `warnings()`. Two files with one id
  (a hand copy, or a move a crash interrupted): the newer `updated` wins, a tie goes to the later column, and the next
  write by the board removes the other copy. The `rev` of a task hashes its column and its file bytes, so a hand move
  changes it.
- **Writes take the lock.** `FileStore.locked` holds an exclusive `flock` on `<dir>/.lock`, taken by every call on its own
  file, so threads and processes on one folder exclude each other (`busy` when it stays taken for the timeout). Network
  file systems are not supported.
- **A commit is all or nothing, across a crash.** It plans every file it will write or remove, writes the plan to
  `.state/txn.json` (fsynced), applies it (task files, then removals, then state blobs, then appended journal lines)
  and deletes the plan. If the process dies in between, the next lock holder replays the plan first; every step can be
  repeated, and an append counts from the length the blob had, so nothing is added twice. Journal lines are added to the
  end of the file without an fsync, so a power loss (not a process crash) may drop the journal's tail but never a task. A reader that takes no lock can
  still see a commit half applied (files are replaced one by one, each atomically, never half written). A commit never
  overwrites or removes a file it could not read: it fails with `invalid` and names the file. A plan that does not
  parse or names a file outside the board is not replayed; the write fails with `invalid` and leaves it for you to check.

## `:rpc`: a board over JSON-RPC 2.0

`RpcServer` answers JSON-RPC 2.0 messages from any `Board`, and `BoardClient` is the same board on the other end, with
suspend functions. Neither moves bytes: the host reads and writes the messages (lines on stdio, WebSocket text frames)
and owns the process, the socket and who may connect.

```kotlin
val connection = RpcServer(boards = { repo -> openBoard(repo) }).connect(scope) { socket.send(it) }
for (message in socket) connection.receive(message)
connection.close()
```

```kotlin
val client = BoardClient(repo = "/src/app") { socket.send(it) }   // the reader calls client.receive(message)
val task = client.create(NewTask("Port the parser")).task
client.watch(since = 0).collect { event -> /* WatchEvent.Changed or WatchEvent.Reset */ }
```

[`rpc/openrpc.json`](rpc/openrpc.json) describes every method, parameter, result and error, and the server answers it
to `rpc.discover`. It comes from the method table the server uses, and a test fails when the file is out of date (its
message holds the new document).

- **Methods.** `board.snapshot`, `task.get`, `task.create`, `task.update`, `task.move`, `task.claim`, `task.release`,
  `task.batch`, `board.changes`, `board.subscribe`, `board.unsubscribe`, `rpc.discover`. Parameters go by name; one the
  method does not have is refused, so a misspelt `if_rev` never turns a guarded write into a plain one. `repo` names the
  project directory, and the host decides which board that is.
- **Errors.** A board failure keeps its stable code in `error.data.code`, next to its details (the current task of a
  `conflict`, the holder of a `claimed`, the step `op` of a batch). `error.code` is -32001 `not_found`, -32002
  `conflict`, -32003 `claimed`, -32004 `key_reused`, -32005 `busy`, -32006 `remote` and the standard -32602 for
  `invalid`.
- **Order.** Requests of one connection take effect in the order they came. Only a `board.changes` with `wait_s` (up to
  30 seconds) is served on the side, so a long poll does not hold up the requests behind it.
- **Changes.** `board.subscribe` sends each change as a `board.changed` notification with the `subscription` and one of
  `change`, `reset` (the seq to go on from after reading the board again) and `error` (the subscription ended).

## `:sync`: a board and a tracker, both ways

`Sync` keeps a board and the issues of one tracker the same. A tracker implements `Remote` (`list`, `get`, `create`,
`update`, `move`); the host gives it a `SyncStore`, the file `.sync/<remote>.json` next to a board in a folder, which
it must lock and replace in one step. `:github` is the first tracker; no file-backed `SyncStore` is in the package yet.

```kotlin
val report = Sync(store, remote, syncStore, BoardOptions(idPrefix = "R")).run(SyncOptions(prefer = Prefer.Newer))
report.actions; report.conflicts; report.problems                                  // dryRun = true writes nothing
```

- **Merge by field.** The sync state holds the values both sides agreed on last. A field one side changed goes to the
  other side; a field both sides changed differently is a conflict, listed in the report and settled by `prefer`:
  `Newer` (by the task's and the issue's `updated`), `Local` or `Remote`. Without an agreed value, the side that is not
  at the default wins. Fields outside `Remote.stores` stay on the board and are listed as `notSynced`.
- **New on one side.** An active task gets an issue (`all = true`: every task). An issue with an id becomes that task
  under the same id. An issue without one, a stray, gets the next free id and is marked with it.
- **Gone on one side.** A task deleted from the board closes its issue as `closed`, "deleted locally", and is not
  created again unless somebody reopens the issue. While the store reports files it cannot read, no issue is closed. An
  issue the tracker no longer has leaves the task in place without its link, and the next run gives an active task a new
  issue.
- **Closed stays closed.** An issue closed on the tracker is reopened only when the task had been finished at the last
  sync and the board has moved it back since.
- **Held tasks.** The board's own rules apply to what comes in, so a task is never taken from an agent whose lease is
  live. Such a task, and any other whose write is refused, is listed in `problems`, and the next run tries again.
- **Direction.** `Push` writes only to the tracker, `Pull` only to the board; strays are taken in by `Both` alone.
- **Crashes and races.** The board's lock is not held while the tracker is asked. Each local write is one batch that
  names the `rev` the merge was decided on, and the state is saved after each task. A run that dies after creating an
  issue finds it again by its id and does not create a second one. Writes are journaled as `sync:<kind>`.

## `:github`: the issues of a repository

```kotlin
val remote = GithubTracker(httpClient, "owner/name", token)     // an http.HttpClient of pyrlyn-kit
```

- **Which issues.** Those with the label `rtok` (`GithubOptions.label`), open and closed; pull requests are left out. To
  hand an issue to the board, give it that label.
- **How a task looks.** The title is `R12. Ship it`, and labels hold the rest, as rtok's own board writes them:
  `rtok:R12`, `rtok:p:0` (not for priority 2), `rtok:owner:<assignee>`, `rtok:needs:R3`, `rtok:conflicts:R4`,
  `rtok:parallel`, `rtok:in-progress`. Done closes the issue as completed, closed as not planned. All other labels stay.
- **Not synced.** The parent, which would take one more request per issue. The report becomes a comment when the issue is
  closed and is not read back.
- **Access.** GitHub drops the labels of an issue made without write access and says nothing. The tracker asks for the
  access once and creates nothing without it; otherwise every run would create the issue again.
- **Limits.** Two writes are a second apart (`writeGap`). After GitHub refused a call for its rate, the tracker sends
  nothing for a minute, so the rest of the run ends up in `problems` and the next run continues.

Failures are one `BoardException` with a stable `code`: `not_found`, `conflict`, `claimed`, `invalid`, `key_reused`,
`busy`, `remote`.
