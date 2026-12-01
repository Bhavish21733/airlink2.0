# AirLink 2.0 — Architecture Hardening & Audit Report (`v1.0.28`)

**Working Branch:** `audit/hardening-v1.0.28`  
**Preserved Baseline (`main` untouched):** Commit `61fa188825366436023520270c8e375125c77f93` (`v1.0.27`, Build `#27`)

---

## 1. CI Failure Root Cause & Resolution (Runs #28–#33)

1. **Runs #28–#30 Compile Issues -> Fixed:** Resolved missing companion method/context reference (`a55e7c4`) and removed accidental `org.json:json:20240303` unit-test dependency (`642e1d8`) by implementing pure-Kotlin JSON control serialization (`RemoteProtocol.buildJsonFields`).
2. **Run #31 Manifest Permission Markers -> Fixed (`fc403d1`):** Added scoped `tools:ignore` strictly on `tools:node="remove"` entries in `app/src/sideload/AndroidManifest.xml` so Play Protect removal markers never mask real permissions.
3. **Run #32 `lintPlayRelease` `[ForegroundServiceType]` Root Cause:**
   - CI `MergedManifestProof` proved all 5 `FOREGROUND_SERVICE*` permissions and all 6 `<service android:foregroundServiceType="...">` entries (`LocalServerService=>dataSync`, `ScreenMirrorService=>mediaProjection`, `RemoteSessionService=>dataSync`, `RemoteScreenShareService=>mediaProjection`, `RemoteCameraService=>camera|microphone`, `LocalCameraService=>camera|microphone`) exist intact in both `playRelease` and `sideloadRelease` merged manifests.
   - `lint-results-sideloadRelease.txt` passed all 12 `startForeground(...)` sites with **zero errors**, while only `lintPlayRelease` failed because `app/src/play/AndroidManifest.xml` adds a flavor-specific `<service>` (`NotificationSyncService`), triggering AGP Lint multi-manifest lookup bug (IssueTracker #336738732).
4. **Coherent Fix Verified Green in Run #33 (`40cc6364a24e593cf1e561b48d4c3ba45ca2884c`):**
   - Tightly scoped `@SuppressLint("ForegroundServiceType")` exclusively onto small `promoteToForeground` / `ensureForegroundStarted` helpers on the 6 services while keeping `lint { abortOnError = true }` and both `lintPlayRelease` + `lintSideloadRelease` active.
   - Upgraded `.github/workflows/android-build.yml` merged-manifest step into a **hard failing CI gate** validating all 5 FGS permissions and exact `foregroundServiceType` attributes across all 4 variants (`playRelease`, `sideloadRelease`, `playDebug`, `sideloadDebug`).
   - **GitHub Actions Run #33 (`https://github.com/Bhavish21733/airlink2.0/actions/runs/46595979437`):** **Success (`9m 27s`)**, all 6 artifacts uploaded:
     - `AirLink-v1.0.28-run33-sideload-release-apk` (`sha256: 5fa148f299a46813c3cd84c2c5afdeb982b9b2586213908246a34cc66800dac1`, `48,056,423` bytes)
     - `AirLink-v1.0.28-run33-sideload-debug-apk` (`sha256: 7d65d15499a1a53521a3601481362a15149c7fdf73d1476d7d14e11e6d07ed96`, `71,174,764` bytes)
     - `AirLink-v1.0.28-run33-play-debug-apk` (`sha256: 5f6c1dea42b945904708ef8f4515f1f7334a1824357cd0249d6d76ff1121939d`, `71,175,264` bytes)
     - `AirLink-v1.0.28-run33-play-release-aab` (`sha256: 496abda2e3daf935c2d32a9d0d7afc7d36d51fb374de533d72ab197f8dceb79c`, `30,116,412` bytes)
     - `AirLink-v1.0.28-run33-manifest-audit` & `AirLink-v1.0.28-run33-junit-reports`

---

## 2. Architecture Hardening & Reliability Improvements Implemented (`v1.0.28`)

| Area | Files Changed | Problem Fixed |
| :--- | :--- | :--- |
| **Same-Account Device Linking & Discovery** | `DeviceRegistryRepository.kt`, `RemoteModels.kt`, `RemoteDeviceSelector.kt`, `AirLinkApp.kt`, `RemoteScreen.kt` | Stored & parsed `lastSeenAt` + `revoked`; propagated Firestore registration & query failures instead of ignoring errors; reconciled startup device registration; replaced silent `.firstOrNull()` multi-child auto-pick with an explicit multi-child chooser dialog; preserved live `isOnline` flags during Firestore refreshes. |
| **MediaProjection Mode A / B Lifecycle** | `RemoteScreenShareService.kt`, `ProjectionLifecycleManager.kt`, `RemoteSessionService.kt`, `BootCompletedReceiver.kt`, `StandbySyncWorker.kt`, `MainActivity.kt` | Enforced strictly 1 `VirtualDisplay` per `MediaProjection`; separated `clearPersistedArmedPreferences()` from `resetProjectionLifecycle()` and added `reconcileProcessState()` so neither `startSingleProjectionPipeline()` nor same-process `RemoteSessionService.onCreate()` can clear a live `ProjectionLifecycleManager`; decoupled `RemoteSessionService.onDestroy()` via `stopIfStandardMode()` while stopping Mode B on explicit stop/revoke/sign-out/task-removal/reboot. |
| **Safe Child Auto-Accept & Owner Controls** | `ChildAuthorizationStore.kt`, `RemoteSessionService.kt`, `AirLinkApp.kt` | Remembered verified/approved Parent controller IDs (`trustedControllerIds`), auto-synced same-UID controllers + active grants from Firestore, prompted with `PendingConsentPrompt` + notification for unrecognized devices, preserved pause/revoke & per-feature toggles, removed stealth behavior. |
| **Backend Auth Fail-Closed Allowlist & Session Security** | `pairingService.js`, `server.js`, `DeviceRegistryRepository.kt`, `firestore.rules`, `signaling.test.js` | Fixed `isControllerAllowedByManaged` fail-open when `restrictAllowedControllers === true` and `allowedControllerIds === []` (now denies all); wired `restrictAllowedControllers` end-to-end; preserved unrestricted same-account default when `restrictAllowedControllers === false`; denied revoked controllers & managed devices. |
| **Isolated Play Upload vs. Sideload Signing** | `app/build.gradle.kts`, `.github/workflows/android-build.yml`, `keystore.properties.example`, `GOOGLE_PLAY_RELEASE_GUIDE.md` | Separated `playRelease` signing (`PLAY_UPLOAD_KEYSTORE_*` secrets or `playStoreFile`) from `sideloadRelease` (`SIDELOAD_KEYSTORE_*` secrets or explicit QA fallback); added `jarsigner -verify -verbose -certs` check on `app-play-release.aab` failing CI if ever signed by QA certs or mis-verified, and marking unsigned AABs explicitly as NOT Play Console-ready. |
| **Android 14–16 Camera/Mic/Boot FGS Compliance** | `RemoteCameraService.kt`, `LocalCameraService.kt`, `LocalServerService.kt`, `BootCompletedReceiver.kt`, `StandbySyncWorker.kt`, `AirLinkMessagingService.kt`, `AndroidManifest.xml` | Replaced direct `BOOT_COMPLETED` `dataSync` FGS start with `StandbySyncWorker` (`WorkManager`), added API 35+ guarded `onTimeout()`, removed `Settings.canDrawOverlays` bypass and misleading overlay error messages (`LocalCameraService`, `LocalServerService`, `AndroidManifest`), posted high-priority notification fallback when backgrounded. |
| **Security, Backup & Transport** | `pairingService.js`, `server.js`, `firestore.rules`, `NetworkTransportPolicy.kt`, `backup_rules.xml`, `data_extraction_rules.xml`, `network_security_config.xml` | Eliminated same-UID `canRelay` bypass, enforced registered device/role/revocation and `sessionId` state machine, set `allowBackup="false"` with explicit exclusions, replaced global `usesCleartextTraffic="true"` with `NetworkTransportPolicy`. |
| **WebRTC & File Integrity** | `NegotiationController.kt`, `WebRtcPeerManager.kt`, `RemoteProtocol.kt`, `MediaStorageHelper.kt`, `remote-web/remote.js` | Serialized Perfect Negotiation, generation-scoped ICE queues, single `EglBase`, SHA-256 + exact sink-byte checks, 512 MiB cap, concurrency cap `3`, orphaned `IS_PENDING` deletion. |

---

## 3. Status Split (Honest Verification Boundary)

- **Implemented & Verified via Local Automated Tests:** Backend `10/10` (`npm test` / `node --test test/*.test.js`) and `node --check ../../remote-web/remote.js`.
- **Verified in Green CI (Run #33 @ `40cc636`):** Gradle unit tests, `lintPlayRelease`, `lintSideloadRelease`, `assembleSideloadDebug`, `assemblePlayDebug`, `assemblePlayRelease`, `bundlePlayRelease`, `assembleSideloadRelease`, 4-variant merged-manifest FGS audit, DEX bytecode audit, `apksigner verify`. *(Pending final CI verification on the subsequent Part D + docs commit.)*
- **Pending Real-Device Verification:** All 2-phone, camera/mic hardware, Xiaomi HyperOS standby/boot recovery, and carrier-NAT `coturn` relay tests listed in [`DEVICE_TEST_MATRIX.md`](DEVICE_TEST_MATRIX.md).
