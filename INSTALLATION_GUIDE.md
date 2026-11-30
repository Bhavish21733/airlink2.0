# AirLink Installation & Sideload Guide

## Why Google Play Protect Blocks WhatsApp APK Installs
Google Play Protect **Enhanced Fraud Protection** automatically blocks APKs installed from **internet-sideloading sources** (WhatsApp, Chrome, messaging apps, file managers opening downloaded APKs) if the APK declares **any** of:
- `NotificationListenerService` / `BIND_NOTIFICATION_LISTENER_SERVICE`
- `READ_SMS` / `RECEIVE_SMS`
- `AccessibilityService`

AirLink has **zero** SMS or Accessibility permissions, so the original WhatsApp block was triggered specifically by `NotificationSyncService` (`BIND_NOTIFICATION_LISTENER_SERVICE`).

---

## Which AirLink Build Should You Install?

| Variant | Artifact | Notification Sync | Install Method Without Play Protect Block |
| :--- | :--- | :--- | :--- |
| **`sideloadDebug`** | `AirLink-sideload-debug-apk` (`app-sideload-debug.apk`) | Excluded (`NOTIFICATION_SYNC_SUPPORTED = false`) | Direct sideload / WhatsApp / Browser (subject to Play Protect scan on device; excludes Notification Listener) |
| **`playDebug` (Full Features)** | `AirLink-play-debug-apk` (`app-play-debug.apk`) | **Included (All Features)** | Install via **USB `adb install`** from your PC (local ADB bypasses internet-sideloading source restrictions cleanly, no feature loss!) |
| **`playRelease` (Full Features)** | `AirLink-play-release-aab` (`app-play-release.aab`) | **Included (All Features)** | Upload signed `.aab` to **Google Play Console -> Internal Testing** and install from Google Play Store |

---

## Option A: Install Full-Feature Variant on Your Mobile via USB (`adb`) — No Feature Loss
1. On your phone: **Settings -> About phone** -> tap **Build number** 7 times -> **Developer options -> USB debugging ON**.
2. Download `AirLink-play-debug-apk` from GitHub Actions and unzip `app-play-debug.apk`.
3. Plug your phone into your PC via USB and run:
   ```powershell
   adb install -r app-play-debug.apk
   ```
   *(Installing via ADB from your PC is local developer installation, not an internet-sideload source like WhatsApp, so you keep 100% of features including `NotificationSyncService` without disabling Play Protect.)*

## Option B: Install Full-Feature Variant via Google Play Internal Testing
See [GOOGLE_PLAY_RELEASE_GUIDE.md](GOOGLE_PLAY_RELEASE_GUIDE.md) Section 6 to upload the signed `app-play-release.aab` and install via your Play Store tester link.

## Option C: Test Sideload Variant (`app-sideload-debug.apk`)
1. Download `AirLink-sideload-debug-apk` from GitHub Actions and unzip `app-sideload-debug.apk`.
2. Send/open on your phone without disabling Play Protect and verify installation completes cleanly (Notification Sync is marked unavailable in this variant; all Local Wi-Fi, Media, Nearby, Remote Files, Screen Mirror, Camera, and Billing features remain active).

## Verify SHA-256 Checksum
```powershell
Get-FileHash app-play-debug.apk -Algorithm SHA256
Get-FileHash app-sideload-debug.apk -Algorithm SHA256
```
