# OG Island — Android Dynamic Island

OG Island is a native Kotlin Android application that places a camera-aligned, animated status island over the front-camera cutout. The repository started as a README-only shell; this branch adds a first working Android implementation rather than treating the concept as a static mockup.

> **Status:** implementation baseline in progress. Source and Android project configuration are present, but a build or device run has **not** been verified in this sandbox because Java, Gradle and the Android SDK are not installed. Do not treat this as a release APK or a fully completed version of the requested feature set.

## Target

- Samsung Galaxy A14 5G as the design target; cutout position is queried at runtime rather than hard-coded.
- Android 8.0 (API 26) minimum; Android 15 (API 35) target/compile SDK.
- Kotlin, Android Views/Canvas, one application module, no third-party runtime UI or analytics dependencies.
- Android Gradle Plugin 8.9.2, Gradle 8.11.1 wrapper, JDK 17.

## Implemented in this baseline

- **Real overlay:** user-started foreground service, `TYPE_APPLICATION_OVERLAY`, display-cutout-aware layout, configurable size/radius/offsets and a narrow touchable region around the island. The compact pill remains dimensionally fixed while its idle pixel matrix animates.
- **One activity coordinator:** notification, media-session, timer, stopwatch, battery and optional connected-Bluetooth updates feed one priority-sorted model. The overlay service owns one window; activities do not create their own services/windows.
- **Canvas engine:** animated border variants (Neon Swimmer, Flowing Light, Breathing Glow, Pixel Runner, Dual Energy, Aurora Flow, Liquid Border, Spark Trail, Energy Pulse and Liquid Reflection), ten pixel-field patterns, theme colours, reduced/balanced/smooth/high-quality frame pacing, and a 400 ms morph transition.
- **Multiple activity pills:** independent activity records, priority selection, compact mini-pill row, overflow pill, per-activity accents and drag reordering within a priority class.
- **Working controls where Android exposes them:** MediaSession play/pause/previous/next/seek; timer pause/resume/add-minute/reset/cancel; stopwatch start/pause/lap-count/reset; notification open/dismiss and source-published notification actions; battery/Bluetooth settings shortcuts.
- **System integrations:** notification listener (opt-in), active MediaSession monitoring, charging broadcasts and optional `BLUETOOTH_CONNECT`-gated connected-profile status. Notification previews and settings remain local.
- **Drag/share:** accepts supported `ClipData` MIME types delivered to the overlay and forwards the item to Android's Sharesheet. This is subject to the source app and Android's cross-app drag permissions.
- **Island Studio:** live renderer preview, six themes, dimensions/radius/border/transparency, custom hex colours, border/expansion/pixel animation selection, frame quality, glow/speed, mini pills, collapse delay, camera offsets, activity priority ordering and local named presets.
- **Local tools:** persistent timer and stopwatch state; automatic collapse resets on interaction and is suspended while a call/navigation activity is present.
- **No root or accessibility interception.** No notification or contact information is uploaded.

## Known platform limitations / incomplete scope

This is a substantial first implementation, not the entire product specification. In particular:

- This workspace has no Android toolchain, so there is no verified build, emulator test, Samsung-device test, signed release or APK yet.
- Camera/cutout geometry, touch routing, One UI overlay policy and Android 15 foreground-service policy still need on-device validation on a Galaxy A14 5G. The Studio offsets are provided for calibration.
- Audio “equalizer” pixels are playback-state animations, **not** measured audio amplitude. Capturing other apps' audio is not generally available to an ordinary overlay and is intentionally not requested.
- Calls, navigation, downloads, screen recording and transfer controls are available only to the extent the source app exposes them through an active notification/action. OG Island does not claim universal call control, private video metadata, screen capture, or unrestricted third-party playback control.
- Notification quick reply/mark-as-read, grouped-notification presentation, per-activity collapse policies, gesture remapping, a complete drag destination chooser, activity history and all requested special glass effects remain follow-up work.
- Timer completion appears for 10 seconds in the island and posts an Android timer notification when notification permission is available; alert behavior and resilience under vendor battery killing still need device testing.
- Reordering is limited to same-priority activity groups; the compact row shows a bounded set plus an overflow pill.

See [implementation status](docs/IMPLEMENTATION_STATUS.md), [privacy and permissions](docs/PRIVACY_AND_PERMISSIONS.md), and the [manual test plan](docs/MANUAL_TEST_PLAN.md).

## Build

1. Install Android Studio with **JDK 17** and Android SDK Platform **35** plus build tools.
2. Open this repository directory in Android Studio and allow Gradle sync.
3. Or, with a local JDK 17 and Android SDK configured:

   ```bash
   ./gradlew :app:assembleDebug
   ./gradlew :app:testDebugUnitTest
   ```

4. The debug APK, if the build succeeds, is written to `app/build/outputs/apk/debug/app-debug.apk`.
5. Install on a test device with `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

The first build needs access to Google's Maven repository, Maven Central and the Gradle distribution host. This execution environment does not provide Java/Gradle/Android SDK, so those build commands were not run here. A release APK additionally needs a user-managed signing configuration; no signing credentials are included.

## First-run setup

1. Launch **OG Island**.
2. Grant **Display over other apps** to render the camera-aligned window.
3. Enable **Notification access** only if you want notification previews and active media-session integration.
4. Optionally grant **Connected Bluetooth device names**; this reads connected profiles only and never scans nearby devices.
5. Tap **Enable Dynamic Island**. Android may request notification permission for the ongoing foreground-service notification.
6. Adjust cutout offsets and pill geometry in **ISLAND STUDIO** if the vendor's display metrics differ from the system cutout bounds.

Disabling notification access does not block the overlay, timer, stopwatch or charging indicator. See the privacy document for each permission's purpose and data handling.
