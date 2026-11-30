# AirLink Testing Report

**Report Date:** 2026-11-30  
**Environment:** Windows 11 host (`Node.js v24.19.0`, `npm 11.17.0`; **no JDK or Android SDK installed locally**).

---

## 1. Executed & Observed Automated Checks

| Area | Command / Tool | Result | Scope & Notes |
| :--- | :--- | :--- | :--- |
| **Signaling Backend (`backend/signaling/`)** | `npm.cmd test` (`node --test test/*.test.js`) | **Passed (7/7 tests)** | Verified HMAC-SHA1 TURN credentials, `/healthz`, `/api/ice-config` 401/200 auth, single-use/expiring/rate-limited pairing codes (409/410/429), unauthenticated WSS rejection (4401), cross-UID hijack block (4403), PC Browser (`web`) & Android (`android`) SDP/ICE/bye relay, disconnect `peer-offline`, FCM wake reporting, `/api/pairing/revoke` session termination, and `/api/billing/verify` missing-secret handling. Uses `InMemoryPairingStore` and test token verifier. |
| **Web JavaScript Syntax** | `node --check` on `remote-web/remote.js` & `app/src/main/assets/web/app.js` | **Passed** | Syntax valid on both local and remote web controllers. |
| **Android Manifest & Resources** | PowerShell `[xml]` parse across `app/src/**/*.xml` | **Passed (8/8 XML files)** | Well-formed XML on manifest, adaptive icons, strings, themes, and `file_paths.xml`. |
| **Local Web Preview (Browser Subagent)** | `preview_server.mjs` at `http://127.0.0.1:4173` | **Passed (UI Render Only)** | Verified local UI & remote sign-in layout render with HTTP 200 and zero console errors using **mock local preview data only** (`127.0.0.1` is NOT remote connectivity). |

---

## 2. Not Yet Executed / Blocked Locally (Requires CI / Android Studio / Physical Phones)

| Item | Current Status | Reason / Blocker |
| :--- | :--- | :--- |
| **Android Gradle Compile (`assembleDebug`, `assembleRelease`, `bundleRelease`)** | **Not Compiled Locally** | JDK 17 and Android SDK are not installed on this Windows host (`android.exe` blocked by Windows Application Control `os error 4551`). Ready to build via `.github/workflows/android-build.yml` or Android Studio. |
| **Android JVM Unit Tests (`NotificationPrivacyFilterTest`, `RemoteProtocolTest`)** | **Implemented, Not Executed Locally** | Requires JDK/Gradle runner (included in `.github/workflows/android-build.yml` via `gradle testDebugUnitTest`). |
| **Live Firebase Auth / Firestore / FCM** | **Implemented, Not Executed** | Requires user's `app/google-services.json`, `FIREBASE_SERVICE_ACCOUNT_JSON`, and `remote.properties`. |
| **Two-Device Cross-Network WebRTC (P2P + Forced TURN)** | **Not Executed** | Requires deployed Render signaling + Oracle `coturn` + two real Android phones across Wi-Fi and mobile data. |
| **Real-Device Camera, Screen Mirror, File Transfers, Play Billing** | **Not Executed** | Requires APK installation on real Android hardware and Play Console License Testing setup. |
