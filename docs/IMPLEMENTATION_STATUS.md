# Implementation status

## Repository inspection

At the start of this work the repository contained only `README.md` with `# OG_ISLAND`; there was no Android source, Gradle configuration, manifest, test suite or existing feature to preserve. This branch establishes the initial app structure.

## Architecture in this baseline

| Area | Implementation |
| --- | --- |
| App shell | Native `MainActivity`, Overview and ISLAND STUDIO pages |
| Overlay lifecycle | One `IslandOverlayService` foreground service owns one `TYPE_APPLICATION_OVERLAY` window |
| Camera alignment | `CameraCutoutManager` reads `WindowMetrics` / `DisplayCutout`; manual dp offsets are local settings |
| Activity state | `ActivityCoordinator` is the single ordered in-process activity source |
| Notifications | Opt-in `NotificationListenerService`; local title/text, small icon, progress and available action labels |
| Media | Authorized active `MediaSession` controllers and transport controls |
| Local activities | SharedPreferences-backed timer and stopwatch engines |
| System activities | Battery-charging broadcasts; optional Bluetooth connected-profile query |
| Rendering | `IslandCanvasView` plus reusable `PixelMatrixEngine`, custom Canvas drawing and Android property animation |
| Preferences | SharedPreferences; six themes and local JSON-named presets |
| Sharing | Android drag/drop permission request, `ClipData` forwarding to `Intent.createChooser` |

## Completion matrix

### Implemented baseline

- Overlay grant flow, foreground-service notification/action, single-window lifecycle and screen/orientation position refresh.
- Dynamic cutout positioning with fallback to display center and Studio adjustment offsets.
- Compact and expanded layouts, tap/double-tap/long-press/swipe handling, animation pacing, touch-region limiting, mini-pill selection and same-priority reordering.
- Ten border animation selections and ten pixel patterns; six themes; geometry, palette, transparency, speed, glow and quality customization.
- MediaSession metadata, current play/pause state and transport controls; timer and stopwatch controls; battery charging percent; optional connected Bluetooth name/battery.
- Notification stacking, generic notification open/dismiss, and only source-published call/notification actions.
- Activity priority editor, custom collapse delay, preset save/load and best-effort Android drag-and-drop to Sharesheet.

### Partial / platform-dependent

- Camera alignment and overlay touch region must be validated against One UI/Android 15, including rotation, gesture navigation, cutout coordinate space and obscured-touch behavior.
- Notification classification is heuristic and does not fully model group summaries, remote-input replies or category-specific app semantics.
- Media metadata and controls depend on source app MediaSession publication. Pixel movement is not audio capture.
- Call accept/decline appears only when the call notification exposes matching actions; ordinary apps cannot control every Telecom call.
- Bluetooth is queried only for connected profiles after `BLUETOOTH_CONNECT`; exact profile coverage and battery availability vary by device.
- Cross-app drag-and-drop depends on the source app providing `ClipData` and URI grants; Android may block a drag from reaching an overlay.
- Local timer state survives process recreation; completion remains in the island briefly and posts a notification if allowed, but there is no exact-alarm permission or independent alarm service. Vendor battery restrictions can still stop a process.

### Not implemented yet

- Signed/release APK and Play-ready special-use foreground-service policy review.
- Per-activity auto-collapse durations, gesture remapping, notification remote-input quick reply/mark-as-read, persistent grouped-notification UI, activity history and preset deletion/export.
- First-party MediaProjection screen recording, full download manager integration, Google Maps turn-by-turn source integration, audio-level sensing, lyrics/favourites/shuffle/repeat and full Bluetooth audio routing controls.
- Destination-specific drag actions, file thumbnails/speed estimates, dynamic call contact image/phone details, call mute/hold/keypad and all requested special visual effects.
- Instrumented tests, Android 15 emulator run and physical Galaxy A14 5G verification.

## Build/test result

**Not built in this sandbox.** `java`, `gradle`, `sdkmanager`, `adb` and `kotlinc` are absent. No APK was generated. The repository includes a structural Python verifier and small JUnit catalog/priority invariants, but neither could substitute for Kotlin compilation; the Gradle tests were not run. Only XML/project-structure validation has been executed here. Android compilation and runtime claims remain unverified until the Android toolchain or a physical device is available.

## Recommended next steps

1. Sync and compile with JDK 17 + Android SDK 35; fix any compiler/API issues.
2. Run on an Android 15 emulator and a Samsung Galaxy A14 5G; verify cutout coordinates and tap-through region.
3. Test foreground-service start restrictions and One UI battery management; refine notification channel and special-use subtype for intended distribution.
4. Add instrumentation/UI tests for permission denial/grant, overlay attach/detach, rotation, notification/media priority, simultaneous activities, timer persistence and drag-and-share.
5. Implement remaining per-activity policies and actual-source integrations only where public Android APIs permit.
6. Produce a signed release APK only after device testing and a signing configuration is supplied outside the repository.
