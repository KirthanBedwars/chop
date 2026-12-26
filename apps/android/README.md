# Spliceleaf for Android

An independent native Android adaptation of [Chop](https://github.com/ReedG20/chop)'s editing workflow, under the repository's [AGPL-3.0 license](../../LICENSE). Not an official Chop build. Android 8.0 or later. It does not run Electron or require a Mac.

## Make a cut

1. Tap **Add video** and pick one or more videos. Projects reference the originals through Android's document picker. Moving or deleting the files can break playback. Project data stays in app storage and is lost on uninstall.
2. Tap a timeline clip, scrub within it and choose **Set in**, **Set out** or **Split**. Swipe the tools sideways for reordering, duplication, deletion or muting the entire sequence. **Undo** retains up to 50 changes during the editing session. **Projects** reopens saved drafts.
3. Type commands and press **Apply**. For example: `split at 1.5; select 1; delete; keep first 3; mute`. Each time is in seconds relative to the selected clip after preceding edits. The entire line succeeds or fails together.
4. Alternatively type a request and use **Ask another app**. The Android share sheet sends text only after confirmation. Choose an assistant that accepts plain text, then review and paste its response into the command field. This is not a built-in AI model or a connection to the desktop agent CLIs.
5. Choose **Export** and a new MP4 destination. Keep the app open during encoding. Allow space for a temporary render plus the output. Cancelling can leave an empty destination document. Codec and mixed-source support depend on the device.

This version supports one sequential video track. It does not import desktop project folders, render HTML layers, transcribe speech or access Community.

## Build

The [Android APK workflow](../../.github/workflows/android.yml) runs on changes to this directory or the workflow. Once on the default branch it can also be started from **Actions → Android APK → Run workflow**. Download and unzip `Spliceleaf-debug` to install the debug-signed APK. Ephemeral runner keys may differ between builds; do not uninstall an existing build with important drafts. Use a stable private signing key for distribution and provide corresponding source.

For local builds install JDK 17, Gradle 8.11.1, Android SDK platform 35 and build tools 35.0.0. Set `ANDROID_HOME` to the SDK root. From the repository root run:

```sh
gradle -p apps/android testDebugUnitTest lintDebug assembleDebug
```

The APK is under `apps/android/build/outputs/apk/debug/`.
