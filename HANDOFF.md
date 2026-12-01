# AirLink 2.0 — Project Handoff & Developer Guide

This document explains everything needed to resume, build, deploy, and maintain **AirLink 2.0** from any laptop, Codespace, or Cloud IDE without exposing credentials in Git.

---

## 1. Architecture Overview

AirLink is a 100% Cloud-connected Android Parent/Child device management suite with two strict roles built into one APK:

1. **Parent Phone (`RemoteRole.CONTROLLER`)**
   - Connects over Firebase Auth + Cloud Firestore + Node.js WebSocket Signaling + WebRTC (`stream-webrtc-android`).
   - Can only see and connect to `managed` (Child) devices under the same Firebase UID (or explicitly paired via 8-char cloud pairing codes).
   - Remote tools in [`DeviceControllerWorkspace.kt`](app/src/main/java/com/airlink/transfer/ui/DeviceControllerWorkspace.kt):
     - **Rear & Front Camera** + **Flash/Torch** + **Live Flip** + **Live Mic On/Off**
     - **Standalone One-Way Audio Only** (WebRTC `AudioTrack` with hardware AEC/Noise Suppression)
     - **Live Screen Mirroring** (uses 1-time armed `MediaProjection` inside `RemoteScreenShareService`)
     - **Files & Media Browser** (upload, download, rename, delete over WebRTC DataChannel)
     - **Installed Apps List** + **Bidirectional Clipboard Sync**
     - **Notification Sync** (Play build only)

2. **Child Phone (`RemoteRole.MANAGED`)**
   - Dedicated **One-Time Child Setup & Protected Standby** screen ([`AirLinkApp.kt`](app/src/main/java/com/airlink/transfer/ui/AirLinkApp.kt)) with explicit owner controls (`ChildAuthorizationStore`).
   - Cannot access Parent controls or initiate sessions against Parent phones.
   - Persists explicit runtime grants and remembers trusted Parent device IDs across reboots (`BOOT_COMPLETED`, `QUICKBOOT_POWERON`, `MY_PACKAGE_REPLACED` via [`BootCompletedReceiver.kt`](app/src/main/java/com/airlink/transfer/remote/service/BootCompletedReceiver.kt) + [`StandbySyncWorker.kt`](app/src/main/java/com/airlink/transfer/remote/service/StandbySyncWorker.kt) WorkManager sync + `ConnectivityManager.NetworkCallback` in [`RemoteSessionService.kt`](app/src/main/java/com/airlink/transfer/remote/service/RemoteSessionService.kt)):
     - `CAMERA`
     - `RECORD_AUDIO`
     - Media storage permissions (`READ_MEDIA_*` / `READ_EXTERNAL_STORAGE`)
     - Unrestricted Battery Optimization (best-effort push wake & standby resilience)
     - Screen Sharing Modes: Mode A (`STANDARD` per-session consent) and optional Mode B (`CONTINUOUS` owner-enabled single-`VirtualDisplay` hub in `RemoteScreenShareService`, automatically cleared on stop/revocation/reboot per Android `MediaProjection` policy)
     - Note: On Android 14–16 (`targetSdk=36`), `SYSTEM_ALERT_WINDOW` does **not** bypass foreground-service camera/mic eligibility; when AirLink is backgrounded and `RemoteCameraService` is not already active, AirLink surfaces a high-priority Pending Action Notification so the owner brings AirLink to the foreground cleanly.

---

## 2. Build Flavors & Play Protect Compliance

Configured in [`app/build.gradle.kts`](app/build.gradle.kts) and verified automatically in [`.github/workflows/android-build.yml`](.github/workflows/android-build.yml):

| Flavor | Application ID | Purpose | NotificationListenerService | Self-Updater Permission |
| :--- | :--- | :--- | :--- | :--- |
| `sideload` | `com.airlink.transfer.sideload` | Direct APK / WhatsApp / In-App Update install without Play Protect blocks | Removed via `sideload` manifest + source set | `REQUEST_INSTALL_PACKAGES` |
| `play` | `com.airlink.transfer` | Google Play Store AAB distribution | Included | Excluded |

Every CI run audits merged manifests, APK permissions (`aapt2`), compiled `.dex` bytecode (ensuring zero `NotificationListenerService`, `READ_SMS`, `RECEIVE_SMS`, or `AccessibilityService` leaks in `sideload`), and `apksigner` signatures.

---

## 3. Repository Map

