---
title: pyrlyn-taskboard
tags:
  - packages
  - module
---

# pyrlyn-taskboard

The engine of rtok's task board as a Kotlin Multiplatform library. Its `Board` lets many
clients (threads, processes, agents) read and write one board in parallel without losing each
other's work.

- Directory: [`pyrlyn-taskboard/`](../../pyrlyn-taskboard)
- Group: `pyrlyn.taskboard`
- Targets: macosArm64, linuxX64, linuxArm64, mingwX64
- Depends on: kotlinx-serialization-json, kotlinx-coroutines-core and
  `org.kotlincrypto.hash:sha2` in `:core`; [[pyrlyn-kit]] (`:fs`, `:yaml-aot`) in `:files` and
  (`:http`) in `:github`;
  [[shared-settings]] for the build

## Modules

| Module | Coordinate | Holds |
| --- | --- | --- |
| `:core` | `pyrlyn.taskboard:core` | The model (`Task`, `Status`, `TaskId`, `Rev`, `Patch`, `Op`, `Write`), the JSON codec, the `Store` SPI and the engine behind `Board`. No platform code. |
| `:testing` | `pyrlyn.taskboard:testing` | `MemoryStore` (a real in-memory store whose lock is a real mutex), `FakeClock`, the `Race` kit |
| `:files` | `pyrlyn.taskboard:files` | `FileStore(dir)`: a board as a folder of Markdown files. Native source sets only. |
| `:rpc` | `pyrlyn.taskboard:rpc` | JSON-RPC 2.0 over any `Board`, without a transport: `RpcServer`, `BoardClient` and the OpenRPC document. No platform code. |
| `:sync` | `pyrlyn.taskboard:sync` | The `Remote` interface a tracker implements and `Sync`, the two-way merge with it. No platform code. |
| `:github` | `pyrlyn.taskboard:github` | `GithubTracker`: the issues of a GitHub repository as a `Remote`. No platform code; the host gives the HTTP client and the token. |

A `Store` only reads, locks and writes; the engine owns every rule.

```mermaid
flowchart LR
    clients["Clients<br/>threads, processes, agents"] --> board["Board (:core)"]
    far["BoardClient (:rpc)"] -- "JSON-RPC 2.0, the host's transport" --> server["RpcServer (:rpc)"]
    server --> board
    board --> spi["Store SPI"]
    spi --> mem["MemoryStore (:testing)"]
    spi --> files["FileStore (:files)"]
    files --> kit["pyrlyn-kit :fs, :yaml-aot"]
```

## What the engine guarantees

- **Revisions.** Every task read carries a `rev`. `Write(ifRev = rev)` is a strict
  compare-and-set; `Write(baseRev = rev)` merges unless a field it sets changed since that
  revision.
- **Atomic operations.** `create`, `update`, `move`, `claim` and `release` each run under one
  lock hold. `claim(null, agent)` picks the next ready task and claims it in the same hold.
- **Batches.** `batch(ops)` applies all operations or none.
- **Idempotency keys.** A retried write with the same `key` returns the first result.
- **Leases.** A claim is a lease with a TTL; an expired lease can be taken over.
- **Journal.** Every change is journaled; `changes(since)` and `watch(since)` feed clients.

Failures are one `BoardException` with a stable `code`: `not_found`, `conflict`, `claimed`,
`invalid`, `key_reused`, `busy`, `remote`.

## The file store

`FileStore` keeps one folder per status (`todo`, `in-progress`, `done`, `closed`) with one
`<ID>-<slug>.md` file per task, a `.lock` file, and engine state under `.state/`. Reads take
no lock; writes hold an exclusive `flock` on `.lock`. A commit is planned in
`.state/txn.json` first and replayed by the next lock holder if the process dies part-way.
Network file systems are not supported. The package
[README](../../pyrlyn-taskboard/README.md) documents the file format and its limits in
detail.

## JSON-RPC

`RpcServer` serves any `Board` over JSON-RPC 2.0 and `BoardClient` is that board on the other end
of the connection. The host moves the messages and decides who may connect. Requests of one
connection take effect in order; a `board.changes` that waits does not hold up the others, and
`board.subscribe` sends changes as `board.changed` notifications. A board failure keeps its
stable code in `error.data.code`.

[`openrpc.json`](../../pyrlyn-taskboard/rpc/openrpc.json) describes the methods. It is built from
the table the server uses, and a test keeps the checked-in file equal to it.

## Sync with a tracker

`Sync` merges a board with the issues of one tracker, field by field, against the values both
sides agreed on last. A field both sides changed is settled by `prefer` (`Newer`, `Local` or
`Remote`) and listed in the report. Issues with an id become tasks under that id, strays get the
next free one, and a task deleted from the board closes its issue. The package
[README](../../pyrlyn-taskboard/README.md) has every rule. `GithubTracker` is the first tracker; it writes
tasks the way rtok's own board does.

## Planned

From the package's [roadmap](../../pyrlyn-taskboard/roadmap.md), approved and not built yet:
a file for the sync state, and tracker modules for GitLab, Linear and Jira.

See also the package [AGENTS.md](../../pyrlyn-taskboard/AGENTS.md) and
[plan](../../pyrlyn-taskboard/plan/README.md).
