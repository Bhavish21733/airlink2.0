# AirLink 2.0 — Security Audit & Hardening Summary (`v1.0.28`)

This audit documents vulnerabilities discovered in baseline commit `61fa188825366436023520270c8e375125c77f93` (`v1.0.27`) and exact mitigations implemented on branch `audit/hardening-v1.0.28`.

---

## 1. Critical Findings Fixed

### F-01 (High): Same-UID `canRelay` Bypass & Fail-Open Empty Allowlist Bug
- **Baseline issue (`pairingService.js` lines 112–115, 240–243):** `canRelay()` returned `true` unconditionally whenever `peerUid === uid`. Additionally, `isControllerAllowedByManaged()` failed open when `restrictAllowedControllers === true` and `allowedControllerIds` was empty (`[]`), and `registerDevice()` dropped `restrictAllowedControllers`.
- **Fix in `v1.0.28`:** Removed the unconditional return and wired `restrictAllowedControllers` across `DeviceRegistryRepository.kt`, `server.js`, `pairingService.js`, and `firestore.rules`. Even when `peerUid === uid`, `InMemoryPairingStore` and `FirestorePairingStore` now verify:
  1. Both `fromDevice` and `toDevice` are actively registered under `users/{uid}/devices/{deviceId}` (`getDevice` non-null).
  2. Neither device has `revoked === true`.
  3. Roles are strictly complementary (`controller` ↔ `managed` via `areRolesCompatible`).
  4. The managed device's `restrictAllowedControllers`, `allowedControllerIds`, and `revokedControllerIds` explicitly permit that controller (failing closed whenever `restrictAllowedControllers === true` and `allowedControllerIds` is empty).

### F-02 (High): WebSocket Auth Trusted Unverified `msg.role`, `msg.clientType`, and Unregistered `deviceId`
- **Baseline issue (`server.js`):** WebSocket `"auth"` accepted `role` and `clientType` from the client message without checking the registered device document.
- **Fix in `v1.0.28`:**
  - Added `POST /api/devices/register` (and synced `DeviceRegistryRepository.registerCurrentDevice` before connecting WebSocket).
  - WS `"auth"` looks up `pairingStore.getDevice({ uid, deviceId })`; unregistered devices, revoked devices, or conflicting `role`/`platform` claims are rejected with code `4403`.
  - Passive re-registration does **not** clear an existing `revoked: true` flag unless `explicitRestore: true` is sent intentionally.
  - `POST /api/devices/wake` enforces `canRelay(...)` *before* checking FCM token presence (`403` before `404`/`503`) to prevent unauthorized wakes or target probing.

### F-03 (High): Missing Explicit Server-Side Session State & Directional Signaling Enforcement
- **Baseline issue (`server.js`):** `offer`, `answer`, and `ice-candidate` could be sent directly without completing `controller -> managed` `session-request` + `managed -> controller` `session-accept`, and stale session messages were not bound to a `sessionId`.
- **Fix in `v1.0.28`:**
  - Added `peerSessions` state map with `{ sessionId, uid, controllerDeviceId, managedDeviceId, state: "pending"|"active"|"closed", authorized, createdAtMs, acceptedAtMs, expiresAtMs }`.
  - Only `controller -> managed` may send `session-request`.
  - Only `managed -> controller` may send `session-accept` / `session-reject` against a valid, non-expired `pending` request.
  - `offer`, `answer`, `ice-candidate`, and `ice-restart` require an `active`, `authorized === true`, non-expired `peerSession` and matching `sessionId`.

### F-04 (Medium): Auto Backup Exposed Device Identity, Firebase Auth, FCM & Policy Preferences
- **Baseline issue (`AndroidManifest.xml` line 47):** `android:allowBackup="true"` allowed cloud backup and Android D2D device migration to restore `airlink_remote_prefs`, Firebase tokens, device IDs, and local history onto a different physical device.
- **Fix in `v1.0.28`:** Set `android:allowBackup="false"`, added `@xml/backup_rules` (`fullBackupContent`) and `@xml/data_extraction_rules` (`cloud-backup` & `device-transfer`, `tools:targetApi="31"`), excluding `airlink_remote_prefs.xml`, `airlink_firebase_config.xml`, `airlink_audit_log.xml`, `airlink_saved_local_devices.xml`, `airlink_notif_privacy.xml`, Firebase auth/appid stores, and databases.

