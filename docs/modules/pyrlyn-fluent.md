---
title: pyrlyn-fluent
tags:
  - packages
  - module
---

# pyrlyn-fluent

Fluent components for Compose Multiplatform in the Pyrlyn Windows 11 design system: a wall
under a window material, a title bar with caption buttons, a navigation view, a content
layer, cards with a lit edge, extruded icons, controls, an activity flyout and a content
dialog. It has no business logic.

- Directory: [`pyrlyn-fluent/`](../../pyrlyn-fluent)
- Module: `:fluent`, coordinate `pyrlyn.fluent:fluent`, package `pyrlyn.fluent`
- Targets: jvm, wasmJs
- Depends on: [[pyrlyn-glass]] (`pyrlyn.glass:glass`, exposed as `api`); Compose
  Multiplatform 1.12.2; JNA 5.19.1 on jvm; [[shared-settings]] for the build

## Entry points

Sources are in [`fluent/src`](../../pyrlyn-fluent/fluent/src):

| File | Holds |
| --- | --- |
| `Colors.kt` | `FluentColors`, `WindowMaterial`, `Presets`, `FluentType`, `FluentTheme` |
| `Surfaces.kt` | `Wall`, `WindowMaterialLayer`, `Modifier.card`, `Modifier.lift`, `AppIcon`, `FeatureIcon`, `BrandTile` |
| `Controls.kt` | buttons, `SearchBox`, `ToggleSwitch`, `ComboBox`, `FluentSlider`, `RadioButtons`, `Swatch`, `SelectorBar`, badges, `ReleaseTag`, `CommandField`, `TerminalOutput`, progress |
| `Layout.kt` | `TitleBar`, `CaptionButtons`, `NavItem`, `ContentLayer`, `PageHead`, `Breadcrumb` |
| `Panels.kt` | `Panel`, `LiftPanel`, `ListRow`, `SettingsCard`, `Tile`, `FeatureCard`, `StatCard`, `ActivityFlyout`, `InfoBar`, `FactsList`, `LogRow`, `HeroPanel`, `HeroScene` |
| `Dialog.kt` | `ContentDialog` |
| `WindowZones.kt` | `WindowZone`, `WindowZones`, `Modifier.windowZone`: which parts of a self-drawn title bar move the window |
| `WindowsFrame.kt` (jvm) | `WindowsFrame`: the system frame on Windows 11 for an undecorated window |

## The native frame

`jvmMain` holds one thing: `WindowsFrame`. On Windows 11 it gives an undecorated
`ComposeWindow` the system's rounded corners, shadow, Snap Layouts and system menu, and puts
Mica or Acrylic behind a see-through canvas; `LocalWindowBackdrop` then drops the wall and
the fill. Attach it before the window is first shown. It returns null off Windows 11 and the
window keeps working as it was. JNA stays `internal`.

Everything else is `commonMain` and takes platform actions as callbacks.

See the package [README](../../pyrlyn-fluent/README.md) and
[AGENTS.md](../../pyrlyn-fluent/AGENTS.md).
