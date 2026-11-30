# AirLink Implementation Checklist (7-Stage Tracker)

**Statuses:** `1. Designed` · `2. Implemented` · `3. Compiled` · `4. Automated tests passed` · `5. Installed on device` · `6. Real-device functionality verified` · `7. Release-ready`

| Component | Current Status | Notes |
| :--- | :--- | :--- |
| Repository hygiene, `.gitignore`, Firestore rules, env templates | **2. Implemented** | Rules & templates present; Firebase deploy requires user project. |
| Android API 36 Gradle & AGP `8.13.2` / Gradle `8.13` / Kotlin `2.4.21` | **4. Automated tests passed** | CI Run `46339441334` passed `testDebugUnitTest` & `assembleDebug` (`AirLink-debug-apk`, SHA-256 `55496d38818ff5b8d70659f1a231b88407b83688f816536fc7a438d373aab768`). |
| Local Wi-Fi server (`LocalServerService`), QR, NSD, local screen mirror | **3. Compiled** | Compiled in `AirLink-debug-apk`; awaiting physical phone verification. |
| Node.js WSS signaling, rate limits, TURN HMAC, revocation, billing hook | **4. Automated tests passed** | **7/7** `node --test` cases passed; pending cloud deploy. |
| Firebase Auth, Firestore device registry, best-effort FCM wake | **3. Compiled** | Compiled cleanly without secrets (`google-services` conditional); requires user `google-services.json` + `remote.properties` for live test. |
| WebRTC engine (`Auto P2P` & `Force TURN`), chunked SHA-256 files & cancel | **4. Automated tests passed** | `RemoteProtocolTest` passed in CI `testDebugUnitTest`; awaiting real-device P2P/TURN test. |
| Consent-based WebRTC screen viewing (`RemoteScreenShareService`) | **3. Compiled** | Compiled in `AirLink-debug-apk`; awaiting real-device test. |
| Authorized remote camera (`RemoteCameraService` + `Camera2` + torch) | **3. Compiled** | Compiled in `AirLink-debug-apk`; awaiting real-device test. |
| Notification privacy controls & audit log (`NotificationPrivacyPrefs`, `AuditLogStore`) | **4. Automated tests passed** | `NotificationPrivacyFilterTest` passed in CI `testDebugUnitTest`; awaiting real-device test. |
| Supported remote assistance (`assist_pointer` visual guidance) | **3. Compiled** | Compiled in `AirLink-debug-apk`; awaiting real-device test. |
| Android 5-tab Material 3 UI (`Home`, `Connect`, `Files`, `Remote`, `Manage`) + Dark/Light | **3. Compiled** | Compiled in `AirLink-debug-apk`; awaiting real-device test. |
| PC Browser Remote Controller (`remote-web/`) | **2. Implemented** | JS syntax valid; UI render checked on localhost; awaiting live backend + phone test. |
| Release APK / Play `.aab` & real-device cross-network verification | **Pending (5–7)** | Install `AirLink-debug-apk` on real devices and deploy Firebase + Render + TURN. |