### F-05 (Medium): Global `android:usesCleartextTraffic="true"` on All Builds
- **Baseline issue (`AndroidManifest.xml` line 53):** `usesCleartextTraffic="true"` enabled cleartext HTTP for any public host across both `play` and `sideload` builds.
- **Fix in `v1.0.28`:** Replaced global `usesCleartextTraffic="true"` with `@xml/network_security_config` (explicitly setting `cleartextTrafficPermitted="false"` on cloud/auth/Firebase/GitHub/Render domains) **and** added `NetworkTransportPolicy` in Kotlin enforcing `https://`/`wss://` for all non-LAN/non-loopback hosts in `SignalingClient`, `DeviceRegistryRepository`, and `LocalPeerSessionManager`. *(Note: Local Wi-Fi direct transfer connects to dynamic hotspot LAN IPs like `192.168.x.x:8080`, which Android XML `<domain-config>` cannot express as CIDR wildcards, so XML `<base-config>` stays open for RFC1918 peer sockets while Kotlin enforces strict RFC1918/loopback checks.)*

### F-06 (Medium): File Transfer Coordinator Size, Concurrency & Disk-Error Propagation Gaps
- **Baseline issue (`RemoteProtocol.kt`, `MediaStorageHelper.kt`):** Duplicate `transferId` overwrote pipes, no size or concurrency limit existed, `MediaStorageHelper` could fall back after partial read leaving orphaned `IS_PENDING=1` entries, and background writer errors didn't block `file_done` success completion callbacks.
- **Fix in `v1.0.28`:** Enforced `transferId` regex (`^[a-zA-Z0-9._-]{3,64}$`), duplicate ID rejection, concurrency cap (`3`), max size cap (`512 MiB`), exact `expectedSize == bytesReceived == bytesWrittenToSink` validation, SHA-256 verification, backpressure stall timeout (`30s`), orphaned `IS_PENDING` cleanup, and full writer error propagation prior to calling `onDownloadComplete`.

---

## 2. Google Play Policy & Monitoring Evaluation

1. **Sideload vs. Play Flavor Boundary:**
   - `sideload` (`com.airlink.transfer.sideload`) removes `NotificationSyncService` and `BIND_NOTIFICATION_LISTENER_SERVICE` from merged manifest and DEX bytecode (audited by `aapt2` and DEX checks in CI) and includes `REQUEST_INSTALL_PACKAGES` for GitHub self-update APKs.
   - `play` (`com.airlink.transfer`) omits `REQUEST_INSTALL_PACKAGES` and retains `NotificationSyncService` with explicit redaction and package exclusions.
2. **`IsMonitoringTool` Metadata & Play Store Policy:**
   - AirLink has **not** added `is_monitoring_tool` manifest metadata arbitrarily because under Google Play's Monitoring/Stalkerware policy, `is_monitoring_tool` declarations are restricted specifically to disclosed Parental Control or Enterprise MDM applications undergoing Play Console policy declaration, Data Safety review, and Privacy Policy alignment.
   - Any Play Store submission featuring remote child-monitoring workflows must match Play Console's **Parental Control** or **Authorized Remote Support** category declarations, preserve prominent in-app consent and persistent OS notifications, never disguise/hide the launcher icon, and accurately declare foreground service types (`dataSync`, `mediaProjection`, `camera`, `microphone`) in Play Console App Content.
3. **Secret Hygiene:**
   - Zero secrets (`FIREBASE_SERVICE_ACCOUNT_JSON`, `google-services.json`, `.jks`, `TURN_SHARED_SECRET`, `remote.properties`) are tracked in Git. `.gitignore` and CI build env injections remain enforced.
