# Implementation status

OG Island is a native Android debug implementation, not a signed release or a claim that every system-level Dynamic-Island feature is available on every device.

## Current architecture and implemented features

| Area | Implementation |
| --- | --- |
| App shell | Native `MainActivity`, Overview and ISLAND STUDIO pages |
| Overlay lifecycle | User-enabled `IslandOverlayService` foreground service owns the `TYPE_APPLICATION_OVERLAY` |
| Camera alignment | `CameraCutoutManager` reads `WindowMetrics` / `DisplayCutout`; local horizontal/vertical calibration offsets are available |
| Activity state | `ActivityCoordinator` is the single ordered in-process source for notification, media, local timer/stopwatch, system and app-started download activities |
| Notifications | Opt-in `NotificationListenerService`; source-published actions, `RemoteInput` quick replies, grouped-child summary/count, open/dismiss and mark-as-read when exposed by the source |
| Media | Authorized active `MediaSession` controllers and public transport controls; no audio capture |
| Local activities | SharedPreferences-backed timer and stopwatch engines; persistent local event history is optional and title-only |
| System activities | Battery-charging broadcasts; optional `BLUETOOTH_CONNECT`-gated connected-profile query |
| Downloads | Explicitly user-entered HTTPS URLs are enqueued through public `DownloadManager` APIs. OG Island persists only its own download IDs, samples progress while the overlay service runs, supports cancel/open/dismiss, and writes to app-specific external Downloads storage. |
| Navigation | A Maps launch affordance uses public `google.navigation:` / `geo:` intents; route details depend on an observable source notification. |
| Screen recording | Notification-listener classification only; no recording, capture, or control of Android's system recorder. |
| Rendering | `IslandCanvasView`, `PixelMatrixEngine`, ten border animations, ten pixel patterns and five Canvas glass finishes |
| Interaction | Persisted tap/double-tap/long-press/horizontal/vertical gesture mappings, mini-pill selection, same-priority reordering and per-activity auto-collapse overrides |
| Preferences | SharedPreferences; six themes, local JSON-named presets, geometry/color/animation configuration; versioned preset import/export via the Storage Access Framework and delete controls |
| Sharing | Type-aware Android Sharesheet for all dropped clip items; copy-text/open-file shortcut intents where available; temporary drag URI permission is required |

## Implemented behavior in more detail

- Notification replies use only action `RemoteInput` data published in the active notification. A text/suggestion prompt is shown; no reply is sent until the user confirms. “Mark as read” is a label-matched, source-published notification action, not an inferred private API.
- Android child notifications with the same `Notification.group` render as one pill with a group label/count. A representative child supplies the available open/reply/dismiss action.
- Activity history is opt-in and disabled by default. It stores at most 100 local event summaries (title, type, start/update/end time), not notification bodies or reply text. The app exposes view, clear and disable controls.
- Per-activity collapse policies are stored with settings and named presets. An absent override inherits the global delay; zero disables collapse for that type; user-entered values are bounded to 0–600 seconds. Calls and navigation remain persistent by design.
- Preset export/import uses versioned JSON files selected with Android's Storage Access Framework. The importer accepts the current portable envelope and legacy raw preset objects, validates known fields, clamps numeric settings and ignores unknown values. Presets remain local until the user explicitly exports a file.
- Maps launch uses only public URI intents. OG Island does not query a route, obtain location, or call a Google SDK/service directly. If Maps publishes a navigation notification and the user enables notification access, the listener may classify it for the pill.
- OG-Island-started downloads are limited to HTTPS URLs entered by the user and tracked by their DownloadManager IDs. Android's system DownloadManager performs the transfer. Other apps' downloads are not queried; their visible notifications may still be classified by the notification listener. Completed files are stored in the app-specific external Downloads directory and remain there when the activity pill is dismissed.
- Screen recording is surfaced only when the listener receives a notification with screen-recording wording. OG Island does not start capture, request `MediaProjection`, or read video/audio frames.
- Gesture settings and glass finish are included in local settings and named presets. Glass finishes are Canvas-rendered visuals, not a blur/refraction of pixels from other apps.
- Drag sharing handles text and multiple URI items rather than silently selecting only the first clip item. If the overlay context cannot obtain an Android temporary URI drag permission, URI drops are rejected with an explanatory toast; text-only drops can still use the chooser.

## Platform limits and remaining scope

- Camera/cutout geometry, overlay touch routing, One UI behavior, Android 15 foreground-service policy, system DownloadManager behavior and file-picker round trips require emulator/device verification. No physical Galaxy A14 5G test is claimed.
- Notification reply/mark-as-read, media buttons, call actions, Maps turn-by-turn details and screen-recording status depend on source apps/system software publishing supported public notifications/actions or MediaSessions.
- Ordinary apps cannot inspect private video metadata, control every Telecom call, capture other apps' audio, or query/control other apps' private DownloadManager records. No `RECORD_AUDIO`, `MEDIA_PROJECTION`, phone-state, contacts, location or accessibility permissions are requested. The normal `INTERNET` permission exists only to support the user-requested DownloadManager transfer.
- Service-backed overlay windows are not Activities; Android may refuse cross-app URI drag permissions for them. The UI fails safely rather than pretending every file drop can be shared.
- Activity-history export, a signed release APK and Play-distribution review are not included.

## Build and verification

The last previously verified GitHub Actions run was [run 48561360964](https://github.com/rsak0730-cmyk/OG_ISLAND/actions/runs/48561360964), for commit `3aa5a392634e7302afe537ba08302723b0836bc1`. It passed `:app:testDebugUnitTest` and `:app:assembleDebug` and uploaded `OG-Island-debug-APK` (1,012,724 bytes; 14-day retention). That run predates the current per-activity collapse, preset import/export/delete, Maps, DownloadManager and screen-recording classification work; it is not verification of the current tree.

`python3 tools/verify_project.py` is a structural XML/project check only. It does not compile Kotlin, run lint, or verify device behavior. See the [manual test plan](MANUAL_TEST_PLAN.md) for device scenarios and the [privacy document](PRIVACY_AND_PERMISSIONS.md) for local data handling.