- **Android App UI & State:**
  - `app/src/main/java/com/airlink/transfer/MainActivity.kt` — Per-permission launcher, once-only startup grant check, App Settings escalation, `MediaProjection` launchers
  - `app/src/main/java/com/airlink/transfer/ui/AirLinkApp.kt` — Role selection, `ChildProtectedSetupScreen` (separate perms, Notification Access + Rebind + Toggle, Audio Standby, Mode B Screen), `ParentDeviceHomeTab`, `ReliabilityDialog`, `AdvancedServerDialog` (redacted diagnostics copy)
  - `app/src/main/java/com/airlink/transfer/ui/DeviceControllerWorkspace.kt` — Live Camera, Audio Output routing (`Speaker`/`Earpiece`/`Headset`/`Mute`), Screen Mirror, Files, Apps, Clipboard, Child-reported Alerts UI
  - `app/src/main/java/com/airlink/transfer/data/NotificationOutbox.kt` — Bounded duplicate-resistant notification queue flushed on WebRTC DataChannel connect
  - `app/src/main/java/com/airlink/transfer/update/AppUpdateManager.kt` — In-app GitHub Releases updater (with `github.com/releases/latest` rate-limit fallback)
- **Remote Cloud & WebRTC Layer:**
  - `app/src/main/java/com/airlink/transfer/remote/model/DeviceReachabilityTracker.kt` — Pure-JVM presence/attempt state machine (`ONLINE`, `CONNECTING`, `CONNECTED`, `RECONNECTING`, `OFFLINE`, `LAST_SEEN`), stage-aware timeouts (`55s` wake / `35s` negotiation / `25s` reconnect), and stale `peer-offline` suppression
  - `app/src/main/java/com/airlink/transfer/remote/rtc/RemoteAudioRouter.kt` — WebRTC speakerphone/earpiece/Bluetooth routing & teardown
  - `app/src/main/java/com/airlink/transfer/remote/security/PermissionPromptPlanner.kt` & `DiagnosticLogFormatter.kt` — Runtime permission planner & secret-redacted diagnostic exporter
- **Remote Cloud & WebRTC Layer:**
  - `app/src/main/java/com/airlink/transfer/remote/auth/FirebaseAuthRepository.kt` — Firebase Auth + `BuildConfig` / runtime `FirebaseOptions` init
  - `app/src/main/java/com/airlink/transfer/remote/firestore/DeviceRegistryRepository.kt` — Firestore device registration (`lastSeenAt`, `revoked`, `allowedControllerIds`), pairing codes, ICE/wake API calls
  - `app/src/main/java/com/airlink/transfer/remote/model/RemoteDeviceSelector.kt` — Multi-child selection, cloud presence reconciliation, and last-seen formatting
  - `app/src/main/java/com/airlink/transfer/remote/security/ChildAuthorizationStore.kt` — Explicit child permissions, trusted controller memory, and pause/revoke gate
  - `app/src/main/java/com/airlink/transfer/remote/security/NetworkTransportPolicy.kt` — Enforces HTTPS/WSS on public domains while allowing RFC1918 LAN HTTP
  - `app/src/main/java/com/airlink/transfer/remote/signaling/SignalingClient.kt` — Reconnecting WebSocket client (`OkHttp`) with exponential backoff + jitter
  - `app/src/main/java/com/airlink/transfer/remote/rtc/WebRtcPeerManager.kt` — WebRTC `PeerConnection`, `NegotiationController` (serialized glare/SDP/ICE locks), Camera/Mic tracks, and `RemoteProtocol` file verification
  - `app/src/main/java/com/airlink/transfer/remote/rtc/ProjectionLifecycleManager.kt` — Single-`VirtualDisplay` Mode A / Mode B state machine
  - `app/src/main/java/com/airlink/transfer/remote/service/RemoteSessionService.kt` — Standby `dataSync` FGS (`START_NOT_STICKY` + `onTimeout` API 35+ guard), network callback + command dispatch
  - `app/src/main/java/com/airlink/transfer/remote/service/RemoteCameraService.kt` — Foreground `camera|microphone` and `ACTION_START_AUDIO_ONLY` service (`onTimeout` guarded)
  - `app/src/main/java/com/airlink/transfer/remote/service/RemoteScreenShareService.kt` — Foreground `mediaProjection` single-`VirtualDisplay` service (Mode A + Mode B)
  - `app/src/main/java/com/airlink/transfer/remote/service/BootCompletedReceiver.kt` — Enqueues `StandbySyncWorker` (`WorkManager`) on boot/update and clears stale armed screen-capture prefs
