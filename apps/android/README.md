# Spliceleaf for Android

An independent [AGPL-3.0](../../LICENSE) adaptation of [Chop](https://github.com/ReedG20/chop). Not an official build. Requires Android 8+ and an up-to-date Android System WebView. The Kotlin launcher packages the original React workspace locally instead of running Electron. Kotlin and Media3 handle document picking, source storage, encoding and saving. The previous Java editor remains available from Settings for older projects.

The workspace uses `dev.spliceleaf.workspace` so the older `dev.spliceleaf.editor` APK can remain installed with its drafts even when CI signatures differ. App data is not shared between the packages. The previous editor in Settings only accesses drafts created within this installation.

## Editing

- Open the sample project, or start a video, attach local media and press Send. A blank prompt builds the initial timeline offline. With a prompt, choose local-only, API or Termux. Project metadata, editing history and unsent drafts stay in the private WebView profile. Imported sources are copied into app storage. Uninstalling or clearing data deletes these. Deleting projects does not currently reclaim source files.
- Tap Edit timeline, select a clip and use the inspector tabs for timing, framing, effects and typography. Drag or trim clips directly; use Select to build a multi-clip selection and use frame-step controls for precise placement. Export renders picture layers, timed stills, text, audio, gaps and fades through Media3. Output dimensions and supported codecs depend on the device. Export progress is shown in review; saved files open in a video player or share sheet.
- Chat sends recent messages, notes, filenames and timing, not media, after confirmation. Proposed edits are constrained to supported timeline operations and require review. API models are editable at confirmation; keys stay in memory. The CLI path requires Termux with an authenticated `codex` or `claude` on the standard Termux path and external commands enabled. Grant command access only to apps you trust. Stopping a request discards its result, not necessarily the underlying job or its charges. Transcription separately sends AAC audio (up to 23 MB) to OpenAI after confirmation.
- This is not full desktop parity. No Node/HTML composition engine, macOS automation, community publishing, remote downloads, local transcription, live agent steering or desktop library interchange. Chat does not inspect the footage. Not all desktop options apply on Android.

## Build

The [Actions workflow](../../.github/workflows/android.yml) builds the renderer, runs browser and timeline checks, assembles and verifies the APK. Download `Spliceleaf-debug`. CI debug signing keys can change between runs; do not uninstall an existing app with important drafts to resolve signature conflicts. For distribution, sign using a stable private key and provide matching source.

Local build with Bun 1.4.4, Node 24, JDK 17, Gradle 8.11.1, Android SDK 35 and build tools 35.0.0:

```sh
bun install --frozen-lockfile --ignore-scripts
(cd apps/desktop && node --test android/timeline.test.mjs && bun run vite build --config android/vite.config.ts)
(cd apps/desktop && node android/smoke.mjs)
gradle -p apps/android testDebugUnitTest lintDebug assembleDebug
```

The offscreen browser test requires Chrome and simulates Android file writes and export callbacks. CI also launches an Android 15 emulator, tests real WebView restoration, renders a multilayer MP4 and inspects its decoded frames and audio. It does not test every device codec, document provider or live credential.
