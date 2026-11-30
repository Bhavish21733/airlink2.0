# AirLink Testing Report

**Report Date:** 2026-11-30  
**Repository:** `https://github.com/Bhavish21733/airlink2.0` (`main`)

---

## 1. Executed & Observed Automated Checks & Builds

| Area | Command / Tool | Result | Scope & Exact Observed Details |
| :--- | :--- | :--- | :--- |
| **Multi-Flavor Android Build, Unit Tests, R8, Lint & Manifest Audit** | GitHub Actions Run [`46345527708`](https://github.com/Bhavish21733/airlink2.0/actions/runs/46345527708) (commit `a4547e6fbc60c3c2a943ced4f327a64c3950c392`, JDK 17, Gradle 8.13, AGP 8.13.2, Kotlin 2.4.21, `compileSdk 36`, `targetSdk 36`) | **Passed (`conclusion=success`)** | Passed `testSideloadDebugUnitTest`, `testPlayDebugUnitTest` (`NotificationPrivacyFilterTest`, `RemoteProtocolTest`, `LocalConnectionCodeTest`), `assembleSideloadDebug`, `assemblePlayDebug`, `assemblePlayRelease`, `bundlePlayRelease`, `:app:minifyPlayReleaseWithR8`, `:app:lintVitalPlayRelease`, and `aapt2` manifest/permission audit. |
| **Sideload APK (`app-sideload-debug.apk`)** | `sha256sum` & `aapt2 dump permissions` / `xmltree` in CI Run `46345527708` | **Verified** | SHA-256: `1d372b7bf4ab83fc2c6c922e5fc8c292cbebf855037c58a174145f0ce2c8b4ce` (`70,613,207` bytes, artifact `AirLink-sideload-debug-apk`, ID `15343134982`). Strips `NotificationSyncService`, `BIND_NOTIFICATION_LISTENER_SERVICE`, `READ_SMS`, `RECEIVE_SMS`, `BIND_ACCESSIBILITY_SERVICE`. |
| **Full Play Debug APK (`app-play-debug.apk`)** | `sha256sum` & `aapt2 dump permissions` in CI Run `46345527708` | **Verified** | SHA-256: `4de632a9df61fb239fce81de9c416aece22cacbaa0250214e80a091d9e4d1872` (`70,613,307` bytes, artifact `AirLink-play-debug-apk`, ID `15344575036`). Preserves full feature set including `NotificationSyncService` + local/remote Camera + Mic. |
| **Play Release AAB (`app-play-release.aab`)** | `sha256sum` in CI Run `46345527708` | **Verified (Unsigned until user keystore added)** | SHA-256: `277c46dd47e34cee59171517675331b66c298fca1221fcfc513bfdd50ea45e40` (`29,820,267` bytes, artifact `AirLink-play-release-aab`, ID `15343394280`). |
| **Manifest Audit Reports** | Uploaded CI Artifact | **Verified** | Artifact `AirLink-manifest-audit` (`id: 15344610053`, `17,653` bytes) containing merged manifests and `aapt2` permission dumps for both flavors. |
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
