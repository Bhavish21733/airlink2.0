# AirLink 2.0 — Permissions & Android 14/15/16 Behavior Matrix (`v1.0.29`)

This document describes the exact runtime and foreground-service behavior implemented in `audit/reliability-v1.0.29` (building on `audit/hardening-v1.0.28`) across Android API levels (`minSdk = 26`, `targetSdk = 36`). It distinguishes enforced Android OS limits from AirLink owner controls so behavior is completely predictable.

---

## 0. `v1.0.29` Permission, Audio Standby & Notification Behavior Upgrades

- **Runtime Prompt Hygiene (`PermissionPromptPlanner` + `MainActivity.kt`):**
  - Startup permission request (`POST_NOTIFICATIONS` + `READ_MEDIA_*` / `READ_EXTERNAL_STORAGE`) runs **once** on initial launch instead of nagging on every open.
  - Clicking Camera or Microphone **Allow** requests only the missing permission rather than re-requesting both or re-prompting granted permissions.
  - Permanently denied permissions open Android's App Info -> Permissions screen; UI explicitly guides users to pick **"While using the app"** instead of **"Only this time"** (which Android auto-revokes shortly after leaving the app).
  - `PermissionsDialog` `"Photos & Media"` reflects actual `Granted ✓` state dynamically.
- **Strict FGS Type Separation (`RemoteCameraService.kt` + `RemoteSessionService.kt`):**
  - Tracks `hasCameraFgs` and `hasMicrophoneFgs` independently. An active `FOREGROUND_SERVICE_TYPE_MICROPHONE` service **never** unlocks background `CAMERA` FGS promotion on Android 14–16.
- **Owner-Enabled Remote Audio Standby (`ACTION_START_AUDIO_STANDBY`):**
  - Started **only** by explicit owner action while AirLink is visible (with `RECORD_AUDIO` granted), using `FOREGROUND_SERVICE_TYPE_MICROPHONE` (no 6-hour OS timeout limit on Android 14/15/16). Captures **zero** audio until an authorized Parent sends `request_audio_view`, and downgrades back to standby on `stop_audio_view` instead of killing Standby.
- **Notification Sync (`NotificationSyncService` + `NotificationOutbox`):**
  - `play` flavor implements `onListenerConnected()` / `onListenerDisconnected()` with `requestRebind()`, filters group summaries/ongoing/self events, queues up to `50` offline alerts in `NotificationOutbox` until WebRTC connects, and reports capability via `device_status` so even a Sideload Parent displays notifications from a Play Child. `sideload` flavor remains completely free of `NotificationListenerService`.

---

## 1. MediaProjection & Screen Sharing Modes (`RemoteScreenShareService`)

| Scenario / Transition | Mode A (`ScreenCaptureMode.STANDARD`) | Mode B (`ScreenCaptureMode.CONTINUOUS`) | Enforcement / Implementation |
| :--- | :--- | :--- | :--- |
| **Consent prompt required?** | Yes, per capture session via `MediaProjectionManager.createScreenCaptureIntent()` | Yes, once when child owner explicitly taps **Enable Continuous Mode** in active UI | `MainActivity.kt` (`remoteScreenShareLauncher`, `armChildScreenLauncher`) |
| **`MediaProjection.createVirtualDisplay(...)` count per grant** | Strictly **1** | Strictly **1** (created once when Mode B starts and retained across reconnects) | `ProjectionLifecycleManager` + single `SurfaceTextureHelper` hub in `RemoteScreenShareService.kt` |
| **Controller stops viewing (`stop_screen_view`)** | Tears down `VirtualDisplay`, stops `MediaProjection`, stops `RemoteScreenShareService` | Detaches WebRTC `CapturerObserver` ONLY; keeps single `VirtualDisplay` + visible notification alive | `ProjectionLifecycleManager.onRemoteStreamStopped()` |
| **WebRTC PeerConnection disconnect / signaling teardown** | `stopIfStandardMode()` stops projection & service; next view requires new consent | Single `VirtualDisplay` stays alive across peer disconnects and transient `RemoteSessionService` restarts | `RemoteSessionService.disconnectPeerSession()` & `RemoteSessionService.onDestroy()` |
| **Screen rotation / Display resize** | Resizes `SurfaceTextureHelper` + calls `virtualDisplay.resize(w, h, dpi)` | Same — `DisplayManager.DisplayListener` + `onCapturedContentResize` resize without recreating display | `RemoteScreenShareService.kt` |
| **System Stop action (`MediaProjection.Callback.onStop`)** | Full teardown, clears prefs & UI state, stops service | Full teardown, clears armed flags & UI state, stops service; requires fresh prompt | `RemoteScreenShareService.projectionCallback` |
| **App task removal / Process kill / Reboot** | Cleared on destroy/boot (`clearArmedPrefs()`); never persisted or replayed | Cleared on destroy/task removal/process restart/`BOOT_COMPLETED` (`BootCompletedReceiver` -> `clearArmedPrefs()`) | Android `MediaProjection` tokens cannot survive process death or reboot |

