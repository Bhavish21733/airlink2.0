package com.airlink.transfer.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.airlink.transfer.BuildConfig
import com.airlink.transfer.billing.BillingManager
import com.airlink.transfer.data.ClipboardHelper
import com.airlink.transfer.data.InstalledAppItem
import com.airlink.transfer.data.MediaStorageHelper
import com.airlink.transfer.data.NotificationPrivacyPrefs
import com.airlink.transfer.data.StoredFileItem
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.model.DeviceReachabilityState
import com.airlink.transfer.remote.model.IceTransportMode
import com.airlink.transfer.remote.model.RemoteDeviceRecord
import com.airlink.transfer.remote.model.RemoteDeviceSelector
import com.airlink.transfer.remote.model.RemotePhase
import com.airlink.transfer.remote.model.RemoteRole
import com.airlink.transfer.remote.model.ScreenCaptureMode
import com.airlink.transfer.remote.security.ChildAuthorizationStore
import com.airlink.transfer.remote.security.DiagnosticLogFormatter
import com.airlink.transfer.remote.security.PermissionPromptPlanner
import com.airlink.transfer.remote.service.CallSyncBridge
import com.airlink.transfer.remote.service.RemoteCameraService
import com.airlink.transfer.remote.service.RemoteScreenShareService
import com.airlink.transfer.remote.service.RemoteSessionService
import com.airlink.transfer.service.CameraStreamHub
import com.airlink.transfer.service.NotificationSyncService
import com.airlink.transfer.update.AppUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BrandBlue = Color(0xFF3B5BDB)
private val BrandIndigo = Color(0xFF4C6EF5)
private val BrandEmerald = Color(0xFF0CA678)

private suspend fun syncManagedDevicesFromCloud(
    registryRepo: DeviceRegistryRepository
): Result<List<RemoteDeviceRecord>> {
    val res = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevicesResult() }
    res.onSuccess { devs ->
        ServerState.updateRemote { state ->
            val merged = RemoteDeviceSelector.mergeAuthorizedDevices(
                existing = state.devices,
                fresh = devs,
                filterRole = RemoteRole.MANAGED
            )
            state.copy(devices = merged)
        }
        RemoteSessionService.activeInstance?.refreshOnlinePeers()
        val currentState = ServerState.state.value.remote
        if (currentState.role == RemoteRole.CONTROLLER) {
            val target = currentState.devices.firstOrNull { it.deviceId == currentState.selectedDeviceId }
                ?: currentState.devices.firstOrNull { !it.revoked && it.role == RemoteRole.MANAGED.wireValue }
            if (target != null) {
                RemoteSessionService.activeInstance?.startObservingSelectedChildTelemetry(
                    target.ownerUid,
                    target.deviceId
                )
            }
        }
    }.onFailure { err ->
        ServerState.updateRemote {
            it.copy(errorMessage = err.message ?: "Unable to sync saved child devices from Firebase.")
        }
    }
    return res
}
private val BrandAmber = Color(0xFFF59F00)
private val SoftBgLight = Color(0xFFF5F7FB)

