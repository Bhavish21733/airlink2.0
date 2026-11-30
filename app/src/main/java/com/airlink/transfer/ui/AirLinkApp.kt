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
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Wifi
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
import com.airlink.transfer.BuildConfig
import com.airlink.transfer.billing.BillingManager
import com.airlink.transfer.data.ClipboardHelper
import com.airlink.transfer.data.InstalledAppItem
import com.airlink.transfer.data.MediaStorageHelper
import com.airlink.transfer.data.NotificationPrivacyPrefs
import com.airlink.transfer.data.StoredFileItem
import com.airlink.transfer.model.NearbyPeer
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.network.LocalConnectionCode
import com.airlink.transfer.network.LocalPeerSessionManager
import com.airlink.transfer.network.NearbyDiscoveryManager
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.model.IceTransportMode
import com.airlink.transfer.remote.model.RemotePhase
import com.airlink.transfer.remote.service.RemoteCameraService
import com.airlink.transfer.remote.service.RemoteScreenShareService
import com.airlink.transfer.remote.service.RemoteSessionService
import com.airlink.transfer.service.CameraStreamHub
import com.airlink.transfer.service.LocalCameraService
import com.airlink.transfer.service.LocalServerService
import com.airlink.transfer.service.NotificationSyncService
import com.airlink.transfer.service.ScreenMirrorService
import com.airlink.transfer.update.AppUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BrandBlue = Color(0xFF3B5BDB)
private val BrandIndigo = Color(0xFF4C6EF5)
private val BrandEmerald = Color(0xFF0CA678)
private val BrandAmber = Color(0xFFF59F00)
private val BrandSky = Color(0xFF228BE6)
private val SoftBgLight = Color(0xFFF5F7FB)

