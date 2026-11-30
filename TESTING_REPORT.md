# AirLink Testing Report

**Report Date:** 2026-11-30  
**Repository:** `https://github.com/Bhavish21733/airlink2.0` (`main`)

---

## 1. Executed & Observed Automated Checks & Builds

| Area | Command / Tool | Result | Scope & Exact Observed Details |
| :--- | :--- | :--- | :--- |
| **Android CI Build & Unit Tests (`testDebugUnitTest` + `assembleDebug`)** | GitHub Actions Run [`46339441334`](https://github.com/Bhavish21733/airlink2.0/actions/runs/46339441334) (commit `47df15b2eca604f4f62572ac488cbc9c2db71c7c`, JDK 17, Gradle 8.13, AGP 8.13.2, Kotlin 2.4.21, API 36) | **Passed (`conclusion=success`)** | Compiled `compileSdk = 36` / `targetSdk = 36` cleanly, passed `testDebugUnitTest` (`NotificationPrivacyFilterTest`, `RemoteProtocolTest`), built `app/build/outputs/apk/debug/app-debug.apk`, and uploaded artifact **`AirLink-debug-apk`** (`id: 15340934366`, `47,076,947` bytes). Note: compiled without `app/google-services.json` (Local Wi-Fi works immediately; Remote Firebase sign-in stays disabled until `app/google-services.json` is added). |
| **APK SHA-256 Checksum** | `sha256sum app/build/outputs/apk/debug/app-debug.apk` in CI Run `46339441334` | **Verified** | `55496d38818ff5b8d70659f1a231b88407b83688f816536fc7a438d373aab768` |
| **Signaling Backend (`backend/signaling/`)** | `npm.cmd test` (`node --test test/*.test.js`) | **Passed (7/7 tests)** | Verified HMAC-SHA1 TURN credentials, `/healthz`, `/api/ice-config`, pairing TTL/reuse/rate-limiting, WSS auth & cross-UID hijack block, Web & Android relay, FCM wake reporting, `/api/pairing/revoke`, and `/api/billing/verify` (`501`). |
| **Web JavaScript Syntax** | `node --check` on `remote-web/remote.js` & `app/src/main/assets/web/app.js` | **Passed** | Zero syntax errors across local & remote dashboards. |
| **Android Manifest & Resources** | PowerShell `[xml]` parse across `app/src/**/*.xml` | **Passed (8/8 XML files)** | Well-formed XML across manifest, adaptive icons, strings, themes, and `file_paths.xml`. |
| **Local Web Preview (Browser Subagent)** | `preview_server.mjs` at `http://127.0.0.1:4173` | **Passed (UI Render Only)** | Rendered Local & Remote web dashboards with HTTP 200 using **mock local data only** (`127.0.0.1` is NOT remote connectivity). |

---

## 2. Not Yet Executed (Requires User Setup, Cloud Deploy & Real Android Devices)

| Item | Current Status | Remaining Action |
| :--- | :--- | :--- |
| **Release `.apk` / Signed `.aab` (`assembleRelease`, `bundleRelease`)** | **Not Built Yet** | Generate keystore and run signed release build after updating `applicationId` and adding `app/google-services.json`. |
| **Live Firebase Auth / Firestore / FCM** | **Not Verified Live** | Create Firebase Spark project, add `app/google-services.json` & `remote.properties`, deploy `firebase/firestore.rules`, and rebuild APK. |
| **Cloud Signaling & TURN Deployment** | **Not Deployed** | Deploy `backend/signaling/` to Render and `coturn` to Oracle Cloud Always Free (`BACKEND_DEPLOYMENT_GUIDE.md`). |
| **Device Install & Cross-Network Verification** | **Not Executed** | Download `AirLink-debug-apk` from GitHub Actions, install on two Android phones, and verify all items in `TESTING_CHECKLIST.md`. |
