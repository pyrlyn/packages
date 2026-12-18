---
title: pyrlyn-snapshot
tags:
  - packages
  - module
---

# pyrlyn-snapshot

Snapshot assertions for Kotlin Multiplatform, written after Rust's
[insta](https://insta.rs). Snapshots use insta's `.snap` format, so a project ported from
Rust keeps its `.snap` files.

- Directory: [`pyrlyn-snapshot/`](../../pyrlyn-snapshot)
- Module: `:snapshot`, coordinate `pyrlyn.snapshot:snapshot`, package `snapshot`
- Targets: jvm, macosArm64, linuxX64, linuxArm64, mingwX64, wasmJs (Node)
- Depends on: nothing at run time; [[shared-settings]] for the build

## Entry points

- `assertSnapshot(name, actual, expression?)`: compares with `<dir>/<prefix>__<name>.snap`.
- `assertDebugSnapshot(name, value)`: the same over a multi-line `toString()`.
- `assertInlineSnapshot(actual, expected)`: compares with a literal, ignoring its indentation.
- `withSettings(SnapshotSettings(...)) { }`: directory, name prefix, header `source`,
  redactions and update mode.
- `SnapFile`, `lineDiff`, `normalize`: the file format and the diff, for tools.

## Configuration

| Variable | Effect |
| --- | --- |
| `SNAPSHOT_DIR` | where `.snap` files live; the consumer's test task sets it |
| `SNAPSHOT_UPDATE` (or insta's `INSTA_UPDATE`) | `new` writes `<name>.snap.new` and fails; `always` writes the `.snap` and passes; `no` writes nothing and fails |
| `CI` | when set, the default update mode is `no`; otherwise it is `new` |

Inline snapshots cannot rewrite the call site; a mismatch prints the new literal to paste. On
wasmJs, files go through Node's `fs`; in a browser only inline snapshots work.

See the package [README](../../pyrlyn-snapshot/README.md) for the Gradle wiring and examples,
and its [AGENTS.md](../../pyrlyn-snapshot/AGENTS.md).
