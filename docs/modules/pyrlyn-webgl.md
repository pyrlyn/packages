---
title: pyrlyn-webgl
tags:
  - packages
  - module
---

# pyrlyn-webgl

Reusable WebGL2 rendering for Kotlin/Wasm (Compose Multiplatform on the web), with a generic
graph scene.

- Directory: [`pyrlyn-webgl/`](../../pyrlyn-webgl)
- Group: `pyrlyn.webgl`
- Targets: wasmJs for every module; `:graph` also has jvm, where its common code is tested
- Depends on: `kotlinx-browser` 0.5.0 and Compose Multiplatform 1.12.2;
  [[shared-settings]] for the build

## Modules

| Module | Holds |
| --- | --- |
| `:webgl` | A thin typed WebGL2 wrapper: `Gl.of(canvas)`, `begin`, `program(vs, fs)`, `Program.set(uniform)`, `buffer()`, `FloatBuffer.upload`, `vertexArray().attribute`, `draw(program, vao, Mode, count)` |
| `:webgl-compose` | `@Composable WebGlCanvas(scene: GlScene)`: hosts a canvas through `HtmlElementView`, resizes with the device pixel ratio, runs a `requestAnimationFrame` loop while `animating()`, and reports pointer and wheel input as `CanvasInput`. Depends on `:webgl`. |
| `:graph` | A graph cloud. Common code: the model (`Cloud`, `Graph`, `Node`, `Edge`), `forceLayout`, `layoutCloud`, `Camera` (pan, zoom about the cursor, `fit`, eased `flyTo`), level of detail (`detailOf`) and `pick`. wasmJs: `CloudState` and `CloudRenderer`. Depends on `:webgl` on wasmJs. |

## Rules worth knowing

- Generic only: no consumer types or mapping; consumers own their mapping and tests.
- Platform-free logic goes into `:graph` `commonMain` with jvm tests; wasmJs code stays thin.

See the package [README](../../pyrlyn-webgl/README.md) and
[AGENTS.md](../../pyrlyn-webgl/AGENTS.md).
