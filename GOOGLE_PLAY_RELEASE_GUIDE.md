# AirLink Google Play Release & Compliance Guide

## 1. API Level & Build Toolchain (Verified API 36 Target)
- `compileSdk = 36`, `targetSdk = 36`, `minSdk = 26`
- AGP `8.11.0`, Gradle `8.13`, Kotlin `2.1.20`, JDK `17`
- Edge-to-edge enabled via `enableEdgeToEdge()` in `MainActivity.kt` with Material 3 `Scaffold` insets.
- Audit large-screen (`>= 600dp`) adaptive layouts and Android 16 safer intents before submission.

## 2. Unique Application ID & Signing
1. Change `applicationId` in `app/build.gradle.kts` from `"com.airlink.transfer"` to your unique domain ID (e.g. `"com.yourcompany.airlink"`), matching `app/google-services.json`.
2. Generate an upload keystore (`.jks`) and enable **Play App Signing** in Google Play Console.

## 3. Foreground Service & Permission Declarations (Play Console)
AirLink uses only scoped, policy-compliant permissions (no `READ_SMS`, no `CALL_LOG`, no `QUERY_ALL_PACKAGES`, no `AccessibilityService`):
- `foregroundServiceType="dataSync"` (`LocalServerService`, `RemoteSessionService`): Keeps user-initiated Wi-Fi/WebRTC file transfers active.
- `foregroundServiceType="mediaProjection"` (`ScreenMirrorService`, `RemoteScreenShareService`): Activated only after explicit Android `MediaProjection` dialog consent, with persistent stop notification.
- `foregroundServiceType="camera|microphone"` (`RemoteCameraService`): Activated only after explicit owner consent while the app is open in foreground (`while-in-use` Android 14–16 compliance), with persistent stop notification.
- `BIND_NOTIFICATION_LISTENER_SERVICE` (`NotificationSyncService`): User-enabled in Android Settings with privacy redaction and package exclusions.

## 4. Monitoring-App Policy Evaluation
- **Important:** Do **NOT** market or distribute AirLink as covert surveillance, spouse-tracking, or hidden monitoring software.
- Play Store's Monitoring & Stalkerware policy strictly prohibits hidden icons, silent permissions, or unconsented remote viewing.
- AirLink maintains explicit in-app owner consent dialogs, system privacy indicators, persistent notifications with one-tap stop, and an instant device revocation kill-switch. Confirm your Play Console **Device & Network Abuse** and **Data Safety** disclosures match your exact intended distribution model.

## 5. Google Play Billing Setup
1. In Play Console -> **Monetize -> Products -> Subscriptions**, create:
   - `airlink_pro_monthly` (recommended initial price: `\$1.99 / month`)
   - `airlink_pro_yearly` (recommended initial price: `\$14.99 / year`)
2. Never ship debug Pro overrides (`BuildConfig.DEBUG` automatically disables the debug test switch in release `.aab`).
3. Configure Google Play Developer API service account credentials on your backend for `POST /api/billing/verify` before relying on server-enforced Pro relay quotas.
4. Calculate relay bandwidth costs (`coturn` egress per GB) before advertising Pro bandwidth limits.

---

## 6. Signed AAB & Google Play Internal Testing Distribution (Full-Feature Variant)
1. **Create an Upload Keystore (Once):**
   ```powershell
   keytool -genkeypair -v -keystore airlink-upload.jks -keyalg RSA -keysize 2048 -validity 10000 -alias airlink
   ```
2. **Configure Signing Separately for Play vs. Sideload (Gitignored / GitHub Secrets):**
   - **Local:** Copy `keystore.properties.example` to `keystore.properties` and set `playStoreFile` / `playStorePassword` / `playKeyAlias` / `playKeyPassword` (Play upload key) and `sideloadStoreFile` / `sideloadStorePassword` / `sideloadKeyAlias` / `sideloadKeyPassword` (persistent sideload key).
   - **GitHub Actions Secrets (Strictly Separated):**
     - **Play Upload Signing:** `PLAY_UPLOAD_KEYSTORE_BASE64`, `PLAY_UPLOAD_KEYSTORE_PASSWORD`, `PLAY_UPLOAD_KEY_ALIAS`, `PLAY_UPLOAD_KEY_PASSWORD`
     - **Sideload Signing (for stable in-place APK updates):** `SIDELOAD_KEYSTORE_BASE64`, `SIDELOAD_KEYSTORE_PASSWORD`, `SIDELOAD_KEY_ALIAS`, `SIDELOAD_KEY_PASSWORD`
     - Never sign Play `.aab` with the temporary sideload QA key; CI verifies `app-play-release.aab` via `jarsigner -verify -verbose -certs` and marks unsigned AABs explicitly as **NOT Play Console-ready**.
3. **Build Signed Release AAB (`play` flavor):**
   ```bash
   gradle bundlePlayRelease
   ```
   Output: `app/build/outputs/bundle/playRelease/app-play-release.aab`
4. **Upload to Google Play Console -> Internal Testing:**
   - Open [play.google.com/console](https://play.google.com/console) -> select **AirLink**.
   - Go to **Testing -> Internal testing -> Create new release**.
   - Upload the signed `app-play-release.aab`, enter release notes, and save/roll out to Internal Testing.
   - Under **Testers**, create an email list containing your mobile Google account emails and copy the **Join on Android** opt-in link.
   - Open that opt-in link on your test phones -> tap **Accept invite -> Download on Google Play**.
   - Play Store distributes the full-feature `play` variant (including `NotificationSyncService`) with Play App Signing and zero sideloading warnings.
