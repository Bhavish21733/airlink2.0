# AirLink 2.0 — WebRTC, MediaProjection, Audio & Signaling Reliability Report (`v1.0.29`)

**Branch:** `audit/reliability-v1.0.29` (from `audit/hardening-v1.0.28` @ `376f50b`)  
**Baseline:** `61fa188825366436023520270c8e375125c77f93` (`v1.0.27`)

---

## 0. Reliability Upgrades Added in `v1.0.29`

1. **Separated Device Presence & Attempt Lifecycle (`DeviceReachabilityTracker.kt`, `SignalingClient.kt`, `server.js`):**
   - `server.js` tracks `connectedAtMs`, `lastHeartbeatAtMs`, and monotonic `presenceEpoch` per WS session; closes superseded sockets after updating `sessions` so roaming (Wi-Fi <-> Cellular) never emits stale `peer-offline` events; pushes `peer-online` immediately to `supportsPresenceEvents: true` controllers; and distinguishes `reason: "target_not_connected"` (during wake) from `"socket_closed"` and `"heartbeat_timeout"`.
   - `RemoteSessionService.kt` replaces the fixed `25_000L` timeout with stage-aware timeouts (`55_000L` wake covering Render cold start + FCM push, `35_000L` negotiation reset on SDP/ICE progress, `25_000L` reconnect grace) and keeps device reachability in `RECONNECTING` (`createOffer(iceRestart = true)`) across temporary ICE drops.
2. **One-Way Audio Playback Routing & Camera Hardware Error Guard (`WebRtcPeerManager.kt`, `RemoteAudioRouter.kt`, `RemoteCameraService.kt`):**
   - `onAddTrack` handles remote `AudioTrack` (`setEnabled`, volume control, `onRemoteAudioTrack` callback), and `RemoteAudioRouter` configures `AudioManager.MODE_IN_COMMUNICATION` defaulting to Speakerphone (`setCommunicationDevice` on Android 12+, `isSpeakerphoneOn` on API <31) with Earpiece/Bluetooth headset & Mute switching plus clean teardown.
   - `RemoteCameraService` tracks `hasCameraFgs` and `hasMicrophoneFgs` strictly separately and supports explicit owner-armed `ACTION_START_AUDIO_STANDBY` (captures zero audio until `request_audio_view`; downgrades cleanly via `ACTION_DOWNGRADE_TO_AUDIO_STANDBY` on `stop_audio_view`).
   - `startCameraTrack` and `startAudioOnlyTrack` catch `CameraAccessException` / hardware busy errors cleanly, releasing `SurfaceTextureHelper`/`VideoSource`/`CameraVideoCapturer` and freeing FGS state.
3. **Notification Queueing & Diagnostics (`NotificationOutbox.kt`, `DiagnosticLogFormatter.kt`):**
   - Buffered offline notifications (`maxQueued = 50`) flushed in order on `onDataChannelsReady()` with key/window deduplication; redacted diagnostic copy strips Bearer tokens, URL token queries, emails, UIDs, and SDP ICE passwords.

---

## 1. Hardened Component Summary (`v1.0.28` + `v1.0.29`)

1. **MediaProjection Single-`VirtualDisplay` Architecture (`RemoteScreenShareService.kt`, `ProjectionLifecycleManager.kt`):**
   - Corrected the prior `ReusableProjectionCapturer` lifecycle defect where `VirtualDisplay` could be released and recreated repeatedly on the same `MediaProjection` token (which fails on Android 14–16).
   - Now creates strictly **one** `VirtualDisplay` and one `SurfaceTextureHelper` per `MediaProjection` inside `RemoteScreenShareService`, registers `MediaProjection.Callback`, handles `DisplayManager.DisplayListener` / `onCapturedContentResize` via `resize()`, and separates capture ownership from WebRTC track subscription (`attachSubscriber` / `detachSubscriber`).
   - Enforced `clearPersistedArmedPreferences()` vs `resetProjectionLifecycle()` + `reconcileProcessState()` inside `RemoteScreenShareService` & `ProjectionSessionController`, ensuring live Mode B captures are never wiped during pipeline setup or transient `RemoteSessionService.onCreate()` restarts.
   - Added end-to-end `ProjectionSessionController` integration tests (`ProjectionLifecycleTest.kt`) covering Mode A full teardown and Mode B `DETACH_SUBSCRIBER_KEEP_DISPLAY` -> `reconcileProcessState` -> `REUSE_EXISTING_VIRTUAL_DISPLAY` -> `createVirtualDisplayCount == 1` -> explicit stop / revocation -> post-process reset.

