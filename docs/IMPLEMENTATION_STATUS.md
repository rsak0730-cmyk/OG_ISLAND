# Implementation status

OG Island is a native Android debug implementation, not a signed release or a claim that every system-level Dynamic-Island feature is available on every device.

## Current architecture and implemented features

| Area | Implementation |
| --- | --- |
| App shell | Native `MainActivity`, Overview and ISLAND STUDIO pages |
| Overlay lifecycle | User-enabled `IslandOverlayService` foreground service owns the `TYPE_APPLICATION_OVERLAY` |
| Camera geometry and placement | `CameraGeometryManager` reads maximum display metrics, cutout bounds and system-bar insets with attached-root/legacy fallbacks; `IslandBoundsManager` clamps placement and returns the same host width/height consumed by the overlay service and Canvas view |
| Activity state | `ActivityCoordinator` is the single ordered in-process source for notification, media, local timer/stopwatch, system and app-started download activities |
| Notifications | Opt-in `NotificationListenerService`; source-published actions, `RemoteInput` quick replies, grouped-child summary/count, open/dismiss and mark-as-read when exposed by the source |
| Media | Authorized active `MediaSession` controllers and public transport controls; no audio capture |
| Local activities | SharedPreferences-backed timer deadline and stopwatch elapsed state; both republish when the app or overlay service resumes. Optional title-only event history (100-entry bound) can be viewed, cleared, disabled and exported as JSON |
| System activities | Battery-charging broadcasts; optional `BLUETOOTH_CONNECT`-gated connected-profile query |
| Downloads | Explicitly user-entered HTTPS URLs are enqueued through public `DownloadManager` APIs. OG Island persists only its own download IDs, samples progress while the overlay service runs, supports cancel/open/dismiss, and writes to app-specific external Downloads storage. |
| Navigation | A Maps launch affordance uses public `google.navigation:` / `geo:` intents; route details depend on an observable source notification. |
| Screen recording | Per-session Android MediaProjection consent starts a silent H.264 capture foreground service; its notification (when allowed) and Android system controls can stop it. App-specific Movies files can be listed, opened, shared or deleted from Overview. |
| Rendering | A single `IslandCanvasView` coordinates `CameraMaskRenderer`, `IslandShapeRenderer`, `ContentLayoutManager` and `AnimationController`; it is shared by the overlay and scaled Studio preview, alongside `PixelMatrixEngine`, ten border styles, ten pixel patterns and five Canvas glass finishes |
| Interaction | Persisted gesture mappings, camera-safe mini-pill selection, same-priority reordering, action hit targets and per-activity auto-collapse overrides; dispatch is gated by the path-derived island/mini-pill region with the camera exclusion removed |
| Preferences | SharedPreferences; six themes, local JSON-named presets, geometry/color/animation configuration; versioned preset import/export via the Storage Access Framework and delete controls |
| Sharing | Android document picker plus multi-file Sharesheet for reliable access; overlay drag/drop handles all clip items and requires a valid temporary URI permission for file content |

## Implemented behavior in more detail

