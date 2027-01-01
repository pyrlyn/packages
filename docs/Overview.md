---
title: Overview
tags:
  - packages
  - overview
---

# Overview

This repository holds Kotlin Multiplatform packages shared by the pyrlyn tools, and the Gradle
build settings they share. There are eleven top-level builds: ten `pyrlyn-*` packages and
`shared-settings`. The repository root has no Gradle build of its own.

Nothing is published to a Maven or plugin repository. A consumer checks this repository out
into a directory named `packages/` somewhere above its own build and includes the packages it
needs as Gradle included builds. [[Usage]] shows how, and [[Architecture]] explains the lookup.

## What is here

| Package | Kind | What it is |
| --- | --- | --- |
| [[pyrlyn-glass]] | UI | Glass components for Compose Multiplatform; also holds the glyphs and grid the other looks share |
| [[pyrlyn-adwaita]] | UI | Adwaita-style components for Compose Multiplatform |
| [[pyrlyn-fluent]] | UI | Fluent components for Compose Multiplatform, with a native window frame on Windows 11 |
| [[pyrlyn-macos]] | UI | macOS-style components for Compose Multiplatform |
| [[pyrlyn-kit]] | Library | Eighteen small Kotlin/Native modules: command lines, files, archives, TOML, YAML, semver, HTTP, SQLite, child processes |
| [[pyrlyn-snapshot]] | Library | Snapshot assertions in insta's `.snap` format |
| [[pyrlyn-sync]] | Library | gRPC sync contracts and the Kotlin sync client |
| [[pyrlyn-taskboard]] | Library | The task board engine, with an in-memory store and a store on a folder of Markdown files |
| [[pyrlyn-wasm]] | Library | An engine-neutral WebAssembly host interface with a Chasm adapter |
| [[pyrlyn-webgl]] | Library | WebGL2 rendering for Kotlin/Wasm, with a graph scene |
| [[shared-settings]] | Build | Gradle convention plugins: ktlint, detekt, Kotlin/Native settings, repositories, remote build cache |

## Current state

All eleven builds are checked by CI with `./gradlew check` on macOS arm64. The state of each
package's plans is in its own `roadmap.md` and `ideas.md`:

- [[pyrlyn-taskboard]] has approved work that is not built yet: an `rpc` module, a file for
  the sync state and tracker modules for GitHub, GitLab, Linear and Jira.
- The other packages with a roadmap file say that nothing is approved yet.
- [[pyrlyn-snapshot]] and [[pyrlyn-webgl]] have no roadmap or plan files.

Limits stated by the packages:

- [[pyrlyn-kit]]: `linuxArm64` compiles `:archive` against headers and links nothing, because
  ConanCenter has no Linux arm64 binaries. Windows tests run on a Windows machine, not in CI.
- [[pyrlyn-sync]]: no Windows target, because the kotlinx-rpc version in use does not build
  gRPC for mingw.
- The UI packages have no live backdrop blur, because Compose has none; materials are
  translucent fills over a wall or wallpaper the window draws itself.

## Related pyrlyn projects

- The root README names Octo and rtok as consumers. Package plan files also name ketch-kotlin
  and backend-kotlin.
- [[pyrlyn-sync]] is a Kotlin port of two crates from
  [pyrlyn/backend](https://github.com/pyrlyn/backend), and its `.proto` files must stay
  identical to that repository's.
- The root `.gitignore` excludes a `crates/` directory, which is a separate repository
  (pyrlyn/crates) that can sit next to these packages in a workspace.
- Renovate extends the shared preset in `pyrlyn/.github`.
