# Implementation status

OG Island is a native Android debug implementation, not a signed release or a claim that every system-level Dynamic-Island feature is available on every device.

## Current architecture and implemented features

| Area | Implementation |
| --- | --- |
| App shell | Native `MainActivity`, Overview and ISLAND STUDIO pages |
| Overlay lifecycle | User-enabled `IslandOverlayService` foreground service owns the `TYPE_APPLICATION_OVERLAY` |
| Camera alignment | `CameraCutoutManager` reads `WindowMetrics` / `DisplayCutout`; local horizontal/vertical calibration offsets are available |
| Activity state | `ActivityCoordinator` is the single ordered in-process source for notification, media, local timer/stopwatch and system activities |
| Notifications | Opt-in `NotificationListenerService`; source-published actions, `RemoteInput` quick replies, grouped-child summary/count, open/dismiss and mark-as-read when exposed by the source |
| Media | Authorized active `MediaSession` controllers and public transport controls; no audio capture |
| Local activities | SharedPreferences-backed timer and stopwatch engines; persistent local event history is optional and title-only |
| System activities | Battery-charging broadcasts; optional `BLUETOOTH_CONNECT`-gated connected-profile query |
| Rendering | `IslandCanvasView`, `PixelMatrixEngine`, ten border animations, ten pixel patterns and five Canvas glass finishes |
| Interaction | Persisted tap/double-tap/long-press/horizontal/vertical gesture mappings, mini-pill selection and same-priority reordering |
| Preferences | SharedPreferences; six themes, local JSON-named presets, geometry/color/animation configuration |
| Sharing | Type-aware Android Sharesheet for all dropped clip items; copy-text/open-file shortcut intents where available; temporary drag URI permission is required |

## Implemented behavior in more detail

- Notification replies use only action `RemoteInput` data published in the active notification. A text/suggestion prompt is shown; no reply is sent until the user confirms. “Mark as read” is a label-matched, source-published notification action, not an inferred private API.
- Android child notifications with the same `Notification.group` render as one pill with a group label/count. A representative child supplies the available open/reply/dismiss action.
- Activity history is opt-in and disabled by default. It stores at most 100 local event summaries (title, type, start/update/end time), not notification bodies or reply text. The app exposes view, clear and disable controls.
- Gesture settings and glass finish are included in local settings and named presets. Glass finishes are Canvas-rendered visuals, not a blur/refraction of pixels from other apps.
- Drag sharing handles text and multiple URI items rather than silently selecting only the first clip item. If the overlay context cannot obtain an Android temporary URI drag permission, URI drops are rejected with an explanatory toast; text-only drops can still use the chooser.

## Platform limits and remaining scope

- Camera/cutout geometry, overlay touch routing, One UI behavior and Android 15 foreground-service policy require emulator/device verification. No physical Galaxy A14 5G test is claimed.
- Notification reply/mark-as-read, media buttons, call actions, navigation, downloads and transfers depend on source apps publishing supported public actions or MediaSessions.
- Ordinary apps cannot inspect private video metadata, control every Telecom call, capture other apps' audio, or offer unrestricted download/screen-recording integration. No `RECORD_AUDIO`, `MEDIA_PROJECTION`, phone-state, contacts, location or accessibility permissions are requested.
- Service-backed overlay windows are not Activities; Android may refuse cross-app URI drag permissions for them. The UI fails safely rather than pretending every file drop can be shared.
- Auto-collapse is global, not per-activity. Preset deletion/export, activity-history export, dedicated first-party Maps/download/screen-recording integrations, a signed release APK and Play-distribution review are not included.

## Build and verification

The `Android APK` GitHub Actions workflow passed `:app:testDebugUnitTest` and `:app:assembleDebug` for commit `b7a2cdae8f8d1aafea3cfc99ef0cc4094487a6f6` in [run 48560991408](https://github.com/rsak0730-cmyk/OG_ISLAND/actions/runs/48560991408). It uploaded `OG-Island-debug-APK` (1,012,727 bytes; 14-day retention). Unit tests cover catalogs/defaults and grouped-notification presentation; they do not verify Android runtime behavior.

`python3 tools/verify_project.py` is a structural XML/project check only. It does not compile Kotlin, run lint, or verify device behavior. See the [manual test plan](MANUAL_TEST_PLAN.md) for device scenarios and the [privacy document](PRIVACY_AND_PERMISSIONS.md) for local data handling.
