package com.airlink.transfer.remote.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.airlink.transfer.BuildConfig
import com.airlink.transfer.MainActivity
import com.airlink.transfer.data.ClipboardHelper
import com.airlink.transfer.data.MediaStorageHelper
import com.airlink.transfer.data.NotificationPrivacyFilter
import com.airlink.transfer.data.NotificationPrivacyPrefs
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.model.SyncedNotification
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.model.AssistGuidance
import com.airlink.transfer.remote.model.IceConfigBundle
import com.airlink.transfer.remote.model.OnlinePeerInfo
import com.airlink.transfer.remote.model.PendingConsentPrompt
import com.airlink.transfer.remote.model.RemoteDeviceRecord
import com.airlink.transfer.remote.model.RemoteDeviceSelector
import com.airlink.transfer.remote.model.RemotePhase
import com.airlink.transfer.remote.model.RemoteRole
import com.airlink.transfer.remote.model.ScreenCaptureMode
import com.airlink.transfer.remote.rtc.CameraTorchHelper
import com.airlink.transfer.remote.rtc.RemoteProtocol
import com.airlink.transfer.remote.rtc.WebRtcEglProvider
import com.airlink.transfer.remote.rtc.WebRtcPeerManager
import com.airlink.transfer.remote.security.AuditLogStore
import com.airlink.transfer.remote.security.ChildAuthorizationPolicy
import com.airlink.transfer.remote.security.ChildAuthorizationStore
import com.airlink.transfer.remote.signaling.SignalingClient
import com.airlink.transfer.service.NotificationSyncService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.util.UUID