@Composable
fun AirLinkApp(
    billingManager: BillingManager,
    isDarkMode: Boolean,
    onToggleDarkMode: (Boolean) -> Unit,
    onRequestScreenMirror: () -> Unit,
    onRequestRemoteScreenShare: () -> Unit,
    onArmChildScreenMirror: () -> Unit,
    onRequestMediaPermissions: () -> Unit,
    onRequestCameraMicPermissions: () -> Unit,
    onPickFilesToSend: ((List<Uri>) -> Unit) -> Unit,
    onRequestSinglePermission: (String) -> Unit = { _ -> onRequestCameraMicPermissions() }
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val isRemoteConnected =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN

    val authRepo = remember { FirebaseAuthRepository(context) }
    val registryRepo = remember { DeviceRegistryRepository(context, authRepo) }
    val remotePrefs = remember { context.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE) }

    var selectedTab by remember { mutableIntStateOf(0) } // 0=Device, 1=Connect, 2=Files, 3=My
    var activeControllerTool by remember { mutableIntStateOf(0) }
    var showControllerOverlay by remember { mutableStateOf(false) }
    var permRefreshTick by remember { mutableIntStateOf(0) }

    // Shared modal dialogs
    var showPairingCodeModal by remember { mutableStateOf(false) }
    var showPermissionsModal by remember { mutableStateOf(false) }
    var showReliabilityModal by remember { mutableStateOf(false) }
    var showProModal by remember { mutableStateOf(false) }
    var showAdvancedModal by remember { mutableStateOf(false) }
    var showNotificationsModal by remember { mutableStateOf(false) }
    var showCloudSetupModal by remember { mutableStateOf(false) }
    var showUpdateModal by remember { mutableStateOf(false) }
    var pendingChildPairPrompt by remember { mutableStateOf(false) }
    var pendingChooserTool by remember { mutableStateOf<Pair<Int, String?>?>(null) }

    // Refresh permissions & cloud peers every time the user returns to the app
    val lifecycleOwner = context as? LifecycleOwner
    DisposableEffect(lifecycleOwner, remote.isSignedIn) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permRefreshTick++
                if (remote.isSignedIn && remote.role == RemoteRole.CONTROLLER) {
                    scope.launch { syncManagedDevicesFromCloud(registryRepo) }
                }
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose { lifecycleOwner?.lifecycle?.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        AppUpdateManager.checkForUpdates(silent = true)
        val configured = authRepo.isFirebaseConfigured()
        val signedIn = authRepo.isSignedIn()
        val devId = authRepo.getOrCreateDeviceId()
        val savedWss = remotePrefs.getString("wss_url", null) ?: BuildConfig.REMOTE_SIGNALING_WSS_URL
        val savedApi = remotePrefs.getString("api_url", null) ?: BuildConfig.REMOTE_API_BASE_URL
        val savedRoleWire = remotePrefs.getString("device_role", null)
        val resolvedRole = when (savedRoleWire) {
            RemoteRole.MANAGED.wireValue -> RemoteRole.MANAGED
            RemoteRole.CONTROLLER.wireValue -> RemoteRole.CONTROLLER
            else -> RemoteRole.CONTROLLER
        }
        ServerState.updateRemote {
            it.copy(
                isFirebaseConfigured = configured,
                isSignedIn = signedIn,
                uid = authRepo.currentUid().orEmpty(),
                userEmail = authRepo.currentEmail().orEmpty(),
                localDeviceId = devId,
                role = resolvedRole,
                signalingUrl = savedWss,
                apiBaseUrl = savedApi,
                isScreenMirrorArmed = RemoteScreenShareService.isCaptureReady(),
                screenCaptureMode = RemoteScreenShareService.currentMode() ?: ScreenCaptureMode.STANDARD
            )
        }
        RemoteSessionService.onScreenShareConsentApproved = onRequestRemoteScreenShare
        if (signedIn) {
            val regRes = withContext(Dispatchers.IO) {
                registryRepo.registerCurrentDevice(resolvedRole, explicitRestore = false)
            }
            regRes.onFailure { err ->
                ServerState.updateRemote {
                    it.copy(errorMessage = "Device registration sync failed: ${err.message ?: "Check Firebase & network"}")
                }
            }
            if (resolvedRole == RemoteRole.CONTROLLER) {
                syncManagedDevicesFromCloud(registryRepo)
            }
            if (savedWss.isNotBlank()) {
                runCatching {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_START_STANDBY }
                    )
                }
            }
        }
    }

    LaunchedEffect(remote.isSignedIn, remote.role, remote.isStandbyActive, remote.selectedDeviceId, remote.devices.size) {
        if (remote.isSignedIn && remote.role == RemoteRole.CONTROLLER) {
            val target = remote.devices.firstOrNull { it.deviceId == remote.selectedDeviceId }
                ?: remote.devices.firstOrNull { !it.revoked && it.role == RemoteRole.MANAGED.wireValue }
            if (target != null) {
                RemoteSessionService.activeInstance?.startObservingSelectedChildTelemetry(
                    target.ownerUid,
                    target.deviceId
                )
            }
        }
    }

    // Helper: Connect automatically when a single/selected child is known, or prompt user when multiple exist
    fun connectOrOpenChild(toolIndex: Int, autoActionOp: String? = null) {
        if (isRemoteConnected) {
            autoActionOp?.let { RemoteSessionService.activeInstance?.sendControlCommand(it) }
            activeControllerTool = toolIndex
            showControllerOverlay = true
            return
        }
        when (
            val sel = RemoteDeviceSelector.selectChildForAction(
                devices = remote.devices,
                selectedDeviceId = remote.selectedDeviceId,
                connectedPeerId = remote.connectedPeerId
            )
        ) {
            RemoteDeviceSelector.ChildSelectionResult.NoChildLinked -> {
                pendingChildPairPrompt = true
            }
            is RemoteDeviceSelector.ChildSelectionResult.RequireChooser -> {
                pendingChooserTool = toolIndex to autoActionOp
            }
            is RemoteDeviceSelector.ChildSelectionResult.Selected -> {
                val target = sel.device
                ServerState.updateRemote { it.copy(selectedDeviceId = target.deviceId) }
                if (!remote.isStandbyActive) {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_START_STANDBY }
                    )
                }
                RemoteSessionService.activeInstance?.startObservingSelectedChildTelemetry(target.ownerUid, target.deviceId)
                RemoteSessionService.activeInstance?.initiateRemoteConnection(target.deviceId)
                activeControllerTool = toolIndex
                showControllerOverlay = true
            }
        }
    }

    pendingChooserTool?.let { (toolIdx, _) ->
        val children = remote.devices.filter { !it.revoked && it.role == RemoteRole.MANAGED.wireValue }
        AlertDialog(
            onDismissRequest = { pendingChooserTool = null },
            title = { Text("Select Child Phone") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Multiple Child devices are saved under ${remote.userEmail.ifBlank { "this account" }}. Select which device to control:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    children.forEach { child ->
                        val statusLabel = RemoteDeviceSelector.formatLastSeenLabel(child.lastSeenAtMs, child.isOnline)
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                pendingChooserTool = null
                                ServerState.updateRemote { it.copy(selectedDeviceId = child.deviceId) }
                                if (!remote.isStandbyActive) {
                                    ContextCompat.startForegroundService(
                                        context,
                                        Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_START_STANDBY }
                                    )
                                }
                                RemoteSessionService.activeInstance?.startObservingSelectedChildTelemetry(child.ownerUid, child.deviceId)
                                RemoteSessionService.activeInstance?.initiateRemoteConnection(child.deviceId)
                                activeControllerTool = toolIdx
                                showControllerOverlay = true
                            }
                        ) {
                            Text("${child.deviceName} · $statusLabel", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pendingChooserTool = null }) { Text("Cancel") }
            }
        )
    }

    // Visual Assistance Guidance Prompt
    remote.assistGuidance?.let { guide ->
        AlertDialog(
            onDismissRequest = { ServerState.updateRemote { it.copy(assistGuidance = null) } },
            title = { Text("Remote Guidance") },
            text = { Text(guide.label) },
            confirmButton = {
                when (guide.actionType) {
                    "open_wifi" -> Button(onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }) { Text("Open Wi-Fi") }
                    "open_app_settings" -> Button(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", context.packageName, null)
                            }
                        )
                    }) { Text("App Settings") }
                    "clipboard" -> Button(onClick = {
                        ClipboardHelper.setClipboardText(context, guide.actionValue)
                        Toast.makeText(context, "Copied text", Toast.LENGTH_SHORT).show()
                        ServerState.updateRemote { it.copy(assistGuidance = null) }
                    }) { Text("Copy Text") }
                    else -> Button(onClick = { ServerState.updateRemote { it.copy(assistGuidance = null) } }) { Text("OK") }
                }
            },
            dismissButton = {
                TextButton(onClick = { ServerState.updateRemote { it.copy(assistGuidance = null) } }) { Text("Dismiss") }
            }
        )
    }

    if (pendingChildPairPrompt) {
        AlertDialog(
            onDismissRequest = { pendingChildPairPrompt = false },
            title = { Text("Set Up Child Phone First") },
            text = {
                Text(
                    "1. Install AirLink on your Child phone.\n" +
                        "2. Choose 'Child Phone' on the welcome screen and Sign In with ${remote.userEmail.ifBlank { "the same email" }}.\n" +
                        "3. Allow the 1-time permissions there — then tap Refresh here!"
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                    onClick = {
                        pendingChildPairPrompt = false
                        scope.launch {
                            syncManagedDevicesFromCloud(registryRepo)
                        }
                    }
                ) { Text("Refresh Child Devices") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingChildPairPrompt = false
                    showPairingCodeModal = true
                }) { Text("Enter Cloud Code") }
            }
        )
    }

    // Shared Modal Dialogs (100% Cloud — Zero Port/IP UI!)
    if (showPairingCodeModal) {
        CloudCodeLinkDialog(
            registryRepo = registryRepo,
            onDismiss = { showPairingCodeModal = false }
        )
    }
    if (showPermissionsModal) {
        PermissionsDialog(
            refreshTick = permRefreshTick,
            onRequestCameraMic = onRequestCameraMicPermissions,
            onRequestSinglePermission = onRequestSinglePermission,
            onRequestMedia = onRequestMediaPermissions,
            onArmScreenMirror = onArmChildScreenMirror,
            onDismiss = { showPermissionsModal = false }
        )
    }
    if (showReliabilityModal) {
        ReliabilityDialog(refreshTick = permRefreshTick, onDismiss = { showReliabilityModal = false })
    }
    if (showProModal) {
        SubscriptionDialog(billingManager = billingManager, onDismiss = { showProModal = false })
    }
    if (showAdvancedModal) {
        AdvancedServerDialog(remotePrefs = remotePrefs, onDismiss = { showAdvancedModal = false })
    }
    if (showNotificationsModal) {
        NotificationsViewerDialog(
            isConnectedRemote = isRemoteConnected,
            onDismiss = { showNotificationsModal = false }
        )
    }
    if (showCloudSetupModal) {
        CloudSetupDialog(
            authRepo = authRepo,
            remotePrefs = remotePrefs,
            onDismiss = { showCloudSetupModal = false }
        )
    }
    if (showUpdateModal) {
        UpdateAppDialog(onDismiss = { showUpdateModal = false })
    }

    val containerBg = if (isDarkMode) MaterialTheme.colorScheme.background else SoftBgLight

    // STRICT ROLE SEPARATION:
    // 1. Not Signed In -> Role-choice Welcome + Cloud Login Screen
    // 2. Signed In as Child (MANAGED) -> Dedicated 1-Time Child Permissions Setup & Protected Status Screen
    // 3. Signed In as Parent (CONTROLLER) -> Full Parental Control Dashboard (Zero Port/IP UI)
    if (!remote.isSignedIn) {
        Surface(modifier = Modifier.fillMaxSize(), color = containerBg) {
            AuthOnboardingScreen(
                authRepo = authRepo,
                registryRepo = registryRepo,
                remotePrefs = remotePrefs,
                isDarkMode = isDarkMode,
                onOpenCloudSetup = { showCloudSetupModal = true },
                onOpenUpdate = {
                    AppUpdateManager.checkForUpdates(silent = false)
                    showUpdateModal = true
                }
            )
        }
    } else if (remote.role == RemoteRole.MANAGED) {
        Surface(modifier = Modifier.fillMaxSize(), color = containerBg) {
            ChildProtectedSetupScreen(
                refreshTick = permRefreshTick,
                authRepo = authRepo,
                remotePrefs = remotePrefs,
                isDarkMode = isDarkMode,
                onRequestCameraMic = onRequestCameraMicPermissions,
                onRequestSinglePermission = onRequestSinglePermission,
                onRequestMedia = onRequestMediaPermissions,
                onArmScreenMirror = onArmChildScreenMirror,
                onOpenUpdate = {
                    AppUpdateManager.checkForUpdates(silent = false)
                    showUpdateModal = true
                }
            )
        }
    } else {
        Scaffold(
            containerColor = containerBg,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                NavigationBar(
                    containerColor = if (isDarkMode) MaterialTheme.colorScheme.surface else Color.White,
                    tonalElevation = 4.dp
                ) {
                    val navColors = NavigationBarItemDefaults.colors(
                        selectedIconColor = BrandBlue,
                        selectedTextColor = BrandBlue,
                        indicatorColor = BrandBlue.copy(alpha = 0.12f)
                    )
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = {
                            selectedTab = 0
                            showControllerOverlay = false
                        },
                        icon = { Icon(Icons.Default.PhoneAndroid, contentDescription = "Device") },
                        label = { Text("Device") },
                        colors = navColors
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = {
                            selectedTab = 1
                            showControllerOverlay = false
                        },
                        icon = { Icon(Icons.Default.Devices, contentDescription = "Devices") },
                        label = { Text("Connect") },
                        colors = navColors
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = {
                            selectedTab = 2
                            showControllerOverlay = false
                        },
                        icon = { Icon(Icons.Default.Folder, contentDescription = "Files") },
                        label = { Text("Files") },
                        colors = navColors
                    )
                    NavigationBarItem(
                        selected = selectedTab == 3,
                        onClick = {
                            selectedTab = 3
                            showControllerOverlay = false
                        },
                        icon = { Icon(Icons.Default.Person, contentDescription = "My") },
                        label = { Text("My") },
                        colors = navColors
                    )
                }
            }
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                val showActiveWorkspace = showControllerOverlay &&
                    (isRemoteConnected || remote.phase == RemotePhase.NEGOTIATING_WEBRTC || remote.connectedPeerId.isNotBlank())
                if (showActiveWorkspace) {
                    val connectedChildName = remote.devices
                        .firstOrNull { it.deviceId == remote.connectedPeerId }
                        ?.deviceName
                        ?: "Child Phone"
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(top = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                TextButton(onClick = { showControllerOverlay = false }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                                    Spacer(Modifier.size(4.dp))
                                    Text("Back to Device")
                                }
                                Text(connectedChildName, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        item {
                            DeviceControllerWorkspace(
                                initialTool = activeControllerTool,
                                onPickFilesToSend = onPickFilesToSend
                            )
                        }
                    }
                } else {
                    when (selectedTab) {
                        0 -> ParentDeviceHomeTab(
                            isDarkMode = isDarkMode,
                            onConnectOrOpenTool = { tool, op -> connectOrOpenChild(tool, op) },
                            onOpenPairingCode = { showPairingCodeModal = true },
                            onOpenNotifications = { showNotificationsModal = true },
                            onOpenPro = { showProModal = true },
                            onOpenReliability = { showReliabilityModal = true },
                            onGoToConnectTab = { selectedTab = 1 },
                            onGoToFilesTab = { selectedTab = 2 },
                            onPickFilesToSend = onPickFilesToSend
                        )
                        1 -> ParentConnectTab(
                            registryRepo = registryRepo,
                            onOpenPairingCode = { showPairingCodeModal = true },
                            onConnectChild = { childId ->
                                val childRec = remote.devices.firstOrNull { it.deviceId == childId }
                                ServerState.updateRemote { it.copy(selectedDeviceId = childId) }
                                if (!remote.isStandbyActive) {
                                    ContextCompat.startForegroundService(
                                        context,
                                        Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_START_STANDBY }
                                    )
                                }
                                if (childRec != null) {
                                    RemoteSessionService.activeInstance?.startObservingSelectedChildTelemetry(
                                        childRec.ownerUid,
                                        childRec.deviceId
                                    )
                                }
                                RemoteSessionService.activeInstance?.initiateRemoteConnection(childId)
                                activeControllerTool = 0
                                showControllerOverlay = true
                            }
                        )
                        2 -> LocalFilesAndMediaTab()
                        3 -> ParentProfileTab(
                            authRepo = authRepo,
                            remotePrefs = remotePrefs,
                            isDarkMode = isDarkMode,
                            onToggleDarkMode = onToggleDarkMode,
                            onOpenPro = { showProModal = true },
                            onGoToConnect = { selectedTab = 1 },
                            onOpenReliability = { showReliabilityModal = true },
                            onOpenAdvanced = { showAdvancedModal = true },
                            onOpenUpdate = {
                                AppUpdateManager.checkForUpdates(silent = false)
                                showUpdateModal = true
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AuthOnboardingScreen(
    authRepo: FirebaseAuthRepository,
    registryRepo: DeviceRegistryRepository,
    remotePrefs: android.content.SharedPreferences,
    isDarkMode: Boolean,
    onOpenCloudSetup: () -> Unit,
    onOpenUpdate: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val updateState by AppUpdateManager.state.collectAsState()

    var chosenRole by remember { mutableStateOf(remote.role) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(listOf(Color(0xFF3352D8), BrandIndigo)),
                        shape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 22.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("AirLink Cloud", color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "Remote Camera, Mic & Screen Care over 4G/5G/Wi-Fi",
                        color = Color.White.copy(alpha = 0.88f),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // Step 1: Pick Role Clearly (Parent vs Child)
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Choose This Phone's Role", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    RoleChoiceCard(
                        title = "Parent Phone",
                        subtitle = "Control & view child phone",
                        icon = Icons.Default.Devices,
                        selected = chosenRole == RemoteRole.CONTROLLER,
                        modifier = Modifier.weight(1f),
                        onClick = { chosenRole = RemoteRole.CONTROLLER }
                    )
                    RoleChoiceCard(
                        title = "Child Phone",
                        subtitle = "1-time setup on target phone",
                        icon = Icons.Default.Shield,
                        selected = chosenRole == RemoteRole.MANAGED,
                        modifier = Modifier.weight(1f),
                        onClick = { chosenRole = RemoteRole.MANAGED }
                    )
                }
            }
        }

        // Step 2: Sign In or Create Account
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (chosenRole == RemoteRole.MANAGED) "2. Sign In on Child Phone"
                            else "2. Sign In on Parent Phone",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            "Use the same Email & Password on your Child phone and Parent phone to link them automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it },
                            label = { Text("Email") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("Password (min 6 chars)") },
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                TextButton(onClick = { showPassword = !showPassword }) {
                                    Text(if (showPassword) "Hide" else "Show")
                                }
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (remote.errorMessage.isNotBlank()) {
                            Text(remote.errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }

                        suspend fun completeAuthSuccess(uid: String) {
                            remotePrefs.edit().putString("device_role", chosenRole.wireValue).apply()
                            ServerState.updateRemote {
                                it.copy(
                                    isSignedIn = true,
                                    uid = uid,
                                    userEmail = authRepo.currentEmail().orEmpty(),
                                    role = chosenRole,
                                    errorMessage = ""
                                )
                            }
                            val regRes = withContext(Dispatchers.IO) {
                                registryRepo.registerCurrentDevice(chosenRole, explicitRestore = true)
                            }
                            regRes.onFailure { err ->
                                ServerState.updateRemote {
                                    it.copy(
                                        errorMessage = "Signed in, but cloud device registration failed: ${err.message ?: "Check Firebase setup"}"
                                    )
                                }
                            }
                            if (chosenRole == RemoteRole.CONTROLLER) {
                                syncManagedDevicesFromCloud(registryRepo)
                            }
                            val wss = remote.signalingUrl.ifBlank { BuildConfig.REMOTE_SIGNALING_WSS_URL }
                            if (wss.isNotBlank()) {
                                runCatching {
                                    ContextCompat.startForegroundService(
                                        context,
                                        Intent(context, RemoteSessionService::class.java).apply {
                                            action = RemoteSessionService.ACTION_START_STANDBY
                                        }
                                    )
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                enabled = !isBusy && remote.isFirebaseConfigured && email.isNotBlank() && password.length >= 6,
                                colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    isBusy = true
                                    scope.launch {
                                        authRepo.signIn(email, password).onSuccess { uid ->
                                            completeAuthSuccess(uid)
                                        }.onFailure { err ->
                                            ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Sign in failed") }
                                        }
                                        isBusy = false
                                    }
                                }
                            ) { Text(if (isBusy) "Signing In..." else "Sign In") }

                            OutlinedButton(
                                enabled = !isBusy && remote.isFirebaseConfigured && email.isNotBlank() && password.length >= 6,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    isBusy = true
                                    scope.launch {
                                        authRepo.signUp(email, password).onSuccess { uid ->
                                            completeAuthSuccess(uid)
                                        }.onFailure { err ->
                                            ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Registration failed") }
                                        }
                                        isBusy = false
                                    }
                                }
                            ) { Text("Create Account") }
                        }

                        if (!remote.isFirebaseConfigured) {
                            OutlinedButton(onClick = onOpenCloudSetup, modifier = Modifier.fillMaxWidth()) {
                                Text("Configure Cloud Backend")
                            }
                        }
                    }
                }
            }
        }

        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    MenuRowItem(
                        icon = Icons.Default.Refresh,
                        title = "Check for App Updates",
                        trailingText = if (updateState.updateAvailable) "New!" else "V${BuildConfig.VERSION_NAME}",
                        onClick = onOpenUpdate
                    )
                }
            }
        }
    }
}

