---
title: pyrlyn-glass
tags:
  - packages
  - module
---

# pyrlyn-glass

Glass components for Compose Multiplatform: panes over a soft wallpaper with a lit edge,
buttons, a segmented control, a search field, badges, a modal sheet, a floating status bar,
list rows, tiles, cards, a hero panel, a sidebar and a toolbar. It has no business logic.

- Directory: [`pyrlyn-glass/`](../../pyrlyn-glass)
- Module: `:glass`, coordinate `pyrlyn.glass:glass`, package `pyrlyn.glass`
- Targets: jvm, wasmJs, Android, iosArm64, iosSimulatorArm64
- Depends on: Compose Multiplatform 1.12.2 (`runtime`, `foundation`, `ui`, `material3`);
  [[shared-settings]] for the build
- Used by: [[pyrlyn-adwaita]] and [[pyrlyn-fluent]], which take `Glyph`, `GlyphIcon` and
  `AutoGrid` from here

## Entry points

Sources are in
[`glass/src/commonMain`](../../pyrlyn-glass/glass/src/commonMain). The package README maps
files to components:

| File | Holds |
| --- | --- |
| `Colors.kt` | `GlassColors`, `Pane`, `GlassTheme` |
| `Surfaces.kt` | `Wallpaper`, `Modifier.glass`, `Modifier.tilt`, `LetterIcon`, `ColorTile`, text styles |
| `Glyph.kt` | `Glyph`, `GlyphIcon` |
| `Controls.kt` | buttons, `Segmented`, `SearchField`, `Badge`, `Tag`, `CommandField`, `GlassSwitch`, `GlassSlider`, `Select`, `Swatch` |
| `Panels.kt` | `Sheet`, `StatusBar`, `ListRow`, `Tile`, `FeatureCard`, `StatCard`, `Facts`, `HeroPanel` |
| `Layout.kt` | `SidebarItem`, `Toolbar`, `NavigationArrows`, `AutoGrid` |

A consumer maps its own tokens to `GlassColors` and wraps its UI in `GlassTheme(colors)`.

## Platform source sets

Components are in `commonMain`. Code that differs on Android is split between `skikoMain`
(jvm, wasmJs and iOS, where Compose draws with Skiko) and `androidMain`.

## Build notes

- The Android target needs an Android SDK. `ANDROID_HOME` comes from the `android-sdk` tool in
  the root [`mise.toml`](../../mise.toml), and the SDK levels are in
  [`gradle.properties`](../../pyrlyn-glass/gradle.properties) (`pyrlyn.android.compileSdk`,
  `pyrlyn.android.minSdk`).
- UI tests run on jvm. wasmJs is compiled but its browser test task is disabled.

See the package [README](../../pyrlyn-glass/README.md) and
[AGENTS.md](../../pyrlyn-glass/AGENTS.md).
