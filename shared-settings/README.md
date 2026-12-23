# shared-settings

Shared Gradle build settings, used as an included build from a checkout of [pyrlyn/packages](https://github.com/pyrlyn/packages) (not published to a plugin repository).

It lives in the workspace's `packages/`. Consumer `settings.gradle.kts` looks it up in every
ancestor directory, so the build works from the main checkout and from a worktree nested deeper
(for example `.rtok/worktrees/`); `SHARED_SETTINGS_DIR` points elsewhere. Other shared builds in
`packages/` (such as `kotlin-wasm`) are found the same way:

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
    extra["kotlinWasmDir"] = sharedBuild("kotlin-wasm", "KOTLIN_WASM_DIR")
}

plugins { id("shared.settings") }

includeBuild(extra["kotlinWasmDir"] as String)
```

`includeBuild` inside `pluginManagement` takes a `String`: a `File` silently resolves to the outer
`Settings.includeBuild` and the plugins are not found.

Consumer root `build.gradle.kts` (same `plugins {}` block as the Kotlin Multiplatform plugin):

```kotlin
plugins { id("shared.settings.native") }
```

## `shared.settings.native`

For every subproject that applies `org.jetbrains.kotlin.multiplatform`:

| Setting | Default | Property (`diffuser.*`, legacy `rtok.*`) |
|---|---|---|
| Targets macosArm64 (+ linuxX64, linuxArm64) | macosArm64 | `allTargets=true` |
| `linkRelease*` outputs never cached | on | — |
| Release size: `-Xbinary=smallBinary=true`, `-Xbinary=latin1Strings=true`, strip (`-dead_strip -x -S` on macOS, `--gc-sections -s` on Linux) | none | `releaseSize=none\|all\|small,latin1,strip` |
| Fast release: K/N release binary cache (`enableReleaseBinaryCache`), no whole-program LTO; never ship | off | `release.fast=true` |

Release options apply to RELEASE non-test binaries only; debug and test binaries are untouched.
Versions live in `gradle/libs.versions.toml`; KGP is `compileOnly`, the consumer's Kotlin plugin is used at runtime.

Rename: `rootProject.name`, plugin id in `build.gradle.kts`, package `shared.settings`.

## `shared.settings.ktlint`

Applied automatically by `shared.settings.native` to every subproject with `org.jetbrains.kotlin.multiplatform`
or `org.jetbrains.kotlin.jvm` (can also be applied directly per module). Uses `org.jlleitschuh.gradle.ktlint`
(version in `gradle/libs.versions.toml`, ktlint engine pinned there too).

- `./gradlew ktlintCheck`: lint; part of `check`.
- `./gradlew ktlintFormat`: auto-format.
- Every test task (`AbstractTestTask`: K/N test runs, `jvmTest`, `allTests`, custom `KotlinNativeHostTest`
  tasks) depends on the module's `ktlintCheck`, so style errors fail before tests, locally and in CI.
- Files under `build/` and `generated/` are excluded. Rule tweaks go in the consumer's `.editorconfig`.

## shared.settings.cstatic

Per-module plugin: compiles `src/nativeInterop/c/<name>.c` into `build/native/macosArm64/lib<name>.a` (xcrun clang, macOS arm64) and links it via cinterop `staticLibraries`:

```kotlin
plugins { id("shared.settings.cstatic") }
configure<shared.settings.CStaticExtension> { library(name = "rtok_spawn", cinterop = "spawn") }
```

## Dependency verification

Every build in this repository keeps `gradle/verification-metadata.xml`: the SHA-256 of everything it downloads,
plugins and included builds' dependencies too. A download with no matching hash fails the build.

- Gradle reads the file of the root build only. Each build's file covers what its included builds need when it
  runs on its own, and an app that includes one of these builds is not checked against it.
- Refresh a build after changing a dependency, a plugin, the Gradle version or an included build's dependencies:

  ```bash
  ./gradlew --refresh-dependencies --write-verification-metadata sha256 check
  ```

  ```bash
  ./gradlew --refresh-dependencies --init-script ../shared-settings/verification-hosts.init.gradle.kts --write-verification-metadata sha256 help
  ```

  This directory has no wrapper: run both with `../kotlin-kit/gradlew -p .`. Run `check`, not only `help`: Node.js
  is fetched while tasks run, so `help` never sees it. Keep `--refresh-dependencies`: without it, parent POMs and
  BOMs already in the Gradle cache are not read, so they are not recorded and a machine with an empty cache fails.
  Do it in each build that uses the dependency (`kotlin-fluent` and `kotlin-adwaita` include `kotlin-glass`,
  `kotlin-sync` includes `kotlin-kit`).
- The second command is what keeps a refresh on one host from failing the others. Kotlin/Native, Node.js, buf and
  Compose's Skiko runtime are separate downloads per host, and a host only fetches its own;
  `verification-hosts.init.gradle.kts` fetches the rest from the versions the first command wrote. A new
  host-specific download goes into that script's lists.
- Refreshing only adds entries. To drop old versions, empty `<components>`, keep `<configuration>`, and run both
  commands. `<configuration>` trusts `-sources.jar` and `-javadoc.jar` because IDEs fetch them for reading, and
  neither is ever run.
- Review a refresh like the dependency change it is: a hash that changed for an unchanged version means the
  download changed, so find out why before accepting it.