class RemoteSessionService : Service(), SignalingClient.Listener, WebRtcPeerManager.Listener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var authRepo: FirebaseAuthRepository
    private lateinit var registryRepo: DeviceRegistryRepository
    private lateinit var privacyPrefs: NotificationPrivacyPrefs
    private lateinit var auditStore: AuditLogStore
    private lateinit var childAuthStore: ChildAuthorizationStore

    private var signalingClient: SignalingClient? = null
    private var rtcManager: WebRtcPeerManager? = null
    private var fileCoordinator: RemoteProtocol.FileTransferCoordinator? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var notifJob: Job? = null
    private var connectionTimeoutJob: Job? = null
    private var iceRestartJob: Job? = null

    private var currentIceConfig: IceConfigBundle? = null
    private var currentRole: RemoteRole = RemoteRole.MANAGED
    private var targetPeerId: String = ""
    @Volatile
    private var activeSignalingSessionId: String = ""
    private var pendingConnectDeviceId: String? = null
    private var isInitiatorRole: Boolean = false
    private var pendingCameraFront: Boolean = false
    private var pendingCameraAudio: Boolean = false
    private var pendingCameraResolution: String = "720p"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        authRepo = FirebaseAuthRepository(applicationContext)
        registryRepo = DeviceRegistryRepository(applicationContext, authRepo)
        privacyPrefs = NotificationPrivacyPrefs(applicationContext)
        auditStore = AuditLogStore(applicationContext)
        childAuthStore = ChildAuthorizationStore(applicationContext)

        // Reconcile stale prefs safely without wiping an already-live Mode B capture in this process.
        RemoteScreenShareService.reconcileProcessState(applicationContext)
        val initialChildAuth = childAuthStore.load()

        ServerState.updateRemote {
            it.copy(
                auditLogs = auditStore.loadAll(),
                childAuth = initialChildAuth,
                remoteAccessAllowed = !initialChildAuth.remoteAccessPaused
            )
        }

        rtcManager = WebRtcPeerManager(applicationContext, this)
        fileCoordinator = RemoteProtocol.FileTransferCoordinator(
            context = applicationContext,
            sendFileText = { rtcManager?.sendFileText(it) == true },
            sendFileBinary = { rtcManager?.sendFileBinary(it) == true },
            bufferedAmount = { rtcManager?.fileChannelBufferedAmount() ?: 0L },
            onProgress = { progress -> ServerState.updateRemote { it.copy(activeTransfer = progress) } },
            onStatus = { msg -> ServerState.updateRemote { it.copy(statusMessage = msg) } },
            onDownloadComplete = { name, bytes ->
                ServerState.recordTransfer(bytes)
                auditStore.record("REMOTE_FILE_RECEIVED", "$name ($bytes bytes)")
                ServerState.updateRemote { it.copy(statusMessage = "Saved $name ($bytes bytes)") }
            }
        )
        remoteEglContext = WebRtcEglProvider.eglContext
        observeLiveNotifications()
        registerNetworkRecovery()
    }

    private fun registerNetworkRecovery() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        connectivityManager = cm
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (ServerState.state.value.remote.isStandbyActive) {
                    signalingClient?.reconnectIfDisconnected()
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    // Validated across all 4 variant merged manifests by CI gate; avoids AGP 8.13.2 Lint bug #336738732 in play flavor.
    @SuppressLint("ForegroundServiceType")
    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("standby_opted_in", false)
                    .apply()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_STANDBY, null -> {
                val notification = buildStandbyNotification("Standby online for remote access")
                try {
                    promoteToForeground(notification)
                } catch (ex: Exception) {
                    val detail = "Android prevented starting background dataSync service: ${ex.message}"
                    auditStore.record("STANDBY_FGS_BLOCKED", detail)
                    showForegroundActionNotification(
                        "Tap to Start AirLink Standby",
                        "Open AirLink directly to resume live standby connection."
                    )
                    ServerState.updateRemote {
                        it.copy(isStandbyActive = false, pendingActionMessage = detail)
                    }
                    stopSelf()
                    return START_NOT_STICKY
                }

                val remotePrefs = getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
                remotePrefs.edit().putBoolean("standby_opted_in", true).apply()
                val savedRole = if (remotePrefs.getString("device_role", null) == RemoteRole.MANAGED.wireValue) {
                    RemoteRole.MANAGED
                } else {
                    ServerState.state.value.remote.role
                }
                val savedWss = remotePrefs.getString("wss_url", null)?.takeIf { it.isNotBlank() }
                    ?: ServerState.state.value.remote.signalingUrl.ifBlank { BuildConfig.REMOTE_SIGNALING_WSS_URL }
                val savedApi = remotePrefs.getString("api_url", null)?.takeIf { it.isNotBlank() }
                    ?: ServerState.state.value.remote.apiBaseUrl.ifBlank { BuildConfig.REMOTE_API_BASE_URL }

                currentRole = savedRole
                ServerState.updateRemote {
                    it.copy(
                        isFirebaseConfigured = authRepo.isFirebaseConfigured(),
                        isSignedIn = authRepo.isSignedIn(),
                        uid = authRepo.currentUid().orEmpty(),
                        userEmail = authRepo.currentEmail().orEmpty(),
                        localDeviceId = authRepo.getOrCreateDeviceId(),
                        role = savedRole,
                        signalingUrl = savedWss,
                        apiBaseUrl = savedApi
                    )
                }
                startSignaling(savedWss, currentRole)
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            super.onTimeout(startId, fgsType)
        }
        val detail = "Android ended background dataSync service after reaching its foreground service time limit (type=$fgsType)."
        auditStore.record("FGS_TIMEOUT", detail)
        showForegroundActionNotification(
            "AirLink Standby Paused by Android",
            "Android time-limited background sync. Tap to reopen AirLink."
        )
        disconnectPeerSession()
        signalingClient?.disconnect()
        ServerState.updateRemote {
            it.copy(
                isStandbyActive = false,
                phase = RemotePhase.IDLE,
                pendingActionMessage = detail
            )
        }
        stopSelf(startId)
    }

    private fun startSignaling(wssUrl: String, role: RemoteRole) {
        if (!authRepo.isSignedIn()) {
            ServerState.updateRemote {
                it.copy(phase = RemotePhase.ERROR, errorMessage = "Sign in to Firebase first.")
            }
            stopSelf()
            return
        }
        if (wssUrl.isBlank()) {
            ServerState.updateRemote {
                it.copy(
                    phase = RemotePhase.ERROR,
                    errorMessage = "Configure Signaling WSS URL in Remote Settings or remote.properties."
                )
            }
            stopSelf()
            return
        }

        ServerState.updateRemote {
            it.copy(
                isStandbyActive = true,
                phase = RemotePhase.AUTHENTICATING,
                errorMessage = "",
                pendingActionMessage = ""
            )
        }

        signalingClient?.disconnect()
        val client = SignalingClient(
            scope = scope,
            tokenProvider = { force -> authRepo.getIdToken(force) },
            deviceId = authRepo.getOrCreateDeviceId(),
            listener = this
        )
        signalingClient = client
        scope.launch {
            val regRes = kotlinx.coroutines.withContext(Dispatchers.IO) {
                registryRepo.registerCurrentDevice(role)
            }
            regRes.onFailure { err ->
                auditStore.record("DEVICE_REGISTER_FAILED", err.message ?: "Firestore device sync failed")
            }
            if (role == RemoteRole.MANAGED) {
                refreshTrustedControllersFromRegistry()
            }
            client.connect(wssUrl, role)
        }
    }

    private suspend fun refreshTrustedControllersFromRegistry() {
        val res = kotlinx.coroutines.withContext(Dispatchers.IO) {
            registryRepo.listAuthorizedControllerIds()
        }
        res.onSuccess { (authorizedIds, revokedIds) ->
            childAuthStore.syncTrustedControllers(authorizedIds, revokedIds)
        }
    }

    private fun acceptAuthorizedSession(fromId: String, fromClient: String, incomingSessionId: String) {
        targetPeerId = fromId
        activeSignalingSessionId = incomingSessionId
        isInitiatorRole = false
        val ice = currentIceConfig
        if (ice != null) {
            rtcManager?.startPeerConnection(
                iceServers = ice.iceServers,
                iceTransportMode = ServerState.state.value.remote.iceTransportMode,
                isInitiator = false,
                polite = true
            )
        }
        signalingClient?.sendJson(JSONObject().apply {
            put("type", "session-accept")
            put("toDeviceId", fromId)
            if (incomingSessionId.isNotBlank()) put("sessionId", incomingSessionId)
        })
        updateStandbyNotification("Live session with $fromId")
        auditStore.record("SESSION_ACCEPTED", "Accepted authorized controller $fromId ($fromClient)")
        ServerState.updateRemote {
            it.copy(
                pendingConsent = null,
                pendingActionMessage = "",
                phase = RemotePhase.NEGOTIATING_WEBRTC,
                connectedPeerId = fromId,
                statusMessage = "Connected to $fromId"
            )
        }
        startSessionTimeoutWatchdog()
    }

    fun initiateRemoteConnection(peerDeviceId: String) {
        val ice = currentIceConfig
        if (ice == null) {
            pendingConnectDeviceId = peerDeviceId
            ServerState.updateRemote {
                it.copy(
                    connectedPeerId = peerDeviceId,
                    errorMessage = "",
                    statusMessage = "Connecting to cloud signaling..."
                )
            }
            return
        }
        pendingConnectDeviceId = null
        targetPeerId = peerDeviceId
        isInitiatorRole = true
        ServerState.updateRemote {
            it.copy(
                phase = RemotePhase.NEGOTIATING_WEBRTC,
                connectedPeerId = peerDeviceId,
                errorMessage = "",
                statusMessage = "Requesting remote session..."
            )
        }

        startSessionTimeoutWatchdog()
        val apiBase = ServerState.state.value.remote.apiBaseUrl.ifBlank { BuildConfig.REMOTE_API_BASE_URL }
        if (apiBase.isNotBlank()) {
            scope.launch(Dispatchers.IO) {
                registryRepo.sendBestEffortWake(apiBase, peerDeviceId)
            }
        }
        signalingClient?.sendJson(JSONObject().apply {
            put("type", "session-request")
            put("toDeviceId", peerDeviceId)
        })
    }

    fun respondToConsent(accepted: Boolean) {
        val prompt = ServerState.state.value.remote.pendingConsent ?: return
        ServerState.updateRemote { it.copy(pendingConsent = null) }

        when (prompt.requestType) {
            "session" -> {
                if (accepted) {
                    val childAuth = childAuthStore.load()
                    val decision = ChildAuthorizationPolicy.evaluateSessionRequest(childAuth, prompt.fromDeviceId)
                    if (!decision.allowed) {
                        signalingClient?.sendJson(JSONObject().apply {
                            put("type", "session-reject")
                            put("toDeviceId", prompt.fromDeviceId)
                            if (activeSignalingSessionId.isNotBlank()) put("sessionId", activeSignalingSessionId)
                            put("reason", decision.reason)
                        })
                        return
                    }
                    childAuthStore.rememberTrustedController(prompt.fromDeviceId)
                    acceptAuthorizedSession(prompt.fromDeviceId, prompt.fromClientType, activeSignalingSessionId)
                } else {
                    auditStore.record("SESSION_DECLINED", "Declined ${prompt.fromDeviceId}")
                    signalingClient?.sendJson(JSONObject().apply {
                        put("type", "session-reject")
                        put("toDeviceId", prompt.fromDeviceId)
                        if (activeSignalingSessionId.isNotBlank()) put("sessionId", activeSignalingSessionId)
                    })
                }
            }
            "screen_view" -> {
                if (accepted && !childAuthStore.load().remoteAccessPaused && childAuthStore.load().allowScreenSharing) {
                    auditStore.record("SCREEN_VIEW_APPROVED", "Controller ${prompt.fromDeviceId}")
                    onScreenShareConsentApproved?.invoke()
                } else {
                    auditStore.record("SCREEN_VIEW_DECLINED", "Controller ${prompt.fromDeviceId}")
                    sendControlJson(JSONObject().apply {
                        put("op", "screen_view_status")
                        put("active", false)
                        put("reason", "Screen viewing declined by device owner.")
                    })
                }
            }
            "camera_view" -> {
                if (accepted) {
                    val hasCamPerm = ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                    val hasMicPerm = ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    val decision = ChildAuthorizationPolicy.evaluateCameraRequest(
                        config = childAuthStore.load(),
                        frontCamera = pendingCameraFront,
                        includeAudio = pendingCameraAudio,
                        hasCameraPermission = hasCamPerm,
                        hasMicPermission = hasMicPerm,
                        isForegroundEligible = isAppInForeground || RemoteCameraService.isRunning
                    )
                    if (!decision.allowed) {
                        reportCameraRejected(decision.reason)
                        return
                    }
                    auditStore.record("CAMERA_VIEW_APPROVED", "Front=$pendingCameraFront Audio=$pendingCameraAudio")
                    val starter = onCameraConsentApproved
                    if (starter != null && isAppInForeground) {
                        starter(pendingCameraFront, pendingCameraAudio, pendingCameraResolution)
                    } else {
                        try {
                            val svcIntent = Intent(applicationContext, RemoteCameraService::class.java).apply {
                                putExtra(RemoteCameraService.EXTRA_FRONT, pendingCameraFront)
                                putExtra(RemoteCameraService.EXTRA_AUDIO, pendingCameraAudio)
                                putExtra(RemoteCameraService.EXTRA_RESOLUTION, pendingCameraResolution)
                            }
                            ContextCompat.startForegroundService(applicationContext, svcIntent)
                        } catch (ex: Exception) {
                            reportCameraRejected("Android blocked camera start (${ex.message}).")
                        }
                    }
                } else {
                    auditStore.record("CAMERA_VIEW_DECLINED", "Controller ${prompt.fromDeviceId}")
                    reportCameraRejected("Camera access declined by device owner.")
                }
            }
        }
    }

    fun sendControlCommand(op: String, extras: Map<String, Any> = emptyMap()) {
        val json = JSONObject().put("op", op)
        extras.forEach { (k, v) -> json.put(k, v) }
        sendControlJson(json)
    }

    fun refreshOnlinePeers() {
        signalingClient?.requestOnlinePeers()
    }

    fun uploadUriRemotely(uri: Uri) {
        val coordinator = fileCoordinator ?: return
        scope.launch(Dispatchers.IO) {
            coordinator.sendUriToPeer(uri, UUID.randomUUID().toString(), "upload")
        }
    }

    fun cancelActiveTransfer() {
        val tid = ServerState.state.value.remote.activeTransfer?.transferId ?: return
        fileCoordinator?.cancelTransfer(tid)
    }

    fun disconnectPeerSession() {
        connectionTimeoutJob?.cancel()
        // Mode A stops on session end; Mode B keeps single VirtualDisplay alive until disabled/revoked/destroyed
        RemoteScreenShareService.stopIfStandardMode(applicationContext)
        stopService(Intent(applicationContext, RemoteCameraService::class.java))
        if (targetPeerId.isNotBlank()) {
            signalingClient?.sendJson(JSONObject().apply {
                put("type", "bye")
                put("toDeviceId", targetPeerId)
                if (activeSignalingSessionId.isNotBlank()) put("sessionId", activeSignalingSessionId)
            })
            auditStore.record("SESSION_ENDED", "Ended session with $targetPeerId")
        }
        rtcManager?.closePeerConnection()
        remoteVideoTrackFlow.value = null
        targetPeerId = ""
        activeSignalingSessionId = ""
        ServerState.updateRemote {
            it.copy(
                phase = if (it.isStandbyActive) RemotePhase.SIGNALING_ONLINE else RemotePhase.IDLE,
                connectedPeerId = "",
                activeIceCandidateType = "",
                isRemoteScreenActive = false,
                isRemoteCameraActive = false,
                isRemoteAudioOnlyActive = false,
                isCameraAudioEnabled = false,
                isTorchOn = false,
                activeTransfer = null,
                assistGuidance = null,
                remoteFiles = emptyList(),
                remoteApps = emptyList(),
                remoteClipboardText = "",
                statusMessage = "Session ended"
            )
        }
        if (ServerState.state.value.remote.isStandbyActive) {
            updateStandbyNotification("Standby online for remote access")
        }
    }

    private fun startSessionTimeoutWatchdog() {
        connectionTimeoutJob?.cancel()
        connectionTimeoutJob = scope.launch {
            delay(25_000L)
            val phase = ServerState.state.value.remote.phase
            if (phase == RemotePhase.NEGOTIATING_WEBRTC || phase == RemotePhase.WAKING_DEVICE) {
                ServerState.updateRemote {
                    it.copy(
                        phase = RemotePhase.ERROR,
                        errorMessage = "Connection timed out (25s). Device may be asleep or blocked without TURN."
                    )
                }
                rtcManager?.closePeerConnection()
            }
        }
    }

    private fun observeLiveNotifications() {
        notifJob?.cancel()
        notifJob = scope.launch {
            NotificationSyncService.liveEvents.collect { notif ->
                val state = ServerState.state.value.remote
                if (state.role == RemoteRole.MANAGED &&
                    (state.phase == RemotePhase.CONNECTED_P2P || state.phase == RemotePhase.CONNECTED_TURN)
                ) {
                    val filtered = NotificationPrivacyFilter.filterForRemote(notif, privacyPrefs.load())
                    if (filtered != null) {
                        sendNotificationPacket(filtered)
                    }
                }
            }
        }
    }

    private fun sendNotificationPacket(notif: SyncedNotification) {
        sendControlJson(JSONObject().apply {
            put("op", "notification")
            put("app", notif.app)
            put("title", notif.title)
            put("text", notif.text)
            put("timestamp", notif.timestamp)
        })
    }

    private fun sendControlJson(json: JSONObject) {
        rtcManager?.sendControlText(json.toString())
    }

    // SignalingClient.Listener callbacks
    override fun onHeartbeat(timestampMs: Long) {
        ServerState.updateRemote { it.copy(lastHeartbeatAtMs = timestampMs) }
    }

    override fun onAuthenticated(iceConfig: IceConfigBundle) {
        currentIceConfig = iceConfig
        ServerState.updateRemote {
            it.copy(
                phase = RemotePhase.SIGNALING_ONLINE,
                isStandbyActive = true,
                isTurnConfigured = iceConfig.turnConfigured,
                turnMode = iceConfig.turnMode,
                errorMessage = "",
                statusMessage = "Online as ${if (currentRole == RemoteRole.MANAGED) "Child Phone" else "Parent Phone"}"
            )
        }
        updateStandbyNotification("Online as ${if (currentRole == RemoteRole.MANAGED) "Child Phone" else "Parent Phone"}")
        scope.launch(Dispatchers.IO) {
            registryRepo.touchLastSeen(currentRole)
            if (currentRole == RemoteRole.MANAGED) {
                refreshTrustedControllersFromRegistry()
            }
        }
        pendingConnectDeviceId?.let { queued ->
            pendingConnectDeviceId = null
            initiateRemoteConnection(queued)
        }
    }

    override fun onOnlinePeers(peers: List<OnlinePeerInfo>) {
        ServerState.updateRemote { state ->
            val filterRole = if (state.role == RemoteRole.CONTROLLER) RemoteRole.MANAGED else null
            val merged = RemoteDeviceSelector.applyOnlinePeers(
                existing = state.devices,
                peers = peers,
                ownerUid = state.uid,
                filterRole = filterRole
            )
            state.copy(devices = merged)
        }
    }

    override fun onSignalingMessage(type: String, payload: JSONObject) {
        val fromId = payload.optString("fromDeviceId")
        val fromClient = payload.optString("fromClientType", "unknown")
        val incomingSessionId = payload.optString("sessionId", "")
        when (type) {
            "session-request" -> {
                if (ServerState.state.value.remote.role == RemoteRole.CONTROLLER) {
                    signalingClient?.sendJson(JSONObject().apply {
                        put("type", "session-reject")
                        put("toDeviceId", fromId)
                        if (incomingSessionId.isNotBlank()) put("sessionId", incomingSessionId)
                    })
                    auditStore.record("SESSION_REJECTED_ROLE", "Controller device ignores incoming session requests")
                    return
                }
                val childAuth = childAuthStore.load()
                val sessionDecision = ChildAuthorizationPolicy.evaluateSessionRequest(
                    config = childAuth,
                    controllerDeviceId = fromId,
                    requireTrustedController = true
                )
                if (sessionDecision.allowed) {
                    acceptAuthorizedSession(fromId, fromClient, incomingSessionId)
                } else if (!sessionDecision.requireForegroundPrompt) {
                    signalingClient?.sendJson(JSONObject().apply {
                        put("type", "session-reject")
                        put("toDeviceId", fromId)
                        if (incomingSessionId.isNotBlank()) put("sessionId", incomingSessionId)
                        put("reason", sessionDecision.reason)
                    })
                    auditStore.record("SESSION_BLOCKED", sessionDecision.reason)
                } else {
                    scope.launch {
                        refreshTrustedControllersFromRegistry()
                        val reevaluated = ChildAuthorizationPolicy.evaluateSessionRequest(
                            config = childAuthStore.load(),
                            controllerDeviceId = fromId,
                            requireTrustedController = true
                        )
                        if (reevaluated.allowed) {
                            acceptAuthorizedSession(fromId, fromClient, incomingSessionId)
                        } else if (!reevaluated.requireForegroundPrompt) {
                            signalingClient?.sendJson(JSONObject().apply {
                                put("type", "session-reject")
                                put("toDeviceId", fromId)
                                if (incomingSessionId.isNotBlank()) put("sessionId", incomingSessionId)
                                put("reason", reevaluated.reason)
                            })
                            auditStore.record("SESSION_BLOCKED", reevaluated.reason)
                        } else {
                            activeSignalingSessionId = incomingSessionId
                            val msg = "Unrecognized device $fromId ($fromClient) requested remote access."
                            auditStore.record("SESSION_PROMPT_UNRECOGNIZED", msg)
                            showForegroundActionNotification("Approve Controller in AirLink", msg)
                            ServerState.updateRemote {
                                it.copy(
                                    pendingActionMessage = msg,
                                    pendingConsent = PendingConsentPrompt(
                                        fromDeviceId = fromId,
                                        fromClientType = fromClient,
                                        requestType = "session",
                                        extraDetail = "Approve this parent/controller device before streaming"
                                    )
                                )
                            }
                        }
                    }
                }
            }
            "session-accept" -> {
                val ice = currentIceConfig ?: return
                targetPeerId = fromId
                activeSignalingSessionId = incomingSessionId
                rtcManager?.startPeerConnection(
                    iceServers = ice.iceServers,
                    iceTransportMode = ServerState.state.value.remote.iceTransportMode,
                    isInitiator = true,
                    polite = false
                )
            }
            "session-reject" -> {
                connectionTimeoutJob?.cancel()
                activeSignalingSessionId = ""
                val reason = payload.optString("reason", "Session declined or disabled on remote device.")
                ServerState.updateRemote {
                    it.copy(
                        phase = RemotePhase.SIGNALING_ONLINE,
                        connectedPeerId = "",
                        errorMessage = reason
                    )
                }
            }
            "offer" -> {
                if (incomingSessionId.isNotBlank() && activeSignalingSessionId.isNotBlank() &&
                    incomingSessionId != activeSignalingSessionId
                ) {
                    return
                }
                if (incomingSessionId.isNotBlank() && activeSignalingSessionId.isBlank()) {
                    activeSignalingSessionId = incomingSessionId
                }
                targetPeerId = fromId
                rtcManager?.handleRemoteOffer(payload.optString("sdp"))
            }
            "answer" -> {
                if (incomingSessionId.isNotBlank() && activeSignalingSessionId.isNotBlank() &&
                    incomingSessionId != activeSignalingSessionId
                ) {
                    return
                }
                rtcManager?.handleRemoteAnswer(payload.optString("sdp"))
            }
            "ice-candidate" -> {
                if (incomingSessionId.isNotBlank() && activeSignalingSessionId.isNotBlank() &&
                    incomingSessionId != activeSignalingSessionId
                ) {
                    return
                }
                val cand = payload.optJSONObject("candidate") ?: return
                rtcManager?.addIceCandidate(
                    cand.optString("sdpMid"),
                    cand.optInt("sdpMLineIndex", 0),
                    cand.optString("candidate")
                )
            }
            "bye" -> disconnectPeerSession()
        }
    }

    override fun onPeerOffline(peerDeviceId: String) {
        if (peerDeviceId == targetPeerId) {
            disconnectPeerSession()
            ServerState.updateRemote { it.copy(errorMessage = "Peer $peerDeviceId went offline.") }
        }
        signalingClient?.requestOnlinePeers()
    }

    override fun onReconnecting(attempt: Int, reason: String) {
        ServerState.updateRemote {
            it.copy(
                phase = RemotePhase.RECONNECTING,
                statusMessage = "Reconnecting signaling (#$attempt): $reason"
            )
        }
    }

    override fun onError(message: String) {
        ServerState.updateRemote { it.copy(errorMessage = message) }
    }

    override fun onDisconnected() {
        ServerState.updateRemote {
            it.copy(isStandbyActive = false, phase = RemotePhase.IDLE)
        }
    }

    // WebRtcPeerManager.Listener callbacks
    override fun onIceCandidateGenerated(candidate: IceCandidate) {
        if (targetPeerId.isBlank()) return
        signalingClient?.sendJson(JSONObject().apply {
            put("type", "ice-candidate")
            put("toDeviceId", targetPeerId)
            if (activeSignalingSessionId.isNotBlank()) put("sessionId", activeSignalingSessionId)
            put("candidate", JSONObject().apply {
                put("sdpMid", candidate.sdpMid)
                put("sdpMLineIndex", candidate.sdpMLineIndex)
                put("candidate", candidate.sdp)
            })
        })
    }

    override fun onLocalDescriptionReady(sdp: SessionDescription) {
        if (targetPeerId.isBlank()) return
        val type = if (sdp.type == SessionDescription.Type.OFFER) "offer" else "answer"
        signalingClient?.sendJson(JSONObject().apply {
            put("type", type)
            put("toDeviceId", targetPeerId)
            if (activeSignalingSessionId.isNotBlank()) put("sessionId", activeSignalingSessionId)
            put("sdp", sdp.description)
        })
    }

    override fun onIceStateChanged(state: PeerConnection.IceConnectionState, selectedPath: String?) {
        when (state) {
            PeerConnection.IceConnectionState.CONNECTED,
            PeerConnection.IceConnectionState.COMPLETED -> {
                connectionTimeoutJob?.cancel()
                iceRestartJob?.cancel()
                val isRelay = selectedPath?.contains("relay", ignoreCase = true) == true
                ServerState.updateRemote {
                    it.copy(
                        phase = if (isRelay) RemotePhase.CONNECTED_TURN else RemotePhase.CONNECTED_P2P,
                        activeIceCandidateType = selectedPath ?: "p2p",
                        errorMessage = "",
                        statusMessage = "Connected (${selectedPath ?: "WebRTC"})"
                    )
                }
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> {
                ServerState.updateRemote {
                    it.copy(phase = RemotePhase.RECONNECTING, statusMessage = "ICE interrupted, attempting recovery...")
                }
                iceRestartJob?.cancel()
                iceRestartJob = scope.launch {
                    delay(4_000L)
                    if (isInitiatorRole && targetPeerId.isNotBlank() &&
                        ServerState.state.value.remote.phase == RemotePhase.RECONNECTING
                    ) {
                        rtcManager?.createOffer(iceRestart = true)
                    }
                }
            }
            PeerConnection.IceConnectionState.FAILED -> {
                iceRestartJob?.cancel()
                ServerState.updateRemote {
                    it.copy(
                        phase = RemotePhase.ERROR,
                        errorMessage = "WebRTC ICE failed. Direct P2P blocked by mobile carrier NAT — add a free TURN relay (Metered/Oracle) in Render or test on Wi-Fi."
                    )
                }
            }
            else -> {}
        }
    }

    override fun onDataChannelsReady() {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val freeBytes = StatFs(Environment.getDataDirectory().path).availableBytes
        sendControlJson(JSONObject().apply {
            put("op", "device_status")
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            put("battery", battery)
            put("freeBytes", freeBytes)
        })
        if (isInitiatorRole || ServerState.state.value.remote.role == RemoteRole.CONTROLLER) {
            sendControlCommand("list_files", mapOf("category" to "airlink"))
        }
    }

    override fun onControlMessage(text: String) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (json.optString("op")) {
            "ping" -> sendControlJson(JSONObject().put("op", "pong").put("ts", json.optLong("ts")))

            // File management
            "list_files" -> {
                val category = json.optString("category", "airlink")
                scope.launch(Dispatchers.IO) {
                    sendControlJson(JSONObject(RemoteProtocol.buildFilesListJson(applicationContext, category)))
                }
            }
            "files_list" -> {
                val files = RemoteProtocol.parseFilesList(json)
                val category = json.optString("category", "airlink")
                ServerState.updateRemote { it.copy(remoteFiles = files, activeFileCategory = category) }
            }
            "download_file" -> {
                val id = json.optString("id")
                val tid = json.optString("transferId", UUID.randomUUID().toString())
                scope.launch(Dispatchers.IO) {
                    fileCoordinator?.sendStoredFileToPeer(id, tid, "download")
                }
            }
            "rename_file" -> {
                val id = json.optString("id")
                val newName = json.optString("newName")
                val cat = json.optString("category", "airlink")
                scope.launch(Dispatchers.IO) {
                    val ok = MediaStorageHelper.renameAirLinkFile(applicationContext, id, newName)
                    sendControlJson(JSONObject().put("op", "file_renamed").put("id", id).put("ok", ok))
                    sendControlJson(JSONObject(RemoteProtocol.buildFilesListJson(applicationContext, cat)))
                }
            }
            "delete_file" -> {
                val id = json.optString("id")
                val cat = json.optString("category", "airlink")
                scope.launch(Dispatchers.IO) {
                    val ok = MediaStorageHelper.deleteAirLinkFile(applicationContext, id)
                    sendControlJson(JSONObject().put("op", "file_deleted").put("id", id).put("ok", ok))
                    sendControlJson(JSONObject(RemoteProtocol.buildFilesListJson(applicationContext, cat)))
                }
            }
            "file_renamed", "file_deleted" -> {
                sendControlCommand("list_files", mapOf("category" to ServerState.state.value.remote.activeFileCategory))
            }

            // Screen viewing (Mode A single-session prompt OR Mode B owner-enabled persistent single VirtualDisplay)
            "request_screen_view" -> {
                val childAuth = childAuthStore.load()
                val screenDecision = ChildAuthorizationPolicy.evaluateScreenShareRequest(
                    config = childAuth,
                    captureReady = RemoteScreenShareService.isCaptureReady()
                )
                if (screenDecision.allowed) {
                    val modeLabel = RemoteScreenShareService.currentMode()?.label ?: "Active"
                    auditStore.record("SCREEN_VIEW_STARTED", "Attached WebRTC to existing single VirtualDisplay ($modeLabel)")
                    val ok = rtcManager?.startScreenShareFromProjection(RemoteScreenShareService.activeProjection) == true
                    if (ok) {
                        sendControlJson(JSONObject().apply {
                            put("op", "screen_view_status")
                            put("active", true)
                            put("mode", RemoteScreenShareService.currentMode()?.wireValue ?: "standard")
                        })
                        ServerState.updateRemote {
                            it.copy(
                                isRemoteScreenActive = true,
                                isScreenMirrorArmed = true,
                                isRemoteCameraActive = false,
                                pendingConsent = null,
                                errorMessage = ""
                            )
                        }
                    } else {
                        sendControlJson(JSONObject().apply {
                            put("op", "screen_view_status")
                            put("active", false)
                            put("reason", "Screen capture session is no longer active; child owner must re-authorize.")
                        })
                    }
                } else if (!screenDecision.requireForegroundPrompt) {
                    auditStore.record("SCREEN_VIEW_DENIED", screenDecision.reason)
                    sendControlJson(JSONObject().apply {
                        put("op", "screen_view_status")
                        put("active", false)
                        put("reason", screenDecision.reason)
                    })
                } else if (isAppInForeground) {
                    auditStore.record("SCREEN_VIEW_PROMPT", "Launching official Android screen-capture consent for $targetPeerId")
                    onScreenShareConsentApproved?.invoke()
                } else {
                    auditStore.record("SCREEN_VIEW_PENDING", screenDecision.reason)
                    showForegroundActionNotification(
                        "Screen Share Requested",
                        "Tap to open AirLink and allow Screen Sharing (Standard or Continuous Mode)."
                    )
                    ServerState.updateRemote {
                        it.copy(
                            pendingConsent = PendingConsentPrompt(targetPeerId, "controller", "screen_view"),
                            pendingActionMessage = screenDecision.reason
                        )
                    }
                    sendControlJson(JSONObject().apply {
                        put("op", "screen_view_status")
                        put("active", false)
                        put("reason", screenDecision.reason)
                    })
                }
            }
            "screen_quality" -> {
                val preset = json.optString("preset", "720p")
                val (maxEdge, fps, bps) = when (preset) {
                    "360p" -> Triple(360, 10, 450_000)
                    "540p" -> Triple(540, 12, 900_000)
                    else -> Triple(720, 15, 1_500_000)
                }
                rtcManager?.updateScreenResolutionOrBitrate(maxEdge, fps, bps)
            }
            "stop_screen_view" -> {
                // Mode A stops service/projection cleanly; Mode B keeps single VirtualDisplay armed!
                rtcManager?.stopScreenShareTrack(endRemoteView = true)
                ServerState.updateRemote { it.copy(isRemoteScreenActive = false) }
                sendControlJson(JSONObject().apply {
                    put("op", "screen_view_status")
                    put("active", false)
                })
            }
            "screen_view_status" -> {
                val active = json.optBoolean("active", false)
                val reason = json.optString("reason", "")
                ServerState.updateRemote {
                    it.copy(
                        isRemoteScreenActive = active,
                        statusMessage = if (reason.isNotBlank()) reason else it.statusMessage
                    )
                }
            }

            // Authorized Remote Camera (explicit owner consent + Android 14-16 while-in-use FGS eligibility)
            "request_camera_view" -> {
                pendingCameraFront = json.optBoolean("front", false)
                pendingCameraAudio = json.optBoolean("includeAudio", false)
                pendingCameraResolution = json.optString("resolution", "720p")

                val childAuth = childAuthStore.load()
                val hasCamPerm = ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                val hasMicPerm = ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                // SYSTEM_ALERT_WINDOW never authorizes background camera/mic FGS on Android 14-16.
                val foregroundEligible = isAppInForeground || RemoteCameraService.isRunning
                val decision = ChildAuthorizationPolicy.evaluateCameraRequest(
                    config = childAuth,
                    frontCamera = pendingCameraFront,
                    includeAudio = pendingCameraAudio,
                    hasCameraPermission = hasCamPerm,
                    hasMicPermission = hasMicPerm,
                    isForegroundEligible = foregroundEligible
                )
                if (!decision.allowed) {
                    auditStore.record("CAMERA_VIEW_DENIED", decision.reason)
                    if (decision.requireForegroundPrompt) {
                        showForegroundActionNotification(
                            "Remote Camera Requested",
                            decision.reason
                        )
                        ServerState.updateRemote {
                            it.copy(
                                pendingActionMessage = decision.reason,
                                pendingConsent = PendingConsentPrompt(
                                    fromDeviceId = targetPeerId,
                                    fromClientType = "controller",
                                    requestType = "camera_view",
                                    extraDetail = if (pendingCameraFront) "Front Camera" else "Rear Camera"
                                )
                            )
                        }
                    }
                    reportCameraRejected(decision.reason)
                    return
                }

                auditStore.record("CAMERA_VIEW_APPROVED", "Started Front=$pendingCameraFront Audio=$pendingCameraAudio")
                val starter = onCameraConsentApproved
                if (starter != null && isAppInForeground) {
                    starter(pendingCameraFront, pendingCameraAudio, pendingCameraResolution)
                } else {
                    try {
                        val svcIntent = Intent(applicationContext, RemoteCameraService::class.java).apply {
                            putExtra(RemoteCameraService.EXTRA_FRONT, pendingCameraFront)
                            putExtra(RemoteCameraService.EXTRA_AUDIO, pendingCameraAudio)
                            putExtra(RemoteCameraService.EXTRA_RESOLUTION, pendingCameraResolution)
                        }
                        ContextCompat.startForegroundService(applicationContext, svcIntent)
                    } catch (ex: Exception) {
                        val msg = "Android restricted background camera FGS launch; open AirLink on child device (${ex.message})."
                        auditStore.record("CAMERA_FGS_BLOCKED", msg)
                        showForegroundActionNotification("Open AirLink to Start Camera", msg)
                        reportCameraRejected(msg)
                    }
                }
            }
            "switch_camera" -> {
                rtcManager?.switchCamera()
            }
            "camera_quality" -> {
                val res = json.optString("resolution", "720p")
                val (w, h, fps, bps) = when (res) {
                    "480p" -> listOf(640, 480, 20, 600_000)
                    else -> listOf(1280, 720, 24, 1_200_000)
                }
                rtcManager?.updateCameraQuality(w, h, fps, bps)
                ServerState.updateRemote { it.copy(cameraResolution = res) }
            }
            "toggle_torch" -> {
                val enable = json.optBoolean("enabled", false)
                val res = CameraTorchHelper.setRearTorch(applicationContext, enable)
                res.onSuccess { active ->
                    ServerState.updateRemote { it.copy(isTorchOn = active) }
                    sendControlJson(JSONObject().apply {
                        put("op", "torch_status")
                        put("enabled", active)
                        put("supported", true)
                    })
                }.onFailure { err ->
                    sendControlJson(JSONObject().apply {
                        put("op", "torch_status")
                        put("enabled", false)
                        put("supported", false)
                        put("error", err.message ?: "Torch unsupported")
                    })
                }
            }
            "stop_camera_view" -> {
                stopService(Intent(applicationContext, RemoteCameraService::class.java))
                rtcManager?.stopCameraTrack()
                ServerState.updateRemote { it.copy(isRemoteCameraActive = false, isCameraAudioEnabled = false, isTorchOn = false) }
            }
            "request_audio_view" -> {
                val childAuth = childAuthStore.load()
                val hasMicPerm = ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                val foregroundEligible = isAppInForeground || RemoteCameraService.isRunning
                val decision = ChildAuthorizationPolicy.evaluateAudioOnlyRequest(
                    config = childAuth,
                    hasMicPermission = hasMicPerm,
                    isForegroundEligible = foregroundEligible
                )
                if (!decision.allowed) {
                    auditStore.record("AUDIO_VIEW_DENIED", decision.reason)
                    if (decision.requireForegroundPrompt) {
                        showForegroundActionNotification("Remote Microphone Requested", decision.reason)
                        ServerState.updateRemote { it.copy(pendingActionMessage = decision.reason) }
                    }
                    reportAudioRejected(decision.reason)
                    return
                }
                try {
                    ContextCompat.startForegroundService(
                        applicationContext,
                        Intent(applicationContext, RemoteCameraService::class.java).apply {
                            action = RemoteCameraService.ACTION_START_AUDIO_ONLY
                        }
                    )
                } catch (ex: Exception) {
                    val msg = "Android restricted background microphone start; open AirLink on child device (${ex.message})."
                    auditStore.record("AUDIO_FGS_BLOCKED", msg)
                    showForegroundActionNotification("Open AirLink to Start Microphone", msg)
                    reportAudioRejected(msg)
                }
            }
            "stop_audio_view" -> {
                stopService(Intent(applicationContext, RemoteCameraService::class.java))
                rtcManager?.stopAudioTrackOnly()
                ServerState.updateRemote { it.copy(isRemoteAudioOnlyActive = false, isCameraAudioEnabled = false) }
                sendControlJson(JSONObject().apply {
                    put("op", "audio_view_status")
                    put("active", false)
                    put("cameraAudio", false)
                })
            }
            "toggle_camera_audio" -> {
                val desired = json.optBoolean("enabled", false)
                if (desired && !childAuthStore.load().allowOneWayMic) {
                    reportAudioRejected("One-way microphone is disabled on the child device.")
                    return
                }
                val ok = rtcManager?.setAudioEnabled(desired) == true
                ServerState.updateRemote { it.copy(isCameraAudioEnabled = desired && ok) }
                sendControlJson(JSONObject().apply {
                    put("op", "audio_view_status")
                    put("active", ServerState.state.value.remote.isRemoteAudioOnlyActive)
                    put("cameraAudio", desired && ok)
                })
            }
            "audio_view_status" -> {
                val active = json.optBoolean("active", false)
                val camAudio = json.optBoolean("cameraAudio", false)
                val reason = json.optString("reason", "")
                ServerState.updateRemote {
                    it.copy(
                        isRemoteAudioOnlyActive = active,
                        isCameraAudioEnabled = camAudio,
                        errorMessage = if (reason.isNotBlank() && !active) reason else it.errorMessage,
                        statusMessage = if (active) "Listening to child microphone (WebRTC)" else it.statusMessage
                    )
                }
            }
            "list_apps" -> {
                scope.launch(Dispatchers.IO) {
                    sendControlJson(JSONObject(RemoteProtocol.buildAppsListJson(applicationContext)))
                }
            }
            "apps_list" -> {
                val apps = RemoteProtocol.parseAppsList(json)
                ServerState.updateRemote { it.copy(remoteApps = apps) }
            }
            "get_clipboard" -> {
                val txt = ClipboardHelper.readClipboardText(applicationContext)
                sendControlJson(JSONObject().put("op", "clipboard_text").put("text", txt))
            }
            "set_clipboard" -> {
                val txt = json.optString("text", "")
                ClipboardHelper.setClipboardText(applicationContext, txt)
                sendControlJson(JSONObject().put("op", "clipboard_text").put("text", txt))
            }
            "clipboard_text" -> {
                val txt = json.optString("text", "")
                ServerState.updateRemote { it.copy(remoteClipboardText = txt) }
            }
            "camera_view_status" -> {
                val active = json.optBoolean("active", false)
                val reason = json.optString("reason", "")
                ServerState.updateRemote {
                    it.copy(
                        isRemoteCameraActive = active,
                        isCameraFront = json.optBoolean("front", it.isCameraFront),
                        isCameraAudioEnabled = json.optBoolean("audio", it.isCameraAudioEnabled),
                        errorMessage = if (reason.isNotBlank() && !active) reason else if (active) "" else it.errorMessage,
                        statusMessage = if (reason.isNotBlank()) reason else it.statusMessage
                    )
                }
            }
            "torch_status" -> {
                val enabled = json.optBoolean("enabled", false)
                val err = json.optString("error", "")
                ServerState.updateRemote {
                    it.copy(
                        isTorchOn = enabled,
                        statusMessage = if (err.isNotBlank()) err else it.statusMessage
                    )
                }
            }

            // Supported Remote Assistance (Visual pointer & user-consented settings/action prompts)
            "assist_pointer" -> {
                val guidance = AssistGuidance(
                    xNorm = json.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f),
                    yNorm = json.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f),
                    label = json.optString("label", "Controller pointed here"),
                    actionType = json.optString("actionType", ""),
                    actionValue = json.optString("actionValue", "")
                )
                ServerState.updateRemote { it.copy(assistGuidance = guidance) }
            }
            "assist_clear" -> {
                ServerState.updateRemote { it.copy(assistGuidance = null) }
            }

            // Notifications
            "notification" -> {
                val notif = SyncedNotification(
                    app = json.optString("app"),
                    title = json.optString("title"),
                    text = json.optString("text"),
                    timestamp = json.optLong("timestamp", System.currentTimeMillis())
                )
                ServerState.updateRemote {
                    it.copy(remoteNotifications = (listOf(notif) + it.remoteNotifications).take(40))
                }
            }
        }
    }

    override fun onFileTextMessage(text: String) {
        fileCoordinator?.onFileText(text)
    }

    override fun onFileBinaryMessage(bytes: ByteArray) {
        fileCoordinator?.onFileBinary(bytes)
    }

    override fun onRemoteVideoTrack(track: VideoTrack?) {
        remoteVideoTrackFlow.value = track
        if (track == null) {
            ServerState.updateRemote { it.copy(isRemoteScreenActive = false, isRemoteCameraActive = false) }
        } else {
            ServerState.updateRemote {
                if (it.isRemoteCameraActive) it else it.copy(isRemoteScreenActive = true)
            }
        }
    }

    override fun onScreenCaptureStopped() {
        ServerState.updateRemote { it.copy(isRemoteScreenActive = false) }
        sendControlJson(JSONObject().apply {
            put("op", "screen_view_status")
            put("active", false)
            put("reason", "Stopped by user on managed device.")
        })
    }

    override fun onCameraSwitched(isFront: Boolean) {
        ServerState.updateRemote { it.copy(isCameraFront = isFront) }
        sendControlJson(JSONObject().apply {
            put("op", "camera_view_status")
            put("active", true)
            put("front", isFront)
        })
    }

    override fun onDestroy() {
        activeInstance = null
        networkCallback?.let { cb -> runCatching { connectivityManager?.unregisterNetworkCallback(cb) } }
        networkCallback = null
        connectionTimeoutJob?.cancel()
        iceRestartJob?.cancel()
        notifJob?.cancel()
        // Keep owner-enabled Mode B (CONTINUOUS) capture independent of temporary signaling restarts;
        // explicit Stop / Revoke / Sign Out / TaskRemoval / system onStop still tear down Mode B.
        RemoteScreenShareService.stopIfStandardMode(applicationContext)
        stopService(Intent(applicationContext, RemoteCameraService::class.java))
        signalingClient?.disconnect()
        fileCoordinator?.closeAll()
        rtcManager?.release()
        remoteEglContext = null
        remoteVideoTrackFlow.value = null
        scope.cancel()
        ServerState.updateRemote {
            it.copy(
                isStandbyActive = false,
                phase = RemotePhase.IDLE,
                connectedPeerId = "",
                isRemoteScreenActive = false,
                isRemoteCameraActive = false,
                isTorchOn = false,
                activeTransfer = null
            )
        }
        super.onDestroy()
    }

    private fun showForegroundActionNotification(title: String, text: String) {
        val channelId = "airlink_remote_wake"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(channelId, "AirLink Remote Requests", NotificationManager.IMPORTANCE_HIGH)
        )
        val openIntent = PendingIntent.getActivity(
            this,
            3030,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            manager.notify(3031, notification)
        }
    }

    private fun buildStandbyNotification(subtitle: String): Notification {
        val channelId = "airlink_remote_session"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                channelId,
                "AirLink Remote Standby",
                NotificationManager.IMPORTANCE_LOW
            )
        )
        val openIntent = PendingIntent.getActivity(
            this,
            3010,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            3011,
            Intent(this, RemoteSessionService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("AirLink Remote Access")
            .setContentText(subtitle)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Disconnect", stopIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateStandbyNotification(subtitle: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            manager.notify(NOTIFICATION_ID, buildStandbyNotification(subtitle))
        }
    }

    companion object {
        const val NOTIFICATION_ID = 3004
        const val ACTION_START_STANDBY = "com.airlink.transfer.REMOTE_START"
        const val ACTION_STOP = "com.airlink.transfer.REMOTE_STOP"

        @Volatile
        var isAppInForeground: Boolean = false
        var activeInstance: RemoteSessionService? = null
        var remoteEglContext: EglBase.Context? = null
        val remoteVideoTrackFlow = MutableStateFlow<VideoTrack?>(null)
        var onScreenShareConsentApproved: (() -> Unit)? = null
        var onCameraConsentApproved: ((Boolean, Boolean, String) -> Unit)? = null

        fun onScreenShareServiceStarted(continuousMode: Boolean) {
            val svc = activeInstance ?: return
            if (!continuousMode) {
                attachMediaProjectionForRemoteView(RemoteScreenShareService.activeProjection ?: return)
            } else {
                ServerState.updateRemote {
                    it.copy(
                        isScreenMirrorArmed = true,
                        screenCaptureMode = ScreenCaptureMode.CONTINUOUS,
                        pendingConsent = null,
                        statusMessage = "Continuous Screen Sharing enabled (1 VirtualDisplay active)."
                    )
                }
            }
        }

        fun attachMediaProjectionForRemoteView(projection: MediaProjection) {
            val ok = activeInstance?.rtcManager?.startScreenShareFromProjection(projection) == true
            if (ok) {
                activeInstance?.sendControlJson(JSONObject().apply {
                    put("op", "screen_view_status")
                    put("active", true)
                    put("mode", RemoteScreenShareService.currentMode()?.wireValue ?: "standard")
                })
                ServerState.updateRemote {
                    it.copy(
                        isRemoteScreenActive = true,
                        isScreenMirrorArmed = true,
                        isRemoteCameraActive = false,
                        pendingConsent = null,
                        errorMessage = ""
                    )
                }
            }
        }

        fun attachMediaProjectionForRemoteView(data: Intent) {
            activeInstance?.rtcManager?.startScreenShareTrack(data)
            activeInstance?.sendControlJson(JSONObject().apply {
                put("op", "screen_view_status")
                put("active", true)
            })
            ServerState.updateRemote { it.copy(isRemoteScreenActive = true, isRemoteCameraActive = false, errorMessage = "") }
        }

        fun stopRemoteScreenShare() {
            activeInstance?.rtcManager?.stopScreenShareTrack(endRemoteView = true)
            ServerState.updateRemote { it.copy(isRemoteScreenActive = false) }
            activeInstance?.sendControlJson(JSONObject().apply {
                put("op", "screen_view_status")
                put("active", false)
            })
        }

        fun attachAudioOnlyForRemoteView() {
            val started = activeInstance?.rtcManager?.startAudioOnlyTrack() == true
            if (started) {
                ServerState.updateRemote {
                    it.copy(isRemoteAudioOnlyActive = true, isCameraAudioEnabled = true, errorMessage = "")
                }
                activeInstance?.sendControlJson(JSONObject().apply {
                    put("op", "audio_view_status")
                    put("active", true)
                    put("cameraAudio", true)
                })
            } else {
                reportAudioRejected("Unable to start microphone on child phone.")
            }
        }

        fun stopRemoteAudioOnly() {
            activeInstance?.rtcManager?.stopAudioTrackOnly()
            ServerState.updateRemote { it.copy(isRemoteAudioOnlyActive = false, isCameraAudioEnabled = false) }
            activeInstance?.sendControlJson(JSONObject().apply {
                put("op", "audio_view_status")
                put("active", false)
                put("cameraAudio", false)
            })
        }

        fun reportAudioRejected(reason: String) {
            ServerState.updateRemote { it.copy(isRemoteAudioOnlyActive = false, errorMessage = reason) }
            activeInstance?.sendControlJson(JSONObject().apply {
                put("op", "audio_view_status")
                put("active", false)
                put("cameraAudio", false)
                put("reason", reason)
            })
        }

        fun attachCameraForRemoteView(front: Boolean, includeAudio: Boolean, resolution: String) {
            val (w, h, fps) = when (resolution) {
                "480p" -> Triple(640, 480, 20)
                else -> Triple(1280, 720, 24)
            }
            val started = activeInstance?.rtcManager?.startCameraTrack(front, w, h, fps, includeAudio) == true
            if (started) {
                ServerState.updateRemote {
                    it.copy(
                        isRemoteCameraActive = true,
                        isRemoteScreenActive = false,
                        isCameraFront = front,
                        isCameraAudioEnabled = includeAudio,
                        cameraResolution = resolution,
                        errorMessage = ""
                    )
                }
                activeInstance?.sendControlJson(JSONObject().apply {
                    put("op", "camera_view_status")
                    put("active", true)
                    put("front", front)
                    put("audio", includeAudio)
                })
            } else {
                reportCameraRejected("Unable to open camera hardware.")
            }
        }

        fun stopRemoteCamera() {
            activeInstance?.rtcManager?.stopCameraTrack()
            ServerState.updateRemote { it.copy(isRemoteCameraActive = false, isTorchOn = false) }
            activeInstance?.sendControlJson(JSONObject().apply {
                put("op", "camera_view_status")
                put("active", false)
            })
        }

        fun reportCameraRejected(reason: String) {
            ServerState.updateRemote { it.copy(isRemoteCameraActive = false, errorMessage = reason) }
            activeInstance?.sendControlJson(JSONObject().apply {
                put("op", "camera_view_status")
                put("active", false)
                put("reason", reason)
            })
        }
    }
}
