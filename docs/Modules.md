---
title: Modules
tags:
  - packages
  - module
---

# Modules

Every top-level directory is one Gradle build. Each has a note here; the Gradle modules
inside a build are listed in that note.

| Build | Gradle modules | Targets | Depends on |
| --- | --- | --- | --- |
| [[pyrlyn-glass]] | `:glass` | jvm, wasmJs, Android, iOS | none |
| [[pyrlyn-adwaita]] | `:adwaita` | jvm, wasmJs | [[pyrlyn-glass]] |
| [[pyrlyn-fluent]] | `:fluent` | jvm, wasmJs | [[pyrlyn-glass]] |
| [[pyrlyn-macos]] | `:macos` | jvm, wasmJs | none |
| [[pyrlyn-kit]] | `:cli`, `:fs`, `:toml`, `:toml-ktoml`, `:toml-aot`, `:yaml-aot`, `:semver`, `:icons`, `:http`, `:http-ktor`, `:db`, `:db-room`, `:db-native`, `:db-testing`, `:db-sqldelight`, `:archive`, `:process`, `:loopback`, `:llm-wire`, `:llm-openai`, `:llm-testing` | macOS arm64, Linux x64 and arm64, Windows x64 | none |
| [[pyrlyn-snapshot]] | `:snapshot` | jvm, macOS arm64, Linux x64 and arm64, Windows x64, wasmJs | none |
| [[pyrlyn-sync]] | `:proto`, `:client`, `:testing` | macOS arm64, Linux x64 and arm64 | [[pyrlyn-kit]] |
| [[pyrlyn-taskboard]] | `:core`, `:testing`, `:files` | macOS arm64, Linux x64 and arm64, Windows x64 | [[pyrlyn-kit]] |
| [[pyrlyn-wasm]] | `:wasm`, `:wasm-chasm` | jvm, macOS arm64, Linux x64 and arm64, Windows x64 | none |
| [[pyrlyn-webgl]] | `:webgl`, `:webgl-compose`, `:graph` | wasmJs (`:graph` also jvm) | none |
| [[shared-settings]] | root plugins build, `settings-plugin` build | Gradle plugins (JVM) | none |

"Depends on" lists other builds of this repository. Every `pyrlyn-*` build also uses
[[shared-settings]] for its build settings. [[Architecture]] has the dependency diagram.

## Files every package keeps

Most packages carry the same set of files next to their sources, where they apply:

| File | Purpose |
| --- | --- |
| `README.md` | what the package is and how to use it |
| `AGENTS.md` (with a `CLAUDE.md` that mirrors it, a symlink in most packages) | rules for working in the package |
| `roadmap.md`, `ideas.md`, `plan/` | approved work, ideas, and the plan with its decisions |
| `toolchain.md` | programs and libraries the package uses, with versions |
| `config/detekt/detekt.yml`, `.editorconfig` | the package's own lint adjustments |
| `gradle/verification-metadata.xml` | checksums of everything the build downloads |

`pyrlyn-snapshot` and `pyrlyn-webgl` have no roadmap, ideas, plan or toolchain files, and
`shared-settings` has only a README.
