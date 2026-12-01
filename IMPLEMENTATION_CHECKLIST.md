# AirLink Implementation Checklist (7-Stage Tracker)

**Statuses:** `1. Designed` · `2. Implemented` · `3. Compiled` · `4. Automated tests passed` · `5. Installed on device` · `6. Real-device functionality verified` · `7. Release-ready`

| Component | Current Status | Notes |
| :--- | :--- | :--- |
| Repository hygiene, `.gitignore`, Firestore rules, env templates | **2. Implemented** | Updated `firebase/firestore.rules` for `revoked` / `allowedControllerIds`; Firebase deploy requires user project. |
| Android API 36 Gradle (`compileSdk 36` / `targetSdk 36`), AGP `8.13.2`, Kotlin `2.4.21`, Fragment `1.8.6` | **4. Automated tests passed** | CI Run #33 (`46595979437`, commit `40cc636`) passed `testSideloadDebugUnitTest`, `testPlayDebugUnitTest`, `lintPlayRelease`, `lintSideloadRelease`, 4-variant merged-manifest FGS audit, `apksigner verify`, R8, and `bundlePlayRelease`. |
| Play Protect split flavors (`sideload` vs `play`) + `aapt2` & DEX audits | **4. Automated tests passed** | `sideload` (`com.airlink.transfer.sideload`) strips `NotificationListenerService` & `enabled_notification_listeners` from both manifest and DEX; `play` preserves full features. |
| Local Wi-Fi server (`LocalServerService`), QR, NSD, files/media/apps, local screen mirror | **5. Installed on device (prior build)** | Earlier APK verified on user's phone; updated Android 14–16 FGS messages & `START_NOT_STICKY` + `onTimeout` build awaits re-install. |
| Local Camera & Mic streaming (`LocalCameraService`, `CameraStreamHub`, Rear/Front/Torch/One-Way Audio/Snapshot) | **3. Compiled** | Compiled in Run #33 across Kotlin, R8 & Lint; awaiting physical phone camera/mic verification. |
| Phone-to-Phone Local Controller & Connection Code (`LocalPeerSessionManager`, `LocalConnectionCode`) | **4. Automated tests passed** | `LocalConnectionCodeTest` passed in CI; RFC1918 transport check via `NetworkTransportPolicy`; awaiting 2-phone Wi-Fi test. |
| Multi-Child & Same-Email UI (`AirLinkApp`, `RemoteDeviceSelector`, `DeviceControllerWorkspace`) | **2. Implemented** | Explicit multi-child chooser dialog, `lastSeenAt` display, registration error reporting & trusted controller revoke added in Part D. |
| Node.js WSS signaling, rate limits, TURN HMAC, session state machine, revocation | **4. Automated tests passed** | **10/10** `npm test` (`node --test`) cases pass (including same-UID `canRelay`, fail-closed empty allowlist, revocation, & reconnect recovery); pending cloud deploy. |
| Firebase Auth, Firestore device registry, trusted controller memory & WorkManager standby sync | **2. Implemented** | `StandbySyncWorker` (`WorkManager`), `ChildAuthorizationStore`, and `listAuthorizedControllerIds` implemented; requires user `google-services.json` + physical testing. |
| WebRTC engine (`NegotiationController`, `ProjectionLifecycleManager`, `Auto P2P` & `Force TURN`, SHA-256 files) | **4. Automated tests passed** | `ProjectionLifecycleTest`, `NegotiationControllerTest`, `FileTransferCoordinatorTest`, `RemoteProtocolTest` passed in CI Run #33; awaiting real-device P2P/TURN test. |
| Consent-based Remote Screen Mode A/B & Camera (`RemoteScreenShareService`, `RemoteCameraService`, `Torch`) | **4. Automated tests passed** | Single-`VirtualDisplay` lifecycle unit-tested; Mode B decoupled from transient `RemoteSessionService.onDestroy()`; awaiting real-device test. |
| Notification privacy controls, backup exclusion & audit log (`NotificationPrivacyPrefs`, `AuditLogStore`) | **4. Automated tests passed** | `NotificationPrivacyFilterTest` & `SecurityAndPolicyTest` passed; `allowBackup="false"` enforced. |
| PC Web Dashboards (`assets/web/` Local + `remote-web/` Remote with Camera, Mic & Snapshot) | **2. Implemented** | JS syntax checked cleanly; local camera tab added; awaiting live phone test. |
| Release `.aab` signing & real-device cross-network verification | **Pending (5–7)** | Configure `keystore.properties` + Firebase + Render/TURN + install on real phones. |
