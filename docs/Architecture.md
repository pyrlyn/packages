---
title: Architecture
tags:
  - packages
  - architecture
---

# Architecture

## Independent builds in one repository

Each top-level directory is a complete Gradle build with its own `settings.gradle.kts` and
`gradle/verification-metadata.xml`. The ten `pyrlyn-*` packages also have their own Gradle
wrapper and `gradle.properties`; `shared-settings` has neither and is built with another
package's wrapper. There is no root build that ties them together. A package
depends on another package the same way an outside consumer does: by including its build.

## Finding sibling builds

Every package's `settings.gradle.kts` defines the same helper inside `pluginManagement`:

```kotlin
fun sharedBuild(name: String, env: String): String =
    System.getenv(env)?.let { settingsDir.resolve(it).path }
        ?: generateSequence(settingsDir.parentFile) { it.parentFile }
            .map { it.resolve("packages/$name") }
            .firstOrNull { it.isDirectory }
            ?.path
        ?: error("packages/$name not found above $settingsDir; set $env")
```

It walks up from the build's directory and takes the first ancestor that contains
`packages/<name>`. This is why the checkout must be named `packages`, and why CI checks the
repository out to `packages/`. The lookup also works from a worktree nested deeper in the
tree. An environment variable overrides it for each build:

| Build | Variable |
| --- | --- |
| `shared-settings` | `SHARED_SETTINGS_DIR` |
| `pyrlyn-kit` | `KOTLIN_KIT_DIR` |
| `pyrlyn-glass` | `KOTLIN_GLASS_DIR` |

Consumer-side examples in the package READMEs use further variables of the same shape
(`KOTLIN_SNAPSHOT_DIR`, `KOTLIN_SYNC_DIR`, `KOTLIN_TASKBOARD_DIR`, `KOTLIN_WASM_DIR`,
`KOTLIN_WEBGL_DIR`); the consumer chooses those names in its own settings file.

Once a build is included, a dependency such as `pyrlyn.kit:toml` is written as an ordinary
module coordinate and Gradle substitutes the included project for it.

## Dependencies between builds

```mermaid
flowchart TD
    ss["shared-settings<br/>convention plugins"]
    glass["pyrlyn-glass"]
    adwaita["pyrlyn-adwaita"]
    fluent["pyrlyn-fluent"]
    macos["pyrlyn-macos"]
    kit["pyrlyn-kit"]
    snapshot["pyrlyn-snapshot"]
    sync["pyrlyn-sync"]
    taskboard["pyrlyn-taskboard"]
    wasm["pyrlyn-wasm"]
    webgl["pyrlyn-webgl"]

    adwaita -- "pyrlyn.glass:glass" --> glass
    fluent -- "pyrlyn.glass:glass" --> glass
    sync -- "pyrlyn.kit:http" --> kit
    taskboard -- "pyrlyn.kit:fs, yaml-aot" --> kit

    glass -.-> ss
    adwaita -.-> ss
    fluent -.-> ss
    macos -.-> ss
    kit -.-> ss
    snapshot -.-> ss
    sync -.-> ss
    taskboard -.-> ss
    wasm -.-> ss
    webgl -.-> ss
```

Solid arrows are library dependencies. Dotted arrows are the build-settings dependency that
every package has: each includes `shared-settings` and its `settings-plugin` build inside
`pluginManagement`, applies the `shared.settings` settings plugin, and applies
`shared.settings.ktlint` and `shared.settings.detekt` to every subproject.

## What `shared-settings` provides

[[shared-settings]] is two Gradle builds: the project plugins at its root and the settings
plugin in `settings-plugin/`. Together they give every package the same repositories, the
same ktlint and detekt setup wired in front of the test tasks, and an optional remote build
cache. The Kotlin plugin itself is declared by each package (version 2.4.21 in every root
build file), and `shared-settings` compiles against it without bundling it.

## Shared conventions

These hold across the packages and are stated in their `AGENTS.md` files or build files:

- **Interface plus adapter.** In [[pyrlyn-kit]] and [[pyrlyn-wasm]] a concern is an
  engine-neutral interface module plus one adapter module per third-party engine
  (`:toml` and `:toml-ktoml`, `:http` and `:http-ktor`, `:db` and `:db-room` or `:db-native`,
  `:wasm` and `:wasm-chasm`). Only the adapter sees third-party types.
- **UI packages carry no business logic.** Components live in `commonMain` and take their
  words, colours and callbacks as parameters; platform APIs arrive as callbacks.
- **Every consumer target stays declared.** A module with no code for a target still declares
  it and compiles to an empty klib there.
  `kotlin.native.ignoreDisabledTargets=true` lets a host skip the targets it cannot build.
- **Warnings are errors.** Every package except `pyrlyn-webgl` sets
  `allWarningsAsErrors` in its root build file.
- **Untrusted input fails with the package's own exception**, never a crash: files, network
  answers, guest memory, JSON.

## Dependency verification

Each build has a `gradle/verification-metadata.xml` with the SHA-256 of every file the build
downloads. Gradle reads the file only when that build is the root build, so a consumer that
includes a package verifies with its own file. [[Build#Dependency verification]] has the
command that rewrites it.
