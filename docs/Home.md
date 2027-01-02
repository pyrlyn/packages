---
title: packages documentation
tags:
  - packages
  - moc
---

# packages

Shared Kotlin packages and Gradle build settings for the pyrlyn tools. Every top-level
directory is its own Gradle build that consumers include from a checkout of this repository.

## Start here

- [[Overview]]: what the repository holds and how the packages relate.
- [[Usage]]: including a package in another Gradle build.
- [[Build]]: toolchain, the `check` gate, dependency verification and CI.
- [[Architecture]]: the composite-build layout and the dependencies between packages.
- [[remaining-work|Remaining work]]: what is left across the packages, in order.

## Packages

[[Modules]] is the index. One note per package:

- UI components for Compose Multiplatform: [[pyrlyn-glass]], [[pyrlyn-adwaita]],
  [[pyrlyn-fluent]], [[pyrlyn-macos]].
- Libraries: [[pyrlyn-kit]], [[pyrlyn-snapshot]], [[pyrlyn-sync]], [[pyrlyn-taskboard]],
  [[pyrlyn-wasm]], [[pyrlyn-webgl]].
- Build settings: [[shared-settings]].

## Files outside the vault

- [README](../README.md): package table, checks and dependency verification.
- Each package keeps its own `README.md`, `AGENTS.md`, `roadmap.md`, `ideas.md`, `toolchain.md`
  and `plan/` in its directory. The package notes link to them.
- [Logo files](../brand/README.md).
