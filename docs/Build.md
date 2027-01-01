---
title: Build and test
tags:
  - packages
  - guide
---

# Build and test

## Toolchain

The root [`mise.toml`](../mise.toml) pins the tools that do not come from Gradle
(`mise install` provides them; its `min_version` is the oldest mise that works, and the one CI installs):

| Tool | Version | Why |
| --- | --- | --- |
| `java` | `temurin-21` | runs Gradle and the Kotlin/Native compiler |
| `python` | `3.15.2` | runs Conan |
| `uv` | `0.13.9` | installs Conan into that Python |
| `conan` | `2.33.0` | the version `pyrlyn-kit`'s `conan.lock` files were made with |
| `android-sdk` | `23.0` | command-line tools for `pyrlyn-glass`'s Android target; sets `ANDROID_HOME` |

Everything else comes from the build:

- Gradle from each package's wrapper: 9.8.2 in most packages, 9.7.1 in `pyrlyn-snapshot`,
  `pyrlyn-wasm` and `pyrlyn-webgl`.
- Kotlin 2.4.21, declared in each package's root `build.gradle.kts` (in a version catalog for
  `pyrlyn-sync`). The Kotlin Gradle plugin downloads Kotlin/Native.
- Compose Multiplatform 1.12.2 in the UI packages and `pyrlyn-webgl`.
- ktlint and detekt through [[shared-settings]].

Packages with a `toolchain.md` list their own programs and libraries there.

## The checkout must be named `packages`

Each build looks for its sibling builds in a `packages/` directory above itself (see
[[Architecture#Finding sibling builds]]). Clone the repository into a directory named
`packages`, or set `SHARED_SETTINGS_DIR` (and `KOTLIN_KIT_DIR`, `KOTLIN_GLASS_DIR` for the
packages that need those builds).

## The gate

From a package's directory:

```sh
./gradlew check
```

`check` compiles, runs the tests for the host, and runs ktlint and detekt. ktlint and detekt
are also wired in front of every test task, so a style error fails before the tests run.

| Command | What it does |
| --- | --- |
| `./gradlew check` | compile, host tests, ktlint, detekt |
| `./gradlew ktlintCheck` | lint only |
| `./gradlew ktlintFormat` | auto-format |
| `./gradlew detektBaseline` | create or refresh `<module>/detekt-baseline.xml` |

`shared-settings` has no wrapper. From its directory:

```sh
../pyrlyn-kit/gradlew -p . check
```

Package-specific needs:

- [[pyrlyn-kit]]: `conan` on `PATH` for `:archive` and `:db-native`.
- [[pyrlyn-glass]]: an Android SDK with its licenses accepted.
- Windows tests of [[pyrlyn-kit]] run on a Windows machine, from the built `test.exe`.

## Dependency verification

Each build's `gradle/verification-metadata.xml` holds the SHA-256 of every file the build
downloads (plugins, libraries, Kotlin/Native, Node.js), so a changed or substituted artifact
fails the build. The checksums were written on macOS arm64; the Linux and Windows variants of
host-specific downloads are trusted by name.

After changing a dependency, rewrite the file from that package's directory:

```sh
./gradlew --write-verification-metadata sha256 check
```

For `shared-settings`:

```sh
../pyrlyn-kit/gradlew -p . --write-verification-metadata sha256 build
```

Gradle reads the file only when the package is the root build. A consumer that includes a
package verifies with its own file.

## CI

[`.github/workflows/ci.yml`](../.github/workflows/ci.yml) runs on pushes to `main`, once
when a pull request to `main` is opened, reopened or marked ready for review, and on manual
dispatch. It does not run for draft pull requests, and later pushes to a pull request start
nothing: comment `/ci` or `run ci` on it to run CI for the last commit.

- First `ktlintCheck` and `detekt` for every `pyrlyn-*` build, in one job on Linux.
- Then one job per build (a matrix of the eleven directories), each on `macos-26`. The first
  failure stops the others.
- The repository is checked out to `packages/` so the sibling lookup works.
- mise installs the JDK and Conan from `mise.toml`.
- The Android SDK platform named by `pyrlyn.android.compileSdk` and the build tools are
  installed with `sdkmanager`.
- `~/.konan` is cached. On a cold cache, the Kotlin/Native archive is downloaded from Maven
  Central and checked against the checksum in `pyrlyn-kit/gradle/verification-metadata.xml`.
- The macOS job then runs `./gradlew check --console=plain`, or
  `../pyrlyn-kit/gradlew -p . check --console=plain` for `shared-settings`.

CI builds and tests on macOS arm64 only. Renovate is configured by [`renovate.json`](../renovate.json).
