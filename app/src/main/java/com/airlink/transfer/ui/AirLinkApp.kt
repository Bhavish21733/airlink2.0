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
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import com.airlink.transfer.service.LocalCameraService
import com.airlink.transfer.service.LocalServerService
import com.airlink.transfer.service.NotificationSyncService
import com.airlink.transfer.service.ScreenMirrorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val AirEmerald = Color(0xFF00A884)
private val AirBlue = Color(0xFF0EA5E9)
private val AirOrange = Color(0xFFF59E0B)
private val AirPurple = Color(0xFF8B5CF6)

@OptIn(ExperimentalMaterial3Api::class)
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
    val localPeerState by LocalPeerSessionManager.state.collectAsState()
    val remote = uiState.remote
    val isRemoteConnected =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN

    val authRepo = remember { FirebaseAuthRepository(context) }
    val registryRepo = remember { DeviceRegistryRepository(context, authRepo) }
    val remotePrefs = remember { context.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE) }

    var selectedTab by remember { mutableIntStateOf(0) }
    var minimizeController by remember { mutableStateOf(false) }

    val discoveryManager = remember { NearbyDiscoveryManager(context) }
    DisposableEffect(Unit) {
        discoveryManager.startDiscovery()
        onDispose { discoveryManager.stopDiscovery() }
    }

    LaunchedEffect(Unit) {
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
        }
    }

    // Global Owner Consent Dialog (Remote Session / Screen View / Camera View)
    remote.pendingConsent?.let { prompt ->
        val title = when (prompt.requestType) {
            "screen_view" -> "Allow Screen Viewing?"
            "camera_view" -> "Allow Camera Access?"
            else -> "Allow Device Connection?"
        }
        val body = when (prompt.requestType) {
            "screen_view" -> "'${prompt.fromDeviceId}' wants to view your phone screen. You can stop anytime."
            "camera_view" -> "'${prompt.fromDeviceId}' requested ${prompt.extraDetail}. Privacy light stays active."
            else -> "'${prompt.fromDeviceId}' (${prompt.fromClientType}) wants to connect to this phone."
        }
        AlertDialog(
            onDismissRequest = { RemoteSessionService.activeInstance?.respondToConsent(false) },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = AirEmerald),
                    onClick = { RemoteSessionService.activeInstance?.respondToConsent(true) }
                ) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = { RemoteSessionService.activeInstance?.respondToConsent(false) }) {
                    Text("Decline")
                }
            }
        )
    }

    // Active Remote Host Indicator Card helper + Guidance Prompt
    remote.assistGuidance?.let { guide ->
        AlertDialog(
            onDismissRequest = { ServerState.updateRemote { it.copy(assistGuidance = null) } },
            title = { Text("Remote Guidance") },
            text = { Text(guide.label) },
            confirmButton = {
                when (guide.actionType) {
                    "open_wifi" -> Button(onClick = {
                        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    }) { Text("Open Wi-Fi") }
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
                    else -> Button(onClick = {
                        ServerState.updateRemote { it.copy(assistGuidance = null) }
                    }) { Text("OK") }
                }
            },
            dismissButton = {
                TextButton(onClick = { ServerState.updateRemote { it.copy(assistGuidance = null) } }) {
                    Text("Dismiss")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(AirEmerald),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Wifi,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text("AirLink", fontWeight = FontWeight.Bold)
                        val isOnlineAny = uiState.isRunning || remote.isStandbyActive
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isOnlineAny) AirEmerald.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = when {
                                    uiState.isRunning && remote.isStandbyActive -> "Wi-Fi + Cloud"
                                    uiState.isRunning -> "Wi-Fi Ready"
                                    remote.isStandbyActive -> "Cloud Ready"
                                    else -> "Standby"
                                },
                                color = if (isOnlineAny) AirEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                },
                actions = {
                    if (uiState.isPro) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = AirOrange.copy(alpha = 0.18f),
                            modifier = Modifier.padding(end = 4.dp)
                        ) {
                            Text(
                                "PRO",
                                color = AirOrange,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    TextButton(onClick = { onToggleDarkMode(!isDarkMode) }) {
                        Text(if (isDarkMode) "Light" else "Dark")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Wifi, contentDescription = "Connect") },
                    label = { Text("Connect") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Build, contentDescription = "Tools") },
                    label = { Text("Tools") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Folder, contentDescription = "Files") },
                    label = { Text("Files") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.Person, contentDescription = "Me") },
                    label = { Text("Me") }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            val showingController =
                (localPeerState.isConnected || isRemoteConnected) && !minimizeController

            when (selectedTab) {
                0 -> {
                    if (showingController) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(onClick = { minimizeController = true }) {
                                        Text("Back to My Devices")
                                    }
                                }
                            }
                            item {
                                DeviceControllerWorkspace(onPickFilesToSend = onPickFilesToSend)
                            }
                        }
                    } else {
                        ConnectDevicesTab(
                            authRepo = authRepo,
                            registryRepo = registryRepo,
                            discoveryManager = discoveryManager,
                            onOpenController = { minimizeController = false },
                            onGoToTools = { selectedTab = 1 }
                        )
                    }
                }
                1 -> ToolsGridTab(
                    onRequestScreenMirror = onRequestScreenMirror,
                    onRequestCameraMicPermissions = onRequestCameraMicPermissions,
                    onPickFilesToSend = onPickFilesToSend,
                    onOpenController = {
                        minimizeController = false
                        selectedTab = 0
                    }
                )
                2 -> LocalFilesAndMediaScreen()
                3 -> MeAndSettingsTab(
                    billingManager = billingManager,
                    authRepo = authRepo,
                    registryRepo = registryRepo,
                    remotePrefs = remotePrefs,
                    onRequestMediaPermissions = onRequestMediaPermissions,
                    onRequestCameraMicPermissions = onRequestCameraMicPermissions
                )
            }
        }
    }
}

