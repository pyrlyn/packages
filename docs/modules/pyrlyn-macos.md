---
title: pyrlyn-macos
tags:
  - packages
  - module
---

# pyrlyn-macos

macOS-style components for Compose Multiplatform from the MacOS-Pyrlyn-UI design: a sidebar
and toolbar, pill buttons, pickers, pop-up buttons, fields, menus, sheets, a chat transcript
and a composer. Dark and light palettes; Inter and Roboto Mono are bundled. It has no
business logic.

- Directory: [`pyrlyn-macos/`](../../pyrlyn-macos)
- Module: `:macos`, coordinate `pyrlyn.macos:macos`, package `pyrlyn.macos`
- Targets: jvm, wasmJs
- Depends on: Compose Multiplatform 1.12.2 (`runtime`, `foundation`, `ui`);
  [[shared-settings]] for the build. It does not use [[pyrlyn-glass]].

## Entry points

Sources are in [`macos/src/commonMain`](../../pyrlyn-macos/macos/src/commonMain):

| File | Holds |
| --- | --- |
| `Theme.kt` | `MacColors`, `MacFonts`, `MacType`, `MacSpace`, `MacRadius`, `MacSize`, `Mac`, `MacTheme`, `Tone` |
| `Content.kt` | `Label`, `ProvideMacContent`, `controlState`, `focusRing` |
| `MacIcon.kt` | `MacIcon`, `Icon` |
| `Controls.kt` | `Button`, `IconButton`, `PickerButton`, `SendButton`, `Chip`, `Switch`, `PopUpButton`, `Field`, `ControlRow` |
| `Fields.kt` | `TextField`, `TextArea`, `SearchField`, `SearchButton` |
| `Lists.kt` | `SectionLabel`, `SidebarRow`, `SettingsItem`, `Status`, `Toolbar`, `ListRow`, hairline modifiers |
| `Surfaces.kt` | elevation modifiers, `Scrim`, `Sheet`, `SheetHeading`, `SheetButtons`, `Rule`, `IconTile`, `StatusDot`, `WindowControls` |
| `Overlays.kt` | `Menu`, `MenuItem`, `MenuSection`, `MenuSeparator`, `HoverCard`, `SplitButton` |
| `Transcript.kt` | `Banner`, `Message`, `CommandCard`, `LabeledDivider`, `Disclosure`, `Composer` |

## Notes

- Components are `commonMain` only. The bundled fonts are the one per-platform part
  (`jvmMain`, `wasmJsMain`).
- The design file draws dark screens only; the light palette is derived from it.
- Compose has no vibrancy, so the sidebar and sheets are opaque fills.

See the package [README](../../pyrlyn-macos/README.md) and
[AGENTS.md](../../pyrlyn-macos/AGENTS.md).
