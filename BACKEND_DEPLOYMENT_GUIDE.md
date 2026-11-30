# AirLink Backend Deployment Guide (Free / Replaceable Tier)

This guide covers deploying the remote control plane for **AirLink** without committing any credentials to Git.

> **Important Free-Tier Expectations:**
> - **Firebase Spark**, **Render Free**, and **Oracle Cloud Always Free** are suitable for development, testing, and early rollout—they do **not** guarantee 100% uptime or unlimited bandwidth.
> - Keep signaling (`REMOTE_SIGNALING_WSS_URL`) and TURN (`TURN_URLS`) environment-driven so you can swap hosting providers anytime with zero app rewrite.
> - **Quickest 1-Click Deploy:** This repo includes [`render.yaml`](render.yaml) at the root — in Render choose **New + -> Blueprint** and select `https://github.com/Bhavish21733/airlink2.0` to deploy the signaling server automatically, then paste your Render URL + Firebase Spark keys into the app under **Connect -> Setup Cloud** (no APK rebuild required).

---

## 1. Firebase Spark Setup (Auth, Firestore, FCM)

1. Go to [console.firebase.google.com](https://console.firebase.google.com) -> **Create project** (Spark Free Plan).
2. **Authentication:**
   - Go to **Build -> Authentication -> Get started**.
   - Enable **Email/Password** (and **Google** sign-in if desired).
3. **Cloud Firestore:**
   - Go to **Build -> Firestore Database -> Create database** (Production mode).
   - Deploy rules and indexes from `firebase/firestore.rules` and `firebase/firestore.indexes.json` using Firebase CLI (`firebase deploy --only firestore`).
   - **Quota note:** Spark gives 50k reads/day and 20k writes/day. AirLink stores *only* device metadata, short-lived pairing grants, and FCM tokens in Firestore. Never stream ICE candidates or notifications through Firestore.
4. **Android App Registration (`google-services.json`):**
   - Add an Android app with package name `com.airlink.transfer` (or your Play Store `applicationId`).
   - Download `google-services.json` and place it at `app/google-services.json` (gitignored; see `app/google-services.json.example`).
5. **Web App Config (for Remote PC Browser Dashboard):**
   - Add a Web app in Firebase Project Settings to get your public Firebase Web config (`apiKey`, `authDomain`, `projectId`).
6. **Service Account Key (for Node.js Signaling Server ONLY):**
   - Project Settings -> **Service accounts -> Generate new private key**.
   - **NEVER commit this JSON file to Git.** Store it in your cloud provider's secret environment variable (`FIREBASE_SERVICE_ACCOUNT_JSON`).

---

## 2. Temporary Signaling Server Deployment (Render Free Tier)

1. Create a **New Web Service** on [render.com](https://render.com) connected to your repo:
   - **Root Directory:** `backend/signaling`
   - **Build Command:** `npm install`
   - **Start Command:** `npm start`
   - **Health Check Path:** `/healthz`
2. Add Environment Variables in Render (refer to `backend/signaling/.env.example`):
   - `PORT=8080` (or Render's auto-injected `PORT`)
   - `NODE_ENV=production`
   - `FIREBASE_PROJECT_ID=<your-project-id>`
   - `FIREBASE_SERVICE_ACCOUNT_JSON=<paste single-line JSON of service account>`
   - `STUN_URLS=stun:stun.l.google.com:19302,stun:stun1.l.google.com:19302`
   - `TURN_URLS=turn:<your-oracle-ip>:3478?transport=udp` *(leave blank initially to test direct STUN P2P first)*
   - `TURN_SHARED_SECRET=<strong-random-32+-char-secret>` *(required once `TURN_URLS` is set)*
   - `TURN_TTL_SECONDS=900`
   - `PAIRING_TTL_SECONDS=600`
   - `PAIRING_MAX_ATTEMPTS=5`
   - `ALLOWED_ORIGINS=https://<your-web-dashboard-domain>`
3. Note: Render's free tier spins down after ~15 minutes of inactivity (first reconnect can take 30–50 seconds).

---

## 3. Experimental TURN Relay Deployment (Oracle Cloud Always Free)

Many mobile carrier networks use symmetric NAT, which blocks direct WebRTC P2P (~20–30% of mobile connections). A TURN server relays encrypted WebRTC packets when direct P2P fails.

1. Create an **Ubuntu VM** in **Oracle Cloud Always Free** (Ensure public IPv4 is assigned).
2. Open Firewall Ports in **both** OCI VCN Security List **and** Ubuntu `ufw`/`iptables`:
   - `3478/UDP` & `3478/TCP` (STUN / TURN)
   - `5349/TCP` (TURNS TLS, recommended once domain/Let's Encrypt is configured)
   - `49152-65535/UDP` (TURN media relay ports)
3. Install `coturn`:
   ```bash
   sudo apt update && sudo apt install -y coturn
   ```
4. Copy `backend/turn/turnserver.conf.example` to `/etc/turnserver.conf`, set:
   - `listening-ip=<VM_PRIVATE_IP>`
   - `external-ip=<VM_PUBLIC_IP>/<VM_PRIVATE_IP>`
   - `realm=turn.yourdomain.com`
   - `static-auth-secret=<EXACT_SAME_SECRET_AS_SIGNALING_TURN_SHARED_SECRET>`
   - Keep all `denied-peer-ip` rules enabled to block SSRF into private networks and `169.254.0.0/16` cloud metadata.
5. Enable and start `coturn`:
   ```bash
   sudo sed -i 's/#TURNSERVER_ENABLED=1/TURNSERVER_ENABLED=1/' /etc/default/coturn
   sudo systemctl enable --now coturn
   ```
6. Update `TURN_URLS` and `TURN_SHARED_SECRET` in Render env vars and redeploy signaling.
7. Verify BOTH connection modes separately using `TESTING_CHECKLIST.md`:
   - Mode A: `ALL` (Direct P2P / STUN)
   - Mode B: `RELAY_ONLY` (Forced `coturn` TURN relay)
