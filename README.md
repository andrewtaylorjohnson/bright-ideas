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
- There are no analytics, tracking or ads, and nothing is collected.
- **Live sync is off until you pair the phone** with your own Bright Ideas sync server (`server/`, which you run on your own Cloudflare account). Until then the tool uses no network at all. Once paired, your canvases, pictures and voice clips are also kept on that server, to keep your devices in step; unpairing (Settings) stops it.
- Canvases can also leave the phone if you sync them with the Bright Ideas desktop app over USB, through LightOS's Tool Manager. They aren't included in Light's cloud backups.
- Permissions: **photos** (`READ_MEDIA_IMAGES`, asked the first time you add a photo), **microphone** (`RECORD_AUDIO`, asked the first time you record a clip), **internet** (`INTERNET`, used only for live sync once paired) and **camera** (`CAMERA`, only to scan the pairing QR code).

## Repository layout

This repository is a fork of Light's SDK. Bright Ideas itself is:

| Path | What |
| --- | --- |
| `tool/lighttool.toml` | Tool id (`com.andre.brightideas`), name, version, permissions |
| `tool/src/main/kotlin/com/andre/ideas/` | The tool (screens, canvas, storage) |
| `tool/src/main/kotlin/com/andre/ideas/model/` | Plain Kotlin canvas model, shared with the desktop app |
| `tool/src/test/` | Unit tests |
| `server/` | The live sync server (Cloudflare Worker + Durable Object, TypeScript; see `server/PROTOCOL.md`). It also serves the website |
| `web/` | The website: the same editor for any computer's browser (Kotlin + Compose for WebAssembly; a separate Gradle project) |
| `desktop/` | The older Windows desktop app and USB sync (a separate Gradle project; Light's build ignores it) |

Everything else (`sdk/`, `plugin/`, `docs/`, `examples/`, ...) is Light's SDK, unchanged. Light's own README is [on their repository](https://github.com/lightphone/light-sdk#readme).

## Building

Needs JDK 17 and the Android SDK.

```sh
./gradlew -DlightSdk.toolOnly=true :tool:assembleDebug        # the tool
./gradlew -DlightSdk.toolOnly=true :tool:testDebugUnitTest    # its tests
./gradlew -DlightSdk.toolOnly=true :tool:lintDebug            # Light's rules
cd web && ./gradlew wasmJsBrowserDistribution                 # the website
cd server && npm install && npm run deploy                    # the sync server and website, to your Cloudflare account
cd desktop && ./gradlew run                                   # the desktop app
```

The website keeps canvases in the browser it's opened in (IndexedDB) unless "Keep canvases on this computer" is turned off in its Settings, and talks only to the server that serves it. Its font is [Arimo](https://github.com/googlefonts/arimo) (SIL Open Font License, `web/src/wasmJsMain/resources/fonts/OFL.txt`), which has the same widths as Arial.

## License

MIT (see `LICENSE`). Bright Ideas © 2026 Andrew Taylor Johnson; Light's SDK © 2026 The Light Phone.
