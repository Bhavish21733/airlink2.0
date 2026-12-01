# AirLink 2.0 — Physical Device Test Matrix (`v1.0.29`)

> **Verification Honesty Rule:** Code edits, Gradle builds, lint checks, backend integration tests, and JVM unit tests verify logic and compilation, **not** physical hardware drivers or live mobile carrier networks. Complete every row below on real Android hardware before promoting any build to production or Play Store Production.

---

## Target Devices & OS Coverage

| Column | Device A (Child / Managed) | Device B (Parent / Controller) | Browser Controller (Optional) |
| :--- | :--- | :--- | :--- |
| Model / OEM | Xiaomi `2310FPCA4I` (HyperOS/MIUI) / Samsung / Pixel | Android 14/15/16 test phone | Desktop Chrome / Edge |
| API Level Targets | **API 34 (Android 14)**, **API 35 (Android 15)**, **API 36 (Android 16)** | API 34 / 35 / 36 | Latest Chromium |
| Build Variant | `app-play-debug.apk` (Notification Sync) & `app-sideload-release.apk` (`com.airlink.transfer.sideload`) | Either `sideload` or `play` APK | `https://<signaling-host>/remote` |

---

## 12-Scenario End-to-End Physical Verification Checklist

| # | Scenario | Action on Real Devices | Expected Result | Real-Device Status |
| :--- | :--- | :--- | :--- | :--- |
| **1** | Same Wi-Fi Standby Reconnect | Child in background (launcher/locked) -> Parent taps Connect | Reaches `ONLINE` / `CONNECTED` cleanly (no premature `"Peer went offline"` while `"Last seen just now"`). | Pending physical device |
| **2** | Child on 4G/5G Mobile Data, Parent on Different Wi-Fi | Child switches off Wi-Fi -> Parent connects (`AUTO_ALL` & `FORCE_RELAY`) | Connects via STUN/TURN; if P2P blocked, TURN reports `relay` cleanly; cold start tolerates >25s wake window. | Pending physical device + TURN VM |
| **3** | Render Free-Tier Cold Start (>30s Sleep) | Wait 15+ min idle -> Parent opens Connect and taps Connect | Shows `Waking Device` / `Connecting to cloud signaling` calmly up to 55s and connects once Render & Child respond. | Pending physical device |
| **4** | Notification Sync When Backgrounded | On Play-build Child with Listener Bound -> lock Child -> receive SMS/WhatsApp/OTP | Arrives on Parent (even if Parent uses Sideload APK!) with no duplicates; offline alerts queue & flush on reconnect. | Pending physical device |
| **5** | Notification Listener Revoke / Disable | Revoke Notification Access in Android Settings OR toggle Forward switch Off on Child | Parent displays Child-disabled status immediately via `device_status`; re-enabling + **Rebind** restores live flow. | Pending physical device |
| **6** | One-Way Mic Stream to Parent Speakerphone | Child owner taps **Enable Audio Standby** (or opens AirLink) -> Parent taps **One-Way Audio** | Parent hears clear voice from Speakerphone by default, can switch Earpiece / Headset / Mute, and stops cleanly keeping Child standby armed (or stopping explicitly). | Pending physical device |
| **7** | Front & Rear Camera + Flashlight Switch | Child foregrounded -> Parent starts Rear Camera -> Flip Front -> Torch -> Stop | Video streams cleanly; Flip works; Torch toggles on Rear; background Camera start shows pending notification (zero `SecurityException`). | Pending physical device |
| **8** | Camera Already In Use | Open another Camera app on Child -> Parent requests Camera | Clean error message `"Camera unavailable or already in use"` reported to Parent; zero crash or leaked capturer. | Pending physical device |
| **9** | Screen Sharing Mode B + Orientation + Drop | Child enables Continuous Mode B -> Parent views screen -> rotate phone -> toggle Airplane 4s -> reconnect | Single `VirtualDisplay` resizes smoothly on rotation, survives temporary ICE `RECONNECTING`, resumes streaming without second prompt. | Pending physical device |
| **10** | Reboot Recovery | Reboot Child with Standby enabled | WorkManager `StandbySyncWorker` syncs FCM token & posts recovery reminder; zero `ForegroundServiceStartNotAllowedException` crash. | Pending physical device |
| **11** | Network Handoff (Wi-Fi -> Mobile Data Mid-Session) | During active session, turn off Wi-Fi on Child | Reconnects WS (`presenceEpoch` supersedes old socket without false `peer-offline`), triggers `ICE restart`, resumes stream. | Pending physical device |
| **12** | Owner Pause / Revoke Mid-Session | Tap **Revoke / Pause Remote Access** on Child | Immediate termination of Camera/Mic/Screen/Session; further Parent requests blocked cleanly. | Pending physical device |

