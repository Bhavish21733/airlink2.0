package com.airlink.transfer.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.network.NearbyDiscoveryManager
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.security.AuditLogStore
import com.airlink.transfer.remote.service.RemoteSessionService
import com.airlink.transfer.remote.ui.RemoteScreen
import com.airlink.transfer.service.LocalServerService
import com.airlink.transfer.service.NotificationSyncService
import com.airlink.transfer.service.ScreenMirrorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    var selectedTab by remember { mutableIntStateOf(0) }
    val state by ServerState.state.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("AirLink", fontWeight = FontWeight.Bold)
                        if (state.isPro) {
                            Spacer(Modifier.size(8.dp))
                            Text(
                                "PRO",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { onToggleDarkMode(!isDarkMode) }) {
                        Icon(
                            imageVector = if (isDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                            contentDescription = "Toggle theme"
                        )
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text("Home") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Wifi, contentDescription = null) },
                    label = { Text("Connect") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Folder, contentDescription = null) },
                    label = { Text("Files") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.Cloud, contentDescription = null) },
                    label = { Text("Remote") }
                )
                NavigationBarItem(
                    selected = selectedTab == 4,
                    onClick = { selectedTab = 4 },
                    icon = { Icon(Icons.Default.Security, contentDescription = null) },
                    label = { Text("Manage") }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when (selectedTab) {
                0 -> HomeDashboardScreen(
                    onNavigateTab = { selectedTab = it },
                    onRequestMediaPermissions = onRequestMediaPermissions
                )
                1 -> ConnectAndNearbyScreen(
                    isRunning = state.isRunning,
                    isScreenMirroring = state.isScreenMirroring,
                    serverUrl = state.serverUrl,
                    pin = state.pin,
                    onRequestScreenMirror = onRequestScreenMirror,
                    onRequestMediaPermissions = onRequestMediaPermissions,
                    onPickFilesToSend = onPickFilesToSend
                )
                2 -> LocalFilesAndMediaScreen()
                3 -> RemoteScreen(
                    onRequestRemoteScreenShare = onRequestRemoteScreenShare,
                    onPickFilesToSend = onPickFilesToSend
                )
                4 -> ManageHubScreen(
                    isPro = state.isPro,
                    isDebugPro = state.isDebugProEnabled,
                    billingManager = billingManager,
                    onRequestMediaPermissions = onRequestMediaPermissions,
                    onRequestCameraMicPermissions = onRequestCameraMicPermissions
                )
            }
        }
    }
}

@Composable
private fun HomeDashboardScreen(
    onNavigateTab: (Int) -> Unit,
    onRequestMediaPermissions: () -> Unit
) {
    val context = LocalContext.current
    val state by ServerState.state.collectAsState()
    val prefs = remember { context.getSharedPreferences("airlink_ui_prefs", Context.MODE_PRIVATE) }
    var showOnboarding by remember { mutableStateOf(!prefs.getBoolean("onboarding_done", false)) }

    val bm = remember { context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager }
    val batteryPct = remember { bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
    val stat = remember { StatFs(Environment.getDataDirectory().path) }
    val freeBytes = stat.availableBytes
    val totalBytes = stat.totalBytes.coerceAtLeast(1L)
    val usedRatio = ((totalBytes - freeBytes).toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)

    if (showOnboarding) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Welcome to AirLink", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("1. Use Connect for zero-cloud Local Wi-Fi PC transfers, media browsing, and phone-to-phone Nearby sharing.")
                Text("2. Use Remote for encrypted internet access (Screen, Camera, Files, Notifications) with explicit device owner consent.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onRequestMediaPermissions) { Text("Setup Media Access") }
                    OutlinedButton(onClick = {
                        prefs.edit().putBoolean("onboarding_done", true).apply()
                        showOnboarding = false
                    }) { Text("Got It") }
                }
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${Build.MANUFACTURER} ${Build.MODEL}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · Battery: $batteryPct%")
            Text("Storage Free: ${formatBytes(freeBytes)} / ${formatBytes(totalBytes)}", style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(progress = { usedRatio }, modifier = Modifier.fillMaxWidth())
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connection Overview", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                text = if (state.isRunning) {
                    "Local Wi-Fi Server: Active (${state.serverUrl} · PIN ${state.pin})"
                } else {
                    "Local Wi-Fi Server: Stopped"
                },
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "Remote Status: ${state.remote.phase.label}" +
                    if (state.remote.connectedPeerId.isNotBlank()) " · Peer: ${state.remote.connectedPeerId}" else "",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "Authorized Remote Devices: ${state.remote.devices.size} · Files Transferred: ${state.filesTransferredCount}",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onNavigateTab(1) }) { Text("Local Wi-Fi") }
                OutlinedButton(onClick = { onNavigateTab(3) }) { Text("Remote Mode") }
                OutlinedButton(onClick = { onNavigateTab(4) }) { Text("Security & Pro") }
            }
        }
    }
}

