---
title: pyrlyn-kit
tags:
  - packages
  - module
---

# pyrlyn-kit

Small Kotlin/Native libraries shared by several projects: command lines, status-line icons,
files, archives, TOML, YAML, semver, HTTP, SQLite and child processes. They started as
rtok-kotlin's `libs/` and are shared so that projects read and write the same formats the
same way.

- Directory: [`pyrlyn-kit/`](../../pyrlyn-kit)
- Group: `pyrlyn.kit`; a consumer depends on `pyrlyn.kit:<module>`
- Targets: macosArm64, linuxX64, linuxArm64, mingwX64 (declared for every module)
- Depends on: [[shared-settings]] for the build; third-party libraries per module, listed in
  the package's [toolchain.md](../../pyrlyn-kit/toolchain.md)
- Used by: [[pyrlyn-sync]] (`:http`) and [[pyrlyn-taskboard]] (`:fs`, `:yaml-aot`)

## Modules

Each concern is an engine-neutral interface plus, where a third-party library does the work,
one adapter module. Consumers program against the interfaces.

| Module | Package | What it holds | Depends on |
| --- | --- | --- | --- |
| `:cli` | `cli` | A declarative command tree (`command`, `Command`, `Arg`, `parse`, `Parsed`, `Matches`, `help`, `completions`, `manPages`) read with clap 4.6's semantics; help, usage and errors match a clap program's output, as do the shell completion scripts and man pages | none |
| `:fs` | `fs` | Crash-safe file writes and tree helpers over POSIX and Win32: `atomic`, `ifChanged`, `copyTree`, `removeAny`, `FileLock`, `rename`, `FsException` and others | kotlinx-io-core |
| `:toml` | `toml` | `TomlReader`, `TomlDocument`, `TomlValues`, `TomlException`; `TomlParser`, a strict TOML 1.1 reader checked against toml-test; `TomlWriter` | kotlinx-serialization-json |
| `:toml-ktoml` | `toml.ktoml` | `KtomlReader`, the adapter over ktoml | `:toml`, ktoml-core |
| `:toml-aot` | `tomlaot` | `TomlDoc`: a TOML editor that keeps comments and layout | none |
| `:yaml-aot` | `yamlaot` | `Yaml.parse` into `YamlValue`; `YamlText` scalar writing | none |
| `:semver` | `semver` | `VersionKey`: version ordering | none |
| `:icons` | `icons` | Status-line icons and the fixed-width gutter they sit in: `icon`, `iconIn`, `OPERATION_ICONS`, `gutter`, `displayWidth` | none |
| `:http` | `http` | The HTTP interface: `HttpClient`, `HttpRequest`, `HttpResponse`, `HttpSettings`, `HttpException`, streaming with `HttpHead` and `HttpBody` | kotlinx-coroutines-core |
| `:http-ktor` | `http.ktor` | `KtorHttp`, the adapter over the Ktor client (Darwin, Curl and WinHttp engines) | `:http`, Ktor |
| `:db` | `db` | The SQL interface: `Db`, `DbDriver`, `Row`, `Cursor`, `DbException` | none |
| `:db-room` | `db.room` | `RoomDbDriver` over androidx.sqlite with bundled SQLite, on macOS and Linux | `:db`, androidx.sqlite |
| `:db-native` | `db.native` | `NativeDbDriver` over SQLite's C API, linked statically from Conan, on Windows | `:db`, sqlite3 (Conan) |
| `:db-testing` | `db.testing` | `DriverContract`: the checks every `Db` adapter's tests run | `:db` |
| `:db-sqldelight` | `db.sqldelight` | `KitSqlDriver`: SQLDelight's generated queries on a `Db` | `:db`, SQLDelight runtime |
| `:archive` | `archive` | Streaming codecs as kotlinx-io sources (`gzipSource`, `bzip2Source`, `xzSource`, `deflateSource`), `TarReader`, `TarWriter`, `ZipReader`, `ZipWriter`, `ArchiveException` | kotlinx-io-core, platform zlib, bzip2 and liblzma (Conan) |
| `:process` | `process` | `Command.runBounded` (no stdin, capped output, a deadline that kills the whole process tree), `Command.status`, `Command.spawnPipes` with `PipedChild`, `currentExe` | none |
| `:loopback` | `loopback` | `LoopbackServer`: an HTTP/1.1 server on 127.0.0.1 for tests, able to send replies that break framing | none |
| `:llm-wire` | `llm.wire` | `ChatProvider` with `ChatRequest`, `Message`, `Content`, `ToolSpec`, and the `ChatEvent`s of an answer (`Usage`, `StopReason`), in no vendor's words; `LlmException` with its `Kind`; `RetryPolicy` and `retrying`; `SseParser` for server-sent events | kotlinx-coroutines-core, kotlinx-serialization-json |
| `:llm-openai` | `llm.openai` | `OpenAiChat` and `OpenAiSettings`: the Chat Completions wire of OpenAI and the servers compatible with it, over `:http`; text, tool calls and usage, streamed | `:llm-wire`, `:http` |
| `:llm-testing` | `llm.testing` | For tests: `ScriptedProvider` with `Answer`, and `FakeModelServer` with `Reply`, a model server behind the `HttpClient` interface that cuts its stream at every byte | `:llm-wire`, `:http` |

The module list is the `include(...)` line of
[`settings.gradle.kts`](../../pyrlyn-kit/settings.gradle.kts). The package
[README](../../pyrlyn-kit/README.md) has the full list of public names per module.

## Source layout

The root build file sets a source-set hierarchy for every module: `native` contains `unix`,
which contains `apple` and `linux`. POSIX code sits in `unixMain` and its Windows counterpart
in `mingwMain`. Win32 calls whose error code matters go through small C shims that read
`GetLastError` before the Kotlin runtime can overwrite it.

## Conan

`:archive` and `:db-native` need `conan` on `PATH`. Their builds run `conan install` against
the module's `conan.lock` with the profiles in [`conan/`](../../pyrlyn-kit/conan); the script
is [`gradle/conan.gradle.kts`](../../pyrlyn-kit/gradle/conan.gradle.kts) and the output goes
to `<module>/build/conan/<target>`.

- macOS and Linux x64 take ConanCenter's prebuilt static bzip2 and liblzma.
- For Windows, bzip2, liblzma and sqlite3 are built from the locked recipes with
  Kotlin/Native's own clang and mingw sysroot. This needs CMake on `PATH`, and Ninja on a
  Windows host.
- `linuxArm64` compiles against the headers and links nothing yet.

## Tests

`./gradlew check` runs the tests on the host's native target. Windows tests run on a Windows
machine: copy `<module>/build/bin/mingwX64/debugTest/test.exe` there and run it. `:toml`
needs `TOML_TEST_DIR` pointing at `toml/testdata/toml-test` for that run.

> [!note]
> [`toml/testdata/toml-test`](../../pyrlyn-kit/toml/testdata/toml-test) is the third-party
> toml-test suite with its own license and README. It is test data, not documentation.

See also the package [AGENTS.md](../../pyrlyn-kit/AGENTS.md) and
[plan decisions](../../pyrlyn-kit/plan/README.md).