@Composable
private fun ConnectDevicesTab(
    authRepo: FirebaseAuthRepository,
    registryRepo: DeviceRegistryRepository,
    discoveryManager: NearbyDiscoveryManager,
    onOpenController: () -> Unit,
    onGoToTools: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val localPeer by LocalPeerSessionManager.state.collectAsState()
    val remote = uiState.remote
    val isRemoteConnected =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN

    var showQrModal by remember { mutableStateOf(false) }
    var showCodeConnectModal by remember { mutableStateOf(false) }
    var showAccountModal by remember { mutableStateOf(false) }
    var selectedNearbyForPin by remember { mutableStateOf<NearbyPeer?>(null) }
    var pinInput by remember { mutableStateOf("") }

    var codeOrAddressInput by remember { mutableStateOf("") }
    var manualPinInput by remember { mutableStateOf("") }

    val localConnectionCode = remember(uiState.isRunning, uiState.serverUrl, uiState.pin) {
        if (uiState.isRunning) LocalConnectionCode.encode(uiState.serverUrl, uiState.pin).orEmpty() else ""
    }

    if (showQrModal && uiState.isRunning) {
        val qrTarget = "${uiState.serverUrl}/?pin=${uiState.pin}"
        val bmp = remember(qrTarget) { generateQrBitmap(qrTarget, 520) }
        AlertDialog(
            onDismissRequest = { showQrModal = false },
            title = { Text("Scan on PC or Parent Phone") },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    bmp?.let {
                        Image(bitmap = it, contentDescription = "AirLink QR", modifier = Modifier.size(210.dp))
                    }
                    Text(uiState.serverUrl, fontWeight = FontWeight.SemiBold)
                    Text("PIN: ${uiState.pin}", color = AirEmerald, fontWeight = FontWeight.Bold)
                    if (localConnectionCode.isNotBlank()) {
                        Text("Code: $localConnectionCode", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showQrModal = false }) { Text("Done") }
            }
        )
    }

    // 4-Digit PIN Dialog for Nearby Wi-Fi Phone
    selectedNearbyForPin?.let { peer ->
        AlertDialog(
            onDismissRequest = { selectedNearbyForPin = null },
            title = { Text("Connect to ${peer.serviceName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter the 4-digit PIN shown on that phone screen:")
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it.filter { ch -> ch.isDigit() }.take(6) },
                        label = { Text("4-Digit PIN") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = pinInput.length >= 4,
                    colors = ButtonDefaults.buttonColors(containerColor = AirEmerald),
                    onClick = {
                        LocalPeerSessionManager.connect(peer.baseUrl, pinInput)
                        selectedNearbyForPin = null
                        pinInput = ""
                        onOpenController()
                    }
                ) { Text("Connect") }
            },
            dismissButton = {
                TextButton(onClick = { selectedNearbyForPin = null }) { Text("Cancel") }
            }
        )
    }

    // Unified "Connect by Code / IP" Dialog
    if (showCodeConnectModal) {
        AlertDialog(
            onDismissRequest = { showCodeConnectModal = false },
            title = { Text("Connect with Code") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Paste the Connection Code shown on the other phone (Wi-Fi AL-... code or 8-char Remote code), or enter IP:Port + PIN.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = codeOrAddressInput,
                        onValueChange = { codeOrAddressInput = it },
                        label = { Text("Connection Code or http://IP:8080") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (codeOrAddressInput.contains(".") || codeOrAddressInput.contains(":")) {
                        OutlinedTextField(
                            value = manualPinInput,
                            onValueChange = { manualPinInput = it.filter { c -> c.isDigit() }.take(6) },
                            label = { Text("4-Digit PIN") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = codeOrAddressInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = AirEmerald),
                    onClick = {
                        val raw = codeOrAddressInput.trim()
                        val decodedLocal = LocalConnectionCode.decode(raw)
                        if (decodedLocal != null) {
                            LocalPeerSessionManager.connect(decodedLocal.baseUrl, decodedLocal.pin)
                            showCodeConnectModal = false
                            codeOrAddressInput = ""
                            onOpenController()
                        } else if (raw.contains(".") || raw.startsWith("http")) {
                            if (manualPinInput.length >= 4) {
                                LocalPeerSessionManager.connect(raw, manualPinInput)
                                showCodeConnectModal = false
                                codeOrAddressInput = ""
                                manualPinInput = ""
                                onOpenController()
                            } else {
                                Toast.makeText(context, "Enter the 4-digit PIN too", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            if (!remote.isSignedIn) {
                                Toast.makeText(context, "Sign in with Email first for Remote 8-char codes", Toast.LENGTH_LONG).show()
                            } else {
                                scope.launch {
                                    val res = registryRepo.claimPairingCode(remote.apiBaseUrl, raw)
                                    res.onSuccess { name ->
                                        val updated = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevices() }
                                        ServerState.updateRemote { it.copy(devices = updated, statusMessage = "Paired with $name") }
                                        RemoteSessionService.activeInstance?.refreshOnlinePeers()
                                        Toast.makeText(context, "Linked $name!", Toast.LENGTH_SHORT).show()
                                        showCodeConnectModal = false
                                        codeOrAddressInput = ""
                                    }.onFailure { err ->
                                        Toast.makeText(context, err.message ?: "Invalid code", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }
                    }
                ) { Text("Connect") }
            },
            dismissButton = {
                TextButton(onClick = { showCodeConnectModal = false }) { Text("Cancel") }
            }
        )
    }

    // Account Sign-In Dialog
    if (showAccountModal) {
        var email by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAccountModal = false },
            title = { Text("AirLink Account") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Sign in with the same email on Parent & Child devices so they appear automatically in My Devices.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("Email Address") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password (min 6 chars)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (remote.errorMessage.isNotBlank()) {
                        Text(remote.errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = email.isNotBlank() && password.length >= 6 && remote.isFirebaseConfigured,
                    colors = ButtonDefaults.buttonColors(containerColor = AirEmerald),
                    onClick = {
                        scope.launch {
                            val res = authRepo.signIn(email, password)
                            res.onSuccess { uid ->
                                ServerState.updateRemote {
                                    it.copy(isSignedIn = true, uid = uid, userEmail = authRepo.currentEmail().orEmpty(), errorMessage = "")
                                }
                                registryRepo.registerCurrentDevice(remote.role)
                                val devices = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevices() }
                                ServerState.updateRemote { it.copy(devices = devices) }
                                showAccountModal = false
                            }.onFailure { err ->
                                ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Sign in failed") }
                            }
                        }
                    }
                ) { Text("Sign In") }
            },
            dismissButton = {
                Row {
                    if (remote.isFirebaseConfigured) {
                        TextButton(
                            enabled = email.isNotBlank() && password.length >= 6,
                            onClick = {
                                scope.launch {
                                    val res = authRepo.signUp(email, password)
                                    res.onSuccess { uid ->
                                        ServerState.updateRemote {
                                            it.copy(isSignedIn = true, uid = uid, userEmail = authRepo.currentEmail().orEmpty(), errorMessage = "")
                                        }
                                        registryRepo.registerCurrentDevice(remote.role)
                                        showAccountModal = false
                                    }.onFailure { err ->
                                        ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Sign up failed") }
                                    }
                                }
                            }
                        ) { Text("Register") }
                    }
                    TextButton(onClick = { showAccountModal = false }) { Text("Cancel") }
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (localPeer.isConnected || isRemoteConnected) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenController),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = AirEmerald.copy(alpha = 0.16f))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Active Control Session", fontWeight = FontWeight.Bold, color = AirEmerald)
                            Text(
                                if (localPeer.isConnected) localPeer.deviceName else remote.connectedPeerId,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = AirEmerald),
                            onClick = onOpenController
                        ) { Text("Open Camera & Controls") }
                    }
                }
            }
        }

        // Clean Email Account Banner
        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        if (remote.isSignedIn) {
                            Text(remote.userEmail, fontWeight = FontWeight.Bold)
                            Text("Same-account devices sync automatically", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else if (remote.isFirebaseConfigured) {
                            Text("Sign in with Email", fontWeight = FontWeight.Bold)
                            Text("Link Parent & Child devices using the same email", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Text("Wi-Fi Direct Mode Ready", fontWeight = FontWeight.Bold)
                            Text("Connect phones or PC over Wi-Fi/Hotspot", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (!remote.isSignedIn && remote.isFirebaseConfigured) {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = AirEmerald),
                            onClick = { showAccountModal = true }
                        ) { Text("Sign In") }
                    } else if (remote.isSignedIn) {
                        Switch(
                            checked = remote.isStandbyActive,
                            onCheckedChange = { enable ->
                                val intent = Intent(context, RemoteSessionService::class.java).apply {
                                    action = if (enable) RemoteSessionService.ACTION_START_STANDBY else RemoteSessionService.ACTION_STOP
                                }
                                if (enable) ContextCompat.startForegroundService(context, intent) else context.startService(intent)
                            }
                        )
                    }
                }
            }
        }

        // Active Host Sharing Card ("This Phone")
        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Share This Phone", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(
                                if (uiState.isRunning) "Running in background even if minimized" else "Turn on so PC or Parent phone can connect",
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
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (localConnectionCode.isNotBlank()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text("Wi-Fi Connection Code", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text(localConnectionCode, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = AirEmerald)
                                        }
                                        Row {
                                            IconButton(onClick = {
                                                copyTextToClipboard(context, localConnectionCode, "Connection Code copied")
                                            }) { Icon(Icons.Default.ContentCopy, contentDescription = "Copy code") }
                                            IconButton(onClick = { showQrModal = true }) {
                                                Icon(Icons.Default.QrCode2, contentDescription = "Show QR")
                                            }
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text("PC Browser Address", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text("${uiState.serverUrl}  ·  PIN ${uiState.pin}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    TextButton(onClick = {
                                        copyTextToClipboard(context, "${uiState.serverUrl}/?pin=${uiState.pin}", "PC Link copied")
                                    }) { Text("Copy URL") }
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onGoToTools, modifier = Modifier.weight(1f)) {
                                Text("Camera & Screen Tools")
                            }
                            if (remote.isSignedIn) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val res = registryRepo.createPairingCode(remote.apiBaseUrl, remote.role)
                                            res.onSuccess { (code, exp) ->
                                                ServerState.updateRemote { it.copy(activePairingCode = code, pairingExpiresAt = exp) }
                                            }.onFailure { err ->
                                                Toast.makeText(context, err.message ?: "Failed", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Remote Code") }
                            }
                        }
                        if (remote.activePairingCode.isNotBlank()) {
                            Text(
                                "Remote 8-Char Code: ${remote.activePairingCode}",
                                color = AirBlue,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Active Host Camera / Screen quick-stop bar if running
                    if (uiState.isCameraActive || uiState.isScreenMirroring || remote.isRemoteCameraActive || remote.isRemoteScreenActive) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = AirOrange.copy(alpha = 0.16f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    when {
                                        uiState.isCameraActive || remote.isRemoteCameraActive -> "Live Camera Sharing Active"
                                        else -> "Live Screen Mirror Active"
                                    },
                                    fontWeight = FontWeight.SemiBold,
                                    color = AirOrange
                                )
                                TextButton(onClick = {
                                    context.startService(Intent(context, LocalCameraService::class.java).apply { action = LocalCameraService.ACTION_STOP })
                                    context.startService(Intent(context, ScreenMirrorService::class.java).apply { action = ScreenMirrorService.ACTION_STOP })
                                    context.startService(Intent(context, RemoteCameraService::class.java).apply { action = RemoteCameraService.ACTION_STOP })
                                    context.startService(Intent(context, RemoteScreenShareService::class.java).apply { action = RemoteScreenShareService.ACTION_STOP })
                                }) { Text("Stop") }
                            }
                        }
                    }
                }
            }
        }

        // My Devices & Nearby Phones ("Control Another Device")
        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("My Devices & Nearby", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Row {
                            IconButton(onClick = {
                                discoveryManager.startDiscovery()
                                if (remote.isSignedIn) {
                                    scope.launch {
                                        val devs = withContext(Dispatchers.IO) { registryRepo.listAuthorizedDevices() }
                                        ServerState.updateRemote { it.copy(devices = devs) }
                                        RemoteSessionService.activeInstance?.refreshOnlinePeers()
                                    }
                                }
                            }) { Icon(Icons.Default.Refresh, contentDescription = "Scan devices") }
                            Button(
                                colors = ButtonDefaults.buttonColors(containerColor = AirBlue),
                                onClick = { showCodeConnectModal = true }
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Code")
                            }
                        }
                    }

                    // Nearby Wi-Fi Phones
                    uiState.discoveredPeers.forEach { peer ->
                        DeviceRowCard(
                            name = peer.serviceName,
                            subtitle = "Nearby Wi-Fi · ${peer.host}:${peer.port}",
                            online = true,
                            actionLabel = "Connect",
                            onAction = { selectedNearbyForPin = peer }
                        )
                    }

                    // Account Cloud Devices
                    remote.devices.forEach { dev ->
                        DeviceRowCard(
                            name = dev.deviceName,
                            subtitle = if (dev.isOnline) "Online via Cloud Account" else "Cloud Account Device",
                            online = dev.isOnline,
                            actionLabel = if (remote.isStandbyActive) "Connect" else "Enable Cloud",
                            secondaryActionLabel = if (!dev.isOnline && remote.isSignedIn) "Wake" else null,
                            onSecondaryAction = {
                                scope.launch {
                                    val res = registryRepo.sendBestEffortWake(remote.apiBaseUrl, dev.deviceId)
                                    res.onSuccess { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
                                        .onFailure { err -> Toast.makeText(context, err.message ?: "Wake unavailable", Toast.LENGTH_SHORT).show() }
                                }
                            },
                            onAction = {
                                if (!remote.isStandbyActive) {
                                    ContextCompat.startForegroundService(
                                        context,
                                        Intent(context, RemoteSessionService::class.java).apply {
                                            action = RemoteSessionService.ACTION_START_STANDBY
                                        }
                                    )
                                } else {
                                    RemoteSessionService.activeInstance?.initiateRemoteConnection(dev.deviceId)
                                    onOpenController()
                                }
                            }
                        )
                    }

                    if (uiState.discoveredPeers.isEmpty() && remote.devices.isEmpty()) {
                        Text(
                            "Turn on 'Share This Phone' on your child device (or sign in with the same email), then tap Scan or '+ Code'.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceRowCard(
    name: String,
    subtitle: String,
    online: Boolean,
    actionLabel: String,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    onAction: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(if (online) AirEmerald.copy(alpha = 0.2f) else Color.Gray.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.PhoneAndroid,
                        contentDescription = null,
                        tint = if (online) AirEmerald else Color.Gray,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(name, fontWeight = FontWeight.SemiBold)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    OutlinedButton(onClick = onSecondaryAction) { Text(secondaryActionLabel) }
                }
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = AirEmerald),
                    onClick = onAction
                ) { Text(actionLabel) }
            }
        }
    }
}

