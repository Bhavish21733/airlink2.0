# AirLink Implementation Checklist (7-Stage Tracker)

**Statuses:** `1. Designed` · `2. Implemented` · `3. Compiled` · `4. Automated tests passed` · `5. Installed on device` · `6. Real-device functionality verified` · `7. Release-ready`

| Component | Current Status | Notes |
| :--- | :--- | :--- |
| Repository hygiene, `.gitignore`, Firestore rules, env templates | **2. Implemented** | Rules & templates present; Firebase deploy requires user project. |
| Android API 36 Gradle (`compileSdk 36` / `targetSdk 36`), AGP `8.13.2`, Kotlin `2.4.21`, Fragment `1.8.6` | **4. Automated tests passed** | CI Run `46417664014` passed `testSideloadDebugUnitTest`, `testPlayDebugUnitTest`, `lintVitalPlayRelease`, `lintVitalSideloadRelease`, `apksigner verify`, R8, and `bundlePlayRelease`. |
| Play Protect split flavors (`sideload` vs `play`) + `aapt2` & DEX audits | **4. Automated tests passed** | `sideload` (`com.airlink.transfer.sideload`, signed `app-sideload-release.apk`) strips `NotificationListenerService` & `enabled_notification_listeners` from both manifest and DEX; `play` preserves full features + signed `.aab` support. |
| Local Wi-Fi server (`LocalServerService`), QR, NSD, files/media/apps, local screen mirror | **5. Installed on device (prior build)** | Earlier APK verified on user's phone for background local Wi-Fi files, photos, videos, apps, keyboard, and screen mirror; updated WakeLock + One-Way Audio build awaits re-install. |
| Local Camera & Mic streaming (`LocalCameraService`, `CameraStreamHub`, Rear/Front/Torch/One-Way Audio/Snapshot) | **3. Compiled** | Compiled cleanly in Run `46417664014` across Kotlin, R8 & Lint; awaiting physical phone camera/mic verification. |
| Phone-to-Phone Local Controller & Connection Code (`LocalPeerSessionManager`, `LocalConnectionCode`) | **4. Automated tests passed** | `LocalConnectionCodeTest` passed in CI; 5s heartbeat, auto-reconnect MJPEG/WAV streaming & NSD control compiled; awaiting 2-phone Wi-Fi test. |
| Screenshot-Matched Light-First UI (`Device`, `Connect`, `Files`, `My`) + `DeviceControllerWorkspace` | **3. Compiled** | Compiled in Run `46417664014`; awaiting physical phone verification. |
| Node.js WSS signaling, rate limits, TURN HMAC, revocation, billing hook, `/api/public-config` | **4. Automated tests passed** | **7/7** `node --test` cases passed; pending cloud deploy. |
| Firebase Auth (same-email auto-linking), Firestore device registry, best-effort FCM wake | **3. Compiled** | Compiled cleanly without secrets (`google-services` conditional); requires user `google-services.json` + `remote.properties`. |
| WebRTC engine (`Auto P2P` & `Force TURN`, track renegotiation, audio playback, SHA-256 files) | **4. Automated tests passed** | `RemoteProtocolTest` passed in CI; mid-session track renegotiation & `AudioTrack` fix compiled; awaiting real-device P2P/TURN test. |
| Consent-based Remote Screen & Camera (`RemoteScreenShareService`, `RemoteCameraService`, `Torch`) | **3. Compiled** | Compiled in Run `46345527708`; awaiting real-device test. |
| Notification privacy controls & audit log (`NotificationPrivacyPrefs`, `AuditLogStore`) | **4. Automated tests passed** | `NotificationPrivacyFilterTest` passed in CI; preserved in `play`, disabled cleanly in `sideload`. |
| PC Web Dashboards (`assets/web/` Local + `remote-web/` Remote with Camera, Mic & Snapshot) | **2. Implemented** | JS syntax checked cleanly; local camera tab added; awaiting live phone test. |
| Release `.aab` signing & real-device cross-network verification | **Pending (5–7)** | Configure `keystore.properties` + Firebase + Render/TURN + install on real phones. |
