# AirLink Backend Deployment Guide (Free / Replaceable Tier)

This guide covers deploying the remote control plane for **AirLink (`v1.0.28`)** without committing any credentials to Git.

> **Important Free-Tier & Carrier-NAT Reality:**
> - **Firebase Spark**, **Render Free**, and **Oracle Cloud Always Free** are suitable for development, testing, and controlled use — they do **not** guarantee 100% uptime or SLA.
> - **TURN is REQUIRED for strict carrier / symmetric NAT:** Without configuring `TURN_URLS` + `TURN_SHARED_SECRET` (or `STATIC_TURN_*`), `/api/ice-config` honestly reports `turnConfigured: false, turnMode: "stun-only"`, and roughly 20–30% of mobile carrier-to-carrier connections may fail ICE (`ICE failed`) when UDP P2P hole-punching is blocked.
> - **Note on Verification Status:** Code and unit tests for HMAC-SHA1 TURN credential generation, signaling session security, allowlist fail-closed logic, revocation, and reconnect recovery pass locally (`10/10` in `npm test`); live cross-carrier `coturn` relay throughput has **not** yet been verified in this workspace because it requires deploying the TURN VM and running physical cellular devices.

---

## 1. Firebase Spark Setup (Auth, Firestore, FCM)

1. Go to [console.firebase.google.com](https://console.firebase.google.com) -> **Create project** (Spark Free Plan).
2. **Authentication:** Enable **Email/Password** (and **Google** sign-in if desired).
3. **Cloud Firestore:** Create database in Production mode and deploy updated rules & indexes:
   ```bash
   firebase deploy --only firestore
   ```
   *(Updated `firebase/firestore.rules` in `v1.0.28` validates `revoked`, `allowedControllerIds`, and `revokedControllerIds` on `users/{uid}/devices/{deviceId}`.)*
4. **Android App Registration (`google-services.json`):** Register `com.airlink.transfer` (and `com.airlink.transfer.sideload` if needed) in Firebase Console and place `google-services.json` under `app/` locally (gitignored).
5. **Service Account Key:** Generate a private key JSON for the Node.js signaling server ONLY and pass via `FIREBASE_SERVICE_ACCOUNT_JSON` secret env var (never commit).

---

## 2. Signaling Server Deployment (Render Free Tier)

1. In Render, deploy from [`render.yaml`](render.yaml) (root directory `backend/signaling`, build `npm ci --omit=dev`, start `npm start`, health check `/healthz`).
2. Required / recommended environment variables (see `backend/signaling/.env.example`):
   - `PORT=8080`
   - `NODE_ENV=production`
   - `FIREBASE_PROJECT_ID`, `FIREBASE_WEB_API_KEY`, `FIREBASE_SERVICE_ACCOUNT_JSON`
   - `STUN_URLS=stun:stun.l.google.com:19302,stun:stun1.l.google.com:19302,stun:stun.cloudflare.com:3478`
   - `TURN_URLS` + `TURN_SHARED_SECRET` *(or `STATIC_TURN_URLS` + `STATIC_TURN_USERNAME` + `STATIC_TURN_CREDENTIAL`)*
   - `SESSION_PENDING_TTL_MS=60000` *(pending `session-request` window before auto-expiry)*
   - `SESSION_MAX_DURATION_MS=14400000` *(max active session lifetime, default 4h)*
   - `ALLOWED_ORIGINS=https://<your-web-dashboard-origin>`
3. Render Free spins down after ~15 minutes without HTTP traffic; first reconnect after sleep takes ~30–50s. Use `/healthz` for uptime checks.

---

## 3. Experimental TURN Relay Deployment (`coturn` on Oracle Cloud Always Free / VPS)

1. Provision an Ubuntu VM with a public IPv4 address.
2. Open both cloud security rules and host firewall (`ufw`):
   - `3478/UDP` & `3478/TCP` (STUN / TURN)
   - `5349/TCP` (TURNS TLS once Let's Encrypt certs are configured)
   - `49152-65535/UDP` (WebRTC relay ports)
3. Install `coturn` and configure `/etc/turnserver.conf` from `backend/turn/turnserver.conf.example`:
   - Set `listening-ip=<VM_PRIVATE_IP>` and `external-ip=<VM_PUBLIC_IP>/<VM_PRIVATE_IP>`
   - Set `realm=turn.yourdomain.com`
   - Set `use-auth-secret` + `static-auth-secret=<EXACT_SAME_TURN_SHARED_SECRET>`
   - Keep `no-multicast-peers`, `no-loopback-peers`, and all `denied-peer-ip` ranges (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16`, `127.0.0.0/8`, `100.64.0.0/10`) intact to block SSRF!
4. Configure `TURN_URLS` (e.g. `turn:turn.yourdomain.com:3478?transport=udp,turns:turn.yourdomain.com:5349?transport=tcp`) and `TURN_SHARED_SECRET` in Render, redeploy, verify `turnConfigured: true` in `/api/ice-config`, and test both `AUTO_ALL` and `FORCE_RELAY` modes between two real devices on cellular data (`DEVICE_TEST_MATRIX.md`).