@Composable
private fun RoleChoiceCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) BrandBlue else Color.White,
        shadowElevation = 2.dp,
        modifier = modifier.border(
            width = if (selected) 0.dp else 1.dp,
            color = Color(0xFFE5EAF3),
            shape = RoundedCornerShape(16.dp)
        )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (selected) Color.White else BrandBlue,
                modifier = Modifier.size(26.dp)
            )
            Text(
                title,
                fontWeight = FontWeight.Bold,
                color = if (selected) Color.White else Color(0xFF111827),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                subtitle,
                color = if (selected) Color.White.copy(alpha = 0.85f) else Color(0xFF4B5563),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

/**
 * Dedicated Child Phone Screen:
 * Only shows 1-Time Permissions Setup + Protected Standby Status. No parent controls or port/IP UI!
 */
@Composable
private fun ChildProtectedSetupScreen(
    refreshTick: Int,
    authRepo: FirebaseAuthRepository,
    remotePrefs: android.content.SharedPreferences,
    isDarkMode: Boolean,
    onRequestCameraMic: () -> Unit,
    onRequestSinglePermission: (String) -> Unit,
    onRequestMedia: () -> Unit,
    onArmScreenMirror: () -> Unit,
    onOpenUpdate: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val childAuthStore = remember { ChildAuthorizationStore(context) }
    val privacyPrefs = remember { NotificationPrivacyPrefs(context) }
    val registryRepo = remember { DeviceRegistryRepository(context, authRepo) }
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val childAuth = remote.childAuth
    val updateState by AppUpdateManager.state.collectAsState()
    var newControllerIdInput by remember { mutableStateOf("") }
    var privacyConfig by remember(refreshTick) { mutableStateOf(privacyPrefs.load()) }
    val listenerBound by NotificationSyncService.listenerConnected.collectAsState()

    LaunchedEffect(Unit) {
        childAuthStore.save(childAuthStore.load())
    }

    val hasCam = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    val hasMic = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val callSyncSupported = remember { CallSyncBridge.isSupported() }
    val hasCallLog = remember(refreshTick) {
        callSyncSupported && CallSyncBridge.hasPermission(context)
    }
    var callSyncOptedIn by remember(refreshTick) { mutableStateOf(CallSyncBridge.isOptedIn(context)) }
    val hasPostNotif = remember(refreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val hasMedia = remember(refreshTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }
    val hasBattery = remember(refreshTick) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }
    val notifEnabled = remember(refreshTick) { NotificationSyncService.isEnabled(context) }
    val screenArmed = remote.isScreenMirrorArmed && RemoteScreenShareService.isCaptureReady()
    var showOptionalSetup by remember { mutableStateOf(false) }

    val isMicCapturingNow = remote.isRemoteAudioOnlyActive || (remote.isRemoteCameraActive && remote.isCameraAudioEnabled)
    val isParentControllingNow =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(listOf(Color(0xFF0CA678), Color(0xFF087F5B))),
                        shape = RoundedCornerShape(bottomStart = 26.dp, bottomEnd = 26.dp)
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 20.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Child Phone · Protected", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "${Build.MANUFACTURER} ${Build.MODEL}".trim() +
                                    " · ${remote.userEmail}" +
                                    if (remote.localDeviceId.isNotBlank()) " · ID ${remote.localDeviceId.take(10)}" else "",
                                color = Color.White.copy(alpha = 0.88f),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.White.copy(alpha = 0.2f)
                        ) {
                            Text(
                                when {
                                    childAuth.remoteAccessPaused -> "Paused"
                                    isParentControllingNow -> "Parent Live"
                                    remote.phase == RemotePhase.RECONNECTING -> "Reconnecting"
                                    remote.isStandbyActive -> "Online"
                                    else -> "Offline"
                                },
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                    Text(
                        "Manage explicit remote permissions below. On Android 14–16, camera & mic require AirLink in foreground, and Continuous Screen Sharing keeps a visible notification until stopped or rebooted.",
                        color = Color.White.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        if (isMicCapturingNow) {
            item {
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFEE2E2))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Microphone Capture Live", fontWeight = FontWeight.Bold, color = Color(0xFF991B1B))
                                Text(
                                    "Your authorized Parent device is currently listening. Ongoing notification is active.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF7F1D1D)
                                )
                            }
                            OutlinedButton(onClick = {
                                RemoteSessionService.stopRemoteAudioOnly()
                                RemoteSessionService.stopRemoteCamera()
                                context.stopService(Intent(context, RemoteCameraService::class.java))
                            }) {
                                Text("Stop")
                            }
                        }
                    }
                }
            }
        }

        if (remote.errorMessage.isNotBlank()) {
            item {
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    WhiteGroupCard(isDarkMode = isDarkMode) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Cloud Sync Notice", fontWeight = FontWeight.Bold, color = Color(0xFFB91C1C))
                            Text(remote.errorMessage, style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = {
                                scope.launch(Dispatchers.IO) {
                                    val res = registryRepo.registerCurrentDevice(RemoteRole.MANAGED, explicitRestore = false)
                                    ServerState.updateRemote { st ->
                                        st.copy(errorMessage = res.exceptionOrNull()?.message ?: "")
                                    }
                                }
                            }) {
                                Text("Retry Cloud Registration")
                            }
                        }
                    }
                }
            }
        }

        if (remote.pendingConsent != null || remote.pendingActionMessage.isNotBlank()) {
            item {
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    WhiteGroupCard(isDarkMode = isDarkMode) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Pending Parent Action", fontWeight = FontWeight.Bold, color = Color(0xFFB45309))
                            Text(
                                remote.pendingActionMessage.ifBlank {
                                    "Controller ${remote.pendingConsent?.fromDeviceId.orEmpty()} requested ${remote.pendingConsent?.requestType.orEmpty()}."
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (remote.pendingConsent != null) {
                                    Button(
                                        onClick = { RemoteSessionService.activeInstance?.respondToConsent(true) },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0CA678))
                                    ) {
                                        Text("Allow Now")
                                    }
                                    OutlinedButton(onClick = { RemoteSessionService.activeInstance?.respondToConsent(false) }) {
                                        Text("Decline")
                                    }
                                } else {
                                    OutlinedButton(onClick = {
                                        ServerState.updateRemote { it.copy(pendingActionMessage = "") }
                                    }) {
                                        Text("Dismiss")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Core 1-Time Child Permissions Setup (Mic, Notifications, Calls, Battery)
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("1-Time Child Setup & Explicit Opt-In", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)

                        PermissionCheckLine("1. Microphone Permission", hasMic) {
                            onRequestSinglePermission(Manifest.permission.RECORD_AUDIO)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            PermissionCheckLine("2. Ongoing Standby Notifications", hasPostNotif) {
                                onRequestSinglePermission(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                        PermissionCheckLine("3. Battery Exemption (Unrestricted)", hasBattery) {
                            val appDetails = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            )
                            runCatching { context.startActivity(appDetails) }
                                .onFailure {
                                    runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                                }
                        }
                        Text(
                            "Tip: Choose 'While using the app' (not 'Only this time') for Mic so Android remembers it. " +
                                PermissionPromptPlanner.oemBackgroundChecklistNote(Build.MANUFACTURER),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        HorizontalDivider()
                        Text("Background Microphone Standby (Separate Opt-In)", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (remote.childAudioStandbyActive) {
                                "Audio Standby Armed ✓ — A persistent notification stays visible; zero audio is recorded until an authorized Parent taps Listen."
                            } else {
                                "Granting Microphone permission does NOT start Audio Standby automatically. Enable Audio Standby below if you want authorized Parent listening available when AirLink is closed (shows an ongoing notification)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (remote.childAudioStandbyActive) BrandEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!remote.childAudioStandbyActive) {
                                Button(
                                    onClick = {
                                        if (!hasMic) {
                                            onRequestSinglePermission(Manifest.permission.RECORD_AUDIO)
                                        } else {
                                            remotePrefs.edit().putBoolean(RemoteCameraService.PREF_AUDIO_STANDBY_OPTED_IN, true).apply()
                                            ContextCompat.startForegroundService(
                                                context,
                                                Intent(context, RemoteCameraService::class.java).apply {
                                                    action = RemoteCameraService.ACTION_START_AUDIO_STANDBY
                                                }
                                            )
                                        }
                                    },
                                    enabled = childAuth.allowOneWayMic && !childAuth.remoteAccessPaused
                                ) {
                                    Text(if (hasMic) "Enable Audio Standby" else "Allow Mic First")
                                }
                            } else {
                                OutlinedButton(onClick = {
                                    remotePrefs.edit().putBoolean(RemoteCameraService.PREF_AUDIO_STANDBY_OPTED_IN, false).apply()
                                    context.stopService(Intent(context, RemoteCameraService::class.java))
                                    RemoteSessionService.activeInstance?.sendDeviceStatusUpdate()
                                    RemoteSessionService.activeInstance?.syncTelemetryToCloudNow()
                                }) {
                                    Text("Stop Audio Standby")
                                }
                            }
                        }

                        HorizontalDivider()
                        Text("Data Sharing Disclosure & Controls", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Text(
                                "When you opt in below, selected notification details (app, title, message text, timestamp)" +
                                    (if (callSyncSupported) " and/or recent call entries (caller name, number, type, duration, ring state)" else "") +
                                    " are synced to your account's Firebase Firestore device record and encrypted WebRTC link so your authorized Parent device can view them even when AirLink is closed. Disabling a toggle below immediately stops syncing and clears stored telemetry.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }

                        if (NotificationSyncService.isSupported()) {
                            PermissionCheckLine("4. Notification Access (OS)", notifEnabled) {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "Listener Status: " + when {
                                            !notifEnabled -> "Disabled in Android Settings"
                                            listenerBound -> "Connected ✓"
                                            else -> "Disconnected (tap Rebind)"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (notifEnabled && listenerBound) BrandEmerald else BrandAmber,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                if (notifEnabled && !listenerBound) {
                                    TextButton(onClick = {
                                        val ok = NotificationSyncService.requestRebindIfPermitted(context)
                                        Toast.makeText(
                                            context,
                                            if (ok) "Requested Android Notification Listener rebind." else "Enable Notification Access in Android Settings first.",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }) {
                                        Text("Rebind")
                                    }
                                }
                            }
                            MenuSwitchItem(
                                icon = Icons.Default.Notifications,
                                title = "Forward Notifications to Parent (Opt-In)",
                                checked = privacyConfig.syncEnabled,
                                onCheckedChange = { enable ->
                                    privacyPrefs.setSyncEnabled(enable)
                                    privacyConfig = privacyPrefs.load()
                                    RemoteSessionService.activeInstance?.sendDeviceStatusUpdate()
                                    RemoteSessionService.activeInstance?.syncTelemetryToCloudNow()
                                }
                            )
                            MenuSwitchItem(
                                icon = Icons.Default.Shield,
                                title = "Hide Notification Message Body",
                                checked = privacyConfig.hideSensitiveBody,
                                onCheckedChange = { hide ->
                                    privacyPrefs.setHideSensitiveBody(hide)
                                    privacyConfig = privacyPrefs.load()
                                }
                            )
                        } else {
                            Text(
                                "Notification Sync: Excluded from the Sideload APK to prevent Play Protect blocks. Install the Play build on the Child phone for Notification Sync.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (callSyncSupported) {
                            PermissionCheckLine("Phone & Call Logs (Sideload Only)", hasCallLog) {
                                onRequestSinglePermission("AIRLINK_CALL_SYNC")
                            }
                            MenuSwitchItem(
                                icon = Icons.Default.Call,
                                title = "Share Calls Data with Parent (Opt-In)",
                                checked = callSyncOptedIn,
                                onCheckedChange = { enable ->
                                    if (enable && !hasCallLog) {
                                        onRequestSinglePermission("AIRLINK_CALL_SYNC")
                                    }
                                    CallSyncBridge.setOptedIn(context, enable)
                                    callSyncOptedIn = CallSyncBridge.isOptedIn(context)
                                    RemoteSessionService.activeInstance?.sendDeviceStatusUpdate()
                                    RemoteSessionService.activeInstance?.syncTelemetryToCloudNow()
                                }
                            )
                        } else {
                            Text(
                                "Calls Data (Call Log): Excluded from the Google Play build in compliance with Google Play policy.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        HorizontalDivider()
                        TextButton(
                            onClick = { showOptionalSetup = !showOptionalSetup },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (showOptionalSetup) "Hide Optional Tools (Camera / Screen / Files)" else "Optional Tools: Camera, Screen & Files")
                        }
                        if (showOptionalSetup) {
                            PermissionCheckLine("Camera (Rear & Front)", hasCam) {
                                onRequestSinglePermission(Manifest.permission.CAMERA)
                            }
                            PermissionCheckLine("Photos, Videos & Files", hasMedia, onAllow = onRequestMedia)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (!screenArmed) {
                                    OutlinedButton(
                                        onClick = onArmScreenMirror,
                                        enabled = childAuth.allowScreenSharing && !childAuth.remoteAccessPaused
                                    ) {
                                        Text("Enable Continuous Screen Mode")
                                    }
                                } else {
                                    OutlinedButton(onClick = { RemoteScreenShareService.stopAll(context) }) {
                                        Text("Stop Continuous Screen Mode")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Explicit Child Authorization Toggles & Controller Allowlist Card
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Owner Access Controls", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)

                        MenuSwitchItem(
                            icon = Icons.Default.Videocam,
                            title = "Allow Remote Rear Camera",
                            checked = childAuth.allowRearCamera,
                            onCheckedChange = { allow ->
                                childAuthStore.update { it.copy(allowRearCamera = allow) }
                                if (!allow && remote.isRemoteCameraActive && !remote.isCameraFront) {
                                    RemoteSessionService.stopRemoteCamera()
                                    context.stopService(Intent(context, RemoteCameraService::class.java))
                                }
                            }
                        )
                        RowDivider()
                        MenuSwitchItem(
                            icon = Icons.Default.Videocam,
                            title = "Allow Remote Front Camera",
                            checked = childAuth.allowFrontCamera,
                            onCheckedChange = { allow ->
                                childAuthStore.update { it.copy(allowFrontCamera = allow) }
                                if (!allow && remote.isRemoteCameraActive && remote.isCameraFront) {
                                    RemoteSessionService.stopRemoteCamera()
                                    context.stopService(Intent(context, RemoteCameraService::class.java))
                                }
                            }
                        )
                        RowDivider()
                        MenuSwitchItem(
                            icon = Icons.Default.Mic,
                            title = "Allow One-Way Microphone",
                            checked = childAuth.allowOneWayMic,
                            onCheckedChange = { allow ->
                                childAuthStore.update { it.copy(allowOneWayMic = allow) }
                                if (!allow) {
                                    RemoteSessionService.stopRemoteAudioOnly()
                                    context.stopService(Intent(context, RemoteCameraService::class.java))
                                }
                            }
                        )
                        RowDivider()
                        MenuSwitchItem(
                            icon = Icons.Default.Cast,
                            title = "Allow Remote Screen Sharing",
                            checked = childAuth.allowScreenSharing,
                            onCheckedChange = { allow ->
                                childAuthStore.update { it.copy(allowScreenSharing = allow) }
                                if (!allow) {
                                    RemoteScreenShareService.stopAll(context)
                                }
                            }
                        )
                        RowDivider()
                        MenuSwitchItem(
                            icon = Icons.Default.Shield,
                            title = "Restrict to Approved Controllers",
                            checked = childAuth.restrictToAllowedControllers,
                            onCheckedChange = { restrict ->
                                childAuthStore.update { it.copy(restrictToAllowedControllers = restrict) }
                                scope.launch(Dispatchers.IO) { registryRepo.registerCurrentDevice(RemoteRole.MANAGED) }
                            }
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = newControllerIdInput,
                                onValueChange = { newControllerIdInput = it },
                                label = { Text("Controller Device ID") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    val clean = newControllerIdInput.trim()
                                    if (clean.isNotBlank()) {
                                        childAuthStore.toggleAllowedController(clean, true)
                                        newControllerIdInput = ""
                                        scope.launch(Dispatchers.IO) { registryRepo.registerCurrentDevice(RemoteRole.MANAGED) }
                                    }
                                }
                            ) {
                                Text("Add")
                            }
                        }

                        val rememberedParents = (childAuth.allowedControllerIds + childAuth.trustedControllerIds)
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                            .distinct()
                        if (rememberedParents.isNotEmpty()) {
                            Text("Trusted Parent Controllers", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            rememberedParents.forEach { cid ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(cid, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    TextButton(onClick = {
                                        childAuthStore.toggleAllowedController(cid, false)
                                        scope.launch(Dispatchers.IO) {
                                            registryRepo.registerCurrentDevice(RemoteRole.MANAGED)
                                        }
                                    }) {
                                        Text("Revoke", color = Color(0xFFB91C1C))
                                    }
                                }
                            }
                        }

                        HorizontalDivider()
                        Button(
                            onClick = {
                                val nextPaused = !childAuth.remoteAccessPaused
                                childAuthStore.update { it.copy(remoteAccessPaused = nextPaused) }
                                if (nextPaused) {
                                    remotePrefs.edit().putBoolean(RemoteCameraService.PREF_AUDIO_STANDBY_OPTED_IN, false).apply()
                                    RemoteScreenShareService.stopAll(context)
                                    context.stopService(Intent(context, RemoteCameraService::class.java))
                                    RemoteSessionService.activeInstance?.disconnectPeerSession()
                                    RemoteSessionService.activeInstance?.syncTelemetryToCloudNow()
                                } else {
                                    scope.launch(Dispatchers.IO) {
                                        registryRepo.registerCurrentDevice(RemoteRole.MANAGED, explicitRestore = true)
                                    }
                                    RemoteSessionService.activeInstance?.syncTelemetryToCloudNow()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (childAuth.remoteAccessPaused) Color(0xFF0CA678) else Color(0xFFB91C1C)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (childAuth.remoteAccessPaused) "Resume Remote Access" else "Revoke / Pause Remote Access")
                        }
                    }
                }
            }
        }

        // Standby & Maintenance Card
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    MenuSwitchItem(
                        icon = Icons.Default.Shield,
                        title = "Keep Online for Parent Control",
                        checked = remote.isStandbyActive,
                        onCheckedChange = { enable ->
                            val intent = Intent(context, RemoteSessionService::class.java).apply {
                                action = if (enable) RemoteSessionService.ACTION_START_STANDBY else RemoteSessionService.ACTION_STOP
                            }
                            if (enable) ContextCompat.startForegroundService(context, intent) else context.startService(intent)
                        }
                    )
                    RowDivider()
                    MenuRowItem(
                        icon = Icons.Default.Refresh,
                        title = "Check for Updates",
                        trailingText = if (updateState.updateAvailable) "New!" else "V${BuildConfig.VERSION_NAME}",
                        onClick = onOpenUpdate
                    )
                }
            }
        }

        // Sign Out Pill
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isDarkMode) MaterialTheme.colorScheme.surface else Color.White,
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, Color(0xFFE5EAF3), RoundedCornerShape(999.dp))
                        .clickable {
                            RemoteScreenShareService.stopAll(context)
                            context.stopService(Intent(context, RemoteCameraService::class.java))
                            context.startService(Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_STOP })
                            remotePrefs.edit().remove("device_role").apply()
                            authRepo.signOut()
                            ServerState.updateRemote {
                                it.copy(
                                    isSignedIn = false,
                                    uid = "",
                                    userEmail = "",
                                    selectedDeviceId = "",
                                    devices = emptyList(),
                                    isScreenMirrorArmed = false
                                )
                            }
                        }
                ) {
                    Box(modifier = Modifier.padding(vertical = 15.dp), contentAlignment = Alignment.Center) {
                        Text("Sign Out", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ParentDeviceHomeTab(
    isDarkMode: Boolean,
    onConnectOrOpenTool: (Int, String?) -> Unit,
    onOpenPairingCode: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenPro: () -> Unit,
    onOpenReliability: () -> Unit,
    onGoToConnectTab: () -> Unit,
    onGoToFilesTab: () -> Unit,
    onPickFilesToSend: ((List<Uri>) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val isRemoteConnected =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN

    val managedChildren = remember(remote.devices) {
        remote.devices.filter { !it.revoked && it.role == RemoteRole.MANAGED.wireValue }
    }
    val selection = RemoteDeviceSelector.selectChildForAction(
        devices = remote.devices,
        selectedDeviceId = remote.selectedDeviceId,
        connectedPeerId = remote.connectedPeerId
    )
    val selectedChild = (selection as? RemoteDeviceSelector.ChildSelectionResult.Selected)?.device

    val headerTitle = when {
        selectedChild != null -> selectedChild.deviceName
        managedChildren.size > 1 -> "${managedChildren.size} Child Phones Saved"
        else -> "No Child Device Linked"
    }
    val headerStatus = when {
        isRemoteConnected -> "${remote.phase.label} · ${remote.activeIceCandidateType.ifBlank { "WebRTC Live" }}"
        remote.phase == RemotePhase.RECONNECTING -> remote.connectionStageDetail.ifBlank { "Reconnecting to Child Phone..." }
        remote.phase == RemotePhase.WAKING_DEVICE -> remote.connectionStageDetail.ifBlank { "Waking Child Phone via push..." }
        remote.phase == RemotePhase.NEGOTIATING_WEBRTC || remote.phase == RemotePhase.AUTHENTICATING ->
            remote.connectionStageDetail.ifBlank { "Connecting to Child Phone..." }
        selectedChild != null -> RemoteDeviceSelector.formatReachabilityBadge(
            selectedChild.reachabilityState,
            selectedChild.lastSeenAtMs
        ) + " · Tap to Connect"
        managedChildren.size > 1 -> "Tap header to select target Child phone"
        else -> "Sign in as 'Child Phone' on target device"
    }

    var showDevicePicker by remember { mutableStateOf(false) }

    if (showDevicePicker) {
        AlertDialog(
            onDismissRequest = { showDevicePicker = false },
            title = { Text("Child Devices") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isRemoteConnected) {
                        OutlinedButton(
                            onClick = {
                                RemoteSessionService.activeInstance?.disconnectPeerSession()
                                showDevicePicker = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Disconnect ${selectedChild?.deviceName ?: "Child"}") }
                    }
                    managedChildren.forEach { child ->
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                            onClick = {
                                showDevicePicker = false
                                ServerState.updateRemote { it.copy(selectedDeviceId = child.deviceId) }
                                RemoteSessionService.activeInstance?.startObservingSelectedChildTelemetry(child.ownerUid, child.deviceId)
                                RemoteSessionService.activeInstance?.initiateRemoteConnection(child.deviceId)
                                onConnectOrOpenTool(0, null)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "${child.deviceName} · ${RemoteDeviceSelector.formatReachabilityBadge(child.reachabilityState, child.lastSeenAtMs)}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            showDevicePicker = false
                            onOpenPairingCode()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("+ Link Child via 8-Char Cloud Code") }
                }
            },
            confirmButton = { TextButton(onClick = { showDevicePicker = false }) { Text("Close") } }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Curved Royal Blue Header
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(listOf(Color(0xFF3352D8), BrandIndigo)),
                        shape = RoundedCornerShape(bottomStart = 26.dp, bottomEnd = 26.dp)
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showDevicePicker = true }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.PhoneAndroid, contentDescription = null, tint = Color.White)
                            }
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        headerTitle,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Switch Child", tint = Color.White)
                                }
                                Text(
                                    headerStatus,
                                    color = Color.White.copy(alpha = 0.86f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row {
                            IconButton(onClick = onOpenNotifications) {
                                Icon(Icons.Default.Notifications, contentDescription = "Alerts", tint = Color.White)
                            }
                            IconButton(onClick = onOpenPairingCode) {
                                Icon(Icons.Default.Add, contentDescription = "Link Child Code", tint = Color.White)
                            }
                        }
                    }

                    // Primary Connect / Open Workspace Pill
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color.White.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (managedChildren.isNotEmpty()) {
                                    onConnectOrOpenTool(0, null)
                                } else {
                                    onGoToConnectTab()
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when {
                                        isRemoteConnected -> "Live Cloud Link Active · Open Remote Tools"
                                        selectedChild != null -> "Connect to ${selectedChild.deviceName}"
                                        managedChildren.size > 1 -> "Choose Child Phone (${managedChildren.size})"
                                        else -> "Link Your Child Phone by Email"
                                    },
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = when {
                                        isRemoteConnected -> "Camera, Screen Mirror, One-Way Audio & Files Ready"
                                        selectedChild != null -> "1-tap remote control over 4G/5G/Wi-Fi"
                                        managedChildren.size > 1 -> "Select which child device to open remotely"
                                        else -> "Open Child Phone & Sign In with ${remote.userEmail}"
                                    },
                                    color = Color.White.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Color.White)
                        }
                    }
                }
            }
        }

        // 3 Hero Pastel Cards: One-Way Mic, Notifications, Calls Data
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp, horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        HeroActionButton(
                            label = "One-Way\nMic",
                            icon = Icons.Default.Mic,
                            bg = Color(0xFFD0EBFF),
                            tint = Color(0xFF1C7ED6),
                            badge = when {
                                remote.isRemoteAudioOnlyActive -> "ON"
                                remote.childAudioStandbyActive -> "READY"
                                else -> null
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            val op = if (isRemoteConnected) {
                                if (remote.isRemoteAudioOnlyActive) "stop_audio_view" else "request_audio_view"
                            } else null
                            onConnectOrOpenTool(0, op)
                        }
                        HeroActionButton(
                            label = "Child\nAlerts",
                            icon = Icons.Default.Notifications,
                            bg = Color(0xFFD3F9D8),
                            tint = Color(0xFF0CA678),
                            badge = if (remote.remoteNotifications.isNotEmpty()) "${remote.remoteNotifications.size}" else null,
                            modifier = Modifier.weight(1f)
                        ) {
                            onConnectOrOpenTool(1, null)
                        }
                        HeroActionButton(
                            label = "Calls\nData",
                            icon = Icons.Default.Call,
                            bg = Color(0xFFFFF3BF),
                            tint = Color(0xFFF08C00),
                            badge = when {
                                remote.childCallState.state == "RINGING" -> "RING"
                                remote.childCallState.state == "IN_CALL" -> "CALL"
                                remote.remoteCalls.isNotEmpty() -> "${remote.remoteCalls.size}"
                                else -> null
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            onConnectOrOpenTool(2, if (isRemoteConnected) "request_calls_log" else null)
                        }
                    }
                }
            }
        }

        // Cloud Status Card
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onGoToConnectTab)
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Child Connection Status", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                            Text(
                                when {
                                    remote.errorMessage.isNotBlank() -> remote.errorMessage
                                    isRemoteConnected -> "Connected to ${selectedChild?.deviceName ?: "Child"}"
                                    remote.phase == RemotePhase.WAKING_DEVICE ||
                                        remote.phase == RemotePhase.NEGOTIATING_WEBRTC ||
                                        remote.phase == RemotePhase.RECONNECTING ->
                                        remote.connectionStageDetail.ifBlank { remote.phase.label }
                                    selectedChild != null -> "${selectedChild.deviceName} · ${RemoteDeviceSelector.formatReachabilityBadge(selectedChild.reachabilityState, selectedChild.lastSeenAtMs)}"
                                    else -> "Child phones linked: ${managedChildren.size}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (remote.errorMessage.isNotBlank()) Color(0xFFB91C1C) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (isRemoteConnected || selectedChild?.isOnline == true) BrandEmerald else BrandAmber)
                        )
                    }
                }
            }
        }

        // Section 1: Secondary Remote Tools (On Hold / Optional)
        item {
            SectionMenuBlock(title = "Other Remote Tools", isDarkMode = isDarkMode) {
                MenuRowItem(Icons.Default.Videocam, "Remote Camera") {
                    onConnectOrOpenTool(3, null)
                }
                RowDivider()
                MenuRowItem(Icons.Default.Cast, "Screen Mirroring (On Hold)") {
                    onConnectOrOpenTool(4, null)
                }
                RowDivider()
                MenuRowItem(Icons.Default.Upload, "Send Files to Child Phone") {
                    if (isRemoteConnected) {
                        onPickFilesToSend { uris -> uris.forEach { RemoteSessionService.activeInstance?.uploadUriRemotely(it) } }
                    } else {
                        onConnectOrOpenTool(5, null)
                    }
                }
                RowDivider()
                MenuRowItem(Icons.Default.Folder, "Browse Child Files & Photos") {
                    if (isRemoteConnected) onConnectOrOpenTool(5, null) else onGoToFilesTab()
                }
                RowDivider()
                MenuRowItem(Icons.Default.Apps, "Child Installed Apps & Clipboard") {
                    onConnectOrOpenTool(6, null)
                }
            }
        }

        // Section 2: Safety & Support
        item {
            SectionMenuBlock(title = "Monitoring & Support", isDarkMode = isDarkMode) {
                MenuRowItem(
                    icon = Icons.Default.Notifications,
                    title = "Child Notification Sync",
                    trailingText = "${remote.remoteNotifications.size}",
                    onClick = { onConnectOrOpenTool(1, null) }
                )
                RowDivider()
                MenuRowItem(
                    icon = Icons.Default.Call,
                    title = "Child Calls Data",
                    trailingText = "${remote.remoteCalls.size}",
                    onClick = { onConnectOrOpenTool(2, if (isRemoteConnected) "request_calls_log" else null) }
                )
                RowDivider()
                MenuRowItem(Icons.Default.BatteryChargingFull, "Connection Reliability", onClick = onOpenReliability)
                RowDivider()
                MenuRowItem(Icons.Default.Star, "AirLink Pro Features", isPro = true, onClick = onOpenPro)
            }
        }
    }
}