---

## 2. Remote Camera & Microphone (`RemoteCameraService` + `ChildAuthorizationPolicy`)

| Condition on Managed (Child) Device | Behavior Implemented in `v1.0.28` | Notes & Compliance |
| :--- | :--- | :--- |
| **`allowRearCamera == false` or `allowFrontCamera == false`** | Immediately denied (`CAMERA_VIEW_DENIED`); returns reason to parent | Controlled independently in **Child Phone -> Owner Access Controls** (`ChildAuthorizationStore`) |
| **`allowOneWayMic == false`** | Denies `request_audio_view` and audio inclusion (`CAMERA_VIEW_DENIED` / `AUDIO_VIEW_DENIED`) | Enforced in `ChildAuthorizationPolicy` and `toggle_camera_audio` |
| **`remoteAccessPaused == true`** | Master pause/revoke blocks all `session-request`, camera, mic, and screen requests | Disables active streams cleanly on toggle |
| **`SYSTEM_ALERT_WINDOW` ("Display over other apps") granted, AirLink backgrounded** | **Does NOT auto-start camera or mic.** Background start is NOT treated as authorized by overlay alone | Fixes the Android 14–16 `SecurityException` caused by launching `camera`/`microphone` FGS while not foreground-eligible |
| **AirLink in background AND `RemoteCameraService` not active** | Does NOT silently retry. Sends `camera_view_status` / `audio_view_status` (`active=false, reason=...`) to parent + posts high-priority **Pending Action Notification** opening `MainActivity` (`Allow Now` / `Decline`) | Respects Android 14/15/16 `while-in-use` FGS eligibility |
| **AirLink in foreground OR `RemoteCameraService.isRunning`** | Starts/updates `RemoteCameraService` with `FOREGROUND_SERVICE_TYPE_CAMERA`, `FOREGROUND_SERVICE_TYPE_MICROPHONE`, or `CAMERA \| MICROPHONE`; OS `ForegroundServiceStartNotAllowedException` caught cleanly with pending-notification fallback | Zero duplicate `AudioSource`/`AudioRecord` tracks during camera ↔ screen ↔ audio switches (`WebRtcPeerManager.mediaLock`) |

---

## 3. Background Connectivity, Reboot Recovery & API 34–36 FGS Limits

| Event / OS Behavior | Implementation (`v1.0.28`) | Honest Limitation |
| :--- | :--- | :--- |
| **Device Reboot (`BOOT_COMPLETED`, `QUICKBOOT_POWERON`, `MY_PACKAGE_REPLACED`)** | Clears all armed screen-mirror prefs; schedules `StandbySyncWorker` via `WorkManager` (`NetworkType.CONNECTED`) instead of launching `dataSync` FGS directly from boot | Android 14–16 blocks direct `BOOT_COMPLETED` `dataSync` FGS start (`ForegroundServiceStartNotAllowedException`). `StandbySyncWorker` refreshes Firebase/FCM token and posts a tap-to-resume standby notification if standby was opted in |
| **Android 15/16 `dataSync` FGS Timeout (~6h rolling quota)** | `RemoteSessionService.onTimeout(startId, fgsType)` and `LocalServerService.onTimeout(...)` (API 35+ guarded) log timeout, disconnect cleanly, post user notification, and call `stopSelf(startId)` | Prevents OS `RemoteServiceException` crash; user taps notification or opens app to restart continuous standby |
| **High-Priority FCM Wake (`AirLinkMessagingService`)** | Checks `ChildAuthorizationPolicy` for `fromDeviceId`; verifies `message.priority == RemoteMessage.PRIORITY_HIGH`; wraps `startForegroundService` in `try/catch` with audit logging & notification fallback if downgraded/restricted | Best-effort under OEM Doze/App Standby (Xiaomi/MIUI/HyperOS, Samsung, OnePlus, Oppo/Realme) |
| **Carrier / Wi-Fi Transition & Server Sleep (Render)** | `SignalingClient` uses exponential backoff (up to 32s) + random jitter (`150–1000ms`), `25s` ping + `75s` silence watchdog (`lastHeartbeatAtMs`), and forced Firebase ID token refresh on `4401` | Render Free tier cold starts take ~30–50s when idle unless pinged externally |
| **Backup & Device Restore (`android:allowBackup="false"`)** | Auto Backup and D2D transfer exclude `airlink_remote_prefs.xml`, Firebase Auth/AppID stores, and audit logs (`backup_rules.xml`, `data_extraction_rules.xml`) | Prevents stale device IDs, auth tokens, or pairing claims from cloning onto another phone |
