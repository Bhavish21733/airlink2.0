# AirLink Installation & Sideload Guide

## Why "App Not Installed" or Google Play Protect Notifications Happen
There are two distinct causes when sideloading updated APKs onto your phone:

1. **Signature Conflict ("App not installed"):**
   If you previously installed an earlier build of `AirLink` (`com.airlink.transfer`) from another CI run or local build, Android blocks installing a new `com.airlink.transfer` APK signed with a different debug/release key. **Fix:** Uninstall the old `AirLink` app first when switching keys, OR use the new **`AirLink Sideload`** build (`com.airlink.transfer.sideload`), which has its own package ID and consistent cached release signing key across builds.
2. **Play Protect Enhanced Fraud Protection / Internet-Sideload Block:**
   Google Play Protect blocks internet-sideloaded APKs (WhatsApp, Chrome, messaging apps) that contain `NotificationListenerService` (`BIND_NOTIFICATION_LISTENER_SERVICE`), `READ_SMS`/`RECEIVE_SMS`, or `AccessibilityService`.
   - **`sideload` variant** (`app-sideload-release.apk` / `AirLink Sideload`): strips `NotificationSyncService` from **both** `AndroidManifest.xml` **and** compiled `classes*.dex` bytecode, sets `android:debuggable="false"` (minified release APK), and uses `com.airlink.transfer.sideload`.
   - **`play` variant** (`app-play-debug.apk` & `app-play-release.aab` / `AirLink`): keeps **100% of features** including `NotificationSyncService`. Install via **USB `adb install`** (no internet-sideload restriction) or **Google Play Internal Testing** (`app-play-release.aab`).

---

## Which Artifact Should You Download?

| Variant | Artifact | Package ID | Notification Sync | Recommended Install Method |
| :--- | :--- | :--- | :--- | :--- |
| **`sideloadRelease` (Recommended Sideload)** | `AirLink-sideload-release-apk` (`app-sideload-release.apk`) | `com.airlink.transfer.sideload` | Excluded (no manifest or DEX hooks) | Direct WhatsApp / Browser install (no signature conflict with `com.airlink.transfer`) |
| **`playDebug` (Full Features)** | `AirLink-play-debug-apk` (`app-play-debug.apk`) | `com.airlink.transfer` | **Included (All Features)** | **Uninstall old AirLink first**, then `adb install -r app-play-debug.apk` over USB |
| **`playRelease` (Play Store Internal Testing)** | `AirLink-play-release-aab` (`app-play-release.aab`) | `com.airlink.transfer` | **Included (All Features)** | Sign with your upload key ([GOOGLE_PLAY_RELEASE_GUIDE.md](GOOGLE_PLAY_RELEASE_GUIDE.md)) and upload to Play Console |

---

## Option A: Direct Phone / WhatsApp Install (Zero Signature Conflict)
1. Download **`AirLink-sideload-release-apk`** (`app-sideload-release.apk`) from GitHub Actions.
2. Open it on your phone. Because its package ID is `com.airlink.transfer.sideload`, it will not conflict with any previous `com.airlink.transfer` install, contains zero NotificationListener/SMS/Accessibility bytecode or manifest entries, and is smaller (`R8` release APK).
3. *(Note: On some phones, Play Protect may still ask to scan a new unrecognized publisher key on the very first install — tap **Scan app** or **More details -> Install anyway** if prompted.)*

## Option B: Install Full-Feature `AirLink` (`play` Flavor) via USB ADB
1. On your phone, **uninstall any previous AirLink APK** if you installed it from an older CI run (avoids Android signature mismatch `"App not installed"`).
2. Enable **Settings -> About phone -> tap Build number 7x -> Developer options -> USB debugging ON**.
3. Download **`AirLink-play-debug-apk`**, unzip `app-play-debug.apk`, plug into PC via USB, and run:
   ```powershell
   adb install -r app-play-debug.apk
   ```
   *(USB `adb` is not an internet-sideloading source, so `NotificationSyncService`, Camera, Mic, Screen Mirroring, and all features work without Play Protect blocking.)*