@Composable
private fun ParentConnectTab(
    registryRepo: DeviceRegistryRepository,
    onOpenPairingCode: () -> Unit,
    onConnectChild: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val managedChildren = remember(remote.devices) {
        remote.devices.filter { it.role == RemoteRole.MANAGED.wireValue }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(listOf(Color(0xFF3352D8), BrandIndigo)),
                        shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Child Devices",
                            color = Color.White,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Cloud Email Linking (${remote.userEmail})",
                            color = Color.White.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Surface(
                        onClick = onOpenPairingCode,
                        shape = RoundedCornerShape(999.dp),
                        color = Color.White,
                        shadowElevation = 2.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, tint = BrandBlue, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Link Code", color = BrandBlue, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("My Child Phones (${managedChildren.size})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                            IconButton(onClick = {
                                scope.launch { syncManagedDevicesFromCloud(registryRepo) }
                            }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                        }

                        if (remote.errorMessage.isNotBlank()) {
                            Text(remote.errorMessage, style = MaterialTheme.typography.bodySmall, color = Color(0xFFB91C1C))
                        }

                        if (managedChildren.isEmpty()) {
                            Text(
                                "No Child Phone registered under ${remote.userEmail} yet.\n" +
                                    "On the target device, open AirLink -> select 'Child Phone' -> Sign In with ${remote.userEmail}, then tap Refresh above.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            managedChildren.forEach { dev ->
                                val isCurrent = (remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN) &&
                                    remote.connectedPeerId == dev.deviceId
                                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(dev.deviceName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                when {
                                                    isCurrent -> "Connected Live"
                                                    else -> RemoteDeviceSelector.formatReachabilityBadge(dev.reachabilityState, dev.lastSeenAtMs)
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (isCurrent || dev.reachabilityState == DeviceReachabilityState.ONLINE ||
                                                    dev.reachabilityState == DeviceReachabilityState.CONNECTED
                                                ) BrandEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Button(
                                            colors = ButtonDefaults.buttonColors(containerColor = if (isCurrent) BrandEmerald else BrandBlue),
                                            onClick = { onConnectChild(dev.deviceId) }
                                        ) { Text(if (isCurrent) "Open" else "Connect", maxLines = 1, softWrap = false) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalFilesAndMediaTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var category by remember { mutableStateOf("airlink") }
    var files by remember { mutableStateOf<List<StoredFileItem>>(emptyList()) }
    var apps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var renameItem by remember { mutableStateOf<StoredFileItem?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var deleteItem by remember { mutableStateOf<StoredFileItem?>(null) }

    fun reload() {
        scope.launch {
            if (category == "apps") {
                apps = withContext(Dispatchers.IO) { MediaStorageHelper.listInstalledApps(context) }
            } else {
                files = withContext(Dispatchers.IO) { MediaStorageHelper.listByCategory(context, category) }
            }
        }
    }

    LaunchedEffect(category) { reload() }

    renameItem?.let { item ->
        AlertDialog(
            onDismissRequest = { renameItem = null },
            title = { Text("Rename File") },
            text = { OutlinedTextField(value = renameInput, onValueChange = { renameInput = it }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    scope.launch(Dispatchers.IO) {
                        MediaStorageHelper.renameAirLinkFile(context, item.id, renameInput)
                        withContext(Dispatchers.Main) { renameItem = null; reload() }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameItem = null }) { Text("Cancel") } }
        )
    }

    deleteItem?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteItem = null },
            title = { Text("Delete File?") },
            text = { Text("Remove '${item.name}' from Downloads/AirLink?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            MediaStorageHelper.deleteAirLinkFile(context, item.id)
                            withContext(Dispatchers.Main) { deleteItem = null; reload() }
                        }
                    }
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteItem = null }) { Text("Cancel") } }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(listOf(Color(0xFF3352D8), BrandIndigo)),
                        shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Saved Downloads", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    IconButton(onClick = { reload() }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = Color.White) }
                }
            }
        }
        item {
            val cats = listOf("airlink" to "AirLink", "images" to "Photos", "videos" to "Videos", "audio" to "Music", "apps" to "Apps")
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(cats) { (key, label) ->
                    if (category == key) {
                        Button(colors = ButtonDefaults.buttonColors(containerColor = BrandBlue), onClick = {}) { Text(label) }
                    } else {
                        OutlinedButton(onClick = { category = key }) { Text(label) }
                    }
                }
            }
        }
        if (category == "apps") {
            items(apps) { app ->
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    WhiteGroupCard {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("${app.appName} (v${app.versionName})", fontWeight = FontWeight.SemiBold)
                            Text("${app.packageName} · ${formatHumanBytes(app.apkSizeBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        } else if (files.isEmpty()) {
            item {
                Text("No items in this category yet.", modifier = Modifier.padding(horizontal = 18.dp), style = MaterialTheme.typography.bodySmall)
            }
        } else {
            items(files) { item ->
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    WhiteGroupCard {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { openStoredFile(context, item) }.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, fontWeight = FontWeight.Medium)
                                Text(formatHumanBytes(item.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (category == "airlink") {
                                Row {
                                    IconButton(onClick = { renameItem = item; renameInput = item.name }) {
                                        Icon(Icons.Default.Edit, contentDescription = "Rename")
                                    }
                                    IconButton(onClick = { deleteItem = item }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ParentProfileTab(
    authRepo: FirebaseAuthRepository,
    remotePrefs: android.content.SharedPreferences,
    isDarkMode: Boolean,
    onToggleDarkMode: (Boolean) -> Unit,
    onOpenPro: () -> Unit,
    onGoToConnect: () -> Unit,
    onOpenReliability: () -> Unit,
    onOpenAdvanced: () -> Unit,
    onOpenUpdate: () -> Unit
) {
    val context = LocalContext.current
    val uiState by ServerState.state.collectAsState()
    val updateState by AppUpdateManager.state.collectAsState()
    val remote = uiState.remote
    var showAbout by remember { mutableStateOf(false) }

    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            title = { Text("About AirLink") },
            text = {
                Text("AirLink ${BuildConfig.VERSION_NAME} (${BuildConfig.DISTRIBUTION_FLAVOR} · API 36)\nCloud Remote Management over Encrypted WebRTC.")
            },
            confirmButton = { TextButton(onClick = { showAbout = false }) { Text("OK") } }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            if (isDarkMode) listOf(Color(0xFF1F2A48), Color(0xFF0B1120))
                            else listOf(Color(0xFFDCE2FA), SoftBgLight)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 20.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFC7D2FE)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Person, contentDescription = null, tint = Color.White, modifier = Modifier.size(32.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = remote.userEmail.substringBefore("@").ifBlank { "Parent Account" },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${remote.userEmail} · Parent Mode",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    MenuRowItem(
                        icon = Icons.Default.Star,
                        title = if (uiState.isPro) "AirLink Pro Active" else "AirLink Pro / Trial",
                        trailingText = if (uiState.isPro) "Active" else "Subscription",
                        isPro = !uiState.isPro,
                        onClick = onOpenPro
                    )
                    RowDivider()
                    MenuRowItem(
                        icon = Icons.Default.Devices,
                        title = "Linked Child Devices",
                        trailingText = "${remote.devices.count { it.role == RemoteRole.MANAGED.wireValue }}",
                        onClick = onGoToConnect
                    )
                    RowDivider()
                    MenuRowItem(Icons.Default.BatteryChargingFull, "Connection Reliability", onClick = onOpenReliability)
                }
            }
        }

        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    MenuRowItem(Icons.Default.Refresh, "Clear Cache") {
                        CameraStreamHub.clearFrames()
                        Toast.makeText(context, "Temporary cache cleared", Toast.LENGTH_SHORT).show()
                    }
                    RowDivider()
                    MenuSwitchItem(
                        icon = Icons.Default.Settings,
                        title = "Dark Appearance",
                        checked = isDarkMode,
                        onCheckedChange = onToggleDarkMode
                    )
                    RowDivider()
                    MenuRowItem(Icons.Default.Email, "Cloud Server & Diagnostics", onClick = onOpenAdvanced)
                    RowDivider()
                    MenuRowItem(
                        icon = Icons.Default.Refresh,
                        title = "Check for Updates",
                        trailingText = if (updateState.updateAvailable) "New!" else "V${BuildConfig.VERSION_NAME}",
                        onClick = onOpenUpdate
                    )
                    RowDivider()
                    MenuRowItem(Icons.Default.Info, "About AirLink", trailingText = "V${BuildConfig.VERSION_NAME}", onClick = { showAbout = true })
                }
            }
        }

        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isDarkMode) MaterialTheme.colorScheme.surface else Color.White,
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, Color(0xFFE5EAF3), RoundedCornerShape(999.dp))
                        .clickable {
                            context.startService(Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_STOP })
                            remotePrefs.edit().remove("device_role").apply()
                            authRepo.signOut()
                            ServerState.updateRemote {
                                it.copy(
                                    isSignedIn = false,
                                    uid = "",
                                    userEmail = "",
                                    selectedDeviceId = "",
                                    devices = emptyList(),
                                    activePairingCode = ""
                                )
                            }
                            Toast.makeText(context, "Signed out", Toast.LENGTH_SHORT).show()
                        }
                ) {
                    Box(modifier = Modifier.padding(vertical = 15.dp), contentAlignment = Alignment.Center) {
                        Text("Sign Out", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun WhiteGroupCard(
    isDarkMode: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isDarkMode) MaterialTheme.colorScheme.surface else Color.White
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        content = content
    )
}

@Composable
private fun SectionMenuBlock(
    title: String,
    isDarkMode: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(15.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(BrandBlue)
            )
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
        }
        WhiteGroupCard(isDarkMode = isDarkMode, content = content)
    }
}

