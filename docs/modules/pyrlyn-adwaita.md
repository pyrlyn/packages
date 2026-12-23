---
title: pyrlyn-adwaita
tags:
  - packages
  - module
---

# pyrlyn-adwaita

Adwaita-style components for Compose Multiplatform in the Pyrlyn Linux design system: a wall
under a dark translucent window, a header bar with a view switcher, boxed lists and
preferences groups, pill buttons, status pills, popovers, toasts and alert dialogs. It has no
business logic. The design system is dark only.

- Directory: [`pyrlyn-adwaita/`](../../pyrlyn-adwaita)
- Module: `:adwaita`, coordinate `pyrlyn.adwaita:adwaita`, package `pyrlyn.adwaita`
- Targets: jvm, wasmJs
- Depends on: [[pyrlyn-glass]] (`pyrlyn.glass:glass`, exposed as `api`) for `Glyph`,
  `GlyphIcon` and `AutoGrid`; Compose Multiplatform 1.12.2; [[shared-settings]] for the build

## Entry points

Sources are in
[`adwaita/src/commonMain`](../../pyrlyn-adwaita/adwaita/src/commonMain):

| File | Holds |
| --- | --- |
| `Colors.kt` | `AdwaitaColors`, `AdwaitaFonts`, `AdwaitaType`, `AdwaitaTheme` |
| `Surfaces.kt` | `Wall`, `WindowGlass`, `Corners`, `Modifier.boxed`, `IconGradient`, `IconSphere`, `AppAvatar` |
| `Controls.kt` | `PillButton`, `FlatButton`, `ViewSwitcher`, `Entry`, `ToggleSwitch`, `StatusPill`, `DotBadge`, `GlowDot`, `TextLink`, `Terminal`, `CommandLine`, `Facts`, `ProgressBar`, `Spinner` |
| `Layout.kt` | `HeaderBar`, `WindowControls`, `Clamp`, `PageHead`, `Breadcrumb`, `PreferencesGroup`, `BoxedList`, `ActionRow`, `RowTitle`, `Tile` |
| `Overlays.kt` | `PopoverMenu`, `MenuItem`, `MenuLabel`, `MenuSeparator`, `Toast`, `Banner`, `AlertDialog` |
| `Panels.kt` | `TintedPanel`, `HeroScene`, `Eyebrow`, `EmptyNote`, `RadioRow`, `Select` |

A consumer includes both this build and `pyrlyn-glass`, then wraps its UI in `AdwaitaTheme`.

## Rules worth knowing

- Components are `commonMain` only. Platform actions arrive as callbacks (`onMinimize`,
  `onToggleMaximize`, `onClose`, `onCopy`).
- A new glyph goes into `pyrlyn-glass`, not here.
- wasmJs is a target so that nothing platform-bound can enter `commonMain`; UI tests run on
  jvm.

See the package [README](../../pyrlyn-adwaita/README.md),
[AGENTS.md](../../pyrlyn-adwaita/AGENTS.md) and
[plan decisions](../../pyrlyn-adwaita/plan/README.md).
