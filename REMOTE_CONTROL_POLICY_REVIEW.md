# Remote Control & Assistance Feasibility and Play Store Policy Review

## 1. Screen Viewing vs. Remote Device Control
AirLink strictly separates **User-Consented Screen Viewing** (`MediaProjection` + WebRTC `VideoTrack`) from **Remote Touch / Input Injection**. Screen viewing lets an authorized controller view the device screen cleanly without injecting touch events or keystrokes.

## 2. Technical Evaluation of Android Remote Touch Control
| Approach | Feasibility (Non-Root) | Google Play Policy Risk | AirLink Status (`v1.0.28`) |
| :--- | :--- | :--- | :--- |
| **`AccessibilityService` + `dispatchGesture`** | Works on Android 7.0+ if user manually grants Accessibility Service in Settings. | **Very High Risk:** Play rejects remote-control `AccessibilityService` unless approved under strict Accessibility API / authorized IT support declaration. | **Not Included** (`RemoteCommand` interface remains extensible). |
| **ADB / `input` shell injection** | Requires USB or Wireless Debugging enabled by user. | **Ineligible for consumer Play apps.** | **Rejected** (never bypass ADB auth). |
| **OEM / Enterprise MDM (`DevicePolicyManager`)** | Requires Device Owner provisioning or OEM platform signature. | Enterprise MDM only, unsuitable for standard consumer installs. | **Out of Scope**. |
| **Visual Remote Assistance (Implemented)** | 100% compatible on Android 8–16 without root, ADB, or Accessibility permissions. | **Compliant:** Zero Accessibility/SMS permissions requested. | **Implemented** (`assist_pointer`, guidance cards, Settings shortcuts, clipboard). |

## 3. Google Play Monitoring & Foreground Service Policy Alignment (`v1.0.28`)
1. **No Covert / Stealth Monitoring:** AirLink **never** hides launcher icons, suppresses Android 14–16 privacy indicators, or silently bypasses `MediaProjection` or background camera/microphone restrictions (`SYSTEM_ALERT_WINDOW` alone is explicitly rejected as background camera/mic authorization).
2. **`is_monitoring_tool` Manifest Evaluation:** We intentionally did **not** inject `is_monitoring_tool` blindly into `app/src/play/AndroidManifest.xml`. If the publisher submits AirLink to Google Play marketed specifically as a Family/Parental Control product rather than a general device/file utility, Play Console requires exact alignment across the Play Store listing, Privacy Policy (`PRIVACY_POLICY.md`), Data Safety form, persistent visible monitoring notifications, and eligible monitoring declaration.
3. **Foreground Service Declarations Required in Play Console (`targetSdk = 36`):**
   - `dataSync` (`LocalServerService`, `RemoteSessionService`): handle `onTimeout()` gracefully on Android 15–16 and use `WorkManager` (`StandbySyncWorker`) after `BOOT_COMPLETED` instead of background `dataSync` FGS launch.
   - `mediaProjection` (`ScreenMirrorService`, `RemoteScreenShareService`): prompt-backed consent with visible ongoing Stop notification and single `VirtualDisplay` per `MediaProjection`.
   - `camera|microphone` (`RemoteCameraService`, `LocalCameraService`): while-in-use foreground-eligible start with explicit child-owner toggles (`allowRearCamera`, `allowFrontCamera`, `allowOneWayMic`), instant Stop notification, and Pending Action Notification fallback when backgrounded.
4. **Flavor Separation:** `sideload` (`com.airlink.transfer.sideload`) strips `NotificationListenerService` and `BIND_NOTIFICATION_LISTENER_SERVICE` cleanly from both merged manifest and compiled DEX bytecode (`Android CI DEX audit`), while `play` (`com.airlink.transfer`) omits `REQUEST_INSTALL_PACKAGES`.
