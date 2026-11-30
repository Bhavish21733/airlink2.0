# AirLink Testing & Release Gate Checklist

> **Strict Gate:** Remote connectivity is **incomplete** until real Android devices connect across separate mobile networks and pass every real-device check below.

---

## 1. Automated Backend Tests (Local Node.js — Verified)
- [x] `GET /healthz` returns `200 OK`
- [x] `GET /api/ice-config` enforces auth (`401`) and returns STUN + short-lived HMAC-SHA1 TURN credentials
- [x] `POST /api/pairing/create` generates 8-char single-use, time-limited pairing code
- [x] `POST /api/pairing/claim` succeeds once, rejects reuse (`409`), rejects expired (`410`), rate-limits brute force (`429`)
- [x] WSS rejects unauthenticated connections / timeouts (`4401`) and cross-UID device hijack (`4403`)
- [x] WSS relays `session-request`, `session-accept`, `offer`, `answer`, `ice-candidate`, `bye` for both `web` and `android` controllers
- [x] Disconnect emits `peer-offline` to linked peer
- [x] `POST /api/pairing/revoke` cancels grants, emits `session-revoked`, and blocks future relay
- [x] `POST /api/billing/verify` enforces inputs and honestly reports `501` without Play service account credentials

## 2. Build & Automated Android Tests (GitHub Actions Run 46339441334)
- [x] `gradle testDebugUnitTest` passes (`NotificationPrivacyFilterTest`, `RemoteProtocolTest`)
- [x] `gradle assembleDebug` produces `app/build/outputs/apk/debug/app-debug.apk` (`compileSdk = 36`, `targetSdk = 36`, SHA-256 `55496d38818ff5b8d70659f1a231b88407b83688f816536fc7a438d373aab768`)
- [ ] `gradle assembleRelease` & `gradle bundleRelease` produce signed `app-release.apk` and `app-release.aab`
- [ ] Android 16 (`targetSdk 36`) edge-to-edge & large-screen (`>= 600dp`) layout verification on real device

## 3. Local Wi-Fi Regression Tests (Real Phone + PC)
- [ ] Local Ktor `:8080` server + PIN/QR pairing + files/photos/videos/audio/docs/APKs/ZIP
- [ ] Local MJPEG screen mirror + clipboard sync + notifications + `Nearby` NSD phone-to-phone

## 4. Real-Device Remote Network Matrix (Pending Deployed Backend + 2 Real Phones)
- [ ] **Same Wi-Fi** (PC Browser ↔ Managed Phone)
- [ ] **Different Wi-Fi networks** (PC Browser ↔ Managed Phone)
- [ ] **Wi-Fi vs. 4G/5G Mobile Data** (PC Browser ↔ Managed Phone)
- [ ] **Mobile Data vs. Mobile Data** (Android Controller ↔ Managed Phone)
- [ ] **Direct P2P (`AUTO_ALL`):** Candidate stats confirm `host` / `srflx` (non-relay)
- [ ] **Forced TURN Relay (`FORCE_RELAY`):** Candidate stats confirm `relay` via `coturn`
- [ ] **Remote File Ops:** Category browse, upload, download, rename, delete, cancel, SHA-256 integrity
- [ ] **Remote Screen Viewing:** Explicit consent + `MediaProjection` + adaptive quality + instant Stop
- [ ] **Authorized Remote Camera:** Foreground consent + rear/front switch + resolution + torch + `while-in-use` background error handling + instant Stop
- [ ] **Supported Remote Assistance:** Visual guidance marker + settings guidance prompt
- [ ] **Notification Sync & Privacy:** Body redaction + package exclusion filter + live delivery
- [ ] **Recovery & Revocation:** Airplane mode / network switch ICE restart + `POST /api/pairing/revoke` instant termination
- [ ] **Play Billing:** License-tester monthly/annual purchase & Restore Purchases
