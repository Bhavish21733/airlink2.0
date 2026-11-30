# AirLink Implementation Checklist (7-Stage Tracker)

**Statuses:** `1. Designed` · `2. Implemented` · `3. Compiled` · `4. Automated tests passed` · `5. Installed on device` · `6. Real-device functionality verified` · `7. Release-ready`

| Component | Current Status | Notes |
| :--- | :--- | :--- |
| Repository hygiene, `.gitignore`, Firestore rules, env templates | **2. Implemented** | Rules & templates present; Firebase deploy requires user project. |
| Android API 36 Gradle & AGP `8.11.0` / Gradle `8.13` config | **2. Implemented** | Configured in `build.gradle.kts`, `app/build.gradle.kts`, CI workflow; awaiting Gradle compile. |
| Local Wi-Fi server (`LocalServerService`), QR, NSD, local screen mirror | **2. Implemented** | Preserved; JS & XML syntax verified. |
| Node.js WSS signaling, rate limits, TURN HMAC, revocation, billing hook | **4. Automated tests passed** | **7/7** `node --test` cases passed; pending cloud deploy. |
| Firebase Auth, Firestore device registry, best-effort FCM wake | **2. Implemented** | Ready for user `google-services.json` and `remote.properties`. |
| WebRTC engine (`Auto P2P` & `Force TURN`), chunked SHA-256 files & cancel | **2. Implemented** | Unit tests written (`RemoteProtocolTest.kt`); awaiting Gradle & real-device test. |
| Consent-based WebRTC screen viewing (`RemoteScreenShareService`) | **2. Implemented** | Enforces per-session `MediaProjection` consent + persistent stop notification. |
| Authorized remote camera (`RemoteCameraService` + `Camera2` + torch) | **2. Implemented** | Enforces foreground `while-in-use` Android 14–16 rules & visible consent. |
| Notification privacy controls & audit log (`NotificationPrivacyPrefs`, `AuditLogStore`) | **2. Implemented** | Unit tests written (`NotificationPrivacyFilterTest.kt`). |
| Supported remote assistance (`assist_pointer` visual guidance) | **2. Implemented** | Play-Store-safe alternative to `AccessibilityService`. |
| Android 5-tab Material 3 UI (`Home`, `Connect`, `Files`, `Remote`, `Manage`) + Dark/Light | **2. Implemented** | Complete Compose UI + `BillingManager.restorePurchases()`. |
| PC Browser Remote Controller (`remote-web/`) | **2. Implemented** | JS syntax valid; UI render checked on localhost; awaiting live backend + phone test. |
| Android APK / AAB compilation & real-device cross-network verification | **Pending (3–7)** | Blocked locally by missing JDK/Android SDK; build via GitHub Actions or Android Studio. |