- The replacement renderer is coordinated only by `IslandCanvasView`; the former renderer's glass and border routines were moved into `IslandShapeRenderer` rather than left active in parallel. `CameraMaskRenderer` builds a conservative notch/oval exclusion from Android's public cutout bounding rectangle (Android does not expose the vendor camera stencil), then clips that region from the background, content, glow, border-animation and mini-pill layers. The same exclusion is subtracted from the view's touchable `Region`; the mask shape still needs device validation.
- `CameraGeometryManager` resolves cutout geometry from maximum window metrics and typed system-bar insets, with attached-root and legacy display-metrics/resource fallbacks. `IslandBoundsManager` is the shared sizing/placement contract: it clamps to safe display bounds, accounts for expanded content and mini rows, and returns the exact host height consumed by `IslandOverlayService` and `IslandCanvasView`.
- The Overview and Studio use the same `IslandCanvasView`, layout manager, theme/configuration and animation controller as the live overlay. Studio maps display-space cutout and pill coordinates into its viewport; it does not use a separate renderer.
- When there is no active main item, the engine uses a dedicated minimal camera-aware idle form; active activities use the configured compact form, can morph to expanded content, and remain selectable through secondary mini-indicators. `IslandBoundsManager` owns shared compact/expanded/window measurements, while `ContentLayoutManager` measures camera-safe compact lanes and expanded content/action regions. `AnimationController` owns morph timing and frame pacing, pauses when the view is detached, hidden or the screen is off, and continues morphs even when continuous border animation is disabled.
- Notification replies use only action `RemoteInput` data published in the active notification. A text/suggestion prompt is shown; no reply is sent until the user confirms. “Mark as read” is a label-matched, source-published notification action, not an inferred private API.
- Android child notifications with the same `Notification.group` render as one pill with a group label/count. A representative child supplies the available open/reply/dismiss action.
- Activity history is opt-in and disabled by default. It stores at most 100 local event summaries (title, type, start/update/end time), not notification bodies or reply text. The app exposes view, clear, disable and explicit JSON export controls.
- Per-activity collapse policies are stored with settings and named presets. An absent override inherits the global delay; zero disables collapse for that type; user-entered values are bounded to 0–600 seconds. Calls and navigation remain persistent by design.
- Preset export/import uses versioned JSON files selected with Android's Storage Access Framework. The importer accepts the current portable envelope and legacy raw preset objects, validates known fields, clamps numeric settings and ignores unknown values. Presets remain local until the user explicitly exports a file.
- Maps launch uses only public URI intents. OG Island does not query a route, obtain location, or call a Google SDK/service directly. If Maps publishes a navigation notification and the user enables notification access, the listener may classify it for the pill.
- OG-Island-started downloads are limited to HTTPS URLs entered by the user and tracked by their DownloadManager IDs. Android's system DownloadManager performs the transfer. Other apps' downloads are not queried; their visible notifications may still be classified by the notification listener. Completed files are stored in the app-specific external Downloads directory and remain there when the activity pill is dismissed.
- Screen recording requires the user to approve Android's MediaProjection prompt for each session. OG Island captures video only (no microphone or audio), saves to the app-specific Movies directory, and exposes open/share/delete controls in Overview. A source/system recording notification can still be classified separately when the user enables notification access.
- Gesture settings and glass finish are included in local settings and named presets. Glass finishes are Canvas-rendered visuals, not a blur/refraction of pixels from other apps.
- Drag sharing handles text and multiple URI items rather than silently selecting only the first clip item. If the overlay context cannot obtain an Android temporary URI drag permission, URI drops are rejected with an explanatory toast; text-only drops can still use the chooser.

## Platform limits and remaining scope

- Camera/cutout geometry, overlay touch routing, One UI behavior, Android 15 foreground-service policy, system DownloadManager behavior and file-picker round trips require emulator/device verification. The overlay attempts to publish a path-derived region through Android's hidden `OnComputeInternalInsetsListener` using reflection, and the window uses `FLAG_NOT_TOUCH_MODAL`; the platform may restrict that unsupported callback at runtime. Visual transparency alone does not guarantee input pass-through. Actual routing to apps underneath remains untested and is not claimed. No physical Galaxy A14 5G test is claimed.
- Notification reply/mark-as-read, media buttons, call actions, Maps turn-by-turn details and external screen-recording status depend on source apps/system software publishing supported public notifications/actions or MediaSessions. OG Island's own capture uses Android's separate per-session consent path.
- Ordinary apps cannot inspect private video metadata, control every Telecom call, capture other apps' audio, or query/control other apps' private DownloadManager records. Screen capture is governed by a fresh Android MediaProjection consent prompt per session; secure or app-protected content may be blank or unavailable. No microphone, phone-state, contacts, location or accessibility permission is requested. The normal `INTERNET` permission exists only to support the user-requested DownloadManager transfer.
- Service-backed overlay windows are not Activities; Android may refuse cross-app URI drag permissions for them. The UI fails safely and offers a picker-based sharing fallback.
- Device-level behavior, a signed release APK and Play-distribution review remain unverified/out of scope.

## Build and verification

The prior GitHub Actions [run 48683137479](https://github.com/rsak0730-cmyk/OG_ISLAND/actions/runs/48683137479) passed the structural check, unit tests, lint, debug APK assembly and artifact upload for the earlier camera-alignment change. It predates this committed coordinated-renderer replacement and does not verify it. The current workspace lacks a full JDK (`javac`), Gradle distribution and Android SDK, so no Gradle build, JUnit result, lint result, APK, screenshot or device result is claimed for this commit. The branch workflow runs the structural check, unit tests, Android lint and debug build; none replace emulator testing or physical-device validation.

`python3 tools/verify_project.py` is a structural XML/project check only. It does not compile Kotlin, run lint or verify device behavior. See the [manual test plan](MANUAL_TEST_PLAN.md) for device scenarios and the [privacy document](PRIVACY_AND_PERMISSIONS.md) for local data handling.
