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
   - Dedicated **One-Time Child Setup & Protected Standby** screen ([`AirLinkApp.kt`](app/src/main/java/com/airlink/transfer/ui/AirLinkApp.kt)).
   - Cannot access Parent controls or initiate sessions against Parent phones.
   - 1-time permissions persisted across reboots (`BOOT_COMPLETED`, `QUICKBOOT_POWERON`, `MY_PACKAGE_REPLACED` via [`BootCompletedReceiver.kt`](app/src/main/java/com/airlink/transfer/remote/service/BootCompletedReceiver.kt) + `START_STICKY` restore + `ConnectivityManager.NetworkCallback` in [`RemoteSessionService.kt`](app/src/main/java/com/airlink/transfer/remote/service/RemoteSessionService.kt)):
     - `CAMERA`
     - `RECORD_AUDIO`
     - `SYSTEM_ALERT_WINDOW` (`Display over other apps` — required on Android 14–16 / `targetSdk=36` to allow background Camera & Mic foreground service start)
     - Media storage permissions (`READ_MEDIA_*` / `READ_EXTERNAL_STORAGE`)
     - Unrestricted Battery Optimization
     - One-Time Screen Mirroring Guard (`RemoteScreenShareService` holds `MediaProjection` until reboot)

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
  - `app/src/main/java/com/airlink/transfer/MainActivity.kt` — Activity permissions, `MediaProjection` arm/view launchers, theme state
  - `app/src/main/java/com/airlink/transfer/ui/AirLinkApp.kt` — Role selection onboarding, `ChildProtectedSetupScreen`, `ParentDeviceHomeTab`, `ParentConnectTab`, `ParentProfileTab`
  - `app/src/main/java/com/airlink/transfer/ui/DeviceControllerWorkspace.kt` — Live Camera, Audio, Screen Mirror, Files, Apps, Clipboard, Alerts UI
  - `app/src/main/java/com/airlink/transfer/update/AppUpdateManager.kt` — In-app GitHub Releases updater (with `github.com/releases/latest` rate-limit fallback)
- **Remote Cloud & WebRTC Layer:**
  - `app/src/main/java/com/airlink/transfer/remote/auth/FirebaseAuthRepository.kt` — Firebase Auth + `BuildConfig` / runtime `FirebaseOptions` init
  - `app/src/main/java/com/airlink/transfer/remote/firestore/DeviceRegistryRepository.kt` — Firestore device registration, pairing codes, ICE/wake API calls
  - `app/src/main/java/com/airlink/transfer/remote/signaling/SignalingClient.kt` — Reconnecting WebSocket client (`OkHttp`)
  - `app/src/main/java/com/airlink/transfer/remote/rtc/WebRtcPeerManager.kt` — WebRTC `PeerConnection`, `ReusableProjectionCapturer`, Camera/Mic tracks, ICE candidate queue, renegotiation glare guard
  - `app/src/main/java/com/airlink/transfer/remote/service/RemoteSessionService.kt` — Always-online Foreground Service + `START_STICKY` restore + network callback + command dispatch
  - `app/src/main/java/com/airlink/transfer/remote/service/RemoteCameraService.kt` — Foreground `camera|microphone` and `ACTION_START_AUDIO_ONLY` service
  - `app/src/main/java/com/airlink/transfer/remote/service/RemoteScreenShareService.kt` — Foreground `mediaProjection` guard
  - `app/src/main/java/com/airlink/transfer/remote/service/BootCompletedReceiver.kt` — Boot & package-update standby auto-start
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
- Optional Play Store release signing secrets: `AIRLINK_KEYSTORE_PATH` / Play keystore setup (or copy `keystore.properties.example`)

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
