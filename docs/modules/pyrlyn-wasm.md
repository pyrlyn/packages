---
title: pyrlyn-wasm
tags:
  - packages
  - module
---

# pyrlyn-wasm

An engine-neutral WebAssembly host interface for Kotlin Multiplatform, with one adapter over
the [Chasm](https://github.com/CharlieTap/chasm) interpreter. Hosts program against the
interface only, so the engine can be swapped without touching them.

- Directory: [`pyrlyn-wasm/`](../../pyrlyn-wasm)
- Group: `pyrlyn.wasm`
- Targets: jvm, macosArm64, linuxX64, linuxArm64, mingwX64
- Depends on: Chasm 2.3.0 in the adapter only; [[shared-settings]] for the build

## Modules

| Module | Package | Holds |
| --- | --- | --- |
| `:wasm` | `wasm` | `WasmValue`, `WasmType`, `WasmMemory`, `HostFunction`, `WasmInstance`, `WasmRuntime`, `WasmException`, the bounds-checked `guestSlice`. No dependencies. |
| `:wasm-chasm` | `wasm.chasm` | `ChasmRuntime`: validates modules before instantiating them and can meter calls with fuel. Depends on `:wasm` (`api`) and Chasm. |

## Rules worth knowing

- Only `:wasm-chasm` sees Chasm types.
- Guest data is untrusted: every read from guest memory is bounds-checked.

See the package [README](../../pyrlyn-wasm/README.md),
[AGENTS.md](../../pyrlyn-wasm/AGENTS.md) and
[plan decisions](../../pyrlyn-wasm/plan/README.md).
