package com.airlink.transfer.remote.model

import com.airlink.transfer.model.SyncedNotification
import com.airlink.transfer.remote.rtc.RemoteProtocol
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.PeerConnection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class RemoteRole(val wireValue: String) {
    MANAGED("managed"),
    CONTROLLER("controller")
}

enum class ScreenCaptureMode(val wireValue: String, val label: String) {
    STANDARD("standard", "Mode A — Standard (Per-Session)"),
    CONTINUOUS("continuous", "Mode B — Continuous (Owner-Enabled)")
}

data class ChildAuthorizationConfig(
    val allowRearCamera: Boolean = true,
    val allowFrontCamera: Boolean = true,
    val allowOneWayMic: Boolean = true,
    val allowScreenSharing: Boolean = true,
    val allowedControllerIds: List<String> = emptyList(),
    val trustedControllerIds: List<String> = emptyList(),
    val restrictToAllowedControllers: Boolean = false,
    val remoteAccessPaused: Boolean = false
)

enum class IceTransportMode(val label: String) {
    AUTO_ALL("Auto (P2P + TURN)"),
    FORCE_RELAY("Force TURN Relay")
}

enum class RemotePhase(val label: String) {
    IDLE("Offline"),
    AUTHENTICATING("Authenticating..."),
    SIGNALING_ONLINE("Online on Signaling"),
    WAKING_DEVICE("Waking Device..."),
    NEGOTIATING_WEBRTC("Negotiating WebRTC..."),
    CONNECTED_P2P("Connected (Direct P2P)"),
    CONNECTED_TURN("Connected (TURN Relay)"),
    RECONNECTING("Reconnecting..."),
    ERROR("Error")
}

enum class DeviceReachabilityState(val label: String) {
    ONLINE("Online"),
    CONNECTING("Connecting..."),
    CONNECTED("Connected"),
    RECONNECTING("Reconnecting..."),
    OFFLINE("Offline"),
    LAST_SEEN("Last seen")
}

data class RemoteDeviceRecord(
    val deviceId: String,
    val deviceName: String,
    val role: String,
    val platform: String,
    val ownerUid: String,
    val isOnline: Boolean = false,
    val lastSeenAtMs: Long = 0L,
    val revoked: Boolean = false,
    val reachabilityState: DeviceReachabilityState = when {
        isOnline -> DeviceReachabilityState.ONLINE
        lastSeenAtMs > 0L -> DeviceReachabilityState.LAST_SEEN
        else -> DeviceReachabilityState.OFFLINE
    },
    val lastHeartbeatAtMs: Long = 0L,
    val presenceEpoch: Long = 0L
)

data class OnlinePeerInfo(
    val deviceId: String,
    val deviceName: String,
    val clientType: String,
    val role: String,
    val lastHeartbeatAtMs: Long = 0L,
    val connectedAtMs: Long = 0L,
    val presenceEpoch: Long = 0L
)

data class RemoteFileSummary(
    val id: String,
    val name: String,
    val size: Long,
    val mimeType: String,
    val dateModifiedSec: Long = 0L
)

data class RemoteAppInfo(
    val appName: String,
    val packageName: String,
    val versionName: String,
    val sizeBytes: Long
)

data class PendingConsentPrompt(
    val fromDeviceId: String,
    val fromClientType: String,
    val requestType: String, // "session", "screen_view", "camera_view"
    val extraDetail: String = ""
)

