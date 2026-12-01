# AirLink Testing Report (`v1.0.29`)

**Report Date:** 2026-12-01  
**Repository:** `https://github.com/Bhavish21733/airlink2.0` (`audit/reliability-v1.0.29`; `main` preserved at `61fa188825366436023520270c8e375125c77f93`, `audit/hardening-v1.0.28` preserved at `376f50bf96210d5bd40944661e3013112e8c0234`)

---

## 1. Executed & Observed Automated Checks & Builds

| Area | Command / Tool | Result | Scope & Exact Observed Details |
| :--- | :--- | :--- | :--- |
| **Signaling Backend (`backend/signaling/`)** | `npm test` (`node --test test/*.test.js`) | **Passed (12/12 tests on `v1.0.29`)** | Verified HMAC-SHA1 TURN credentials, `/healthz`, `/api/ice-config`, pairing TTL/reuse/rate-limiting, WSS auth & cross-UID hijack block, Web & Android relay, FCM wake reporting, `/api/pairing/revoke`, same-UID device registration, fail-closed `restrictAllowedControllers` empty allowlist, `peer-online` push, superseded-socket stale-offline suppression, `target_not_connected` distinction, and `heartbeat_timeout`. |
| **JavaScript Syntax Checks** | `node --check src/config.js`, `src/server.js`, `test/signaling.test.js`, `../../remote-web/remote.js` | **Passed** | Zero syntax errors across backend and web remote client. |
| **`v1.0.29` Android CI Build, Unit Tests & Audits** | GitHub Actions (`audit/reliability-v1.0.29`) | **Pending push & CI completion** | Will run `testSideloadDebugUnitTest` (incl. `ReliabilityHardeningTest`), `testPlayDebugUnitTest`, `lintPlayRelease`, `lintSideloadRelease`, all 4 APK/AAB builds, and 4-variant manifest/DEX/signature audits. |
| **Prior `v1.0.28` Hardening Baseline (CI Run #35)** | GitHub Actions Run [`46615366896`](https://github.com/Bhavish21733/airlink2.0/actions/runs/46615366896) (`376f50b`) | **Passed (`9m 13s`)** | Preserved reference baseline for `v1.0.28` multi-variant APKs, release AAB, manifest audit, and unit tests. |

## 2. Prior `v1.0.28` Artifact Baseline (`46595979437` / `46615366896`)

| Area | Command / Tool | Result | Scope & Exact Observed Details |
| :--- | :--- | :--- | :--- |
| **Multi-Flavor Android Build, Unit Tests, R8, Lint, DEX & Signature Audit** | GitHub Actions Run [`46595979437`](https://github.com/Bhavish21733/airlink2.0/actions/runs/46595979437) (#33, commit `40cc6364a24e593cf1e561b48d4c3ba45ca2884c`, `9m 27s`, JDK 17, Gradle 8.13, AGP 8.13.2, Kotlin 2.4.21, `compileSdk 36`, `targetSdk 36`) | **Passed (`conclusion=success`)** | Passed `testSideloadDebugUnitTest`, `testPlayDebugUnitTest`, `lintPlayRelease`, `lintSideloadRelease`, `assembleSideloadDebug`, `assemblePlayDebug`, `assemblePlayRelease`, `bundlePlayRelease`, `assembleSideloadRelease`, 4-variant merged-manifest FGS audit, `apksigner verify`, `aapt2` manifest/permission checks, and bytecode DEX scans. *(Part D multi-child UI/device registry updates follow this run and require the subsequent green CI run.)* |
| **Sideload Release APK (`app-sideload-release.apk`)** | `sha256sum`, `aapt2`, `apksigner verify`, and DEX scan in CI Run #33 | **Verified** | `com.airlink.transfer.sideload`, `android:debuggable="false"`, `AirLink-v1.0.28-run33-sideload-release-apk`, SHA-256: `5fa148f299a46813c3cd84c2c5afdeb982b9b2586213908246a34cc66800dac1` (`48,056,423` bytes). Zero `NotificationListenerService`, `enabled_notification_listeners`, SMS, or Accessibility in manifest or DEX. |
| **Sideload Debug APK (`app-sideload-debug.apk`)** | `sha256sum`, `aapt2`, & DEX scan in CI Run #33 | **Verified** | `AirLink-v1.0.28-run33-sideload-debug-apk`, SHA-256: `7d65d15499a1a53521a3601481362a15149c7fdf73d1476d7d14e11e6d07ed96` (`71,174,764` bytes). |
| **Full Play Debug APK (`app-play-debug.apk`)** | `sha256sum` & `aapt2 dump permissions` in CI Run #33 | **Verified** | `AirLink-v1.0.28-run33-play-debug-apk` (`com.airlink.transfer`), SHA-256: `5f6c1dea42b945904708ef8f4515f1f7334a1824357cd0249d6d76ff1121939d` (`71,175,264` bytes). Preserves `NotificationSyncService` + local/remote Camera + Mic. |
| **Play Release AAB (`app-play-release.aab`)** | `sha256sum` in CI Run #33 | **Verified (Unsigned until user keystore added)** | `AirLink-v1.0.28-run33-play-release-aab`, SHA-256: `496abda2e3daf935c2d32a9d0d7afc7d36d51fb374de533d72ab197f8dceb79c` (`30,116,412` bytes). |
| **Manifest Audit & JUnit Reports** | Uploaded CI Artifacts (Run #33) | **Verified** | Artifacts `AirLink-v1.0.28-run33-manifest-audit` & `AirLink-v1.0.28-run33-junit-reports`. |
| **Signaling Backend (`backend/signaling/`)** | `npm test` (`node --test test/*.test.js`) | **Passed (10/10 tests)** | Verified HMAC-SHA1 TURN credentials, `/healthz`, `/api/ice-config`, pairing TTL/reuse/rate-limiting, WSS auth & cross-UID hijack block, Web & Android relay, FCM wake reporting, `/api/pairing/revoke`, same-UID device registration, fail-closed `restrictAllowedControllers` empty allowlist, session state machine, and same-account disconnect/reconnect recovery. |
| **Web JavaScript Syntax** | `node --check ../../remote-web/remote.js` | **Passed** | Zero syntax errors across `remote.js`. |

---

## 2. Not Yet Executed (Requires User Setup, Signing Key, Cloud Deploy & Real Android Devices)

| Item | Current Status | Remaining Action |
| :--- | :--- | :--- |
| **Real-Device Local Wi-Fi (Camera + Mic + Screen + AirDroid UI)** | **Compiled — Pending Physical Phone Verification** | Install `AirLink-play-debug-apk` via USB ADB (`INSTALLATION_GUIDE.md`) and test Local Camera (Rear/Front/Flash/Mic/Snapshot), Wi-Fi Connection Code `AL-...`, and Phone-to-Phone / PC Dashboard control. |
| **Real-Device Play Protect Sideload Check (`sideloadDebug`)** | **Compiled — Pending Physical Phone Verification** | Send `app-sideload-debug.apk` via WhatsApp / browser to confirm Play Protect behavior with `NotificationSyncService` removed. |
| **Signed Release `.aab` (`keystore.properties`) & Play Console Internal Testing** | **Unsigned `.aab` Built — Pending Upload Signing Key** | Create upload keystore (`GOOGLE_PLAY_RELEASE_GUIDE.md`), configure GitHub Secrets or local `keystore.properties`, and upload to Play Console Internal Testing. |
| **Live Firebase Auth / Firestore / FCM + Cloud Signaling & TURN** | **Not Deployed Yet** | Add `app/google-services.json` & `remote.properties`, deploy `backend/signaling/` to Render and `coturn` to Oracle Cloud (`BACKEND_DEPLOYMENT_GUIDE.md`), then test across cellular networks. |
