# AirLink — Testing & Google Play Store Publishing Guide

## 1. Two Ways to Build the APK (Choose One)
### Option A: Android Studio on Your PC (Easiest if installing locally)
1. Download and install **Android Studio** (includes JDK 17 and the Android SDK).
2. Open Android Studio -> **Open** -> select `c:\Users\bhavi\Downloads\air droid`.
3. Let Gradle sync automatically and click **Run ▶** with your phone plugged in via USB.

### Option B: Free Cloud APK Build with GitHub Actions (No Android Studio Needed)
1. Push this project folder to a free **GitHub** repository.
2. GitHub automatically runs `.github/workflows/android-build.yml` on Linux with JDK 17 & Gradle 8.7.
3. Open the **Actions** tab on GitHub -> click the latest run -> download **`AirLink-debug-apk`** (`app-debug.apk`) directly onto your mobile phones and install it!

> **Tip:** Before publishing to Google Play, change `applicationId` in `app/build.gradle.kts` from `"com.airlink.transfer"` to your own unique package name (e.g. `"com.yourname.airlink"`), because Play Store package names must be globally unique.

## 2. How to Test on Your Own Mobile Phones
### A. Phone + PC Browser Test
1. Enable **Developer Options** and **USB Debugging** on your Android phone.
2. Connect via USB and click **Run ▶** in Android Studio.
3. Open **AirLink** on your phone and tap **Start Wireless Server**.
4. Open the `http://192.168.x.x:8080` address shown on your phone in your PC browser and enter the 4-digit PIN (or scan the QR code).
5. Test all tabs in the browser:
   - **Files:** Drag & drop uploads, downloads, deletes, and **Download All (ZIP · Pro)**.
   - **Photos & Media:** Browse Photos, Videos, and Audio thumbnails and download originals.
   - **Screen Mirror:** Tap **Start Screen Mirror** on your phone -> click **Connect Stream** in browser.
   - **Apps:** Search installed apps and click **Export APK**.
   - **Clipboard & Alerts:** Sync clipboard text and view live notifications.

### B. Phone-to-Phone Test (Two Mobiles on Same Wi-Fi)
1. Install AirLink on **Phone A** and **Phone B** (both connected to the same Wi-Fi).
2. On **Phone A**, go to **Connect** -> tap **Start Wireless Server** and note the 4-digit PIN.
3. On **Phone B**, go to **Nearby** -> tap Phone A from the discovered list (or type Phone A's URL), enter the 4-digit PIN, and tap **Pick & Send Files to Phone**.
4. Open the **Files** tab on **Phone A** (or your phone's Files app under `Downloads/AirLink`) to verify receipt.

### C. Testing Pro Features Before Play Console Setup
- In debug builds (`Run ▶`), go to the **Pro Plan** tab and toggle **Developer Test Mode** ON to verify Pro features (such as Batch ZIP downloads). This debug switch is automatically removed from release builds.

## 3. Configure Your Low-Cost Pro Plan in Google Play Console
1. Register a Google Play Developer account (\$25 one-time fee).
2. Create your app in Play Console and go to **Monetize -> Products -> Subscriptions**.
3. Create two subscriptions matching `BillingManager.kt`:
   - `airlink_pro_monthly` (recommended: **\$1.99 / month**)
   - `airlink_pro_yearly` (recommended: **\$14.99 / year**)
4. Add your own Gmail address under **Setup -> License Testing** in Play Console so you can test subscriptions for free before public launch.

## 4. Build the Signed Release App Bundle (`.aab`)
1. In Android Studio: **Build -> Generate Signed Bundle / APK -> Android App Bundle**.
2. Create a new Keystore (back up the `.jks` file and passwords safely—losing them prevents future updates).
3. Choose the `release` variant to produce `app/release/app-release.aab`.

## 5. Google Play Review Compliance Checklist
- Host `PRIVACY_POLICY.md` at a public HTTPS URL and paste it in **App content -> Privacy Policy**.
- In **App content -> Data safety**, declare that file transfers, media browsing, clipboard, notifications, and screen mirroring occur strictly on the user's local Wi-Fi network without uploading data to external servers.
- In **Foreground service permissions** declaration (Android 14+):
  - `dataSync`: Explain it keeps local Wi-Fi HTTP file transfers alive while the user switches apps.
  - `mediaProjection`: Record a short screen video showing the user explicitly tapping "Start Screen Mirror", accepting the system dialog, and seeing the persistent stop notification.
- Keep `READ_SMS` and `AccessibilityService` out of the manifest unless you build a default SMS app, so your review goes through smoothly.
