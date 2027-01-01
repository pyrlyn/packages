# Roadmap

Approved, not yet in `plan/`:

- `files` module: `FileStore`, the column-folder board layout from rtok T8.1 (front matter, atomic writes, flock on
  `.lock`, `.state/` files, the `txn.json` redo log), moved out of rtok. Race tests open separate stores on one
  directory from several threads.
- `rpc` module: the JSON-RPC 2.0 method table, a transport-free dispatcher, a Kotlin client and the OpenRPC document.
- `sync` module, the rest: a file-backed `SyncStore` (`.sync/<remote>.json` with a lock), and a run for one task, which
  auto mode needs.
- `github`, `gitlab`, `linear` and `jira` modules: the trackers, over `pyrlyn-kit`'s `http`.
