---
title: shared-settings
tags:
  - packages
  - module
---

# shared-settings

Shared Gradle build settings, used as an included build. It is not published to a plugin
repository. Every package in this repository uses it, and so do outside consumers.

- Directory: [`shared-settings/`](../../shared-settings)
- Two Gradle builds: the project plugins at the root, and the settings plugin in
  [`settings-plugin/`](../../shared-settings/settings-plugin)
- Package: `shared.settings`
- Versions: [`gradle/libs.versions.toml`](../../shared-settings/gradle/libs.versions.toml)
- No Gradle wrapper of its own: build it with another package's wrapper, for example
  `../pyrlyn-kit/gradlew -p . check`

## Plugins

| Plugin id | Kind | Class | What it does |
| --- | --- | --- | --- |
| `shared.settings` | settings | `SettingsConventionPlugin` | Adds `mavenCentral` and `google` for dependency resolution, and an optional S3-compatible remote build cache |
| `shared.settings.native` | root project | `NativeConventionPlugin` | Kotlin/Native targets and release-binary settings for every subproject that uses Kotlin Multiplatform; also applies ktlint |
| `shared.settings.ktlint` | per module | `KtlintConventionPlugin` | `ktlintCheck` as part of `check` and in front of every test task; `ktlintFormat` |
| `shared.settings.detekt` | per module | `DetektConventionPlugin` | detekt with the shared config; part of `check` and in front of every test task |
| `shared.settings.kmp` | root project | `KmpConventionPlugin` | Kotlin Multiplatform, serialization, Dokka, KSP and Kotest for every subproject, aggregated Dokka, opt-in Kover coverage |
| `shared.settings.cstatic` | per module | `CStaticConventionPlugin` | Compiles a module's C helpers into a static library linked through cinterop |

The build files also register each plugin under a legacy id, `ci.diffuser.<name>`, for
branches made before the build was renamed.

The packages in this repository apply `shared.settings`, `shared.settings.ktlint` and
`shared.settings.detekt`. The sources are in
[`src/main/kotlin/shared/settings`](../../shared-settings/src/main/kotlin/shared/settings).

## Configuration

Gradle properties use the prefix `diffuser.` with `rtok.` as a fallback.

| Property | Plugin | Effect |
| --- | --- | --- |
| `diffuser.allTargets=true` | native | adds linuxX64 and linuxArm64 to macosArm64 |
| `diffuser.releaseSize=none\|all\|small,latin1,strip` | native | size options for release binaries |
| `diffuser.release.fast=true` | native | release build from the Kotlin/Native release binary cache; not for shipping |
| `diffuser.coverage=true`, `diffuser.coverage.modules=a,b` | kmp | Kover coverage on a JVM target for the listed modules |
| `diffuser.remoteCache.bucket`, `.prefix`, `.endpoint` | settings | remote build cache location; also read from `DIFFUSER_REMOTE_CACHE_*` environment variables |

The remote cache is on only when both `S3_BUILD_CACHE_ACCESS_KEY_ID` and
`S3_BUILD_CACHE_SECRET_KEY` are set in the environment. It pushes only when `CI` is set.

## detekt configuration

Later files win: detekt's defaults, the shared
[`detekt.yml`](../../shared-settings/src/main/resources/shared/settings/detekt.yml), then the
consumer's optional `<root>/config/detekt/detekt.yml`. The shared file reaches detekt as
`<root>/build/shared-settings/detekt.yml`, written by the root project's `sharedDetektConfig`
task. A baseline lives in `<module>/detekt-baseline.xml` and is refreshed with
`./gradlew detektBaseline`.

## Templates

[`templates/`](../../shared-settings/templates) holds files a consumer copies: recommended
`gradle.properties`, an `.editorconfig`, and `mise.toml` task templates.

## Tests

`check` runs the plugins in throwaway consumer builds with Gradle TestKit
([`src/test`](../../shared-settings/src/test)). Those builds get a copy of
`gradle/verification-metadata.xml`. The package README explains how to refresh that file
after changing the detekt version.

See the package [README](../../shared-settings/README.md) for the consumer snippets.
