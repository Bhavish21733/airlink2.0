# Privacy Policy for AirLink

**Effective Date:** 2026-11-30

AirLink ("we", "our", or "the app") provides local Wi-Fi device management and explicit user-consented remote device access.

## 1. Local Wi-Fi Mode
- Files, media previews, APK exports, clipboard updates, notifications, and local MJPEG screen previews stay strictly on your local Wi-Fi network between paired devices using your pairing PIN. We do not upload local Wi-Fi transfers to external servers.

## 2. Remote Internet Mode (When Signed In & Enabled)
- **Account & Device Registry:** Firebase Authentication and Cloud Firestore store only your user account ID, device names/IDs, pairing grants, and FCM wake tokens needed to establish connections.
- **Peer-to-Peer & Relay Transport:** File transfers (with SHA-256 integrity checks), notification sync, screen viewing, and camera streams travel directly over encrypted WebRTC (DTLS-SRTP and SCTP). When direct peer-to-peer fails due to carrier NAT, encrypted WebRTC traffic passes through a TURN relay without persistent media storage.
- **Screen Viewing & Camera/Microphone Consent:** Screen capture (`MediaProjection`), camera (`Camera2`), and optional microphone streams start only after explicit user consent, remain visible via Android system indicators and persistent stop notifications, and stop immediately upon user revocation.
- **Notification Privacy Controls:** You can pause remote notification sync, redact sensitive message bodies, or exclude specific app packages at any time.

## 3. Purchases
- Subscriptions are processed through **Google Play Billing**. We do not store credit card details.

## 4. Revocation & Contact
You can revoke any paired controller or disable incoming remote access immediately from **Manage -> Security** inside AirLink. Contact: `support@yourdomain.com`.