@Composable
private fun ConnectAndNearbyScreen(
    isRunning: Boolean,
    isScreenMirroring: Boolean,
    serverUrl: String,
    pin: String,
    onRequestScreenMirror: () -> Unit,
    onRequestMediaPermissions: () -> Unit,
    onPickFilesToSend: ((List<Uri>) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by ServerState.state.collectAsState()
    val notifEnabled = NotificationSyncService.isEnabled(context)

    var targetUrl by remember { mutableStateOf("") }
    var targetPin by remember { mutableStateOf("") }
    var transferStatus by remember { mutableStateOf("") }
    var isSending by remember { mutableStateOf(false) }
    val discovery = remember { NearbyDiscoveryManager(context) }

    DisposableEffect(Unit) {
        discovery.startDiscovery()
        onDispose { discovery.stopDiscovery() }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = if (isRunning) "Local Wi-Fi Server Active" else "Local Wi-Fi Transfer (Private LAN)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            if (isRunning && serverUrl.isNotBlank()) {
                Text("Open in PC browser (never exposed to public internet):")
                Text(
                    text = serverUrl,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
                Text("Pairing PIN: $pin", style = MaterialTheme.typography.titleMedium)
                val qr = remember(serverUrl, pin) { generateQrBitmap("$serverUrl/?pin=$pin", 420) }
                qr?.let {
                    Image(bitmap = it, contentDescription = "Connection QR Code", modifier = Modifier.size(180.dp))
                }
            } else {
                Text(
                    "Transfer files, browse media, export APKs, sync notifications, and mirror your screen over local Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Button(
                onClick = {
                    val intent = Intent(context, LocalServerService::class.java)
                    if (isRunning) {
                        intent.action = LocalServerService.ACTION_STOP
                        context.startService(intent)
                    } else {
                        ContextCompat.startForegroundService(context, intent)
                    }
                },
                colors = if (isRunning) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.buttonColors(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isRunning) "Stop Local Server" else "Start Wireless Server")
            }

            if (isRunning) {
                OutlinedButton(
                    onClick = {
                        if (isScreenMirroring) {
                            context.startService(
                                Intent(context, ScreenMirrorService::class.java).apply {
                                    action = ScreenMirrorService.ACTION_STOP
                                }
                            )
                        } else {
                            onRequestScreenMirror()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Cast, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(if (isScreenMirroring) "Stop Local Screen Mirror" else "Start Local Screen Mirror")
                }

                OutlinedButton(
                    onClick = {
                        val text = ClipboardHelper.readClipboardText(context)
                        Toast.makeText(
                            context,
                            if (text.isBlank()) "Clipboard is empty" else "Clipboard synced to PC",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text("Sync Phone Clipboard to PC")
                }
            }
        }
    }

    // Nearby Phone-to-Phone Direct Transfer
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Nearby Phones (Wi-Fi NSD)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = { discovery.startDiscovery() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Scan")
                }
            }
            if (state.discoveredPeers.isEmpty()) {
                Text("Scanning Wi-Fi for AirLink devices... Start server on the receiving phone or enter URL below.", style = MaterialTheme.typography.bodySmall)
            } else {
                state.discoveredPeers.forEach { peer ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { targetUrl = peer.baseUrl },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(peer.serviceName, fontWeight = FontWeight.SemiBold)
                                Text(peer.baseUrl, style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Select", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            OutlinedTextField(
                value = targetUrl,
                onValueChange = { targetUrl = it },
                label = { Text("Receiver URL (http://192.168.x.x:8080)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = targetPin,
                onValueChange = { targetPin = it },
                label = { Text("Receiver 4-digit PIN") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = !isSending && targetUrl.isNotBlank() && targetPin.isNotBlank(),
                onClick = {
                    onPickFilesToSend { uris ->
                        if (uris.isEmpty()) return@onPickFilesToSend
                        scope.launch {
                            isSending = true
                            var sent = 0
                            var lastError: String? = null
                            for (uri in uris) {
                                transferStatus = "Sending ${sent + 1}/${uris.size}..."
                                val res = withContext(Dispatchers.IO) {
                                    NearbyDiscoveryManager.sendUriToPeer(context, targetUrl, targetPin, uri)
                                }
                                if (res.isSuccess) sent++ else lastError = res.exceptionOrNull()?.message
                            }
                            isSending = false
                            transferStatus = if (lastError == null) "Sent $sent file(s)!" else "Sent $sent/${uris.size}: $lastError"
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Send, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(if (isSending) "Sending..." else "Pick & Send Files to Phone")
            }
            if (transferStatus.isNotBlank()) Text(transferStatus, style = MaterialTheme.typography.bodySmall)
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Notifications, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Permissions Quick Setup", fontWeight = FontWeight.SemiBold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (NotificationSyncService.isSupported() && !notifEnabled) {
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }) { Text("Notification Access") }
                }
                OutlinedButton(onClick = onRequestMediaPermissions) { Text("Media Access") }
            }
            if (!NotificationSyncService.isSupported()) {
                Text(
                    "Notification Sync is unavailable in the Sideload build (use Full Play or USB ADB build for Notification Sync).",
                    style = MaterialTheme.typography.bodySmall
                )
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
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("New filename") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            MediaStorageHelper.renameAirLinkFile(context, item.id, renameInput)
                        }
                        renameItem = null
                        reload()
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
            text = { Text("Delete '${item.name}'?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                MediaStorageHelper.deleteAirLinkFile(context, item.id)
                            }
                            deleteItem = null
                            reload()
                        }
                    }
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteItem = null }) { Text("Cancel") } }
        )
    }

    val categories = listOf("airlink", "images", "videos", "audio", "documents", "apps")
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(categories) { cat ->
            if (category == cat) {
                Button(onClick = { category = cat }) { Text(cat.uppercase()) }
            } else {
                OutlinedButton(onClick = { category = cat }) { Text(cat.uppercase()) }
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (category == "apps") "Installed Apps (${apps.size})" else "${category.uppercase()} (${files.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                IconButton(onClick = { reload() }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
            }

            if (category == "apps") {
                apps.forEach { app ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("${app.appName} (v${app.versionName})", fontWeight = FontWeight.Medium)
                            Text("${app.packageName} · ${formatBytes(app.apkSizeBytes)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            } else if (files.isEmpty()) {
                Text("No items found in $category.", style = MaterialTheme.typography.bodySmall)
            } else {
                files.forEach { item ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, fontWeight = FontWeight.Medium)
                                Text(formatBytes(item.size), style = MaterialTheme.typography.bodySmall)
                            }
                            Row {
                                IconButton(onClick = { openStoredFile(context, item) }) {
                                    Icon(Icons.Default.OpenInNew, contentDescription = "Open")
                                }
                                if (category == "airlink") {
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
private fun ManageHubScreen(
    isPro: Boolean,
    isDebugPro: Boolean,
    billingManager: BillingManager,
    onRequestMediaPermissions: () -> Unit,
    onRequestCameraMicPermissions: () -> Unit
) {
    var subTab by remember { mutableIntStateOf(0) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Notifications", "Security", "Pro").forEachIndexed { idx, label ->
            if (subTab == idx) {
                Button(onClick = { subTab = idx }) { Text(label) }
            } else {
                OutlinedButton(onClick = { subTab = idx }) { Text(label) }
            }
        }
    }

    when (subTab) {
        0 -> NotificationsPrivacySection()
        1 -> SecurityAndPermissionsSection(onRequestMediaPermissions, onRequestCameraMicPermissions)
        2 -> ProPlanSection(isPro, isDebugPro, billingManager)
    }
}

@Composable
private fun NotificationsPrivacySection() {
    val context = LocalContext.current
    val state by ServerState.state.collectAsState()
    val privacyPrefs = remember { NotificationPrivacyPrefs(context) }
    var config by remember { mutableStateOf(privacyPrefs.load()) }
    var excludeInput by remember { mutableStateOf("") }
    val listenerEnabled = NotificationSyncService.isEnabled(context)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Notification Sync & Privacy", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (!NotificationSyncService.isSupported()) {
                Text(
                    "Unavailable in Sideload Variant: NotificationListenerService is excluded from this sideload APK so internet-sideloaded installation (WhatsApp/browser) complies with Play Protect Enhanced Fraud Protection. Install the Full Play variant (via Play Internal Testing or USB ADB) to enable Notification Sync.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                Text(
                    if (listenerEnabled) "Listener Permission: Granted" else "Listener Permission: Disabled",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!listenerEnabled) {
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }) { Text("Enable Notification Access") }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Sync Notifications to Remote Sessions")
                Switch(
                    checked = config.syncEnabled,
                    onCheckedChange = {
                        privacyPrefs.setSyncEnabled(it)
                        config = privacyPrefs.load()
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Privacy Mode (Hide Body)")
                    Text("Redacts OTPs & message bodies over remote sync.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = config.hideSensitiveBody,
                    onCheckedChange = {
                        privacyPrefs.setHideSensitiveBody(it)
                        config = privacyPrefs.load()
                    }
                )
            }

            OutlinedTextField(
                value = excludeInput,
                onValueChange = { excludeInput = it },
                label = { Text("Exclude package (e.g. com.whatsapp)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(
                enabled = excludeInput.isNotBlank(),
                onClick = {
                    privacyPrefs.toggleExcludedPackage(excludeInput.trim())
                    config = privacyPrefs.load()
                    excludeInput = ""
                }
            ) { Text("Add / Remove Package Filter") }

            if (config.excludedPackages.isNotEmpty()) {
                Text("Excluded: ${config.excludedPackages.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Recent Device Alerts (${state.notifications.size})", fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { ServerState.clearNotifications() }) { Text("Clear") }
            }
            if (state.notifications.isEmpty()) {
                Text("No notifications captured yet.", style = MaterialTheme.typography.bodySmall)
            } else {
                state.notifications.take(12).forEach { n ->
                    Text("${n.app}: ${n.title} — ${n.text}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SecurityAndPermissionsSection(
    onRequestMediaPermissions: () -> Unit,
    onRequestCameraMicPermissions: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by ServerState.state.collectAsState()
    val remote = state.remote
    val auditStore = remember { AuditLogStore(context) }
    val authRepo = remember { FirebaseAuthRepository(context) }
    val registryRepo = remember { DeviceRegistryRepository(context, authRepo) }

    val camGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val notifGranted = NotificationSyncService.isEnabled(context)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Security & Permissions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Allow Incoming Remote Access")
                    Text("Master kill-switch for remote sessions.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = remote.remoteAccessAllowed,
                    onCheckedChange = { allowed ->
                        ServerState.updateRemote { it.copy(remoteAccessAllowed = allowed) }
                        if (!allowed) RemoteSessionService.activeInstance?.disconnectPeerSession()
                        auditStore.record("REMOTE_ACCESS_TOGGLE", "Allowed=$allowed")
                    }
                )
            }

            Text("Camera: ${if (camGranted) "Granted" else "Not granted"} · Mic: ${if (micGranted) "Granted" else "Not granted"}", style = MaterialTheme.typography.bodySmall)
            Text(
                "Notification Listener: " + when {
                    !NotificationSyncService.isSupported() -> "Unavailable in Sideload variant"
                    notifGranted -> "Granted"
                    else -> "Not granted"
                },
                style = MaterialTheme.typography.bodySmall
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRequestCameraMicPermissions) { Text("Camera/Mic") }
                OutlinedButton(onClick = onRequestMediaPermissions) { Text("Media") }
                if (NotificationSyncService.isSupported()) {
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }) { Text("Alerts") }
                }
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Authorized Devices & Session Revocation", fontWeight = FontWeight.SemiBold)
            if (remote.devices.isEmpty()) {
                Text("No paired remote devices registered.", style = MaterialTheme.typography.bodySmall)
            } else {
                remote.devices.forEach { dev ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dev.deviceName, fontWeight = FontWeight.Medium)
                            Text(dev.deviceId, style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedButton(
                            enabled = remote.apiBaseUrl.isNotBlank() && remote.isSignedIn,
                            onClick = {
                                scope.launch {
                                    val res = registryRepo.revokeDeviceAccess(remote.apiBaseUrl, dev.deviceId)
                                    res.onSuccess { count ->
                                        auditStore.record("DEVICE_REVOKED", "${dev.deviceId} (grants=$count)")
                                        val updated = registryRepo.listAuthorizedDevices()
                                        ServerState.updateRemote {
                                            it.copy(devices = updated, statusMessage = "Revoked ${dev.deviceName}")
                                        }
                                    }.onFailure { err ->
                                        ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Revoke failed") }
                                    }
                                }
                            }
                        ) { Text("Revoke") }
                    }
                }
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Security Audit Log (${remote.auditLogs.size})", fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { auditStore.clear() }) { Text("Clear") }
            }
            val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }
            if (remote.auditLogs.isEmpty()) {
                Text("No security events recorded yet.", style = MaterialTheme.typography.bodySmall)
            } else {
                remote.auditLogs.take(15).forEach { entry ->
                    Text("${fmt.format(Date(entry.timestampMs))} · ${entry.event}: ${entry.detail}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ProPlanSection(
    isPro: Boolean,
    isDebugPro: Boolean,
    billingManager: BillingManager
) {
    val activity = LocalContext.current as? Activity
    val statusMsg by billingManager.statusMessage.collectAsState()
    val monthlyPrice = billingManager.getFormattedPrice(BillingManager.PRODUCT_MONTHLY, "\$1.99 / mo")
    val yearlyPrice = billingManager.getFormattedPrice(BillingManager.PRODUCT_YEARLY, "\$14.99 / yr")

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = if (isPro) "AirLink Pro Active!" else "AirLink Pro — Transparent Pricing",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text("• Free: Local Wi-Fi File Transfer, Photos/Videos/Audio, Nearby Phone-to-Phone, Local Screen Mirror.")
            Text("• Pro: Extended Remote Sessions, Batch ZIP Downloads, Priority Relay Allowance, Remote Camera & Screen, Ad-Free.")
            Text("• Monthly: $monthlyPrice  |  Annual: $yearlyPrice")
        }
    }

    if (!isPro) {
        Button(
            onClick = { activity?.let { billingManager.launchPurchase(it, BillingManager.PRODUCT_MONTHLY) } },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Subscribe Monthly — $monthlyPrice") }

        OutlinedButton(
            onClick = { activity?.let { billingManager.launchPurchase(it, BillingManager.PRODUCT_YEARLY) } },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Subscribe Yearly — $yearlyPrice (Save 37%)") }
    }

    OutlinedButton(
        onClick = { billingManager.restorePurchases() },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Restore Google Play Purchases") }

    if (BuildConfig.DEBUG) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Developer Test Mode (Debug Only)", fontWeight = FontWeight.SemiBold)
                    Text("Simulates Pro entitlement in debug builds only; stripped from release.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = isDebugPro, onCheckedChange = { ServerState.setDebugPro(it) })
            }
        }
    }

    statusMsg?.let { msg ->
        Spacer(Modifier.height(4.dp))
        Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}

private fun openStoredFile(context: Context, item: StoredFileItem) {
    try {
        val uri = item.contentUri ?: item.localFile?.let { file ->
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open with"))
    } catch (_: Exception) {
        Toast.makeText(context, "No app available to open ${item.name}", Toast.LENGTH_SHORT).show()
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    var valNum = bytes.toDouble()
    var idx = 0
    while (valNum >= 1024.0 && idx < units.lastIndex) {
        valNum /= 1024.0
        idx++
    }
    return "%.1f %s".format(valNum, units[idx])
}
