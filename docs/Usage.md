---
title: Usage
tags:
  - packages
  - guide
---

# Usage

Nothing in this repository is published. A consumer includes the builds it needs from a
checkout.

## 1. Place the checkout

Check this repository out as a directory named `packages` in any directory above the consumer
build:

```
workspace/
  packages/          this repository
  apps/my-app/       the consumer build
```

## 2. Find and include the builds

In the consumer's `settings.gradle.kts`, define the lookup helper inside `pluginManagement`,
include `shared-settings`, and include each package you need. This is the pattern from
[`shared-settings/README.md`](../shared-settings/README.md), shown here with `pyrlyn-kit`:

```kotlin
pluginManagement {
    // Defined here because pluginManagement cannot see the rest of the script.
    fun sharedBuild(name: String, env: String): String =
        System.getenv(env)?.let { settingsDir.resolve(it).path }
            ?: generateSequence(settingsDir.parentFile) { it.parentFile }
                .map { it.resolve("packages/$name") }
                .firstOrNull { it.isDirectory }
                ?.path
            ?: error("packages/$name not found above $settingsDir; set $env")
    val sharedSettings = sharedBuild("shared-settings", "SHARED_SETTINGS_DIR")
    includeBuild(sharedSettings)
    includeBuild("$sharedSettings/settings-plugin")
    extra["pyrlynKitDir"] = sharedBuild("pyrlyn-kit", "KOTLIN_KIT_DIR")
}

plugins { id("shared.settings") }

includeBuild(extra["pyrlynKitDir"] as String)
```

> [!warning]
> `includeBuild` inside `pluginManagement` must be given a `String`. A `File` silently
> resolves to the outer `Settings.includeBuild`, and the plugins are not found.

The environment variable named in each `sharedBuild` call points the build somewhere else
when the checkout is not in a `packages/` directory above the consumer.

## 3. Depend on a module

Use the module's coordinate without a version; Gradle substitutes the included project:

```kotlin
dependencies { implementation("pyrlyn.kit:toml-aot") }
```

| Package | Coordinates |
| --- | --- |
| [[pyrlyn-glass]] | `pyrlyn.glass:glass` |
| [[pyrlyn-adwaita]] | `pyrlyn.adwaita:adwaita` (include `pyrlyn-glass` too) |
| [[pyrlyn-fluent]] | `pyrlyn.fluent:fluent` (include `pyrlyn-glass` too) |
| [[pyrlyn-macos]] | `pyrlyn.macos:macos` |
| [[pyrlyn-kit]] | `pyrlyn.kit:<module>`, for example `pyrlyn.kit:fs` |
| [[pyrlyn-snapshot]] | `pyrlyn.snapshot:snapshot` |
| [[pyrlyn-sync]] | `pyrlyn.sync:client`, `pyrlyn.sync:proto`, `pyrlyn.sync:testing` |
| [[pyrlyn-taskboard]] | `pyrlyn.taskboard:core`, `pyrlyn.taskboard:files`, `pyrlyn.taskboard:rpc`, `pyrlyn.taskboard:sync`, `pyrlyn.taskboard:github`, `pyrlyn.taskboard:testing` |
| [[pyrlyn-wasm]] | `pyrlyn.wasm:wasm`, `pyrlyn.wasm:wasm-chasm` |
| [[pyrlyn-webgl]] | `pyrlyn.webgl:webgl`, `pyrlyn.webgl:webgl-compose`, `pyrlyn.webgl:graph` |

A consumer of [[pyrlyn-sync]] also needs JetBrains' `kxrpc-grpc` Maven repository for the
kotlinx-rpc modules; see [`pyrlyn-sync/settings.gradle.kts`](../pyrlyn-sync/settings.gradle.kts).

## 4. Use the shared build settings

To get the shared lint setup in a consumer, apply the plugins from [[shared-settings]]. For a
Kotlin/Native build, the root `build.gradle.kts` applies one plugin next to the Kotlin
Multiplatform plugin:

```kotlin
plugins { id("shared.settings.native") }
```

It applies ktlint to every Kotlin subproject. `shared.settings.detekt` is applied per module.

## Examples

Short examples from the package READMEs.

A glass pane with a button ([[pyrlyn-glass]]):

```kotlin
GlassTheme(colors) {           // colors: GlassColors, mapped from your own tokens
    Box {
        Wallpaper()
        Column(Modifier.glass(Pane.Card).padding(20.dp)) {
            SectionTitle("Hello")
            GlassButton("Go", ButtonKind.Primary) { go() }
        }
    }
}
```

A snapshot test ([[pyrlyn-snapshot]]):

```kotlin
@Test fun rendersTheReport() =
    withSettings(SnapshotSettings(prefix = "report__html")) {
        assertSnapshot("zero", renderHtml(emptyReport()), expression = "out")
    }
```

A task board ([[pyrlyn-taskboard]]):

```kotlin
val board = Boards.open(store, BoardOptions(idPrefix = "R"))
val a = board.create(NewTask("Port the parser"), Write(key = "req-42")).task
board.update(a.value.id, Patch(title = "Port the TOML parser"), Write(baseRev = a.rev))
val mine = board.claim(null, agent = "a1")
```

Each package's README has its full usage section.
