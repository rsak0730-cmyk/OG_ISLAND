# Manual verification plan

Run on Android 15 first, then repeat relevant checks on a Samsung Galaxy A14 5G / One UI. Record OS build, screen density, permission state and result for every run. CI is configured for structural checks, unit tests, lint and debug assembly, but no CI run has validated these current edits and no physical-device results are claimed.

| # | Scenario | Expected result |
| --- | --- | --- |
| 1 | Fresh install and launch | Overview opens; permissions are explained, not silently granted |
| 2 | Deny overlay access | Island service does not leave a window/foreground task running |
| 3 | Grant overlay access and enable; open Overview and Studio while a notification is active | One pill appears centered over the reported camera cutout without covering the app header; no duplicate on re-enable |
| 4 | In Studio, select Deep Ocean Neon and set width 136dp, height 30dp, radius 21dp, border 0.5dp, transparency 55%, and horizontal offset 0dp; then vary each control | Each saved change applies immediately to the live overlay and preview; preview uses the reported device cutout/insets and the same scaled Canvas geometry; cyan/blue/purple border breathes subtly; idle pixel bars sit on both sides of, never over, the cutout |
| 5 | Tap, double-tap, hold, horizontal/vertical swipes | Defaults expand, open source app, show controls, switch, collapse/expand; configured alternatives take effect |
| 6 | Expand/collapse animation under repeated taps | No clipping, stale height, extra overlay or broken corner morph |
| 7 | Start/stop music with notification access | MediaSession title/artwork/play state appears; play/pause/previous/next/seek route to controller |
| 8 | Post notification while music is playing | Notification becomes an independent mini pill; music stays in the coordinator and returns by selection |
| 9 | Post notifications with a `RemoteInput` reply, “Mark as read,” and unrelated “Mark as unread” actions | Reply waits for confirmation; only explicit read/seen actions are labeled as such, while unread and unrelated source actions are not misidentified |
| 10 | Post a grouped conversation with several children | Children collapse into one pill with a group label/count; removing one child updates the count; group summary is not duplicated |
| 11 | Run timer with music and notification | Three independent activity entries; timer controls work and priority does not replace stored entries |
| 12 | Pause/resume/add/reset/cancel timer; rotate/restart process | State and remaining duration behave as documented; timer completion behavior is recorded |
| 13 | Stopwatch start/pause/lap/reset with another activity | Running state, time and lap count update independently |
| 14 | Connect/disconnect Bluetooth after granting access | Connected profile appears/disappears; battery percentage appears only when Android exposes it; no nearby scan and permission denial is graceful |
| 15 | Start/stop charging | Battery percent and charging state appear only while plugged/charging |
| 16 | Use “Share file(s) from device” to select one and multiple documents, then drag text/files onto the overlay | Picker selection opens Android Sharesheet with read access; text drag offers copy/share; URI drag succeeds only with a valid Android grant and otherwise fails with an explanation |
| 17 | Reorder mini pills / exceed visible capacity | Same-priority reorder works; overflow selection remains possible; no overlap outside screen |
| 18 | Switch all themes, border/glass finishes and animation-quality choices | Each finish renders distinctly; local setting persists and frame pacing changes without controls disappearing |
| 19 | Change each gesture mapping in Studio | Tap, double tap, long press, horizontal and vertical swipe use the selected action; preset save/load preserves those choices |
| 20 | Enable activity history; start/update/end activities; export, disable and clear it | Only opt-in titles/event types and timestamps are stored locally; message bodies are never recorded; exported JSON contains the same bounded fields and disable/clear behaves as expected |
| 21 | Set a global auto-collapse delay and per-kind overrides; expand notification, media, timer and download activities | Each type uses its override or inherits the global value; 0 disables collapse, values clamp to 0–600 seconds, interaction restarts the delay; calls/navigation stay persistent |
| 22 | Save, load, export, import, replace and delete a preset in Studio | Settings round-trip through a versioned JSON document; imported values are bounded; delete removes only the chosen local preset; canceling the document picker leaves data unchanged |
| 23 | Enter a destination and choose Open navigation | Google Maps opens the requested destination when installed; otherwise Android shows a geo chooser; turn-by-turn details appear only if Maps publishes a notification |
| 24 | Enter a controlled HTTPS file URL; inspect progress, cancel, finish, open and dismiss | Android DownloadManager handles the request; the dedicated pill tracks the OG Island-enqueued ID and does not duplicate a matching system download notification while tracked; active cancellation stops the job; opening works for a completed file; dismissing a completed pill leaves the file intact |
| 25 | Try blank, malformed, `file:`, `http:` and other unsupported-protocol download URLs | No request is enqueued; the UI explains that HTTPS is required |
| 26 | Start screen recording, approve Android's prompt, stop from the island and from the notification/system controls | Video-only capture runs in a foreground service; Stop ends it cleanly; a playable file appears in Overview without microphone audio |
| 27 | Deny screen-capture consent, then retry; open/share/delete a saved file | Denial starts no capture and preserves prior files; saved MP4 opens in a compatible app, shares through Android's chooser and is removed only after delete confirmation |
| 28 | Attempt capture of secure/app-protected content and rotate the display while recording | Protected content may be blank/unavailable; rotation must not crash the service; unsupported configurations fail gracefully and do not leave a broken partial file |
| 29 | Lock/unlock, screen off/on, process recreation, portrait/landscape rotation; reopen Overview and Studio with a running timer and stopwatch | Expensive frames pause on screen off; window and preview re-resolve orientation-specific cutout/insets without restart; tracked downloads restore with the overlay; timer deadline and stopwatch elapsed state republish after app/service recreation |
| 30 | Run continuously for 60 minutes with repeated notification/media changes | No crash, duplicate listener/window, leak, battery runaway or stale notification entry |
| 31 | Save non-default Studio theme, dimensions, border, transparency and offsets; force-stop and relaunch | All saved values remain unchanged and the preview/live overlay use the same values; no preferences are reset by migration or startup |
| 32 | Compare idle and music/call pixel patterns with the camera visible; expand through all border/glass animations | The reported physical cutout stays unpainted: no background, text, controls, glow or animation crosses its mask; compact content uses a safe side lane and Studio/live appearance remains aligned |
| 33 | Use an emulator/display with no reported cutout, then rotate and return to portrait on the Galaxy A14 | Geometry falls back to display metrics/status-bar inset and a centered camera position without a hard-coded lens rectangle; rotation re-resolves placement, bounds and mask |
| 34 | Fill the overlay with one, two, three and more than six secondary activities; tap overflow, select mini pills, then expand/collapse. Also tap rounded transparent corners, the masked camera area and the empty overlay host; press a control and release outside its button | Mini rows remain centered, clipped and selectable; overflow offers a visible activity; priority promotion and selected-item behavior are consistent; the view rejects points outside the path-derived island/mini-pill region and cancels controls released outside their bounds; underlying-app pass-through is observed only where Android permits it |
| 35 | Remove every activity, then start and finish one activity while Studio and live overlay are visible | The engine enters its camera-aware minimal idle presentation and returns to configured compact/expanded content without a second renderer or stale touch targets |

## Automated checks available in repository

- `python3 tools/verify_project.py` parses Android XML and checks essential module, service and permission declarations. It is a structural check only.
- `./gradlew :app:testDebugUnitTest` includes catalog, priority, notification-group presentation, glass-finish and gesture-default tests.
- The GitHub Actions `Android APK` workflow runs those unit tests, `:app:lintDebug` and `:app:assembleDebug`, then uploads the debug APK.

Build, unit-test and lint success do not replace emulator tests or physical-device validation. Cross-app URI drag permission depends on the source app, target window type and Android version.