@Composable
private fun HeroActionButton(
    label: String,
    icon: ImageVector,
    bg: Color,
    tint: Color,
    badge: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(bg),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(28.dp))
            }
            if (badge != null) {
                Surface(shape = RoundedCornerShape(999.dp), color = Color(0xFFFA5252)) {
                    Text(
                        badge,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            lineHeight = MaterialTheme.typography.bodySmall.lineHeight
        )
    }
}

@Composable
private fun MenuRowItem(
    icon: ImageVector,
    title: String,
    trailingText: String = "",
    isPro: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (isPro) {
                Text("PRO", color = Color(0xFF7950F2), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
            } else if (trailingText.isNotBlank()) {
                Text(trailingText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Color(0xFF9CA3AF), modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun MenuSwitchItem(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun CloudCodeLinkDialog(
    registryRepo: DeviceRegistryRepository,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    var codeInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Link Child by Cloud Code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Phones signed in with the same email link automatically. If linking another email's Child phone, enter its 8-character Cloud Pairing Code below:",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = codeInput,
                    onValueChange = { codeInput = it.uppercase().take(12) },
                    label = { Text("8-Character Cloud Code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = codeInput.trim().length >= 6,
                colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                onClick = {
                    scope.launch {
                        val res = registryRepo.claimPairingCode(remote.apiBaseUrl, codeInput.trim())
                        res.onSuccess { name ->
                            val devs = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevices() }
                                .filter { it.role == RemoteRole.MANAGED.wireValue }
                            ServerState.updateRemote { it.copy(devices = devs, statusMessage = "Linked $name") }
                            RemoteSessionService.activeInstance?.refreshOnlinePeers()
                            Toast.makeText(context, "Linked $name!", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }.onFailure { err ->
                            Toast.makeText(context, err.message ?: "Code failed", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            ) { Text("Link Child") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun UpdateAppDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val st by AppUpdateManager.state.collectAsState()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AirLink App Updates") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Current version: V${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodySmall)
                if (st.isChecking) {
                    Text("Checking latest GitHub release...", style = MaterialTheme.typography.bodyMedium)
                } else if (st.isDownloading) {
                    Text("Downloading update: ${st.downloadProgress}%", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                } else if (st.updateAvailable) {
                    Text("New version available: ${st.latestVersionName}", color = BrandBlue, fontWeight = FontWeight.Bold)
                    if (st.releaseNotes.isNotBlank()) {
                        Text(st.releaseNotes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (st.statusMessage.isNotBlank()) {
                    Text(st.statusMessage, style = MaterialTheme.typography.bodyMedium)
                }
                if (st.errorMessage.isNotBlank()) {
                    Text(st.errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (st.updateAvailable && !st.isDownloading) {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                    onClick = { AppUpdateManager.downloadAndInstall(context) }
                ) { Text("Download & Install") }
            } else if (!st.isChecking && !st.isDownloading) {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                    onClick = { AppUpdateManager.checkForUpdates(silent = false) }
                ) { Text("Check Again") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun CloudSetupDialog(
    authRepo: FirebaseAuthRepository,
    remotePrefs: android.content.SharedPreferences,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val firebasePrefs = remember { context.getSharedPreferences("airlink_firebase_runtime", Context.MODE_PRIVATE) }

    var serverUrl by remember {
        mutableStateOf(
            remote.apiBaseUrl.ifBlank { BuildConfig.REMOTE_API_BASE_URL }
                .ifBlank { "https://airlink-signaling.onrender.com" }
        )
    }
    var projectId by remember { mutableStateOf(firebasePrefs.getString("project_id", "") ?: BuildConfig.FIREBASE_PROJECT_ID) }
    var appId by remember { mutableStateOf(firebasePrefs.getString("app_id", "") ?: BuildConfig.FIREBASE_APP_ID) }
    var apiKey by remember { mutableStateOf(firebasePrefs.getString("api_key", "") ?: BuildConfig.FIREBASE_WEB_API_KEY) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cloud Backend Config") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Override the pre-configured Render URL or Firebase Spark config if hosting your own server.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(value = serverUrl, onValueChange = { serverUrl = it }, label = { Text("Render Backend URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = projectId, onValueChange = { projectId = it }, label = { Text("Firebase Project ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = appId, onValueChange = { appId = it }, label = { Text("Firebase Android App ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("Firebase API Key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(
                colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                onClick = {
                    val cleanBase = serverUrl.trim().trimEnd('/')
                        .replaceFirst("wss://", "https://")
                        .replaceFirst("ws://", "http://")
                        .removeSuffix("/ws")
                    val wss = cleanBase
                        .replaceFirst("https://", "wss://")
                        .replaceFirst("http://", "ws://") + "/ws"

                    remotePrefs.edit()
                        .putString("wss_url", wss)
                        .putString("api_url", cleanBase)
                        .apply()

                    val fbConfigured = if (projectId.isNotBlank() && appId.isNotBlank() && apiKey.isNotBlank()) {
                        authRepo.saveRuntimeFirebaseConfig(projectId, appId, apiKey)
                    } else {
                        authRepo.isFirebaseConfigured()
                    }

                    ServerState.updateRemote {
                        it.copy(
                            signalingUrl = wss,
                            apiBaseUrl = cleanBase,
                            isFirebaseConfigured = fbConfigured
                        )
                    }
                    Toast.makeText(context, "Cloud config updated!", Toast.LENGTH_SHORT).show()
                    onDismiss()
                }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun PermissionsDialog(
    refreshTick: Int,
    onRequestCameraMic: () -> Unit,
    onRequestSinglePermission: (String) -> Unit,
    onRequestMedia: () -> Unit,
    onArmScreenMirror: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val uiState by ServerState.state.collectAsState()
    val hasCam = remember(refreshTick) { ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED }
    val hasMic = remember(refreshTick) { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val callSyncSupported = remember { CallSyncBridge.isSupported() }
    val hasCallLog = remember(refreshTick) { callSyncSupported && CallSyncBridge.hasPermission(context) }
    val hasMedia = remember(refreshTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }
    val notifEnabled = remember(refreshTick) { NotificationSyncService.isEnabled(context) }
    val screenArmed = uiState.remote.isScreenMirrorArmed && RemoteScreenShareService.isCaptureReady()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Required Permissions") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PermissionCheckLine("Microphone (One-Way Audio)", hasMic) {
                    onRequestSinglePermission(Manifest.permission.RECORD_AUDIO)
                }
                if (callSyncSupported) {
                    PermissionCheckLine("Phone & Call Logs (Sideload Only)", hasCallLog) {
                        onRequestSinglePermission("AIRLINK_CALL_SYNC")
                    }
                }
                Text(
                    "Note: Choose 'While using the app' (not 'Only this time') for Mic so Android remembers it permanently.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (NotificationSyncService.isSupported()) {
                    PermissionCheckLine("Notification Sync", notifEnabled) {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                }
                PermissionCheckLine("Camera (Optional)", hasCam) {
                    onRequestSinglePermission(Manifest.permission.CAMERA)
                }
                PermissionCheckLine("Continuous Screen Sharing (Optional)", screenArmed, "Enable Mode B", onArmScreenMirror)
                PermissionCheckLine("Photos & Media (Optional)", hasMedia, onAllow = onRequestMedia)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun PermissionCheckLine(
    label: String,
    granted: Boolean,
    buttonText: String = "Allow",
    onAllow: () -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (granted) {
            Text("Granted ✓", color = BrandEmerald, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
        } else {
            TextButton(onClick = onAllow) { Text(buttonText) }
        }
    }
}

@Composable
private fun ReliabilityDialog(refreshTick: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val pm = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
    val ignoringBattery = remember(refreshTick) { pm.isIgnoringBatteryOptimizations(context.packageName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connection Reliability") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "• ${PermissionPromptPlanner.oemBackgroundChecklistNote(Build.MANUFACTURER)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "• After reboot or app force-stop on Android 14–16, WorkManager re-syncs Push Wake automatically; open AirLink to resume live Standby or Screen Mirror.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    if (ignoringBattery) "Battery Optimization: Unrestricted ✓" else "Battery Optimization: System Managed (tap below)",
                    fontWeight = FontWeight.SemiBold,
                    color = if (ignoringBattery) BrandEmerald else BrandAmber,
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                    onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Open Battery Optimization Settings") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun SubscriptionDialog(billingManager: BillingManager, onDismiss: () -> Unit) {
    val activity = LocalContext.current as? Activity
    val uiState by ServerState.state.collectAsState()
    val status by billingManager.statusMessage.collectAsState()
    val mPrice = billingManager.getFormattedPrice(BillingManager.PRODUCT_MONTHLY, "Monthly")
    val yPrice = billingManager.getFormattedPrice(BillingManager.PRODUCT_YEARLY, "Yearly")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AirLink Pro") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (uiState.isPro) "AirLink Pro is active on this device." else "Unlock multi-device management & priority cloud tools.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = activity != null,
                        onClick = { activity?.let { billingManager.launchPurchase(it, BillingManager.PRODUCT_MONTHLY) } },
                        modifier = Modifier.weight(1f)
                    ) { Text(mPrice) }
                    OutlinedButton(
                        enabled = activity != null,
                        onClick = { activity?.let { billingManager.launchPurchase(it, BillingManager.PRODUCT_YEARLY) } },
                        modifier = Modifier.weight(1f)
                    ) { Text(yPrice) }
                }
                OutlinedButton(onClick = { billingManager.restorePurchases() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Restore Purchases")
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = BrandBlue) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun AdvancedServerDialog(
    remotePrefs: android.content.SharedPreferences,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    var wss by remember { mutableStateOf(remote.signalingUrl.ifBlank { BuildConfig.REMOTE_SIGNALING_WSS_URL }) }
    var api by remember { mutableStateOf(remote.apiBaseUrl.ifBlank { BuildConfig.REMOTE_API_BASE_URL }) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cloud Server & Diagnostics") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = wss, onValueChange = { wss = it }, label = { Text("WSS Signaling URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = api, onValueChange = { api = it }, label = { Text("HTTPS API URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val isAuto = remote.iceTransportMode == IceTransportMode.AUTO_ALL
                    if (isAuto) {
                        Button(onClick = {}, modifier = Modifier.weight(1f)) { Text("Auto ICE") }
                        OutlinedButton(onClick = { ServerState.updateRemote { it.copy(iceTransportMode = IceTransportMode.FORCE_RELAY) } }, modifier = Modifier.weight(1f)) { Text("Force TURN") }
                    } else {
                        OutlinedButton(onClick = { ServerState.updateRemote { it.copy(iceTransportMode = IceTransportMode.AUTO_ALL) } }, modifier = Modifier.weight(1f)) { Text("Auto ICE") }
                        Button(onClick = {}, modifier = Modifier.weight(1f)) { Text("Forced TURN") }
                    }
                }
                Text(
                    "TURN Relay: " + if (remote.isTurnConfigured) "Configured (${remote.turnMode})" else "STUN-only (mobile carrier NAT may need TURN/coturn)",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (remote.isTurnConfigured) BrandEmerald else BrandAmber
                )
                if (remote.connectionStageDetail.isNotBlank()) {
                    Text("Stage: ${remote.connectionStageDetail}", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    onClick = {
                        val summary = DiagnosticLogFormatter.buildSummary(
                            versionName = BuildConfig.VERSION_NAME,
                            flavor = BuildConfig.FLAVOR,
                            sdkInt = Build.VERSION.SDK_INT,
                            state = remote,
                            auditLogs = remote.auditLogs
                        )
                        ClipboardHelper.setClipboardText(context, summary)
                        Toast.makeText(context, "Copied redacted diagnostics", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Copy Redacted Diagnostics")
                }
                if (BuildConfig.DEBUG) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Debug Pro Mode (QA)")
                        Switch(checked = uiState.isDebugProEnabled, onCheckedChange = { ServerState.setDebugPro(it) })
                    }
                }
                Text("Recent Audit (${remote.auditLogs.size})", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                remote.auditLogs.take(3).forEach { log ->
                    Text("${log.event}: ${log.detail}", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                remotePrefs.edit().putString("wss_url", wss.trim()).putString("api_url", api.trim()).apply()
                ServerState.updateRemote { it.copy(signalingUrl = wss.trim(), apiBaseUrl = api.trim()) }
                Toast.makeText(context, "Saved cloud server config", Toast.LENGTH_SHORT).show()
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun NotificationsViewerDialog(isConnectedRemote: Boolean, onDismiss: () -> Unit) {
    val uiState by ServerState.state.collectAsState()
    val useRemoteList = isConnectedRemote || uiState.remote.role == RemoteRole.CONTROLLER
    val list = if (useRemoteList) uiState.remote.remoteNotifications else uiState.notifications
    val supported = if (useRemoteList) {
        uiState.remote.childNotificationSyncSupported ?: true
    } else {
        NotificationSyncService.isSupported()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Device Alerts (${list.size})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!supported) {
                    Text(
                        if (isConnectedRemote) {
                            "The Child phone is running the Sideload build (which omits Notification Access). Install the Play build on the Child phone for live alerts."
                        } else {
                            "Notification Sync is disabled in Sideload builds (Play Protect restriction). Install the Play build on your Child phone for notification mirroring."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                } else if (list.isEmpty()) {
                    Text("No alerts synced yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    list.take(8).forEach { n ->
                        Text("${n.app}: ${n.title} — ${n.text}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

private fun openStoredFile(context: Context, item: StoredFileItem) {
    val uri = item.contentUri ?: item.localFile?.let { file ->
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    } ?: return
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, item.mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(context, "No viewer app found for ${item.name}", Toast.LENGTH_SHORT).show()
    }
}
