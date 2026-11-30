# AirLink Installation & Build Guide

## Prerequisites & Environment Status
- **JDK:** JDK 17 (required by AGP `8.11.0` and Gradle `8.13`).
- **Android SDK:** `compileSdk = 36`, `targetSdk = 36`, `minSdk = 26`.
- **Optional Remote Secrets (gitignored):**
  - Copy your Firebase Android config to `app/google-services.json` (template: `app/google-services.json.example`).
  - Copy `remote.properties.example` to `remote.properties` and set your deployed `REMOTE_SIGNALING_WSS_URL`, `REMOTE_API_BASE_URL`, and `FIREBASE_WEB_API_KEY`.
  - *(Without `app/google-services.json`, the project still compiles cleanly for Local Wi-Fi Mode because `google-services` is applied conditionally in `app/build.gradle.kts`.)*

---

## Option 1: Build APK in the Cloud (GitHub Actions — Zero Local SDK Required)
1. Push this repository to a GitHub repository.
2. GitHub Actions automatically executes `.github/workflows/android-build.yml` (`gradle testDebugUnitTest assembleDebug`).
3. Download the **`AirLink-debug-apk`** artifact from the **Actions** tab.
4. Expected artifact path in build tree:
   `app/build/outputs/apk/debug/app-debug.apk`

## Option 2: Build Locally in Android Studio
1. Install **Android Studio** (Meerkat 2024.3.1+ or newer supporting API 36).
2. Open `c:\Users\bhavi\Downloads\air droid` and wait for Gradle sync.
3. Run unit tests & debug build from terminal or Run ▶:
   ```bash
   gradle testDebugUnitTest assembleDebug
   ```
4. Generate Signed Release APK / Play Store `.aab`:
   - Android Studio -> **Build -> Generate Signed Bundle / APK**.
   - Expected release artifacts:
     - `app/build/outputs/apk/release/app-release.apk`
     - `app/build/outputs/bundle/release/app-release.aab`
   - Never commit `.jks` / `.keystore` files or signing passwords.

## Compute APK SHA-256 Checksum Before Sideloading
- **Windows PowerShell:**
  ```powershell
  Get-FileHash app\build\outputs\apk\debug\app-debug.apk -Algorithm SHA256
  ```
- **macOS / Linux:**
  ```bash
  sha256sum app/build/outputs/apk/debug/app-debug.apk
  ```

## Install on Android Devices
1. Enable **Developer options -> USB debugging** on your test devices, or transfer `app-debug.apk` to your phone and allow installs from your browser/Files app.
2. Via ADB:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