data class AssistGuidance(
    val xNorm: Float,
    val yNorm: Float,
    val label: String,
    val actionType: String = "", // "open_wifi", "open_app_settings", "open_url", "clipboard"
    val actionValue: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

data class AuditLogEntry(
    val timestampMs: Long,
    val event: String,
    val detail: String
)

data class SyncedCallRecord(
    val id: String,
    val name: String,
    val number: String,
    val type: String, // "INCOMING", "OUTGOING", "MISSED", "REJECTED", "BLOCKED", "VOICEMAIL", "UNKNOWN"
    val durationSeconds: Long,
    val timestamp: Long
)

data class ChildCallState(
    val state: String = "IDLE", // "IDLE", "RINGING", "IN_CALL"
    val number: String = "",
    val name: String = "",
    val updatedAtMs: Long = 0L
)

data class RemoteUiState(
    val isFirebaseConfigured: Boolean = false,
    val isSignedIn: Boolean = false,
    val userEmail: String = "",
    val uid: String = "",
    val localDeviceId: String = "",
    val role: RemoteRole = RemoteRole.MANAGED,
    val signalingUrl: String = "",
    val apiBaseUrl: String = "",
    val remoteAccessAllowed: Boolean = true,
    val phase: RemotePhase = RemotePhase.IDLE,
    val signalingConnected: Boolean = false,
    val selectedReachabilityState: DeviceReachabilityState = DeviceReachabilityState.OFFLINE,
    val connectionStageDetail: String = "",
    val isStandbyActive: Boolean = false,
    val iceTransportMode: IceTransportMode = IceTransportMode.AUTO_ALL,
    val activeIceCandidateType: String = "",
    val connectedPeerId: String = "",
    val selectedDeviceId: String = "",
    val isRemoteScreenActive: Boolean = false,
    val isScreenMirrorArmed: Boolean = false,
    val screenCaptureMode: ScreenCaptureMode = ScreenCaptureMode.STANDARD,
    val isTurnConfigured: Boolean = false,
    val turnMode: String = "stun-only",
    val lastHeartbeatAtMs: Long = 0L,
    val childAuth: ChildAuthorizationConfig = ChildAuthorizationConfig(),
    val childNotificationSyncSupported: Boolean? = null,
    val childNotificationSyncEnabled: Boolean = false,
    val childNotificationListenerConnected: Boolean = false,
    val childCallLogSyncSupported: Boolean? = null,
    val childCallLogGranted: Boolean = false,
    val childCallSyncEnabled: Boolean = false,
    val childAudioStandbyActive: Boolean = false,
    val audioOutputRoute: String = "speaker",
    val isRemoteAudioMuted: Boolean = false,
    val remoteAudioGain: Float = 2.0f,
    val batteryOptimizationIgnored: Boolean? = null,
    val pendingActionMessage: String = "",
    val isRemoteCameraActive: Boolean = false,
    val isRemoteAudioOnlyActive: Boolean = false,
    val isCameraFront: Boolean = false,
    val isCameraAudioEnabled: Boolean = false,
    val isTorchOn: Boolean = false,
    val cameraResolution: String = "720p",
    val activePairingCode: String = "",
    val pairingExpiresAt: String = "",
    val devices: List<RemoteDeviceRecord> = emptyList(),
    val remoteFiles: List<RemoteFileSummary> = emptyList(),
    val remoteApps: List<RemoteAppInfo> = emptyList(),
    val remoteClipboardText: String = "",
    val activeFileCategory: String = "airlink",
    val activeTransfer: RemoteProtocol.TransferProgress? = null,
    val remoteNotifications: List<SyncedNotification> = emptyList(),
    val remoteCalls: List<SyncedCallRecord> = emptyList(),
    val childCallState: ChildCallState = ChildCallState(),
    val pendingConsent: PendingConsentPrompt? = null,
    val assistGuidance: AssistGuidance? = null,
    val auditLogs: List<AuditLogEntry> = emptyList(),
    val statusMessage: String = "",
    val errorMessage: String = ""
)

data class IceConfigBundle(
    val iceServers: List<PeerConnection.IceServer>,
    val ttlSeconds: Int,
    val expiresAt: String,
    val turnConfigured: Boolean = false,
    val turnMode: String = "stun-only"
)

/**
 * Extensible remote command contract.
 * Intentionally omits AccessibilityService touch/gesture injection in Milestone 1.
 */
sealed interface RemoteCommand {
    data object Ping : RemoteCommand
    data class ListFiles(val category: String = "airlink") : RemoteCommand
    data class DownloadFile(val fileId: String) : RemoteCommand
    data class RenameFile(val fileId: String, val newName: String) : RemoteCommand
    data class DeleteFile(val fileId: String) : RemoteCommand
    data class CancelTransfer(val transferId: String) : RemoteCommand
    data object RequestScreenView : RemoteCommand
    data object StopScreenView : RemoteCommand
    data class RequestCameraView(val front: Boolean, val includeAudio: Boolean, val resolution: String) : RemoteCommand
    data object SwitchCamera : RemoteCommand
    data class ToggleTorch(val enabled: Boolean) : RemoteCommand
    data object StopCameraView : RemoteCommand
    data class SendAssistGuidance(val guidance: AssistGuidance) : RemoteCommand
}

suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
    }
    addOnFailureListener { ex ->
        if (cont.isActive) cont.resumeWithException(ex)
    }
    addOnCanceledListener {
        cont.cancel()
    }
}