2. **WebRTC Negotiation & Track Serialization (`NegotiationController.kt`, `WebRtcPeerManager.kt`, `WebRtcEglProvider.kt`):**
   - Serialized SDP renegotiation with `negotiationLock` (`Coroutine` Mutex / single-thread executor alignment) and explicit `makingOffer` + `polite` Perfect Negotiation glare handling in both Android (`NegotiationController.kt`) and Web (`remote-web/remote.js`).
   - Outgoing SDP `offer`/`answer` messages wait until `setLocalDescription.onSetSuccess()` completes before transmitting over signaling.
   - Generation-scoped ICE candidate queuing prevents stale ICE candidates from previous connections from leaking into a new `PeerConnection` or crashing before `setRemoteDescription` completes.
   - Serialized audio/video track switches (`mediaLock`) ensure switching Camera <-> Screen <-> One-Way Mic never leaks duplicate `AudioRecord`/`AudioSource` instances.

3. **Backend Signaling Security & Session State (`backend/signaling/src/pairingService.js`, `src/server.js`, `src/config.js`, `src/turnCredentials.js`):**
   - Removed the baseline `peerUid === uid` bypass in `canRelay()` so same-account devices must be registered (`!revoked`), role-compatible (`controller <-> managed`), and permitted by child `allowedControllerIds`/`revokedControllerIds`.
   - Enforced registered device + `!revoked` + matching role/platform on WebSocket `auth`.
   - Added stateful `peerSessions` (`sessionId`, `pending -> active -> closed`, `sessionPendingTtlMs`, `sessionMaxDurationMs`), directional `session-request` (`controller -> managed`) and `session-accept`/`session-reject` (`managed -> controller`), and strict active-`sessionId` checks on `offer`/`answer`/`ice-candidate`/`ice-restart`.
   - Updated `/api/ice-config` to report honest `turnConfigured` boolean and `turnMode` (`ephemeral-hmac` | `static` | `stun-only`).

4. **DataChannel File Transfer Integrity (`RemoteProtocol.kt`, `MediaStorageHelper.kt`):**
   - Added `transferId` format check (`^[a-zA-Z0-9._-]{3,64}$`), max 3 concurrent transfers, 512 MiB cap, `bytesReceived == expectedSize == bytesWrittenToSink` verification, SHA-256 checksum verification, backpressure stall timeout (`30s`), writer failure propagation before completion callbacks, and deletion of incomplete/failed `IS_PENDING` `MediaStore` entries.

---

## 2. Automated Verification Observed

| Check / Suite | Command / Runner | Result | Scope Covered |
| :--- | :--- | :--- | :--- |
| **Backend Signaling, Security & Reconnect Suite** | `npm test` (`node --test test/*.test.js`) | **Passed (10/10)** | HMAC TURN, `/api/ice-config` `401`/config, pairing TTL/reuse/429, WS auth timeout/`4403`, cross-UID block, Android & Web relay, revocation kill switch, same-UID registration/revocation/session state machine, fail-closed `restrictAllowedControllers` empty allowlist, same-account disconnect & reconnect recovery |
| **Web Remote Client Syntax** | `node --check ../../remote-web/remote.js` | **Passed** | Clean syntax across WebRTC glare guard, `sessionId` binding, and jittered reconnect |
| **Android JVM Unit Tests** | CI `testSideloadDebugUnitTest`, `testPlayDebugUnitTest` | **Passed** (Run #33 baseline; expanded `SecurityAndPolicyTest` queued for next CI run) | `ProjectionLifecycleTest`, `NegotiationControllerTest`, `FileTransferCoordinatorTest`, `SecurityAndPolicyTest`, `LocalConnectionCodeTest`, `NotificationPrivacyFilterTest`, `RemoteProtocolTest` |

---

## 3. Pending Live Hardware & Carrier Tests (`DEVICE_TEST_MATRIX.md`)

- Physical 2-phone WebRTC media tests (`AUTO_ALL` Wi-Fi, `FORCE_RELAY` cellular NAT with live `coturn` VM, airplane-mode ICE restart, hardware camera/torch switch, Android 14–16 physical background/boot recovery) remain **Pending** physical Android hardware and deployed cloud infrastructure.
