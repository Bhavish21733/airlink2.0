# AirLink Testing Report

**Report Date:** 2026-11-30  
**Repository:** `https://github.com/Bhavish21733/airlink2.0` (`main`)

---

## 1. Executed & Observed Automated Checks & Builds

| Area | Command / Tool | Result | Scope & Exact Observed Details |
| :--- | :--- | :--- | :--- |
| **Multi-Flavor Android Build, Unit Tests, R8, Lint, DEX & Signature Audit** | GitHub Actions Run [`46403023080`](https://github.com/Bhavish21733/airlink2.0/actions/runs/46403023080) (commit `96faf5d1234e4b32ddfe178381321b58609885e5`, JDK 17, Gradle 8.13, AGP 8.13.2, Kotlin 2.4.21, `compileSdk 36`, `targetSdk 36`) | **Passed (`conclusion=success`)** | Passed `testSideloadDebugUnitTest`, `testPlayDebugUnitTest` (`NotificationPrivacyFilterTest`, `RemoteProtocolTest`, `LocalConnectionCodeTest`), `assembleSideloadDebug`, `assemblePlayDebug`, `assemblePlayRelease`, `bundlePlayRelease`, `assembleSideloadRelease`, `:app:lintVitalPlayRelease`, `:app:lintVitalSideloadRelease`, `apksigner verify`, `aapt2` manifest/permission checks, and bytecode DEX scans. |
| **Sideload Release APK (`app-sideload-release.apk`) — Recommended Sideload** | `sha256sum`, `aapt2`, `apksigner verify`, and DEX bytecode scan in CI Run `46403023080` | **Verified** | Package ID: `com.airlink.transfer.sideload`, `android:debuggable="false"`, V2/V3 signed via persistent CI test keystore (`AirLink-sideload-release-apk`, ID `15371227820`, zip `25,100,363` bytes). APK SHA-256: `5552cb49140bdf667f6f36832c6a731d17f536ceb5cff33d9c55a9c1e671050d` (`47,937,044` bytes). Zero `NotificationListenerService`, `enabled_notification_listeners`, SMS, or Accessibility in manifest or DEX. |
| **Sideload Debug APK (`app-sideload-debug.apk`)** | `sha256sum`, `aapt2`, & DEX scan in CI Run `46403023080` | **Verified** | SHA-256: `a406b2660da033f8722f66b0b95b539f0b1728a6dd72f6c0b33022d1f25c9091` (`70,612,795` bytes, artifact `AirLink-sideload-debug-apk`, ID `15371368006`). |
| **Full Play Debug APK (`app-play-debug.apk`)** | `sha256sum` & `aapt2 dump permissions` in CI Run `46403023080` | **Verified** | Package ID: `com.airlink.transfer`. SHA-256: `b424e72e5d94ffc3254a3111b8f63c6ff8d2917eb73543d761404e0cc7aeb3d0` (`70,613,323` bytes, artifact `AirLink-play-debug-apk`, ID `15371657805`). Preserves full feature set including `NotificationSyncService` + local/remote Camera + Mic. |
| **Play Release AAB (`app-play-release.aab`)** | `sha256sum` in CI Run `46403023080` | **Verified (Unsigned until user keystore added)** | SHA-256: `13d9c43165491b9ec4c0a62663fbc1b0d875d6cf9eb28ef34ad612c4126ff348` (`29,820,285` bytes, artifact `AirLink-play-release-aab`, ID `15371967191`). |
| **Manifest Audit Reports** | Uploaded CI Artifact | **Verified** | Artifact `AirLink-manifest-audit` (`id: 15371947178`, `25,133` bytes) containing merged manifests, `aapt2` permission dumps, and `apksigner` output. |
| **Signaling Backend (`backend/signaling/`)** | `npm.cmd test` (`node --test test/*.test.js`) | **Passed (7/7 tests)** | Verified HMAC-SHA1 TURN credentials, `/healthz`, `/api/ice-config`, pairing TTL/reuse/rate-limiting, WSS auth & cross-UID hijack block, Web & Android relay, FCM wake reporting, `/api/pairing/revoke`, `/api/public-config`, and `/api/billing/verify` (`501`). |
| **Web JavaScript Syntax & XML** | `node --check` + PowerShell `[xml]` parse | **Passed** | Zero syntax errors across `app.js`, `remote.js`, `server.js`, `config.js`, and Android XML manifests/resources. |
| **Local Web Preview (Browser Subagent)** | `preview_server.mjs` at `http://127.0.0.1:4173` | **Passed (UI Render Only)** | Earlier preview rendered Local & Remote web dashboards with HTTP 200 using **mock local data only** (`127.0.0.1` is NOT remote connectivity). |

---

## 2. Not Yet Executed (Requires User Setup, Signing Key, Cloud Deploy & Real Android Devices)

| Item | Current Status | Remaining Action |
| :--- | :--- | :--- |
| **Real-Device Local Wi-Fi (Camera + Mic + Screen + AirDroid UI)** | **Compiled — Pending Physical Phone Verification** | Install `AirLink-play-debug-apk` via USB ADB (`INSTALLATION_GUIDE.md`) and test Local Camera (Rear/Front/Flash/Mic/Snapshot), Wi-Fi Connection Code `AL-...`, and Phone-to-Phone / PC Dashboard control. |
| **Real-Device Play Protect Sideload Check (`sideloadDebug`)** | **Compiled — Pending Physical Phone Verification** | Send `app-sideload-debug.apk` via WhatsApp / browser to confirm Play Protect behavior with `NotificationSyncService` removed. |
| **Signed Release `.aab` (`keystore.properties`) & Play Console Internal Testing** | **Unsigned `.aab` Built — Pending Upload Signing Key** | Create upload keystore (`GOOGLE_PLAY_RELEASE_GUIDE.md`), configure GitHub Secrets or local `keystore.properties`, and upload to Play Console Internal Testing. |
| **Live Firebase Auth / Firestore / FCM + Cloud Signaling & TURN** | **Not Deployed Yet** | Add `app/google-services.json` & `remote.properties`, deploy `backend/signaling/` to Render and `coturn` to Oracle Cloud (`BACKEND_DEPLOYMENT_GUIDE.md`), then test across cellular networks. |