@Composable
fun AirLinkApp(
    billingManager: BillingManager,
    isDarkMode: Boolean,
    onToggleDarkMode: (Boolean) -> Unit,
    onRequestScreenMirror: () -> Unit,
    onRequestRemoteScreenShare: () -> Unit,
    onRequestMediaPermissions: () -> Unit,
    onRequestCameraMicPermissions: () -> Unit,
    onPickFilesToSend: ((List<Uri>) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val localPeer by LocalPeerSessionManager.state.collectAsState()
    val remote = uiState.remote
    val isRemoteConnected =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN

    val authRepo = remember { FirebaseAuthRepository(context) }
    val registryRepo = remember { DeviceRegistryRepository(context, authRepo) }
    val remotePrefs = remember { context.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE) }

    var selectedTab by remember { mutableIntStateOf(0) } // 0=Device, 1=Connect, 2=Files, 3=My
    var activeControllerTool by remember { mutableIntStateOf(0) }
    var showControllerOverlay by remember { mutableStateOf(false) }

    // Global shared modals
    var showConnectModal by remember { mutableStateOf(false) }
    var showAccountModal by remember { mutableStateOf(false) }
    var showPermissionsModal by remember { mutableStateOf(false) }
    var showQrModal by remember { mutableStateOf(false) }
    var showReliabilityModal by remember { mutableStateOf(false) }
    var showProModal by remember { mutableStateOf(false) }
    var showAdvancedModal by remember { mutableStateOf(false) }
    var showNotificationsModal by remember { mutableStateOf(false) }
    var showCloudSetupModal by remember { mutableStateOf(false) }
    var showUpdateModal by remember { mutableStateOf(false) }

    val discoveryManager = remember { NearbyDiscoveryManager(context) }
    DisposableEffect(Unit) {
        discoveryManager.startDiscovery()
        onDispose { discoveryManager.stopDiscovery() }
    }

    LaunchedEffect(Unit) {
        LocalPeerSessionManager.loadSavedDevices(context)
        AppUpdateManager.checkForUpdates(silent = true)
        val configured = authRepo.isFirebaseConfigured()
        val signedIn = authRepo.isSignedIn()
        val devId = authRepo.getOrCreateDeviceId()
        val savedWss = remotePrefs.getString("wss_url", null) ?: BuildConfig.REMOTE_SIGNALING_WSS_URL
        val savedApi = remotePrefs.getString("api_url", null) ?: BuildConfig.REMOTE_API_BASE_URL
        ServerState.updateRemote {
            it.copy(
                isFirebaseConfigured = configured,
                isSignedIn = signedIn,
                uid = authRepo.currentUid().orEmpty(),
                userEmail = authRepo.currentEmail().orEmpty(),
                localDeviceId = devId,
                signalingUrl = savedWss,
                apiBaseUrl = savedApi
            )
        }
        RemoteSessionService.onScreenShareConsentApproved = onRequestRemoteScreenShare
        if (signedIn) {
            val devices = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevices() }
            ServerState.updateRemote { it.copy(devices = devices) }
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

    // Remote Session / Screen / Camera Consent Prompt
    remote.pendingConsent?.let { prompt ->
        val title = when (prompt.requestType) {
            "screen_view" -> "Allow Screen Viewing?"
            "camera_view" -> "Allow Camera Access?"
            else -> "Allow Device Connection?"
        }
        val body = when (prompt.requestType) {
            "screen_view" -> "'${prompt.fromDeviceId}' wants to view your phone screen. You can stop anytime."
            "camera_view" -> "'${prompt.fromDeviceId}' requested ${prompt.extraDetail}. Privacy light stays active."
            else -> "'${prompt.fromDeviceId}' (${prompt.fromClientType}) wants to connect to this device."
        }
        AlertDialog(
            onDismissRequest = { RemoteSessionService.activeInstance?.respondToConsent(false) },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                Button(onClick = { RemoteSessionService.activeInstance?.respondToConsent(true) }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = { RemoteSessionService.activeInstance?.respondToConsent(false) }) { Text("Decline") }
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

    // Shared Modal Dialogs
    if (showConnectModal) {
        ConnectByCodeDialog(
            registryRepo = registryRepo,
            onDismiss = { showConnectModal = false },
            onOpenAccount = {
                showConnectModal = false
                showAccountModal = true
            },
            onConnected = {
                showConnectModal = false
                showControllerOverlay = true
                activeControllerTool = 0
            }
        )
    }
    if (showAccountModal) {
        AccountAuthDialog(
            authRepo = authRepo,
            registryRepo = registryRepo,
            onDismiss = { showAccountModal = false }
        )
    }
    if (showPermissionsModal) {
        PermissionsDialog(
            onRequestCameraMic = onRequestCameraMicPermissions,
            onRequestMedia = onRequestMediaPermissions,
            onDismiss = { showPermissionsModal = false }
        )
    }
    if (showQrModal) {
        LocalCodeAndQrDialog(onDismiss = { showQrModal = false })
    }
    if (showReliabilityModal) {
        ReliabilityDialog(onDismiss = { showReliabilityModal = false })
    }
    if (showProModal) {
        SubscriptionDialog(billingManager = billingManager, onDismiss = { showProModal = false })
    }
    if (showAdvancedModal) {
        AdvancedServerDialog(remotePrefs = remotePrefs, onDismiss = { showAdvancedModal = false })
    }
    if (showNotificationsModal) {
        NotificationsViewerDialog(
            isConnectedRemote = localPeer.isConnected || isRemoteConnected,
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
                    icon = { Icon(Icons.Default.Wifi, contentDescription = "Connect") },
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
            val isChildSessionActive = localPeer.isConnected || isRemoteConnected
            if (showControllerOverlay && isChildSessionActive) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TextButton(onClick = { showControllerOverlay = false }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                                Spacer(Modifier.size(4.dp))
                                Text("Back to Device")
                            }
                            Text(
                                if (localPeer.isConnected) localPeer.deviceName else "Remote Device",
                                fontWeight = FontWeight.Bold
                            )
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
                    0 -> DeviceHomeTab(
                        isDarkMode = isDarkMode,
                        onOpenController = { tool ->
                            activeControllerTool = tool
                            showControllerOverlay = true
                        },
                        onOpenConnectModal = { showConnectModal = true },
                        onOpenPermissions = { showPermissionsModal = true },
                        onOpenQr = { showQrModal = true },
                        onOpenReliability = { showReliabilityModal = true },
                        onOpenPro = { showProModal = true },
                        onOpenNotifications = { showNotificationsModal = true },
                        onGoToConnectTab = { selectedTab = 1 },
                        onGoToFilesTab = { selectedTab = 2 },
                        onRequestScreenMirror = onRequestScreenMirror,
                        onRequestCameraMicPermissions = onRequestCameraMicPermissions,
                        onPickFilesToSend = onPickFilesToSend
                    )
                    1 -> ConnectDevicesTab(
                        discoveryManager = discoveryManager,
                        registryRepo = registryRepo,
                        onOpenAccount = { showAccountModal = true },
                        onOpenCloudSetup = { showCloudSetupModal = true },
                        onOpenConnectCode = { showConnectModal = true },
                        onOpenQr = { showQrModal = true },
                        onOpenReliability = { showReliabilityModal = true },
                        onOpenController = { tool ->
                            activeControllerTool = tool
                            showControllerOverlay = true
                        }
                    )
                    2 -> LocalFilesAndMediaTab()
                    3 -> MyProfileTab(
                        authRepo = authRepo,
                        isDarkMode = isDarkMode,
                        onToggleDarkMode = onToggleDarkMode,
                        onOpenAccount = { showAccountModal = true },
                        onOpenPro = { showProModal = true },
                        onGoToConnect = { selectedTab = 1 },
                        onOpenQr = { showQrModal = true },
                        onOpenPermissions = { showPermissionsModal = true },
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

@Composable
private fun DeviceHomeTab(
    isDarkMode: Boolean,
    onOpenController: (Int) -> Unit,
    onOpenConnectModal: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenQr: () -> Unit,
    onOpenReliability: () -> Unit,
    onOpenPro: () -> Unit,
    onOpenNotifications: () -> Unit,
    onGoToConnectTab: () -> Unit,
    onGoToFilesTab: () -> Unit,
    onRequestScreenMirror: () -> Unit,
    onRequestCameraMicPermissions: () -> Unit,
    onPickFilesToSend: ((List<Uri>) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val uiState by ServerState.state.collectAsState()
    val localPeer by LocalPeerSessionManager.state.collectAsState()
    val remote = uiState.remote
    val isRemoteConnected =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN
    val isControllingOther = localPeer.isConnected || isRemoteConnected

    val privacyPrefs = remember { NotificationPrivacyPrefs(context) }
    var privacyConfig by remember { mutableStateOf(privacyPrefs.load()) }

    var showDevicePicker by remember { mutableStateOf(false) }
    var showHostCameraDialog by remember { mutableStateOf(false) }
    var showClipboardDialog by remember { mutableStateOf(false) }
    var showHostOrConnectPrompt by remember { mutableStateOf<String?>(null) }

    val missingPermissionsCount = countMissingPermissions(context)
    val localCode = remember(uiState.isRunning, uiState.serverUrl, uiState.pin) {
        if (uiState.isRunning) LocalConnectionCode.encode(uiState.serverUrl, uiState.pin).orEmpty() else ""
    }

    val headerDeviceTitle = when {
        localPeer.isConnected -> localPeer.deviceName.ifBlank { "Child Device" }
        isRemoteConnected -> remote.devices.firstOrNull { it.deviceId == remote.connectedPeerId }?.deviceName ?: "Remote Phone"
        else -> "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    }
    val headerStatusText = when {
        localPeer.isConnected -> "Battery ${localPeer.batteryPercent}% · ${if (localPeer.connectionHealthy) "Wi-Fi Live" else "Reconnecting..."}"
        isRemoteConnected -> remote.phase.label
        uiState.isRunning -> "Wi-Fi Ready · PIN ${uiState.pin}"
        remote.isStandbyActive -> "Cloud Standby Active"
        else -> "Tap Share or + to Connect"
    }

    if (showDevicePicker) {
        AlertDialog(
            onDismissRequest = { showDevicePicker = false },
            title = { Text("Select Active Device") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Switch between controlling a Child Phone or managing this phone.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (localPeer.isConnected) {
                        OutlinedButton(
                            onClick = {
                                LocalPeerSessionManager.disconnect()
                                showDevicePicker = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Disconnect ${localPeer.deviceName}") }
                    } else if (isRemoteConnected) {
                        OutlinedButton(
                            onClick = {
                                RemoteSessionService.activeInstance?.disconnectPeerSession()
                                showDevicePicker = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Disconnect Remote Session") }
                    }
                    Button(
                        onClick = {
                            showDevicePicker = false
                            onOpenConnectModal()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue)
                    ) { Text("+ Connect to Another Device") }
                    OutlinedButton(
                        onClick = {
                            showDevicePicker = false
                            onGoToConnectTab()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("View All Linked & Nearby Devices") }
                }
            },
            confirmButton = { TextButton(onClick = { showDevicePicker = false }) { Text("Close") } }
        )
    }

    showHostOrConnectPrompt?.let { actionName ->
        AlertDialog(
            onDismissRequest = { showHostOrConnectPrompt = null },
            title = { Text(actionName) },
            text = {
                Text("Connect to a child phone first, or start sharing this phone's $actionName for your PC/Parent phone.")
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                    onClick = {
                        showHostOrConnectPrompt = null
                        onOpenConnectModal()
                    }
                ) { Text("Connect Child Phone") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val requested = showHostOrConnectPrompt
                    showHostOrConnectPrompt = null
                    when (requested) {
                        "Remote Camera" -> showHostCameraDialog = true
                        "Screen Mirroring" -> {
                            if (uiState.isScreenMirroring) {
                                context.startService(Intent(context, ScreenMirrorService::class.java).apply { action = ScreenMirrorService.ACTION_STOP })
                            } else {
                                if (!uiState.isRunning) {
                                    ContextCompat.startForegroundService(context, Intent(context, LocalServerService::class.java))
                                }
                                onRequestScreenMirror()
                            }
                        }
                        "One-Way Audio" -> {
                            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                            if (!hasMic) {
                                onRequestCameraMicPermissions()
                            } else if (uiState.isMicOnlyActive) {
                                context.startService(Intent(context, LocalCameraService::class.java).apply { action = LocalCameraService.ACTION_STOP })
                            } else {
                                if (!uiState.isRunning) {
                                    ContextCompat.startForegroundService(context, Intent(context, LocalServerService::class.java))
                                }
                                ContextCompat.startForegroundService(
                                    context,
                                    Intent(context, LocalCameraService::class.java).apply { action = LocalCameraService.ACTION_START_MIC_ONLY }
                                )
                            }
                        }
                    }
                }) { Text("Share This Phone") }
            }
        )
    }

    if (showHostCameraDialog) {
        HostCameraDialog(
            onRequestCameraMicPermissions = onRequestCameraMicPermissions,
            onDismiss = { showHostCameraDialog = false }
        )
    }

    if (showClipboardDialog) {
        var clipText by remember { mutableStateOf(ClipboardHelper.readClipboardText(context)) }
        AlertDialog(
            onDismissRequest = { showClipboardDialog = false },
            title = { Text("Shared Clipboard") },
            text = {
                OutlinedTextField(
                    value = clipText,
                    onValueChange = { clipText = it },
                    label = { Text("Phone Clipboard") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (localPeer.isConnected) LocalPeerSessionManager.pushClipboard(clipText)
                    else ClipboardHelper.setClipboardText(context, clipText)
                    Toast.makeText(context, "Clipboard updated", Toast.LENGTH_SHORT).show()
                    showClipboardDialog = false
                }) { Text("Sync") }
            },
            dismissButton = { TextButton(onClick = { showClipboardDialog = false }) { Text("Cancel") } }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Curved Royal Blue Header (Matches reference screenshot 2)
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
                                        headerDeviceTitle,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Switch Device", tint = Color.White)
                                }
                                Text(
                                    headerStatusText,
                                    color = Color.White.copy(alpha = 0.86f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        Row {
                            IconButton(onClick = onOpenNotifications) {
                                Icon(Icons.Default.Notifications, contentDescription = "Alerts", tint = Color.White)
                            }
                            IconButton(onClick = onOpenConnectModal) {
                                Icon(Icons.Default.Add, contentDescription = "Add Device", tint = Color.White)
                            }
                        }
                    }

                    // Blue Status / Quick Link Card inside header
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (isControllingOther) onOpenController(0)
                                else if (uiState.isRunning) onOpenQr()
                                else onOpenConnectModal()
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
                                        isControllingOther -> "Live Link Active · Open Full Controller"
                                        uiState.isRunning -> "Code: $localCode · PC PIN: ${uiState.pin}"
                                        else -> "Connect by Email or Connection Code"
                                    },
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = when {
                                        isControllingOther -> "Tap for Live Camera, Screen Mirror & Files"
                                        uiState.isRunning -> uiState.serverUrl
                                        else -> "Turn on sharing below or tap + to control a phone"
                                    },
                                    color = Color.White.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = Color.White
                            )
                        }
                    }
                }
            }
        }

        // 3 Quick Hero Pastel Cards Card (Remote Camera, Screen Mirroring, One-Way Audio)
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
                            label = "Remote\nCamera",
                            icon = Icons.Default.Videocam,
                            bg = Color(0xFFD3F9D8),
                            tint = Color(0xFF0CA678),
                            badge = if (uiState.isCameraActive || localPeer.isCameraActive) "LIVE" else null,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isControllingOther) onOpenController(0)
                            else showHostOrConnectPrompt = "Remote Camera"
                        }
                        HeroActionButton(
                            label = "Screen\nMirroring",
                            icon = Icons.Default.Cast,
                            bg = Color(0xFFFFF3BF),
                            tint = Color(0xFFF08C00),
                            badge = if (uiState.isScreenMirroring || localPeer.isScreenStreamViewing) "LIVE" else null,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isControllingOther) onOpenController(1)
                            else showHostOrConnectPrompt = "Screen Mirroring"
                        }
                        HeroActionButton(
                            label = "One-Way\nAudio",
                            icon = Icons.Default.Mic,
                            bg = Color(0xFFD0EBFF),
                            tint = Color(0xFF1C7ED6),
                            badge = if (uiState.isMicOnlyActive || localPeer.isAudioListening) "ON" else null,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (localPeer.isConnected) {
                                if (localPeer.isAudioListening || localPeer.isMicOnlyActive) {
                                    LocalPeerSessionManager.stopOneWayAudio()
                                } else {
                                    LocalPeerSessionManager.startOneWayAudio()
                                }
                            } else if (isRemoteConnected) {
                                onOpenController(0)
                            } else {
                                showHostOrConnectPrompt = "One-Way Audio"
                            }
                        }
                    }
                }
            }
        }

        // Device Alerts Card (Matches "Device Alerts · Permissions missing [N]")
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenPermissions)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Device Alerts", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (missingPermissionsCount > 0) Color(0xFFFA5252) else BrandEmerald)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (missingPermissionsCount > 0) BrandAmber else BrandEmerald)
                                )
                                Text(
                                    if (missingPermissionsCount > 0) "Permissions missing" else "All essential permissions granted",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (missingPermissionsCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFFA5252)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("$missingPermissionsCount", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = BrandEmerald, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }

        // Section 1: Files & Media Management
        item {
            SectionMenuBlock(title = "Files & Media Management", isDarkMode = isDarkMode) {
                MenuRowItem(Icons.Default.Upload, "Send Files to Device") {
                    if (localPeer.isConnected) {
                        onPickFilesToSend { uris -> uris.forEach { LocalPeerSessionManager.uploadUri(context, it) } }
                    } else if (isRemoteConnected) {
                        onPickFilesToSend { uris -> uris.forEach { RemoteSessionService.activeInstance?.uploadUriRemotely(it) } }
                    } else {
                        onOpenConnectModal()
                    }
                }
                RowDivider()
                MenuRowItem(Icons.Default.Folder, "Device Files & Downloads") {
                    if (isControllingOther) onOpenController(2) else onGoToFilesTab()
                }
                RowDivider()
                MenuRowItem(Icons.Default.PhotoLibrary, "Photos & Videos Gallery") {
                    if (isControllingOther) onOpenController(2) else onGoToFilesTab()
                }
                RowDivider()
                MenuRowItem(Icons.Default.Apps, "Installed Apps & APK Backup") {
                    if (isControllingOther) onOpenController(3) else onGoToFilesTab()
                }
            }
        }

        // Section 2: Content & Privacy Safety
        item {
            SectionMenuBlock(title = "Content & Privacy Safety", isDarkMode = isDarkMode) {
                MenuRowItem(
                    icon = Icons.Default.Notifications,
                    title = "Notification Sync",
                    trailingText = if (!NotificationSyncService.isSupported()) "Play Build" else "${uiState.notifications.size}",
                    onClick = onOpenNotifications
                )
                RowDivider()
                MenuRowItem(Icons.Default.CameraAlt, "Screen & Camera Snapshots") {
                    if (isControllingOther) onOpenController(0) else showHostCameraDialog = true
                }
                RowDivider()
                MenuSwitchItem(
                    icon = Icons.Default.Security,
                    title = "Mask Sensitive OTP Content",
                    checked = privacyConfig.hideSensitiveBody,
                    onCheckedChange = { hide ->
                        privacyPrefs.setHideSensitiveBody(hide)
                        privacyConfig = privacyPrefs.load()
                    }
                )
                RowDivider()
                MenuSwitchItem(
                    icon = Icons.Default.Lock,
                    title = "Require Remote Approval",
                    checked = remote.remoteAccessAllowed,
                    onCheckedChange = { allow -> ServerState.updateRemote { it.copy(remoteAccessAllowed = allow) } }
                )
            }
        }

        // Section 3: Connection & Support
        item {
            SectionMenuBlock(title = "Connection & Reliability", isDarkMode = isDarkMode) {
                MenuSwitchItem(
                    icon = Icons.Default.Wifi,
                    title = "Share This Device (Wi-Fi Server)",
                    checked = uiState.isRunning,
                    onCheckedChange = { start ->
                        val intent = Intent(context, LocalServerService::class.java)
                        if (start) ContextCompat.startForegroundService(context, intent)
                        else intent.apply { action = LocalServerService.ACTION_STOP }.let { context.startService(it) }
                    }
                )
                RowDivider()
                MenuRowItem(Icons.Default.QrCode2, "Connection Code & QR", trailingText = if (uiState.isRunning) uiState.pin else "Off", onClick = onOpenQr)
                RowDivider()
                MenuRowItem(Icons.Default.BatteryChargingFull, "Keep-Alive & Battery Saver", onClick = onOpenReliability)
                RowDivider()
                MenuRowItem(Icons.Default.Edit, "Shared Clipboard Sync", onClick = { showClipboardDialog = true })
                RowDivider()
                MenuRowItem(Icons.Default.Star, "AirLink Pro Features", isPro = true, onClick = onOpenPro)
            }
        }
    }
}

