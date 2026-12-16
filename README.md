# Bright Ideas

A canvas for notes on the **Light Phone III**: type, handwrite, draw shapes, add photos and voice clips on a page that goes on in every direction. Built with [Light's SDK](https://github.com/lightphone/light-sdk) for LightOS's Tool Library.

## What it does

- **A list of canvases**, newest first, in folders (and folders inside folders). Select several to move or delete them.
- **An endless canvas**: two fingers pan and pinch-zoom; show-all frames everything (or the selection).
- **Tools**: select (move, resize, rotate), text (plain, bulleted lists, checklists), brush and eraser, shapes (rectangle, oval, polygon, freeform polygon, line, arrow; outlined or filled), photos, voice clips, and a marquee (box, oval or polygon lasso).
- **Editing**: 100 steps of undo and redo; double-tap a selection for copy, cut, paste, group and ungroup.
- **Invert colors** in Settings, for white on black or black on white.
- **A desktop app** (`desktop/`, Windows) that edits the same canvases on a computer and syncs them with the phone over USB.

## Privacy

- Canvases are stored on the phone, in the tool's private storage.
- The tool has **no internet permission**: nothing is sent anywhere, and there are no analytics, tracking or ads.
- Canvases leave the phone only if you sync them with the Bright Ideas desktop app, over USB, through LightOS's Tool Manager. They aren't included in Light's cloud backups.
- Permissions: **photos** (`READ_MEDIA_IMAGES`, asked the first time you add a photo) and **microphone** (`RECORD_AUDIO`, asked the first time you record a clip).

## Repository layout

This repository is a fork of Light's SDK. Bright Ideas itself is:

| Path | What |
| --- | --- |
| `tool/lighttool.toml` | Tool id (`com.andre.brightideas`), name, version, permissions |
| `tool/src/main/kotlin/com/andre/ideas/` | The tool (screens, canvas, storage) |
| `tool/src/main/kotlin/com/andre/ideas/model/` | Plain Kotlin canvas model, shared with the desktop app |
| `tool/src/test/` | Unit tests |
| `desktop/` | The Windows desktop app and sync (a separate Gradle project; Light's build ignores it) |

Everything else (`sdk/`, `plugin/`, `docs/`, `examples/`, ...) is Light's SDK, unchanged. Light's own README is [on their repository](https://github.com/lightphone/light-sdk#readme).

## Building

Needs JDK 17 and the Android SDK.

```sh
./gradlew -DlightSdk.toolOnly=true :tool:assembleDebug        # the tool
./gradlew -DlightSdk.toolOnly=true :tool:testDebugUnitTest    # its tests
./gradlew -DlightSdk.toolOnly=true :tool:lintDebug            # Light's rules
cd desktop && ./gradlew run                                   # the desktop app
```

## License

MIT (see `LICENSE`). Bright Ideas © 2026 Andrew Taylor Johnson; Light's SDK © 2026 The Light Phone.