---

## Detailed Subsystem Test Cases (`v1.0.28` + `v1.0.29`)

| ID | Category | Test Case | Expected Result | Real-Device Status |
| :--- | :--- | :--- | :--- | :--- |
| **MP-01** | MediaProjection Mode A | Request screen share without enabling Continuous Mode -> accept system prompt -> stop view | 1 `createVirtualDisplay` call; stops projection & removes notification on `stop_screen_view` | Pending physical device |
| **MP-02** | MediaProjection Mode A | Start second independent screen-share session | Requests fresh Android consent prompt; streams cleanly | Pending physical device |
| **MP-03** | MediaProjection Mode B | Child enables Continuous Mode once -> parent views screen -> stops view -> disconnects -> reconnects | Exactly 1 `createVirtualDisplay` (`createVirtualDisplayInvocationCount() == 1`); reconnect attaches without recreating VirtualDisplay | Pending physical device |
| **MP-04** | MediaProjection Lifecycle | Rotate child phone (portrait ↔ landscape) during live screen share | Remote stream rotates & resizes smoothly (`virtualDisplay.resize`); zero crash | Pending physical device |
| **MP-05** | MediaProjection Lifecycle | Tap Android system "Stop" / cast chip or notification Stop | `onStop()` clears armed flags immediately; parent notified | Pending physical device |
| **MP-06** | MediaProjection Lifecycle | Force-stop app or reboot child device while Mode B active | Armed state is cleared on restart/boot; fresh consent required next session | Pending physical device |
| **CM-01** | Camera & Mic Auth | Disable **Allow Rear Camera** or **Allow Front Camera** or **Allow Mic** in Child setup | Corresponding parent request rejected with explicit owner-policy reason | Pending physical device |
| **CM-02** | Camera & Mic API 34–36 | Child device backgrounded (screen locked or launcher) -> parent taps Rear Camera or One-Way Mic | No `SecurityException` crash; Pending Action Notification posted on child; parent receives actionable foreground-required note | Pending physical device |
| **CM-03** | Camera ↔ Screen ↔ Audio | Switch Rear Cam (Audio On) -> Screen Share -> Stop Screen -> Mic Only -> Stop | Zero orphaned microphone indicator dot, zero duplicate audio echo | Pending physical device |
| **CM-04** | Revocation Kill Switch | Tap **Revoke / Pause Remote Access** on Child phone during live camera + screen session | Immediate teardown of camera/mic FGS, Mode B screen share, and active WebRTC session | Pending physical device |
| **BG-01** | FGS & Reboot | Enable standby on Child phone, reboot phone, wait for Wi-Fi/cellular | No crash on `BOOT_COMPLETED`; `StandbySyncWorker` syncs FCM token & posts recovery notification | Pending physical device |
| **BG-02** | API 35/36 FGS Timeout | Long-running `dataSync` standby approaching OS quota (~6h cumulative) | `onTimeout` cleanly stops service & posts paused notification (no `RemoteServiceException`) | Pending physical device |
| **WR-01** | WebRTC Same Wi-Fi | Parent ↔ Child P2P (`AUTO_ALL`) | Connects; candidate stats report `host` / `srflx` | Pending physical device |
| **WR-02** | WebRTC Cellular NAT | Wi-Fi ↔ 4G/5G Mobile Data (`AUTO_ALL` & `FORCE_RELAY`) | With `coturn` configured: `FORCE_RELAY` connects and reports `relay (TURN)` | Pending TURN VM + 2 phones |
| **WR-03** | WebRTC Disconnect / ICE Restart | Toggle Airplane Mode briefly or switch Wi-Fi -> Mobile Data mid-session | Signaling reconnects with jitter; ICE restarts cleanly via serialized lock | Pending physical device |
| **FT-01** | File Transfer Integrity | Upload/download 0-byte, normal (~5MB), cancelled, and simulated corrupted/oversized file | Exact byte count & SHA-256 verification; failures clean up `IS_PENDING` rows & never falsely report saved | Pending physical device |
