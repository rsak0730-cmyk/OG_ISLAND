# OG Island — Android Dynamic Island

OG Island is a native Kotlin Android app that places a camera-aligned animated status island over the front-camera cutout. The repository now contains a working debug implementation with notification, media, timer, visual-customization and activity-management features.

> **Status:** Android unit tests and the debug APK are built by GitHub Actions. This is not a signed Play Store release, and runtime behavior still needs testing on an Android 15 emulator and the target Samsung Galaxy A14 5G.

## Target

- Samsung Galaxy A14 5G as the design target; cutout position is queried at runtime rather than hard-coded.
- Android 8.0 (API 26) minimum; Android 15 (API 35) target/compile SDK.
- Kotlin, Android Views/Canvas, one application module, no third-party runtime UI or analytics dependencies.
- Android Gradle Plugin 8.9.2, Gradle 8.11.1 wrapper, JDK 17.

## Implemented

- **Overlay and activity coordinator:** user-started foreground service, `TYPE_APPLICATION_OVERLAY`, cutout-aware position/calibration, priority-sorted notification, media-session, timer, stopwatch, battery and optional connected-Bluetooth activities.
- **Activity controls:** MediaSession play/pause/previous/next/seek; timer pause/resume/add-minute/reset/cancel; stopwatch start/pause/lap/reset; open/dismiss and source-published notification actions.
- **Notification actions:** grouped children collapse into a labelled/countable pill. A user-confirmed quick-reply prompt is available when the originating notification publishes a compatible `RemoteInput`; mark-as-read is available when the source publishes a matching action. Replies are sent through that notification action, never a private app API.
- **Rendering:** ten animated border choices, ten pixel patterns, five Canvas glass finishes (frosted, iridescent, liquid, crystal and smoked), six themes, expansion styles, custom colors and frame-quality controls.
- **Gestures:** tap, double-tap, long-press, horizontal-swipe and vertical-swipe behaviors are independently configurable and persist locally.
- **Multiple activities:** activity mini pills, overflow selection, same-priority reordering and dynamic priority ordering.
- **Island Studio:** live renderer preview, geometry and camera offsets, colors, borders, glass, animations, mini pills, collapse delay, gesture mapping, activity priorities and named local presets.
- **Activity history:** optional and off by default. When enabled, at most 100 activity titles/types and timestamps are stored locally; notification bodies and reply text are excluded. The user can view, clear or disable history.
- **Drag/drop chooser:** handles the complete `ClipData` payload, supports multiple items, uses Android's Sharesheet, and offers copy-text/open-item routes where applicable. Cross-app URI access is subject to Android drag-permission rules; the service-backed overlay rejects URI drops when it cannot obtain a temporary grant, rather than opening a broken share target.
- **Local tools and privacy:** persistent timer/stopwatch state, no root or accessibility interception, no analytics or network upload. Audio-looking pixels are visual animations, not audio measurements.

## Platform limits and unfinished scope

This is not a claim that every conceivable Dynamic-Island feature works on every Android device:

- Camera/cutout geometry, touch routing, One UI overlay policy and Android 15 foreground-service policy still need on-device validation. Studio offsets are provided for calibration.
- Quick reply and mark-as-read are available only when the source notification explicitly publishes a compatible `RemoteInput` or action. Call, navigation, download and transfer actions likewise depend on source-app notifications.
- Android does not provide ordinary overlays unrestricted access to other apps' audio, private video metadata, call controls, screen capture or download-manager internals. OG Island does not request `RECORD_AUDIO`, `MEDIA_PROJECTION`, contacts, phone-state, location or accessibility permissions.
- Glass finishes are Canvas-rendered visual treatments; they do not sample or blur pixels from the app behind the overlay.
- Auto-collapse is a global delay, not a per-activity policy. Preset deletion/export, activity-history export and dedicated first-party Maps/download/screen-recording integrations are not included.
- File URI drag-and-drop may be blocked for application-overlay windows by Android or the source app. The app reports this limitation and does not claim universal cross-app file transfer.
- There is no signed release APK or Play-distribution review. A release needs a signing configuration and policy/device review.

See [implementation status](docs/IMPLEMENTATION_STATUS.md), [privacy and permissions](docs/PRIVACY_AND_PERMISSIONS.md), and the [manual test plan](docs/MANUAL_TEST_PLAN.md).

## Build and install

1. Install Android Studio with **JDK 17** and Android SDK Platform **35** plus build tools.
2. Open this repository in Android Studio and allow Gradle sync, or configure a local JDK 17 and Android SDK.
3. Run:

   ```bash
   ./gradlew :app:testDebugUnitTest :app:assembleDebug
   ```

4. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The debug build uses application ID `com.ogisland.app.debug`.
5. Install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions runs the same unit tests/build on pushes to this branch and uploads the APK as **OG-Island-debug-APK**. The successful run for commit `b7a2cda` is [here](https://github.com/rsak0730-cmyk/OG_ISLAND/actions/runs/48560991408). The artifact is a ZIP bundle; extract `app-debug.apk` before installing. It is retained for 14 days.

## First-run setup

1. Launch **OG Island**.
2. Grant **Display over other apps** to render the camera-aligned window.
3. Enable **Notification access** only if you want notification/media details and source-published actions/quick replies.
4. Optionally grant **Connected Bluetooth device names**; this reads connected profiles only and never scans nearby devices.
5. Tap **Enable Dynamic Island**. Android may request notification permission for the ongoing foreground-service notification.
6. Adjust cutout offsets and pill geometry in **ISLAND STUDIO** if the vendor's display metrics differ from the system cutout bounds.

Disabling notification access does not block the overlay, timer, stopwatch or charging indicator. Activity history is a separate opt-in setting. See the privacy document for permission purposes and local data handling.
