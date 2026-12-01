# AirLink Testing & Release Gate Checklist (`v1.0.29`)

> **Strict Gate:** Remote connectivity is **incomplete** until real Android devices connect across separate mobile networks and pass every real-device check below.

---

## 1. Automated Backend Tests (Local Node.js — Verified 12/12 on `v1.0.29`)
- [x] `GET /healthz` returns `200 OK`
- [x] `GET /api/ice-config` enforces auth (`401`) and returns STUN + short-lived HMAC-SHA1 TURN credentials (`turnConfigured`, `turnMode`)
- [x] `POST /api/pairing/create` generates 8-char single-use, time-limited pairing code
- [x] `POST /api/pairing/claim` succeeds once, rejects reuse (`409`), rejects expired (`410`), rate-limits brute force (`429`)
- [x] WSS rejects unauthenticated connections / timeouts (`4401`), unregistered/revoked devices (`4403`), and cross-UID device hijack (`4403`)
- [x] Same-UID `canRelay` enforces complementary roles (`controller <-> managed`), `allowedControllerIds`, and explicit `sessionId` state machine
- [x] WSS relays `session-request`, `session-accept`, `offer`, `answer`, `ice-candidate`, `bye` for both `web` and `android` controllers
- [x] Opted-in `peer-online` push notifications, `presenceEpoch` ordering, superseded-socket stale-offline suppression, `target_not_connected` distinction, and `heartbeat_timeout` expiry (`node --test test/*.test.js` -> **12/12 passed**)
- [x] `POST /api/pairing/revoke` cancels grants, marks same-UID target `revoked`, emits `session-revoked`, and blocks future auth/relay
- [x] `POST /api/billing/verify` enforces inputs and honestly reports `501` without Play service account credentials

## 2. Build, Lint, Manifest Audit, DEX Audit & Unit Tests
- [x] `v1.0.28` baseline passed all Gradle checks in CI Run #35 (`46615366896`); `v1.0.29` CI build pending push of `audit/reliability-v1.0.29`
- [ ] `v1.0.29` `testSideloadDebugUnitTest` + `testPlayDebugUnitTest` (includes `ReliabilityHardeningTest`) + `lintPlayRelease` + `lintSideloadRelease` + 4 APKs/AAB & manifest/DEX/signature audits pass on GitHub Actions
- [x] `gradle testSideloadDebugUnitTest testPlayDebugUnitTest` passes (`ProjectionLifecycleTest`, `NegotiationControllerTest`, `FileTransferCoordinatorTest`, `SecurityAndPolicyTest`, `LocalConnectionCodeTest`, `NotificationPrivacyFilterTest`, `RemoteProtocolTest`)
- [x] `gradle lintPlayRelease lintSideloadRelease assembleSideloadDebug assemblePlayDebug assemblePlayRelease bundlePlayRelease assembleSideloadRelease` passes R8, `apksigner verify`, and 4-variant merged-manifest FGS type/permission audits (`compileSdk = 36`, `targetSdk = 36`)
- [x] `aapt2` + DEX bytecode audits confirm `app-sideload-release.apk` (`com.airlink.transfer.sideload`) has zero `NotificationSyncService`, `NotificationListenerService`, `enabled_notification_listeners`, `BIND_NOTIFICATION_LISTENER_SERVICE`, `READ_SMS`, `RECEIVE_SMS`, or `AccessibilityService` hooks
- [x] `aapt2` audit confirms `app-play-debug.apk` preserves full feature set including `NotificationSyncService`
- [x] `allowBackup="false"` and `@xml/network_security_config` (no global `usesCleartextTraffic="true"`) verified in merged manifests
- [ ] Sign `app-play-release.aab` with your upload keystore (`GOOGLE_PLAY_RELEASE_GUIDE.md`) and upload to Play Console Internal Testing
- [ ] Test installing `app-sideload-release.apk` (`AirLink Sideload`) via WhatsApp/browser on a physical device with Play Protect enabled

## 3. Local Wi-Fi Regression Tests (Real Phone + PC / Second Phone)
- [x] Local Ktor `:8080` server, background persistence, photos/videos/media, apps, clipboard & local screen mirror (verified on earlier build by user)
- [ ] Local Camera & Microphone (`LocalCameraService`: Start Rear, Start Front, Flip Rear/Front, Flashlight, Mic Audio Stream `/api/audio/stream`, Snapshot) on PC Web & Parent APK
- [ ] Phone-to-Phone Wi-Fi Connection Code (`AL-...`) + Nearby NSD + `DeviceControllerWorkspace`

## 4. Real-Device Remote Network Matrix (Pending Deployed Backend + 2 Real Phones)
- [ ] **Same-Email Account Auto-Sync** (`Devices` list across Child APK, Parent APK, and PC Remote Web)
- [ ] **Same Wi-Fi** (PC Browser ↔ Managed Phone)
- [ ] **Different Wi-Fi networks** (PC Browser ↔ Managed Phone)
- [ ] **Wi-Fi vs. 4G/5G Mobile Data** (PC Browser ↔ Managed Phone)
- [ ] **Mobile Data vs. Mobile Data** (Android Controller ↔ Managed Phone)
- [ ] **Direct P2P (`AUTO_ALL`):** Candidate stats confirm `host` / `srflx` (non-relay)
- [ ] **Forced TURN Relay (`FORCE_RELAY`):** Candidate stats confirm `relay` via `coturn`
- [ ] **Remote File Ops:** Category browse, upload, download, rename, delete, cancel, SHA-256 integrity
- [ ] **Remote Screen Viewing:** Explicit consent + `MediaProjection` + WebRTC renegotiation + adaptive quality + instant Stop
- [ ] **Authorized Remote Camera:** Foreground consent + rear/front switch + audio/mic + torch + snapshot + `while-in-use` background error handling + instant Stop
- [ ] **Supported Remote Assistance:** Visual guidance marker + settings guidance prompt
- [ ] **Notification Sync & Privacy:** Body redaction + package exclusion filter + live delivery (`play` flavor only)
- [ ] **Recovery & Revocation:** Airplane mode / network switch ICE restart + `POST /api/pairing/revoke` instant termination
- [ ] **Play Billing:** License-tester monthly/annual purchase & Restore Purchases
