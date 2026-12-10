# OG Island — Android Dynamic Island

OG Island is a native Kotlin Android app that places a camera-aligned animated status island over the front-camera cutout. The repository contains a debug implementation with notification, media, local timer/stopwatch, appearance and activity-management features.

> **Status:** GitHub Actions builds the Android unit tests and debug APK. This is not a signed Play Store release, and runtime behavior still needs testing on an Android 15 emulator and the target Samsung Galaxy A14 5G.

## Target

- Samsung Galaxy A14 5G as the design target; cutout position is queried at runtime rather than hard-coded.
- Android 8.0 (API 26) minimum; Android 15 (API 35) target/compile SDK.
- Kotlin, Android Views/Canvas, one application module, no third-party runtime UI or analytics dependencies.
- Android Gradle Plugin 8.9.2, Gradle 8.11.1 wrapper, JDK 17.

## Implemented

- **Overlay and activity coordinator:** user-started foreground service, `TYPE_APPLICATION_OVERLAY`, cutout-aware position/calibration, priority-sorted notification, media-session, timer, stopwatch, battery, optional connected-Bluetooth and OG-Island-started DownloadManager activities.
- **Activity controls:** MediaSession play/pause/previous/next/seek; timer pause/resume/add-minute/reset/cancel; stopwatch start/pause/lap/reset; open/dismiss and source-published notification actions.
- **Notifications:** grouped children collapse into a labelled/countable pill. User-confirmed quick replies use a source-published `RemoteInput`; mark-as-read appears only when the source exposes a matching action. Supported Maps and screen-recording notifications can be classified as activities.
- **Maps launch:** a user-entered destination opens Google Maps using its public navigation URI, with Android's generic `geo:` chooser as fallback. Turn-by-turn details still depend on Maps publishing an observable notification.
- **Downloads:** the user can submit an HTTPS URL to Android's public `DownloadManager`. OG Island tracks only its own request IDs and progress, can cancel active jobs and open completed files. Files go to OG Island's app-specific Downloads directory; the app does not inspect other apps' download-manager records.
- **Rendering:** ten animated border choices, ten pixel patterns, five Canvas glass finishes (frosted, iridescent, liquid, crystal and smoked), six themes, expansion styles, custom colors and frame-quality controls.
- **Gestures:** tap, double-tap, long-press, horizontal-swipe and vertical-swipe behaviors are independently configurable and persist locally.
- **Multiple activities:** activity mini pills, overflow selection, same-priority reordering and dynamic priority ordering.
- **Island Studio:** live renderer preview, geometry and camera offsets, colors, borders, glass, animations, mini pills, global and per-activity collapse delays, gesture mapping, activity priorities and named presets.
- **Presets:** local save/load/delete plus portable, versioned JSON import/export through Android's document picker. Imported settings are validated and bounded before storage.
- **Activity history:** optional and off by default. When enabled, at most 100 activity titles/types and timestamps are stored locally; notification bodies and reply text are excluded. The user can view, clear or disable history.
- **Drag/drop chooser:** handles the complete `ClipData` payload, supports multiple items, uses Android's Sharesheet, and offers copy-text/open-item routes where applicable. Cross-app URI access is subject to Android drag-permission rules; the service-backed overlay rejects URI drops when it cannot obtain a temporary grant, rather than opening a broken share target.
- **Local tools and privacy:** persistent timer/stopwatch state; no root, accessibility interception, analytics or app-server upload. OG-Island-started downloads are an explicit exception to offline behavior: the URL is handed to Android DownloadManager, which performs the requested transfer. Audio-looking pixels are visual animations, not audio measurements.

## Platform limits

This is not a claim that every conceivable Dynamic-Island feature works on every Android device:

- Camera/cutout geometry, touch routing, One UI overlay policy and Android 15 foreground-service policy still need on-device validation. Studio offsets are provided for calibration.
- Quick reply and mark-as-read are available only when the source notification explicitly publishes a compatible `RemoteInput` or action. Maps turn-by-turn details and screen-recording status are notification-driven and may not be published or visible on every device.
- Android does not provide ordinary overlays unrestricted access to other apps' audio, private video metadata, call controls, screen capture or other apps' download-manager internals. OG Island does not request `RECORD_AUDIO`, `MEDIA_PROJECTION`, contacts, phone-state, location or accessibility permissions.
- OG Island does not start or capture a system screen recording. It only presents a matching recording notification if Android/source software exposes one through notification access.
- The download shortcut is limited to URLs the user explicitly enters and downloads OG Island enqueues itself. It uses Android DownloadManager and app-specific storage; it does not monitor or control arbitrary browser downloads.
- Glass finishes are Canvas-rendered visual treatments; they do not sample or blur pixels from the app behind the overlay.
- Calls and navigation are treated as persistent activities; other expanded activities use the global collapse delay unless overridden per activity type. Activity-history export is not included.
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

GitHub Actions runs the same unit tests/build on pushes to this branch and uploads the APK as **OG-Island-debug-APK**. The last previously verified run for commit `3aa5a392634e7302afe537ba08302723b0836bc1` is [here](https://github.com/rsak0730-cmyk/OG_ISLAND/actions/runs/48561360964); it predates the current per-activity/preset/download changes. The artifact is a ZIP bundle retained for 14 days.

## First-run setup

1. Launch **OG Island**.
2. Grant **Display over other apps** to render the camera-aligned window.
3. Enable **Notification access** only if you want notification/media details and source-published actions/quick replies.
4. Optionally grant **Connected Bluetooth device names**; this reads connected profiles only and never scans nearby devices.
5. Tap **Enable Dynamic Island**. Android may request notification permission for the ongoing foreground-service notification.
6. Adjust cutout offsets and pill geometry in **ISLAND STUDIO** if the vendor's display metrics differ from the system cutout bounds.
7. Enter a download URL only when you want OG Island to start that transfer; Android DownloadManager stores it in the app-specific Downloads directory.

Disabling notification access does not block the overlay, timer, stopwatch, Downloads started by OG Island, or charging indicator. Activity history is a separate opt-in setting. See the privacy document for permission purposes and local data handling.