@Composable
private fun ToolsGridTab(
    onRequestScreenMirror: () -> Unit,
    onRequestCameraMicPermissions: () -> Unit,
    onPickFilesToSend: ((List<Uri>) -> Unit) -> Unit,
    onOpenController: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val localPeer by LocalPeerSessionManager.state.collectAsState()
    val isRemoteConnected =
        uiState.remote.phase == RemotePhase.CONNECTED_P2P || uiState.remote.phase == RemotePhase.CONNECTED_TURN

    var showCameraSheet by remember { mutableStateOf(false) }
    var showClipboardModal by remember { mutableStateOf(false) }
    var showNotifsModal by remember { mutableStateOf(false) }

    if (showCameraSheet) {
        val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        AlertDialog(
            onDismissRequest = { showCameraSheet = false },
            title = { Text("Phone Camera & Microphone") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (!hasCam) {
                            "Grant Camera (and Mic) permission so PC Browser or Parent App can stream Rear/Front camera."
                        } else if (uiState.isCameraActive) {
                            "${if (uiState.isCameraFront) "Front" else "Rear"} Camera is LIVE for connected PC/Parent!"
                        } else {
                            "Start local Camera + Mic feed now or leave ready for PC/Parent connection."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (!hasCam || !hasMic) {
                        Button(onClick = onRequestCameraMicPermissions, modifier = Modifier.fillMaxWidth()) {
                            Text("Grant Camera & Mic Permission")
                        }
                    }
                    if (hasCam) {
                        if (!uiState.isCameraActive) {
                            Button(
                                colors = ButtonDefaults.buttonColors(containerColor = AirEmerald),
                                onClick = {
                                    if (!uiState.isRunning) {
                                        ContextCompat.startForegroundService(context, Intent(context, LocalServerService::class.java))
                                    }
                                    ContextCompat.startForegroundService(
                                        context,
                                        Intent(context, LocalCameraService::class.java).apply {
                                            action = LocalCameraService.ACTION_START
                                            putExtra(LocalCameraService.EXTRA_FRONT, false)
                                            putExtra(LocalCameraService.EXTRA_AUDIO, hasMic)
                                        }
                                    )
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Start Rear Camera" + if (hasMic) " + Mic" else "") }

                            OutlinedButton(
                                onClick = {
                                    if (!uiState.isRunning) {
                                        ContextCompat.startForegroundService(context, Intent(context, LocalServerService::class.java))
                                    }
                                    ContextCompat.startForegroundService(
                                        context,
                                        Intent(context, LocalCameraService::class.java).apply {
                                            action = LocalCameraService.ACTION_START
                                            putExtra(LocalCameraService.EXTRA_FRONT, true)
                                            putExtra(LocalCameraService.EXTRA_AUDIO, hasMic)
                                        }
                                    )
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Start Front Camera" + if (hasMic) " + Mic" else "") }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        context.startService(
                                            Intent(context, LocalCameraService::class.java).apply {
                                                action = LocalCameraService.ACTION_SWITCH
                                            }
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.Cameraswitch, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text("Flip")
                                }
                                OutlinedButton(
                                    onClick = {
                                        context.startService(
                                            Intent(context, LocalCameraService::class.java).apply {
                                                action = LocalCameraService.ACTION_TORCH
                                                putExtra(LocalCameraService.EXTRA_TORCH, !uiState.isTorchOn)
                                            }
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        if (uiState.isTorchOn) Icons.Default.FlashlightOff else Icons.Default.FlashlightOn,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.size(4.dp))
                                    Text(if (uiState.isTorchOn) "Flash Off" else "Flash")
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        context.startService(
                                            Intent(context, LocalCameraService::class.java).apply {
                                                action = LocalCameraService.ACTION_AUDIO
                                                putExtra(LocalCameraService.EXTRA_AUDIO, !uiState.isCameraAudioEnabled)
                                            }
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        if (uiState.isCameraAudioEnabled) Icons.Default.Mic else Icons.Default.MicOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.size(4.dp))
                                    Text(if (uiState.isCameraAudioEnabled) "Mic On" else "Mic Off")
                                }
                                Button(
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                    onClick = {
                                        context.startService(
                                            Intent(context, LocalCameraService::class.java).apply {
                                                action = LocalCameraService.ACTION_STOP
                                            }
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Stop") }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showCameraSheet = false }) { Text("Done") } }
        )
    }

    if (showClipboardModal) {
        var clipText by remember { mutableStateOf(ClipboardHelper.readClipboardText(context)) }
        AlertDialog(
            onDismissRequest = { showClipboardModal = false },
            title = { Text("Clipboard Sync") },
            text = {
                OutlinedTextField(
                    value = clipText,
                    onValueChange = { clipText = it },
                    label = { Text("Phone Clipboard Text") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    ClipboardHelper.setClipboardText(context, clipText)
                    Toast.makeText(context, "Clipboard updated", Toast.LENGTH_SHORT).show()
                    showClipboardModal = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showClipboardModal = false }) { Text("Cancel") } }
        )
    }

    if (showNotifsModal) {
        val supported = NotificationSyncService.isSupported()
        val enabled = NotificationSyncService.isEnabled(context)
        AlertDialog(
            onDismissRequest = { showNotifsModal = false },
            title = { Text("Notification Sync") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!supported) {
                        Text("Unavailable in Sideload Build (Play Protect strips notification listeners on internet sideloads). Install the Play build for live notification mirroring.")
                    } else if (!enabled) {
                        Text("Allow AirLink Notification Access so alerts mirror safely to your PC or Parent device.")
                        Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }) { Text("Enable Notification Access") }
                    } else if (uiState.notifications.isEmpty()) {
                        Text("Notification Sync is active. New alerts will appear here.")
                    } else {
                        uiState.notifications.take(8).forEach { n ->
                            Text("${n.app}: ${n.title} — ${n.text}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showNotifsModal = false }) { Text("Close") } }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Toolbox", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                if (localPeer.isConnected || isRemoteConnected) {
                    "Currently connected to another phone — tap any tool to control it."
                } else {
                    "Simple 1-tap controls for Camera, Mic, Screen Mirror & File Transfer."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                AirDroidToolTile(
                    title = "Remote Camera",
                    subtitle = if (uiState.isCameraActive) "Camera Live" else "Rear / Front + Mic",
                    icon = Icons.Default.Videocam,
                    accent = AirEmerald,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (localPeer.isConnected || isRemoteConnected) onOpenController()
                        else showCameraSheet = true
                    }
                )
                AirDroidToolTile(
                    title = "Screen Mirror",
                    subtitle = if (uiState.isScreenMirroring) "Mirroring Active" else "View Phone Screen",
                    icon = Icons.Default.Cast,
                    accent = AirBlue,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (localPeer.isConnected || isRemoteConnected) {
                            onOpenController()
                        } else if (uiState.isScreenMirroring) {
                            context.startService(Intent(context, ScreenMirrorService::class.java).apply { action = ScreenMirrorService.ACTION_STOP })
                        } else {
                            if (!uiState.isRunning) {
                                ContextCompat.startForegroundService(context, Intent(context, LocalServerService::class.java))
                            }
                            onRequestScreenMirror()
                        }
                    }
                )
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                AirDroidToolTile(
                    title = "Send Files",
                    subtitle = "Photos, Video, APK",
                    icon = Icons.Default.Upload,
                    accent = AirOrange,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (localPeer.isConnected) {
                            onPickFilesToSend { uris -> uris.forEach { LocalPeerSessionManager.uploadUri(context, it) } }
                        } else if (isRemoteConnected) {
                            onPickFilesToSend { uris -> uris.forEach { RemoteSessionService.activeInstance?.uploadUriRemotely(it) } }
                        } else {
                            val peer = uiState.discoveredPeers.firstOrNull()
                            if (peer == null) {
                                Toast.makeText(context, "Connect a phone or open PC link first", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Open Connect tab to pick ${peer.serviceName}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                )
                AirDroidToolTile(
                    title = "Notifications",
                    subtitle = if (NotificationSyncService.isSupported()) "Synced Alerts" else "Sideload Restricted",
                    icon = Icons.Default.Notifications,
                    accent = AirPurple,
                    modifier = Modifier.weight(1f),
                    onClick = { showNotifsModal = true }
                )
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                AirDroidToolTile(
                    title = "Mic & Audio",
                    subtitle = if (uiState.isCameraAudioEnabled) "Mic Streaming" else "One-Way Listen",
                    icon = Icons.Default.Mic,
                    accent = Color(0xFFEC4899),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (localPeer.isConnected || isRemoteConnected) onOpenController()
                        else showCameraSheet = true
                    }
                )
                AirDroidToolTile(
                    title = "Clipboard",
                    subtitle = "Sync Text to PC",
                    icon = Icons.Default.ContentCopy,
                    accent = Color(0xFF14B8A6),
                    modifier = Modifier.weight(1f),
                    onClick = { showClipboardModal = true }
                )
            }
        }

        // Camera Error Banner if user denied or background restricted
        if (uiState.cameraError.isNotBlank()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Text(
                        uiState.cameraError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AirDroidToolTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(24.dp))
            }
            Column {
                Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun LocalFilesAndMediaScreen() {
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
                        withContext(Dispatchers.Main) {
                            renameItem = null
                            reload()
                        }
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
                            withContext(Dispatchers.Main) {
                                deleteItem = null
                                reload()
                            }
                        }
                    }
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteItem = null }) { Text("Cancel") } }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Device Files", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                IconButton(onClick = { reload() }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
            }
        }
        item {
            val cats = listOf("airlink" to "AirLink", "images" to "Photos", "videos" to "Videos", "audio" to "Music", "apps" to "Apps")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(cats) { (key, label) ->
                    val sel = category == key
                    if (sel) {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = AirEmerald),
                            onClick = {}
                        ) { Text(label) }
                    } else {
                        OutlinedButton(onClick = { category = key }) { Text(label) }
                    }
                }
            }
        }
        if (category == "apps") {
            items(apps) { app ->
                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("${app.appName} (v${app.versionName})", fontWeight = FontWeight.SemiBold)
                        Text("${app.packageName} · ${formatHumanBytes(app.apkSizeBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            if (files.isEmpty()) {
                item { Text("No files found in this category.", style = MaterialTheme.typography.bodySmall) }
            } else {
                items(files) { item ->
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { openStoredFile(context, item) },
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, fontWeight = FontWeight.Medium)
                                Text(formatHumanBytes(item.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (category == "airlink") {
                                Row {
                                    IconButton(onClick = {
                                        renameItem = item
                                        renameInput = item.name
                                    }) { Icon(Icons.Default.Edit, contentDescription = "Rename") }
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
private fun MeAndSettingsTab(
    billingManager: BillingManager,
    authRepo: FirebaseAuthRepository,
    registryRepo: DeviceRegistryRepository,
    remotePrefs: android.content.SharedPreferences,
    onRequestMediaPermissions: () -> Unit,
    onRequestCameraMicPermissions: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val privacyPrefs = remember { NotificationPrivacyPrefs(context) }
    var privacyConfig by remember { mutableStateOf(privacyPrefs.load()) }
    var showAdvanced by remember { mutableStateOf(false) }

    var wssUrlInput by remember { mutableStateOf(remote.signalingUrl.ifBlank { BuildConfig.REMOTE_SIGNALING_WSS_URL }) }
    var apiUrlInput by remember { mutableStateOf(remote.apiBaseUrl.ifBlank { BuildConfig.REMOTE_API_BASE_URL }) }

    val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val notifEnabled = NotificationSyncService.isEnabled(context)

    val products by billingManager.products.collectAsState()
    val billingStatus by billingManager.statusMessage.collectAsState()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Account & Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }

        // Account Card
        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Account", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (remote.isSignedIn) {
                        Text(remote.userEmail, fontWeight = FontWeight.SemiBold)
                        Text("Device ID: ${remote.localDeviceId}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = {
                            context.startService(Intent(context, RemoteSessionService::class.java).apply { action = RemoteSessionService.ACTION_STOP })
                            authRepo.signOut()
                            ServerState.updateRemote { it.copy(isSignedIn = false, uid = "", userEmail = "", devices = emptyList(), activePairingCode = "") }
                        }) { Text("Sign Out") }
                    } else {
                        Text(
                            if (remote.isFirebaseConfigured) "Sign in from the Connect tab using your email."
                            else "Local Wi-Fi works immediately without cloud sign-in.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }

        // Permissions Checklist
        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Permissions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                    PermissionRow("Camera (Rear & Front)", hasCamera, onRequestCameraMicPermissions)
                    PermissionRow("Microphone (Remote Audio)", hasMic, onRequestCameraMicPermissions)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Photos & Media", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onRequestMediaPermissions) { Text("Verify") }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Notification Sync", style = MaterialTheme.typography.bodyMedium)
                            if (!NotificationSyncService.isSupported()) {
                                Text("Excluded in Sideload APK", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (NotificationSyncService.isSupported()) {
                            if (notifEnabled) {
                                Text("Enabled", color = AirEmerald, fontWeight = FontWeight.SemiBold)
                            } else {
                                TextButton(onClick = {
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                }) { Text("Allow") }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Hide Sensitive Notification Text")
                            Text("Mask OTP & private message content", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = privacyConfig.hideSensitiveBody,
                            onCheckedChange = { hide ->
                                privacyPrefs.setHideSensitiveBody(hide)
                                privacyConfig = privacyPrefs.load()
                            }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow Remote Connections")
                            Text("Require consent prompt before viewing", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = remote.remoteAccessAllowed,
                            onCheckedChange = { allow -> ServerState.updateRemote { it.copy(remoteAccessAllowed = allow) } }
                        )
                    }
                }
            }
        }

        // Clean Pro Card
        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Star, contentDescription = null, tint = AirOrange)
                        Text("AirLink Pro", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text("Batch ZIP downloads & multi-device remote tools.", style = MaterialTheme.typography.bodySmall)
                    val mPrice = billingManager.getFormattedPrice(BillingManager.PRODUCT_MONTHLY, "Monthly")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = activity != null,
                            onClick = { activity?.let { billingManager.launchPurchase(it, BillingManager.PRODUCT_MONTHLY) } }
                        ) { Text("Upgrade ($mPrice)") }
                        OutlinedButton(onClick = { billingManager.restorePurchases() }) { Text("Restore") }
                    }
                    billingStatus?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    if (products.isEmpty()) {
                        Text("Store offers appear after Play Console setup.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        // Collapsible Advanced & Server Diagnostics (hidden cleanly unless expanded)
        item {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { showAdvanced = !showAdvanced },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Settings, contentDescription = null)
                            Text("Advanced Server & Diagnostics", fontWeight = FontWeight.SemiBold)
                        }
                        Icon(
                            if (showAdvanced) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                            contentDescription = "Expand"
                        )
                    }

                    if (showAdvanced) {
                        OutlinedTextField(
                            value = wssUrlInput,
                            onValueChange = { wssUrlInput = it },
                            label = { Text("Signaling WSS URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = apiUrlInput,
                            onValueChange = { apiUrlInput = it },
                            label = { Text("Signaling HTTPS URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(onClick = {
                            remotePrefs.edit()
                                .putString("wss_url", wssUrlInput.trim())
                                .putString("api_url", apiUrlInput.trim())
                                .apply()
                            ServerState.updateRemote {
                                it.copy(signalingUrl = wssUrlInput.trim(), apiBaseUrl = apiUrlInput.trim())
                            }
                            Toast.makeText(context, "Saved server URLs", Toast.LENGTH_SHORT).show()
                        }) { Text("Save Server URLs") }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val isAuto = remote.iceTransportMode == IceTransportMode.AUTO_ALL
                            if (isAuto) {
                                Button(onClick = {}) { Text("ICE: Auto P2P+TURN") }
                                OutlinedButton(onClick = {
                                    ServerState.updateRemote { it.copy(iceTransportMode = IceTransportMode.FORCE_RELAY) }
                                }) { Text("Force TURN") }
                            } else {
                                OutlinedButton(onClick = {
                                    ServerState.updateRemote { it.copy(iceTransportMode = IceTransportMode.AUTO_ALL) }
                                }) { Text("Auto P2P") }
                                Button(onClick = {}) { Text("ICE: Forced TURN") }
                            }
                        }

                        if (BuildConfig.DEBUG) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Debug Pro Mode (QA)")
                                Switch(checked = uiState.isDebugProEnabled, onCheckedChange = { ServerState.setDebugPro(it) })
                            }
                        }

                        Text("Recent Session Audit (${remote.auditLogs.size})", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall)
                        remote.auditLogs.take(5).forEach { log ->
                            Text("${log.event}: ${log.detail}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, onRequest: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        if (granted) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = AirEmerald, modifier = Modifier.size(16.dp))
                Text("Granted", color = AirEmerald, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            TextButton(onClick = onRequest) { Text("Allow") }
        }
    }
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