@Composable
private fun ConnectDevicesTab(
    discoveryManager: NearbyDiscoveryManager,
    registryRepo: DeviceRegistryRepository,
    onOpenAccount: () -> Unit,
    onOpenCloudSetup: () -> Unit,
    onOpenConnectCode: () -> Unit,
    onOpenQr: () -> Unit,
    onOpenReliability: () -> Unit,
    onOpenController: (Int) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val localPeer by LocalPeerSessionManager.state.collectAsState()
    val savedDevices by LocalPeerSessionManager.savedDevices.collectAsState()
    val remote = uiState.remote
    var selectedNearbyForPin by remember { mutableStateOf<NearbyPeer?>(null) }
    var pinInput by remember { mutableStateOf("") }

    val localCode = remember(uiState.isRunning, uiState.serverUrl, uiState.pin) {
        if (uiState.isRunning) LocalConnectionCode.encode(uiState.serverUrl, uiState.pin).orEmpty() else ""
    }

    selectedNearbyForPin?.let { peer ->
        AlertDialog(
            onDismissRequest = { selectedNearbyForPin = null },
            title = { Text("Enter 4-Digit PIN") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Shown on ${peer.serviceName}:")
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it.filter { c -> c.isDigit() }.take(6) },
                        label = { Text("4-Digit PIN") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = pinInput.length >= 4,
                    colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                    onClick = {
                        LocalPeerSessionManager.connect(peer.baseUrl, pinInput, context)
                        selectedNearbyForPin = null
                        pinInput = ""
                        onOpenController(0)
                    }
                ) { Text("Connect") }
            },
            dismissButton = { TextButton(onClick = { selectedNearbyForPin = null }) { Text("Cancel") } }
        )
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
                            "Connect Devices",
                            color = Color.White,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Same email or Connection Code linking",
                            color = Color.White.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Surface(
                        onClick = onOpenConnectCode,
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
                            Text("Add Device", color = BrandBlue, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // Email Account Card
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    if (remote.isSignedIn) remote.userEmail else "Email Account Linking",
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    when {
                                        remote.isSignedIn -> "Signed in · Same-email devices sync automatically"
                                        remote.isFirebaseConfigured -> "Sign in with the same email on Parent & Child phones"
                                        else -> "Wi-Fi Direct works offline; add Firebase config for Internet remote mode"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (remote.isSignedIn) {
                                Switch(
                                    checked = remote.isStandbyActive,
                                    onCheckedChange = { enable ->
                                        val intent = Intent(context, RemoteSessionService::class.java).apply {
                                            action = if (enable) RemoteSessionService.ACTION_START_STANDBY else RemoteSessionService.ACTION_STOP
                                        }
                                        if (enable) ContextCompat.startForegroundService(context, intent) else context.startService(intent)
                                    }
                                )
                            } else if (remote.isFirebaseConfigured) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = onOpenCloudSetup) { Text("Cloud") }
                                    Button(
                                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                                        onClick = onOpenAccount
                                    ) { Text("Sign In", maxLines = 1, softWrap = false) }
                                }
                            } else {
                                Button(
                                    colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                                    onClick = onOpenCloudSetup
                                ) { Text("Setup Cloud", maxLines = 1, softWrap = false) }
                            }
                        }
                    }
                }
            }
        }

        // Share This Device + Connection Code
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Share This Phone", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (uiState.isRunning) "Wi-Fi server + WakeLock keep-alive ON" else "Turn ON so Parent Phone / PC can connect",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.isRunning,
                                onCheckedChange = { start ->
                                    val intent = Intent(context, LocalServerService::class.java)
                                    if (start) ContextCompat.startForegroundService(context, intent)
                                    else intent.apply { action = LocalServerService.ACTION_STOP }.let { context.startService(it) }
                                }
                            )
                        }

                        if (uiState.isRunning) {
                            Surface(shape = RoundedCornerShape(14.dp), color = BrandBlue.copy(alpha = 0.08f)) {
                                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text("Connection Code", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text(localCode, fontWeight = FontWeight.Bold, color = BrandBlue, style = MaterialTheme.typography.titleMedium)
                                        }
                                        Row {
                                            IconButton(onClick = { copyTextToClipboard(context, localCode, "Code copied") }) {
                                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy")
                                            }
                                            IconButton(onClick = onOpenQr) {
                                                Icon(Icons.Default.QrCode2, contentDescription = "QR")
                                            }
                                        }
                                    }
                                    Text("PC Browser: ${uiState.serverUrl}  ·  PIN ${uiState.pin}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }

                        OutlinedButton(onClick = onOpenReliability, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Connection Keep-Alive & Battery Optimization")
                        }
                    }
                }
            }
        }

        // My Devices & Nearby Phones List
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("My Devices & Nearby", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                            IconButton(onClick = {
                                discoveryManager.startDiscovery()
                                if (remote.isSignedIn) {
                                    scope.launch {
                                        val devs = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevices() }
                                        ServerState.updateRemote { it.copy(devices = devs) }
                                        RemoteSessionService.activeInstance?.refreshOnlinePeers()
                                    }
                                }
                            }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                        }

                        savedDevices.forEach { saved ->
                            val isActive = localPeer.isConnected && localPeer.baseUrl == saved.baseUrl
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(saved.deviceName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            if (isActive) "Connected · ${saved.baseUrl}" else "Saved Device · ${saved.baseUrl}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isActive) BrandEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        IconButton(onClick = { LocalPeerSessionManager.removeSavedDevice(context, saved.baseUrl) }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Remove", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Button(
                                            colors = ButtonDefaults.buttonColors(containerColor = if (isActive) BrandEmerald else BrandBlue),
                                            onClick = {
                                                if (!isActive) {
                                                    LocalPeerSessionManager.connect(saved.baseUrl, saved.pin, context)
                                                }
                                                onOpenController(0)
                                            }
                                        ) { Text(if (isActive) "Open" else "Connect", maxLines = 1, softWrap = false) }
                                    }
                                }
                            }
                        }

                        uiState.discoveredPeers.forEach { peer ->
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(peer.serviceName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("Wi-Fi Nearby · ${peer.host}:${peer.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Button(
                                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                                        onClick = { selectedNearbyForPin = peer }
                                    ) { Text("Connect", maxLines = 1, softWrap = false) }
                                }
                            }
                        }

                        remote.devices.forEach { dev ->
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(dev.deviceName, fontWeight = FontWeight.SemiBold)
                                        Text(if (dev.isOnline) "Cloud Online" else "Cloud Saved", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Button(
                                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                                        onClick = {
                                            if (!remote.isStandbyActive) {
                                                ContextCompat.startForegroundService(
                                                    context,
                                                    Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_START_STANDBY }
                                                )
                                            } else {
                                                RemoteSessionService.activeInstance?.initiateRemoteConnection(dev.deviceId)
                                                onOpenController(0)
                                            }
                                        }
                                    ) { Text(if (remote.isStandbyActive) "Connect" else "Go Online") }
                                }
                            }
                        }

                        if (savedDevices.isEmpty() && uiState.discoveredPeers.isEmpty() && remote.devices.isEmpty()) {
                            Text(
                                "Turn ON 'Share This Phone' on your target device, then tap Refresh or '+ Add Device' above.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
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
                    Text("Files & Media", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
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
private fun MyProfileTab(
    authRepo: FirebaseAuthRepository,
    isDarkMode: Boolean,
    onToggleDarkMode: (Boolean) -> Unit,
    onOpenAccount: () -> Unit,
    onOpenPro: () -> Unit,
    onGoToConnect: () -> Unit,
    onOpenQr: () -> Unit,
    onOpenPermissions: () -> Unit,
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
                Text("AirLink ${BuildConfig.VERSION_NAME} (${BuildConfig.DISTRIBUTION_FLAVOR} · API 36)\nWireless device management over Local Wi-Fi & Encrypted Cloud WebRTC.")
            },
            confirmButton = { TextButton(onClick = { showAbout = false }) { Text("OK") } }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Soft Curved Lavender Profile Header (Exact Match to Screenshot 1)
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { if (!remote.isSignedIn && remote.isFirebaseConfigured) onOpenAccount() },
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
                            text = if (remote.isSignedIn) remote.userEmail.substringBefore("@") else "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = when {
                                    remote.isSignedIn -> remote.userEmail
                                    remote.isFirebaseConfigured -> "Tap to sign in with email"
                                    else -> "Local Wi-Fi Active (${BuildConfig.DISTRIBUTION_FLAVOR})"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        // Card 1: Account & Devices Group (Screenshot 1 layout)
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
                        title = "Linked / Nearby Devices",
                        trailingText = "${uiState.discoveredPeers.size + remote.devices.size}",
                        onClick = onGoToConnect
                    )
                    RowDivider()
                    MenuRowItem(
                        icon = Icons.Default.QrCode2,
                        title = "Connection Code & Admin PIN",
                        trailingText = if (uiState.isRunning) uiState.pin else "Off",
                        onClick = onOpenQr
                    )
                    RowDivider()
                    MenuRowItem(Icons.Default.Security, "Permissions & Privacy", onClick = onOpenPermissions)
                    RowDivider()
                    MenuRowItem(Icons.Default.BatteryChargingFull, "Reliability & Battery Guard", onClick = onOpenReliability)
                }
            }
        }

        // Card 2: Utilities & Support Group (Screenshot 1 layout)
        item {
            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                WhiteGroupCard(isDarkMode = isDarkMode) {
                    MenuRowItem(Icons.Default.Refresh, "Clear Cache") {
                        CameraStreamHub.clearFrames()
                        Toast.makeText(context, "Temporary stream cache cleared", Toast.LENGTH_SHORT).show()
                    }
                    RowDivider()
                    MenuSwitchItem(
                        icon = Icons.Default.Settings,
                        title = "Dark Appearance",
                        checked = isDarkMode,
                        onCheckedChange = onToggleDarkMode
                    )
                    RowDivider()
                    MenuRowItem(Icons.Default.Email, "Advanced Server & Diagnostics", onClick = onOpenAdvanced)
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

        // Sign Out / Sign In Pill Button at Bottom (Matches Screenshot 1)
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
                            if (remote.isSignedIn) {
                                context.startService(Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_STOP })
                                authRepo.signOut()
                                ServerState.updateRemote { it.copy(isSignedIn = false, uid = "", userEmail = "", devices = emptyList(), activePairingCode = "") }
                                Toast.makeText(context, "Signed out", Toast.LENGTH_SHORT).show()
                            } else if (remote.isFirebaseConfigured) {
                                onOpenAccount()
                            } else {
                                onOpenQr()
                            }
                        }
                ) {
                    Box(modifier = Modifier.padding(vertical = 15.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = when {
                                remote.isSignedIn -> "Sign Out"
                                remote.isFirebaseConfigured -> "Sign In with Email"
                                else -> "Show Wi-Fi Connection Code"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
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
private fun HostCameraDialog(
    onRequestCameraMicPermissions: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val uiState by ServerState.state.collectAsState()
    val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share Phone Camera & Mic") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (!hasCam) "Allow Camera & Microphone so Parent phone or PC Browser can view live Rear/Front camera."
                    else if (uiState.isCameraActive) "${if (uiState.isCameraFront) "Front" else "Rear"} Camera is LIVE!"
                    else "Start local Camera + Mic for your PC Browser or Parent phone.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!hasCam || !hasMic) {
                    Button(onClick = onRequestCameraMicPermissions, modifier = Modifier.fillMaxWidth()) {
                        Text("Allow Camera & Mic")
                    }
                }
                if (hasCam) {
                    if (!uiState.isCameraActive) {
                        Button(
                            onClick = {
                                if (!uiState.isRunning) ContextCompat.startForegroundService(context, Intent(context, LocalServerService::class.java))
                                ContextCompat.startForegroundService(context, Intent(context, LocalCameraService::class.java).apply {
                                    action = LocalCameraService.ACTION_START
                                    putExtra(LocalCameraService.EXTRA_FRONT, false)
                                    putExtra(LocalCameraService.EXTRA_AUDIO, hasMic)
                                })
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Start Rear Camera" + if (hasMic) " + Mic" else "") }

                        OutlinedButton(
                            onClick = {
                                if (!uiState.isRunning) ContextCompat.startForegroundService(context, Intent(context, LocalServerService::class.java))
                                ContextCompat.startForegroundService(context, Intent(context, LocalCameraService::class.java).apply {
                                    action = LocalCameraService.ACTION_START
                                    putExtra(LocalCameraService.EXTRA_FRONT, true)
                                    putExtra(LocalCameraService.EXTRA_AUDIO, hasMic)
                                })
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Start Front Camera" + if (hasMic) " + Mic" else "") }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { context.startService(Intent(context, LocalCameraService::class.java).apply { action = LocalCameraService.ACTION_SWITCH }) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Cameraswitch, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Flip")
                            }
                            OutlinedButton(
                                onClick = {
                                    context.startService(Intent(context, LocalCameraService::class.java).apply {
                                        action = LocalCameraService.ACTION_TORCH
                                        putExtra(LocalCameraService.EXTRA_TORCH, !uiState.isTorchOn)
                                    })
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(if (uiState.isTorchOn) Icons.Default.FlashlightOff else Icons.Default.FlashlightOn, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text(if (uiState.isTorchOn) "Off" else "Flash")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    context.startService(Intent(context, LocalCameraService::class.java).apply {
                                        action = LocalCameraService.ACTION_AUDIO
                                        putExtra(LocalCameraService.EXTRA_AUDIO, !uiState.isCameraAudioEnabled)
                                    })
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(if (uiState.isCameraAudioEnabled) Icons.Default.Mic else Icons.Default.MicOff, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text(if (uiState.isCameraAudioEnabled) "Mic On" else "Mic Off")
                            }
                            Button(
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                onClick = { context.startService(Intent(context, LocalCameraService::class.java).apply { action = LocalCameraService.ACTION_STOP }) },
                                modifier = Modifier.weight(1f)
                            ) { Text("Stop") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun ConnectByCodeDialog(
    registryRepo: DeviceRegistryRepository,
    onDismiss: () -> Unit,
    onOpenAccount: () -> Unit,
    onConnected: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    var input by remember { mutableStateOf("") }
    var pinInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect Child Device") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (remote.isSignedIn) {
                    if (remote.devices.isNotEmpty()) {
                        Text("Your Cloud Devices (${remote.userEmail}):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        remote.devices.forEach { dev ->
                            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(dev.deviceName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            if (dev.isOnline) "Cloud Online" else "Cloud Saved",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (dev.isOnline) BrandEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Button(
                                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                                        onClick = {
                                            if (!remote.isStandbyActive) {
                                                ContextCompat.startForegroundService(
                                                    context,
                                                    Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_START_STANDBY }
                                                )
                                            }
                                            RemoteSessionService.activeInstance?.initiateRemoteConnection(dev.deviceId)
                                            onConnected()
                                        }
                                    ) { Text("Connect") }
                                }
                            }
                        }
                    } else {
                        Text(
                            "Signed in as ${remote.userEmail}. Sign in on your child phone with the same email, or tap Refresh.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val devs = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevices() }
                                    ServerState.updateRemote { it.copy(devices = devs) }
                                    RemoteSessionService.activeInstance?.refreshOnlinePeers()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Refresh Cloud Devices") }
                    }
                    HorizontalDivider()
                } else if (remote.isFirebaseConfigured) {
                    Button(
                        onClick = onOpenAccount,
                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Sign In with Email (Remote)") }
                    HorizontalDivider()
                }
                Text(
                    "Or enter an 8-char Cloud Code / Wi-Fi Connection Code (AL-...):",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Connection Code or IP:Port") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (input.contains(".") || input.contains(":")) {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it.filter { ch -> ch.isDigit() }.take(6) },
                        label = { Text("4-Digit PIN") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = input.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                onClick = {
                    val raw = input.trim()
                    val decoded = LocalConnectionCode.decode(raw)
                    if (decoded != null) {
                        LocalPeerSessionManager.connect(decoded.baseUrl, decoded.pin, context)
                        onConnected()
                    } else if (raw.contains(".") || raw.startsWith("http")) {
                        if (pinInput.length >= 4) {
                            LocalPeerSessionManager.connect(raw, pinInput, context)
                            onConnected()
                        } else {
                            Toast.makeText(context, "Enter the 4-digit PIN", Toast.LENGTH_SHORT).show()
                        }
                    } else if (!uiState.remote.isSignedIn) {
                        Toast.makeText(context, "Sign in with Email first for 8-char Cloud Codes", Toast.LENGTH_LONG).show()
                    } else {
                        scope.launch {
                            val res = registryRepo.claimPairingCode(uiState.remote.apiBaseUrl, raw)
                            res.onSuccess { name ->
                                val devs = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevices() }
                                ServerState.updateRemote { it.copy(devices = devs, statusMessage = "Linked $name") }
                                RemoteSessionService.activeInstance?.refreshOnlinePeers()
                                Toast.makeText(context, "Linked $name!", Toast.LENGTH_SHORT).show()
                                onDismiss()
                            }.onFailure { err ->
                                Toast.makeText(context, err.message ?: "Code failed", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            ) { Text("Connect") }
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
    var projectId by remember { mutableStateOf(firebasePrefs.getString("project_id", "") ?: "") }
    var appId by remember { mutableStateOf(firebasePrefs.getString("app_id", "") ?: "") }
    var apiKey by remember { mutableStateOf(firebasePrefs.getString("api_key", "") ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Free Cloud Setup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Paste your free Render URL and Firebase Spark config once on both phones so Email Sign-In & Cloud Codes work over 4G/5G.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("Render Backend URL (https://...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = projectId,
                    onValueChange = { projectId = it },
                    label = { Text("Firebase Project ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = appId,
                    onValueChange = { appId = it },
                    label = { Text("Firebase Android App ID (1:...:android:...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("Firebase API Key (AIza...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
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
                    Toast.makeText(
                        context,
                        if (fbConfigured) "Cloud & Firebase saved! You can Sign In now." else "Render URL saved!",
                        Toast.LENGTH_LONG
                    ).show()
                    onDismiss()
                }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun AccountAuthDialog(
    authRepo: FirebaseAuthRepository,
    registryRepo: DeviceRegistryRepository,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AirLink Account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sign in with the same email on both phones to link them under My Devices.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = email, onValueChange = { email = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { showPassword = !showPassword }) {
                            Text(if (showPassword) "Hide" else "Show")
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (uiState.remote.errorMessage.isNotBlank()) {
                    Text(uiState.remote.errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = email.isNotBlank() && password.length >= 6,
                colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                onClick = {
                    scope.launch {
                        authRepo.signIn(email, password).onSuccess { uid ->
                            val parentRole = com.airlink.transfer.remote.model.RemoteRole.CONTROLLER
                            ServerState.updateRemote { it.copy(isSignedIn = true, uid = uid, userEmail = authRepo.currentEmail().orEmpty(), role = parentRole, errorMessage = "") }
                            registryRepo.registerCurrentDevice(parentRole)
                            val devs = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevices() }
                            ServerState.updateRemote { it.copy(devices = devs) }
                            runCatching {
                                ContextCompat.startForegroundService(
                                    context,
                                    Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_START_STANDBY }
                                )
                            }
                            onDismiss()
                        }.onFailure { err ->
                            ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Sign in failed") }
                        }
                    }
                }
            ) { Text("Sign In") }
        },
        dismissButton = {
            Row {
                TextButton(
                    enabled = email.isNotBlank() && password.length >= 6,
                    onClick = {
                        scope.launch {
                            authRepo.signUp(email, password).onSuccess { uid ->
                                val childRole = com.airlink.transfer.remote.model.RemoteRole.MANAGED
                                ServerState.updateRemote { it.copy(isSignedIn = true, uid = uid, userEmail = authRepo.currentEmail().orEmpty(), role = childRole, errorMessage = "") }
                                registryRepo.registerCurrentDevice(childRole)
                                runCatching {
                                    ContextCompat.startForegroundService(
                                        context,
                                        Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_START_STANDBY }
                                    )
                                }
                                onDismiss()
                            }.onFailure { err ->
                                ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Sign up failed") }
                            }
                        }
                    }
                ) { Text("Register") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
private fun PermissionsDialog(
    onRequestCameraMic: () -> Unit,
    onRequestMedia: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val hasOverlay = Settings.canDrawOverlays(context)
    val notifEnabled = NotificationSyncService.isEnabled(context)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Required Permissions") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PermissionCheckLine("Camera (Rear & Front)", hasCam, onRequestCameraMic)
                PermissionCheckLine("Microphone (One-Way Audio)", hasMic, onRequestCameraMic)
                PermissionCheckLine("Background Camera/Mic (Overlay)", hasOverlay) {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Photos & Media")
                    TextButton(onClick = onRequestMedia) { Text("Allow") }
                }
                if (NotificationSyncService.isSupported()) {
                    PermissionCheckLine("Notification Sync", notifEnabled) {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                } else {
                    Text("Notification Sync: Play Store variant only", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun PermissionCheckLine(label: String, granted: Boolean, onAllow: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        if (granted) {
            Text("Granted", color = BrandEmerald, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
        } else {
            TextButton(onClick = onAllow) { Text("Allow") }
        }
    }
}

@Composable
private fun LocalCodeAndQrDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val uiState by ServerState.state.collectAsState()
    val code = LocalConnectionCode.encode(uiState.serverUrl, uiState.pin).orEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Device Connection Code") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (!uiState.isRunning) {
                    Text("Turn ON 'Share This Device' first to generate your live Wi-Fi code & QR.")
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                        onClick = { ContextCompat.startForegroundService(context, Intent(context, LocalServerService::class.java)) }
                    ) { Text("Start Sharing Now") }
                } else {
                    val bmp = remember(uiState.serverUrl, uiState.pin) { generateQrBitmap("${uiState.serverUrl}/?pin=${uiState.pin}", 480) }
                    bmp?.let { Image(bitmap = it, contentDescription = "QR", modifier = Modifier.size(190.dp)) }
                    Text(code, fontWeight = FontWeight.Bold, color = BrandBlue, style = MaterialTheme.typography.titleLarge)
                    Text("${uiState.serverUrl}  ·  PIN ${uiState.pin}", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun ReliabilityDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val pm = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
    val ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connection Reliability") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "• Wi-Fi Low-Latency Lock & CPU Keep-Alive are built into AirLink's background service.\n" +
                        "• For Realme / Xiaomi / Oppo / Vivo phones, set Battery Usage to 'Unrestricted' / 'Allow background activity' so the OS never pauses background transfers.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    if (ignoringBattery) "Battery Optimization: Unrestricted ✓" else "Battery Optimization: System Managed (tap below to allow background)",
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
                    if (uiState.isPro) "AirLink Pro is active on this device." else "Unlock batch ZIP export & multi-device remote tools.",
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
        title = { Text("Advanced Server & Diagnostics") },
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
                Toast.makeText(context, "Saved server config", Toast.LENGTH_SHORT).show()
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun NotificationsViewerDialog(isConnectedRemote: Boolean, onDismiss: () -> Unit) {
    val uiState by ServerState.state.collectAsState()
    val localPeer by LocalPeerSessionManager.state.collectAsState()
    val list = if (localPeer.isConnected) localPeer.notifications else if (isConnectedRemote) uiState.remote.remoteNotifications else uiState.notifications

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Device Alerts (${list.size})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!NotificationSyncService.isSupported() && !isConnectedRemote) {
                    Text("Notification Sync is disabled in Sideload builds (Play Protect restriction). Install the Play build for notification mirroring.", style = MaterialTheme.typography.bodySmall)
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

private fun countMissingPermissions(context: Context): Int {
    var count = 0
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) count++
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) count++
    if (!Settings.canDrawOverlays(context)) count++
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) count++
    } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
        count++
    }
    if (NotificationSyncService.isSupported() && !NotificationSyncService.isEnabled(context)) count++
    return count
}

private fun copyTextToClipboard(context: Context, text: String, toast: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("AirLink", text))
    Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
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
