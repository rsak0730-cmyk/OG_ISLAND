# Manual verification plan

Run on Android 15 first, then repeat relevant checks on a Samsung Galaxy A14 5G / One UI. Record OS build, screen density, permission state and result for every run. No device/emulator is available in the current sandbox, so all rows remain **not run**.

| # | Scenario | Expected result |
| --- | --- | --- |
| 1 | Fresh install and launch | Overview opens; permissions are explained, not silently granted |
| 2 | Deny overlay access | Island service does not leave a window/foreground task running |
| 3 | Grant overlay access and enable | One pill appears centered over the reported camera cutout; no duplicate on re-enable |
| 4 | Change width/height/radius/offset in Studio | Preview and live overlay update; compact pixels do not resize the pill |
| 5 | Tap, double-tap, hold, horizontal/vertical swipes | Expand, open source app, show controls, switch, collapse/expand respectively |
| 6 | Expand/collapse animation under repeated taps | No clipping, stale height, extra overlay or broken corner morph |
| 7 | Start/stop music with notification access | MediaSession title/artwork/play state appears; play/pause/previous/next/seek route to controller |
| 8 | Post notification while music is playing | Notification becomes a separate mini pill; music stays in coordinator and returns by selection |
| 9 | Call notification with answer/reject actions | Only source-published actions appear; verify action delivery and ensure no phone permission is requested |
| 10 | Run timer with music and notification | Three independent activity entries; timer controls work and priority does not replace stored entries |
| 11 | Pause/resume/add/reset/cancel timer; rotate/restart process | State and remaining duration behave as documented; timer completion behavior is recorded |
| 12 | Stopwatch start/pause/lap/reset with another activity | Running state, time and lap count update independently |
| 13 | Connect/disconnect Bluetooth after granting access | Connected profile appears/disappears; no nearby scan and permission denial is graceful |
| 14 | Start/stop charging | Battery percent and charging state appear only while plugged/charging |
| 15 | Send a supported cross-app drag | Overlay expands only for accepted MIME data; Android Sharesheet receives the granted URI/text |
| 16 | Reorder mini pills / exceed visible capacity | Same-priority reorder works; overflow selection remains possible; no overlap outside screen |
| 17 | Lock/unlock, screen off/on, process recreation, display rotation | Expensive frames pause on screen off; one window reattaches and cutout alignment is recalculated |
| 18 | Switch all themes and animation-quality choices | Local setting persists and frame pacing changes without controls disappearing |
| 19 | Let an expanded non-persistent activity idle | Collapse delay follows selected setting and resets on interaction; call/navigation do not auto-collapse |
| 20 | Run continuously for 60 minutes with repeated notification/media changes | No crash, duplicate listener/window, leak, battery runaway or stale notification entry |

## Automated checks available in repository

- `python3 tools/verify_project.py` parses Android XML and checks essential module, service and permission declarations. It is a structural check only.
- `./gradlew :app:testDebugUnitTest` includes small catalog/priority invariant tests. It was not run in this sandbox.

Neither check replaces Gradle compilation, Android lint, emulator tests or physical-device validation.