- **Backend & Deployment:**
  - `backend/signaling/` — Node.js HTTP + WebSocket signaling relay, Firebase Admin token verification, Firestore pairing grants, STUN/TURN config
  - `render.yaml` — 1-click Render free web-service Blueprint
  - `firebase/firestore.rules` & `firebase/firestore.indexes.json` — Firestore security rules
  - `BACKEND_DEPLOYMENT_GUIDE.md` — Firebase Spark, Render, and Oracle Cloud `coturn` instructions

---

## 4. Secrets & New-Laptop / Cloud IDE Setup (Zero Secrets in Git)

Never commit API keys, `google-services.json`, `serviceAccountKey.json`, or release `.jks` keystores to Git.

### A. GitHub Actions CI/CD Secrets
In GitHub repo **Settings -> Secrets and variables -> Actions**:
- `FIREBASE_WEB_API_KEY` *(required so APKs ship pre-configured for end users)*
- Optional overrides: `REMOTE_SIGNALING_WSS_URL`, `REMOTE_API_BASE_URL`, `FIREBASE_PROJECT_ID`, `FIREBASE_APP_ID`
- **Play Upload Signing Secrets (required before Play Console submission):**
  `PLAY_UPLOAD_KEYSTORE_BASE64`, `PLAY_UPLOAD_KEYSTORE_PASSWORD`, `PLAY_UPLOAD_KEY_ALIAS`, `PLAY_UPLOAD_KEY_PASSWORD`
- **Persistent Sideload Release Secrets (required for stable in-place sideload updates):**
  `SIDELOAD_KEYSTORE_BASE64`, `SIDELOAD_KEYSTORE_PASSWORD`, `SIDELOAD_KEY_ALIAS`, `SIDELOAD_KEY_PASSWORD`
  *(CI falls back to a temporary QA cert ONLY for `sideloadRelease` when `SIDELOAD_KEYSTORE_*` are unset, and never signs Play AABs with QA keys.)*

Every push to `main`:
1. Runs Gradle unit tests + builds `sideloadDebug`, `playDebug`, `playRelease` AAB, and signed `sideloadRelease` APK.
2. Runs manifest + DEX bytecode + `apksigner` audits.
3. Publishes `AirLink-sideload-release.apk` under GitHub Release `build-<run_number>` (`--latest`), which phones pull directly via **Check for Updates**.

### B. Local Development Setup on a New Laptop / Cloud Workspace
1. Clone repository & install Node 20+ (for backend) and JDK 17 + Android SDK 35/36 (or rely on GitHub Actions CI to build APKs).
2. Copy [`remote.properties.example`](remote.properties.example) to `remote.properties` (gitignored) and fill in your Firebase/Render values if building APKs locally instead of CI.
3. Run backend signaling tests locally:
   ```bash
   cd backend/signaling
   npm ci
   npm test
   ```
4. Build Android locally (when Android SDK 36 + JDK 17 are installed):
   ```bash
   ./gradlew testSideloadDebugUnitTest testPlayDebugUnitTest assembleSideloadRelease
   ```

---

## 5. Free Cloud Hosting & Carrier NAT (TURN) Notes

1. **Render Signaling:** Deployed from `render.yaml`. Optionally add a free external pinger (e.g. UptimeRobot / cron-job.org) hitting `https://<your-render-app>.onrender.com/healthz` every 10 minutes to prevent 15-minute idle spin-down.
2. **TURN Relay on Mobile Carrier Data:** If `WebRTC ICE failed` appears on strict 4G/5G carrier NAT, set either:
   - **Dynamic `coturn` (Oracle Always Free VM):** `TURN_URLS` + `TURN_SHARED_SECRET`
   - **Static TURN (e.g., Metered Open Relay free plan):** `STATIC_TURN_URLS` + `STATIC_TURN_USERNAME` + `STATIC_TURN_CREDENTIAL`
   inside Render -> **Environment** -> **Save & Deploy**.
3. **Private Source Option:** You can switch this GitHub repository to **Private** anytime (2,000 free CI build minutes/month). To keep in-app updates working while the repo is Private, proxy `/api/app/latest` and `/api/app/download` through the Render backend using a read-only GitHub PAT env var, or upload release binaries to Firebase Hosting.
