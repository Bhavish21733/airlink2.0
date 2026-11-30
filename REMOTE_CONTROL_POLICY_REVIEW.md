# Remote Control & Assistance Feasibility and Play Store Policy Review

## 1. Screen Viewing vs. Remote Device Control
AirLink strictly separates **Consent-Based Screen Viewing** (`MediaProjection` + WebRTC `VideoTrack`) from **Remote Touch / Input Injection**. Screen viewing allows the controller to see what is on the phone without injecting clicks or keystrokes.

## 2. Technical Evaluation of Android Remote Touch Control
| Approach | Feasibility (Non-Root) | Google Play Policy Risk | Milestone 1 Status |
| :--- | :--- | :--- | :--- |
| **`AccessibilityService` + `dispatchGesture`** | Technically works on Android 7.0+ without root when user manually enables Accessibility Service in System Settings. | **Very High Risk:** Google Play rejects remote-control `AccessibilityService` apps unless you pass strict **Accessibility API Declaration** review proving accessibility or explicit IT/remote-support eligibility, with video proof and prominent consent disclosures. | **Deferred / Not Included** (architecture keeps `RemoteCommand` extensible). |
| **ADB / `input` shell injection** | Works only when USB/Wireless Debugging is enabled by user on a PC/companion. | **Ineligible for general Play Store remote control** (requires developer debugging). | **Rejected** (never bypass ADB auth). |
| **OEM / MDM Enterprise APIs** | Requires Device Owner provisioning or signed OEM keys. | Only for managed enterprise MDM deployments, not consumer Play Store downloads. | **Out of Scope** for consumer app. |
| **Supported Visual Remote Assistance (Implemented)** | Works 100% on Android 8–16 without root, ADB, or `AccessibilityService`. | **Fully Compliant:** Zero restricted permissions. | **Implemented** (`assist_pointer`, guidance cards, settings intents, clipboard). |

## 3. Supported Remote Assistance Workflow in AirLink
Instead of silent touch injection, AirLink implements transparent collaborative assistance:
1. Controller clicks on the live mirrored screen in the PC dashboard (or sends a guidance prompt from Android).
2. Managed device displays a visible **Remote Assistance Guidance** card showing normalized coordinates `(x%, y%)`, instructions, and safe one-tap user actions (**Open Wi-Fi Settings**, **Open App Settings**, **Copy Suggested Text**).
3. If future commercial distribution passes Google Play's Accessibility declaration review, a dedicated opt-in `AccessibilityService` adapter can plug into `RemoteCommand` without rewriting signaling or WebRTC.
