# AirLink — Wireless & Remote Android Device Manager

**AirLink** is an original Kotlin + Jetpack Compose Android application, PC browser dashboard, and Node.js WebRTC signaling platform providing both **Local Wi-Fi Management** and **Remote Internet Management**.

## Architecture Highlights
- **Local Wi-Fi Mode (`LocalServerService`):** Embedded Ktor CIO server on port `8080` (never exposed directly to the public internet) serving a PIN-protected dashboard for file transfer, media gallery, APK export, clipboard sync, local MJPEG screen mirroring (`ScreenMirrorService`), and NSD Phone-to-Phone direct transfer (`NearbyDiscoveryManager`).
- **Remote Internet Mode (`RemoteSessionService` + `backend/signaling/` + `remote-web/`):**
  - **Authentication & Registry:** Firebase Auth (ID tokens) + Firestore device registry + single-use, time-limited, rate-limited pairing codes + instant revocation.
  - **Signaling & NAT Traversal:** Authenticated Node.js WebSocket (`wss://`) signaling + STUN + short-lived HMAC-SHA1 `coturn` TURN fallback (`Auto P2P + TURN` and `Force TURN Relay` diagnostic modes).
  - **Encrypted Media & DataChannels (DTLS-SRTP + SCTP):** Chunked remote file management (`16 KB` chunks with SHA-256 & cancellation), privacy-filtered notification sync, consent-based `MediaProjection` screen viewing, authorized `Camera2` remote camera (`RemoteCameraService`), and Play-Store-safe visual remote assistance.

## Documentation Index
- [INSTALLATION_GUIDE.md](INSTALLATION_GUIDE.md) — Building Debug/Release APKs & `.aab` via Android Studio or GitHub Actions, SHA-256 verification, and phone installation.
- [BACKEND_DEPLOYMENT_GUIDE.md](BACKEND_DEPLOYMENT_GUIDE.md) — Deploying Firebase Spark, Render signaling, and experimental Oracle Cloud `coturn`.
- [GOOGLE_PLAY_RELEASE_GUIDE.md](GOOGLE_PLAY_RELEASE_GUIDE.md) — Target API 36, Foreground Service declarations, Monitoring-App policy, Data Safety, Billing, and Play Console release checklist.
- [REMOTE_CONTROL_POLICY_REVIEW.md](REMOTE_CONTROL_POLICY_REVIEW.md) — Technical & Play Store policy review of `AccessibilityService` vs supported visual assistance.
- [PRIVACY_POLICY.md](PRIVACY_POLICY.md) — User-facing privacy policy.
- [IMPLEMENTATION_CHECKLIST.md](IMPLEMENTATION_CHECKLIST.md) & [TESTING_CHECKLIST.md](TESTING_CHECKLIST.md) — 7-stage status tracker and verification gates.
- [TESTING_REPORT.md](TESTING_REPORT.md) — Observed test results and remaining real-device tests.
