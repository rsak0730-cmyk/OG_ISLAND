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
- **Notifications:** grouped children collapse into a labelled/countable pill. User-confirmed quick replies use a source-published `RemoteInput`; mark-as-read appears only when the source exposes an explicit matching action. Supported Maps and external screen-recording notifications can be classified; OG Island's own recording has a separate local activity.
- **Maps launch:** a user-entered destination opens Google Maps using its public navigation URI, with Android's generic `geo:` chooser as fallback. Turn-by-turn details still depend on Maps publishing an observable notification.
- **Downloads:** the user can submit an HTTPS URL to Android's public `DownloadManager`. OG Island tracks only its own request IDs and progress, can cancel active jobs and open completed files. Files go to OG Island's app-specific Downloads directory; the app does not inspect other apps' download-manager records.
- **Screen recording:** after an explicit Android MediaProjection consent prompt, OG Island can record silent H.264 video, show a foreground notification with Stop (when notifications are allowed), and expose Android's system stop controls. Recordings stay in app-specific Movies storage and can be opened, shared or deleted from Overview. No microphone audio is captured; secure or app-protected content may be blank or unavailable.
- **Rendering:** a single `IslandCanvasView` coordinates safe-inset geometry, a shared overlay-height contract, conservative display-cutout masking, asymmetric compact/expanded shape morphs, measured content layout and quality-paced animation; the live overlay and scaled Studio preview share this engine. The Android touch region follows the rendered island/mini-pill paths with the cutout exclusion removed, while pass-through to apps behind the transparent host remains platform-dependent. No-activity state uses a minimal camera-aware form. It includes ten animated border choices, ten pixel patterns, five Canvas glass finishes (frosted, iridescent, liquid, crystal and smoked), six themes and custom colors.
- **Gestures:** tap, double-tap, long-press, horizontal-swipe and vertical-swipe behaviors are independently configurable and persist locally.
- **Multiple activities:** activity mini pills, overflow selection, same-priority reordering and dynamic priority ordering.
- **Island Studio:** live renderer preview, geometry and camera offsets, colors, borders, glass, animations, mini pills, global and per-activity collapse delays, gesture mapping, activity priorities and named presets.
- **Presets:** local save/load/delete plus portable, versioned JSON import/export through Android's document picker. Imported settings are validated and bounded before storage.
- **Activity history:** optional and off by default. When enabled, at most 100 activity titles/types and timestamps are stored locally; notification bodies and reply text are excluded. The user can view, clear, disable or export history JSON.
- **Sharing:** the Android document picker provides a reliable multi-file Sharesheet path. Overlay drag/drop also handles full `ClipData`, with copy-text/open-item routes where supported; cross-app URI access for overlay drops still depends on Android drag-permission rules and fails safely when no grant is available.
- **Local tools and privacy:** timer deadlines and stopwatch elapsed state persist locally and republish when the app or overlay service resumes; no root, accessibility interception, analytics or app-server upload. OG-Island-started downloads are an explicit exception to offline behavior: the URL is handed to Android DownloadManager, which performs the requested transfer. Audio-looking pixels are visual animations, not audio measurements.

## Platform limits

This is not a claim that every conceivable Dynamic-Island feature works on every Android device:

- Camera/cutout geometry, overlay touch-region pass-through, One UI overlay policy and Android 15 foreground-service policy still need on-device validation. Studio offsets are provided for calibration; transparent-area pass-through is not claimed without a device test.
- Quick reply and mark-as-read are available only when the source notification explicitly publishes a compatible `RemoteInput` or action. Maps turn-by-turn details and external screen-recording status are notification-driven and may not be published or visible on every device; OG Island's own capture status comes from its consented recording service.
- Android does not provide ordinary overlays unrestricted access to other apps' audio, private video metadata, call controls or other apps' download-manager internals. Screen capture requires a fresh Android MediaProjection consent for each session; secure content and apps that block capture may appear blank or unavailable. OG Island records video only and does not request microphone access.
- A source/system screen-recording notification may also be classified when notification access is enabled, but notification visibility and wording vary by device. The app's own recording uses a separate consented MediaProjection foreground service.
- The download shortcut is limited to URLs the user explicitly enters and downloads OG Island enqueues itself. It uses Android DownloadManager and app-specific storage; it does not monitor or control arbitrary browser downloads.
- Glass finishes are Canvas-rendered visual treatments; they do not sample or blur pixels from the app behind the overlay.
- Calls, navigation and an active screen recording stay expanded; other activities use the global collapse delay unless overridden per activity type.
- File URI drag-and-drop may be blocked for application-overlay windows by Android or the source app. Use the built-in document-picker share route when an overlay drop cannot receive a temporary URI grant.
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

The prior GitHub Actions run [48683137479](https://github.com/rsak0730-cmyk/OG_ISLAND/actions/runs/48683137479) passed tests, lint, debug assembly and artifact upload for the earlier camera-alignment change; it predates the current renderer replacement and does not verify these edits. The workflow on this branch runs the structural check, unit tests, Android lint and debug build, then uploads **OG-Island-debug-APK** as a ZIP bundle; extract `app-debug.apk` before installing. No APK or runtime result is claimed for the current engine-replacement commit.

## First-run setup

1. Launch **OG Island**.
2. Grant **Display over other apps** to render the camera-aligned window.
3. Enable **Notification access** only if you want notification/media details and source-published actions/quick replies.
4. Optionally grant **Connected Bluetooth device names**; this reads connected profiles only and never scans nearby devices.
5. Tap **Enable Dynamic Island**. Android may request notification permission for the ongoing foreground-service notification.
6. Adjust cutout offsets and pill geometry in **ISLAND STUDIO** if the vendor's display metrics differ from the system cutout bounds.
7. Enter a download URL only when you want OG Island to start that transfer; Android DownloadManager stores it in the app-specific Downloads directory.
8. To record video, choose **Record this screen** and approve Android's per-session prompt; only video is captured, and the resulting file can be opened, shared or deleted in Overview.

Disabling notification access does not block the overlay, timer, stopwatch, Downloads started by OG Island, charging indicator, or OG Island's independently consented screen recording. Activity history is a separate opt-in setting. See the privacy document for permission purposes and local data handling.
