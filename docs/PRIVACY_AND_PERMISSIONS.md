# Privacy and permission model

OG Island is designed to keep activity information on-device. There is no analytics SDK, network client, contact upload, root use or accessibility service in this baseline. Activity state is held in process memory; customization, timer/stopwatch runtime values and user-created presets use app-local SharedPreferences. Optional activity history is disabled by default and stores at most 100 local event summaries (title, type and timestamp), never notification message bodies; the user can view, clear or disable it from the app.

| Access | Why it is used | Optional? | Data handling |
| --- | --- | --- | --- |
| `SYSTEM_ALERT_WINDOW` | Draw the camera-aligned pill and mini pills above other apps | Required for the overlay | Only the visible island window; user can revoke it in Android settings |
| Notification listener binding | Read notification title/text/icon/progress, group metadata and source-provided actions; obtain active MediaSessions; send a user-confirmed reply only through a source-published `RemoteInput` action | Optional | Read after explicit user enablement; shown in local UI only. Reply text is sent directly to the originating app's notification `PendingIntent`; it is not uploaded or retained in history |
| Local activity history | Remember activity titles, types and start/update/end timestamps | Optional; disabled by default | At most 100 entries in app-private SharedPreferences; notification bodies and reply text are excluded; user can view, clear or disable it |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` | Keep the single user-enabled overlay service alive under Android service rules | Needed while island is active | One ongoing system notification with a stop action; no per-activity services |
| `POST_NOTIFICATIONS` | Show the foreground-service notification on Android 13+ | Optional to overlay operation | Requested when enabling; denying it may reduce service visibility and does not grant notification-listener access |
| `BLUETOOTH_CONNECT` (API 31+) | Read a currently connected profile's device name and, where available, battery percentage | Optional | No discovery/scanning; does not enumerate nearby devices |

No `READ_CONTACTS`, `READ_PHONE_STATE`, `CALL_PHONE`, broad storage, `RECORD_AUDIO`, `MEDIA_PROJECTION`, location or accessibility permission is requested. Call accept/decline and other app actions are invoked only if the source notification exposes a matching `PendingIntent`. Sharing forwards only the clip/URI received from Android drag-and-drop and requests the platform's drag permission.

Notification access is powerful. The app displays a plain-language explanation before sending the user to Android's settings. A user can revoke it at any time; media and notification features then stop updating while other functions continue.
