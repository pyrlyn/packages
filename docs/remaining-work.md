---
title: Remaining work
tags:
  - packages
  - reference
---

# Remaining work

As of 2026-12-31 all eleven builds exist and are used from a checkout. CI on `main` is red because of
a tool version, not because of a package. The only approved feature work is in [[pyrlyn-taskboard]]:
the engine and the file store are done, and the modules around them are not started. The other
packages have nothing approved in their roadmaps.

## P1: main is broken

- [ ] **Get CI on `main` green.** [mise.toml](../mise.toml) asks for mise 2026.12.15 and CI installs an
  older one, so the first job fails. Done when `main` passes on all eleven builds. The fix is
  [#35](https://github.com/pyrlyn/packages/pull/35); its macOS job for [[pyrlyn-fluent]] has not got a
  machine in any run yet. Source: [run 52510459679](https://github.com/pyrlyn/packages/actions/runs/52510459679).

## P2: planned scope

- [ ] **Keep the two mise versions together.** Renovate raised `min_version` in
  [#33](https://github.com/pyrlyn/packages/pull/33) without the version in [ci.cue](../ci/cue/ci.cue), and
  the next update will do it again. Done when one update changes both, or a check on Linux fails
  the pull request that changes only one.
- [ ] **Task board: `rpc` module.** The JSON-RPC 2.0 method table, a dispatcher without a transport, a
  Kotlin client and the OpenRPC document. Source:
  [roadmap](../pyrlyn-taskboard/roadmap.md).
- [ ] **Task board: `sync` module.** The sync engine and the `Remote` interface. Source:
  [roadmap](../pyrlyn-taskboard/roadmap.md).
- [ ] **Task board: trackers.** `github`, `gitlab`, `linear` and `jira` over the HTTP client of
  [[pyrlyn-kit]]. Needs the `Remote` interface. Source: [roadmap](../pyrlyn-taskboard/roadmap.md).
- [ ] **Choose a license.** The repository has no license file, so others have no stated right to use
  the packages. Done when `LICENSE` is in the root and the README names it.

## P3: polish

- [ ] **Bring the notes up to date.** [[Build]] and the `toolchain.md` files name older versions of
  mise, Python, uv, Conan and Gradle than the build uses; the plans of [[pyrlyn-kit]] and
  [[pyrlyn-sync]] say there is no repository yet; the task board roadmap still lists the finished
  `files` module, and its [task T1](../pyrlyn-taskboard/plan/T1/task.md) is still "in progress".
- [ ] **Pay the lint debt of [[pyrlyn-kit]].** Eight ktlint rules are off and four detekt baselines
  hold 13 entries, which its [plan](../pyrlyn-kit/plan/README.md) calls debt to clean up.
- [ ] **Windows tests of [[pyrlyn-kit]] in CI.** They run by hand on a Windows machine today. Source:
  [[Overview#Current state]].

## In progress

- [#34](https://github.com/pyrlyn/packages/pull/34): Conan 2.36.0, after #35.
- [#36](https://github.com/pyrlyn/packages/pull/36): logo in the README.
- [#37](https://github.com/pyrlyn/packages/pull/37): shorter `AGENTS.md` that links to the
  organization policy.

> [!note]
> A manual `/ci` run can post "All jobs passed" although a macOS job was abandoned without a
> machine: this repository still calls the reporter from before
> [pyrlyn/ci#11](https://github.com/pyrlyn/ci/pull/11). Read the run itself until the pinned
> revision moves.

Unapproved ideas stay in the `ideas.md` of each package.
