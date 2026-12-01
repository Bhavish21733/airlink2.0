package com.airlink.transfer.remote.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.airlink.transfer.BuildConfig
import com.airlink.transfer.data.ClipboardHelper
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.model.IceTransportMode
import com.airlink.transfer.remote.model.RemoteDeviceSelector
import com.airlink.transfer.remote.model.RemoteFileSummary
import com.airlink.transfer.remote.model.RemotePhase
import com.airlink.transfer.remote.model.RemoteRole
import com.airlink.transfer.remote.security.DiagnosticLogFormatter
import com.airlink.transfer.remote.service.RemoteCameraService
import com.airlink.transfer.remote.service.RemoteScreenShareService
import com.airlink.transfer.remote.service.RemoteSessionService
import kotlinx.coroutines.launch
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import java.util.UUID

@Composable
fun RemoteScreen(
    onRequestRemoteScreenShare: () -> Unit,
    onPickFilesToSend: ((List<Uri>) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val remoteVideoTrack by RemoteSessionService.remoteVideoTrackFlow.collectAsState()

    val authRepo = remember { FirebaseAuthRepository(context) }
    val registryRepo = remember { DeviceRegistryRepository(context, authRepo) }
    val prefs = remember { context.getSharedPreferences("airlink_remote_prefs", 0) }

    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var pairingInput by remember { mutableStateOf("") }
    var assistLabelInput by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<RemoteFileSummary?>(null) }
    var renameNewText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<RemoteFileSummary?>(null) }

    var wssUrlInput by remember {
        mutableStateOf(prefs.getString("wss_url", null) ?: BuildConfig.REMOTE_SIGNALING_WSS_URL)
    }
    var apiUrlInput by remember {
        mutableStateOf(prefs.getString("api_url", null) ?: BuildConfig.REMOTE_API_BASE_URL)
    }

    LaunchedEffect(Unit) {
        val configured = authRepo.isFirebaseConfigured()
        val signedIn = authRepo.isSignedIn()
        val devId = authRepo.getOrCreateDeviceId()
        ServerState.updateRemote {
            it.copy(
                isFirebaseConfigured = configured,
                isSignedIn = signedIn,
                uid = authRepo.currentUid().orEmpty(),
                userEmail = authRepo.currentEmail().orEmpty(),
                localDeviceId = devId,
                signalingUrl = wssUrlInput,
                apiBaseUrl = apiUrlInput
            )
        }
        RemoteSessionService.onScreenShareConsentApproved = onRequestRemoteScreenShare
        if (signedIn) {
            val devices = registryRepo.listAuthorizedDevices()
            ServerState.updateRemote { it.copy(devices = devices) }
        }
    }

    // Explicit owner consent dialog for Session / Screen / Camera requests
    remote.pendingConsent?.let { prompt ->
        val title = when (prompt.requestType) {
            "screen_view" -> "Allow Remote Screen Viewing?"
            "camera_view" -> "Allow Remote Camera Stream?"
            else -> "Allow Remote Connection?"
        }
        val body = when (prompt.requestType) {
            "screen_view" -> "Controller '${prompt.fromDeviceId}' requests view-only screen sharing. Android will also display its system capture prompt."
            "camera_view" -> "Controller '${prompt.fromDeviceId}' requests ${prompt.extraDetail}. Camera privacy indicator will stay visible and you can stop anytime."
            else -> "Device '${prompt.fromDeviceId}' (${prompt.fromClientType}) wants to start an encrypted AirLink session."
        }
        AlertDialog(
            onDismissRequest = { RemoteSessionService.activeInstance?.respondToConsent(false) },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                Button(onClick = { RemoteSessionService.activeInstance?.respondToConsent(true) }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = { RemoteSessionService.activeInstance?.respondToConsent(false) }) {
                    Text("Decline")
                }
            }
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Remote File") },
            text = {
                OutlinedTextField(
                    value = renameNewText,
                    onValueChange = { renameNewText = it },
                    label = { Text("New file name") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    enabled = renameNewText.isNotBlank(),
                    onClick = {
                        RemoteSessionService.activeInstance?.sendControlCommand(
                            "rename_file",
                            mapOf(
                                "id" to target.id,
                                "newName" to renameNewText.trim(),
                                "category" to remote.activeFileCategory
                            )
                        )
                        renameTarget = null
                    }
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Remote File?") },
            text = { Text("Permanently delete '${target.name}' from the managed phone?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        RemoteSessionService.activeInstance?.sendControlCommand(
                            "delete_file",
                            mapOf("id" to target.id, "category" to remote.activeFileCategory)
                        )
                        deleteTarget = null
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            }
        )
    }

    // Supported Remote Assistance Guidance Banner (Displayed on Managed device when Controller guides)
    remote.assistGuidance?.let { guide ->
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Remote Assistance Guidance", fontWeight = FontWeight.Bold)
                Text(guide.label)
                Text(
                    "Pointer Location: (${(guide.xNorm * 100).toInt()}%, ${(guide.yNorm * 100).toInt()}%)",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (guide.actionType) {
                        "open_wifi" -> Button(onClick = {
                            context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                        }) { Text("Open Wi-Fi Settings") }
                        "open_app_settings" -> Button(onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                            )
                        }) { Text("Open App Settings") }
                        "clipboard" -> Button(onClick = {
                            ClipboardHelper.setClipboardText(context, guide.actionValue)
                            Toast.makeText(context, "Copied assistance text", Toast.LENGTH_SHORT).show()
                        }) { Text("Copy Suggested Text") }
                    }
                    OutlinedButton(onClick = {
                        ServerState.updateRemote { it.copy(assistGuidance = null) }
                    }) { Text("Dismiss") }
                }
            }
        }
    }

    if (!remote.isFirebaseConfigured) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Firebase Not Configured in APK", fontWeight = FontWeight.Bold)
                Text(
                    "Add app/google-services.json and remote.properties before compiling for live Remote Mode. Local Wi-Fi mode works without Firebase.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    // Signaling Endpoints Card
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Signaling Backend", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = wssUrlInput,
                onValueChange = { wssUrlInput = it },
                label = { Text("WSS Signaling URL (wss://...)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = apiUrlInput,
                onValueChange = { apiUrlInput = it },
                label = { Text("HTTPS API URL (https://...)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(onClick = {
                prefs.edit()
                    .putString("wss_url", wssUrlInput.trim())
                    .putString("api_url", apiUrlInput.trim())
                    .apply()
                ServerState.updateRemote {
                    it.copy(signalingUrl = wssUrlInput.trim(), apiBaseUrl = apiUrlInput.trim())
                }
                Toast.makeText(context, "Signaling URLs saved", Toast.LENGTH_SHORT).show()
            }) {
                Text("Save Endpoints")
            }
        }
    }

    // Firebase Auth Card
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Remote Account", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (remote.isSignedIn) {
                Text("Signed in: ${remote.userEmail}")
                Text("Device ID: ${remote.localDeviceId}", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    context.startService(
                        Intent(context, RemoteSessionService::class.java).apply {
                            action = RemoteSessionService.ACTION_STOP
                        }
                    )
                    authRepo.signOut()
                    ServerState.updateRemote {
                        it.copy(
                            isSignedIn = false,
                            uid = "",
                            userEmail = "",
                            devices = emptyList(),
                            activePairingCode = ""
                        )
                    }
                }) {
                    Text("Sign Out")
                }
            } else {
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
                    label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = remote.isFirebaseConfigured && email.isNotBlank() && password.length >= 6,
                        onClick = {
                            scope.launch {
                                val res = authRepo.signIn(email, password)
                                res.onSuccess { uid ->
                                    ServerState.updateRemote {
                                        it.copy(
                                            isSignedIn = true,
                                            uid = uid,
                                            userEmail = authRepo.currentEmail().orEmpty(),
                                            errorMessage = ""
                                        )
                                    }
                                    registryRepo.registerCurrentDevice(remote.role)
                                    val devices = registryRepo.listAuthorizedDevices()
                                    ServerState.updateRemote { it.copy(devices = devices) }
                                }.onFailure { err ->
                                    ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Sign in failed") }
                                }
                            }
                        }
                    ) { Text("Sign In") }

                    OutlinedButton(
                        enabled = remote.isFirebaseConfigured && email.isNotBlank() && password.length >= 6,
                        onClick = {
                            scope.launch {
                                val res = authRepo.signUp(email, password)
                                res.onSuccess { uid ->
                                    ServerState.updateRemote {
                                        it.copy(
                                            isSignedIn = true,
                                            uid = uid,
                                            userEmail = authRepo.currentEmail().orEmpty(),
                                            errorMessage = ""
                                        )
                                    }
                                    registryRepo.registerCurrentDevice(remote.role)
                                }.onFailure { err ->
                                    ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Sign up failed") }
                                }
                            }
                        }
                    ) { Text("Create Account") }
                }
            }
        }
    }

    if (remote.isSignedIn) {
        // Role, ICE Mode & Standby
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Connection & Diagnostics", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModeToggleButton("Managed Device", remote.role == RemoteRole.MANAGED) {
                        ServerState.updateRemote { it.copy(role = RemoteRole.MANAGED) }
                    }
                    ModeToggleButton("Controller (Parent)", remote.role == RemoteRole.CONTROLLER) {
                        ServerState.updateRemote { it.copy(role = RemoteRole.CONTROLLER) }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModeToggleButton("Auto P2P + TURN", remote.iceTransportMode == IceTransportMode.AUTO_ALL) {
                        ServerState.updateRemote { it.copy(iceTransportMode = IceTransportMode.AUTO_ALL) }
                    }
                    ModeToggleButton("Force TURN Relay", remote.iceTransportMode == IceTransportMode.FORCE_RELAY) {
                        ServerState.updateRemote { it.copy(iceTransportMode = IceTransportMode.FORCE_RELAY) }
                    }
                }

                Text("Status: ${remote.phase.label}", fontWeight = FontWeight.Medium)
                Text(
                    "TURN Relay: " + if (remote.isTurnConfigured) "Configured (${remote.turnMode})" else "STUN-only (strict NAT/4G may need coturn)",
                    style = MaterialTheme.typography.bodySmall
                )
                if (remote.connectionStageDetail.isNotBlank()) {
                    Text(remote.connectionStageDetail, style = MaterialTheme.typography.bodySmall)
                }
                if (remote.activeIceCandidateType.isNotBlank()) {
                    Text("Active ICE Path: ${remote.activeIceCandidateType}", style = MaterialTheme.typography.bodySmall)
                }
                if (remote.statusMessage.isNotBlank()) {
                    Text(remote.statusMessage, style = MaterialTheme.typography.bodySmall)
                }
                if (remote.errorMessage.isNotBlank()) {
                    Text(remote.errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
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

                Button(
                    onClick = {
                        val intent = Intent(context, RemoteSessionService::class.java)
                        if (remote.isStandbyActive) {
                            intent.action = RemoteSessionService.ACTION_STOP
                            context.startService(intent)
                        } else {
                            ServerState.updateRemote {
                                it.copy(signalingUrl = wssUrlInput.trim(), apiBaseUrl = apiUrlInput.trim())
                            }
                            intent.action = RemoteSessionService.ACTION_START_STANDBY
                            ContextCompat.startForegroundService(context, intent)
                        }
                    },
                    colors = if (remote.isStandbyActive) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CloudDone, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(if (remote.isStandbyActive) "Go Offline (Stop Remote)" else "Go Online on Remote Signaling")
                }
            }
        }

        // Single-use Pairing Code Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Secure Device Pairing (Single-Use)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (remote.role == RemoteRole.MANAGED) {
                    Button(onClick = {
                        scope.launch {
                            val res = registryRepo.createPairingCode(apiUrlInput.trim(), remote.role)
                            res.onSuccess { (code, exp) ->
                                ServerState.updateRemote {
                                    it.copy(activePairingCode = code, pairingExpiresAt = exp, errorMessage = "")
                                }
                            }.onFailure { err ->
                                ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Failed to create code") }
                            }
                        }
                    }) { Text("Generate 8-Char Pairing Code") }

                    if (remote.activePairingCode.isNotBlank()) {
                        Text(
                            text = remote.activePairingCode,
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        Text("Single-use · Expires: ${remote.pairingExpiresAt}", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    OutlinedTextField(
                        value = pairingInput,
                        onValueChange = { pairingInput = it },
                        label = { Text("Enter 8-Char Managed Device Code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = pairingInput.isNotBlank(),
                        onClick = {
                            scope.launch {
                                val res = registryRepo.claimPairingCode(apiUrlInput.trim(), pairingInput)
                                res.onSuccess { name ->
                                    pairingInput = ""
                                    val updated = registryRepo.listAuthorizedDevices()
                                    ServerState.updateRemote {
                                        it.copy(devices = updated, statusMessage = "Paired with $name", errorMessage = "")
                                    }
                                }.onFailure { err ->
                                    ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Claim failed") }
                                }
                            }
                        }
                    ) { Text("Claim & Pair Device") }
                }
            }
        }

        // Managed Active Screen / Camera Quick Revoke Card
        if (remote.role == RemoteRole.MANAGED && (remote.isRemoteScreenActive || remote.isRemoteCameraActive)) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (remote.isRemoteCameraActive) "Remote Camera Stream Active" else "Remote Screen Viewing Active",
                        fontWeight = FontWeight.Bold
                    )
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            if (remote.isRemoteCameraActive) {
                                context.startService(
                                    Intent(context, RemoteCameraService::class.java).apply {
                                        action = RemoteCameraService.ACTION_STOP
                                    }
                                )
                            } else {
                                context.startService(
                                    Intent(context, RemoteScreenShareService::class.java).apply {
                                        action = RemoteScreenShareService.ACTION_STOP
                                    }
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Stop Sharing Immediately") }
                }
            }
        }

        // Controller View: Devices List + Full Remote Session Controls
        if (remote.role == RemoteRole.CONTROLLER) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Authorized Managed Devices", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        IconButton(onClick = {
                            scope.launch {
                                val res = registryRepo.listAuthorizedDevicesResult()
                                res.onSuccess { list ->
                                    ServerState.updateRemote { st ->
                                        st.copy(
                                            devices = RemoteDeviceSelector.mergeAuthorizedDevices(st.devices, list),
                                            errorMessage = ""
                                        )
                                    }
                                    RemoteSessionService.activeInstance?.refreshOnlinePeers()
                                }.onFailure { err ->
                                    ServerState.updateRemote {
                                        it.copy(errorMessage = err.message ?: "Failed to refresh device list")
                                    }
                                }
                            }
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh devices")
                        }
                    }

                    if (remote.devices.isEmpty()) {
                        Text("No managed devices found yet.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        remote.devices.forEach { dev ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        "${dev.deviceName} · ${RemoteDeviceSelector.formatReachabilityBadge(dev.reachabilityState, dev.lastSeenAtMs)}",
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text("${dev.deviceId} · ${dev.platform}", style = MaterialTheme.typography.bodySmall)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = {
                                            scope.launch {
                                                ServerState.updateRemote { it.copy(phase = RemotePhase.WAKING_DEVICE) }
                                                val res = registryRepo.sendBestEffortWake(apiUrlInput.trim(), dev.deviceId)
                                                res.onSuccess { note ->
                                                    ServerState.updateRemote { it.copy(statusMessage = note) }
                                                }.onFailure { err ->
                                                    ServerState.updateRemote { it.copy(errorMessage = err.message ?: "Wake failed") }
                                                }
                                            }
                                        }) { Text("Wake (FCM)") }

                                        Button(
                                            enabled = remote.isStandbyActive,
                                            onClick = {
                                                RemoteSessionService.activeInstance?.initiateRemoteConnection(dev.deviceId)
                                            }
                                        ) { Text("Connect") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Active Remote Session", fontWeight = FontWeight.Bold)
                            OutlinedButton(onClick = {
                                RemoteSessionService.activeInstance?.disconnectPeerSession()
                            }) { Text("Disconnect") }
                        }

                        // Screen & Camera Controls
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val op = if (remote.isRemoteScreenActive) "stop_screen_view" else "request_screen_view"
                                RemoteSessionService.activeInstance?.sendControlCommand(op)
                            }) {
                                Icon(Icons.Default.Cast, contentDescription = null)
                                Spacer(Modifier.size(6.dp))
                                Text(if (remote.isRemoteScreenActive) "Stop Screen" else "Screen View")
                            }

                            Button(onClick = {
                                if (remote.isRemoteCameraActive) {
                                    RemoteSessionService.activeInstance?.sendControlCommand("stop_camera_view")
                                } else {
                                    RemoteSessionService.activeInstance?.sendControlCommand(
                                        "request_camera_view",
                                        mapOf("front" to false, "includeAudio" to false, "resolution" to "720p")
                                    )
                                }
                            }) {
                                Icon(Icons.Default.Videocam, contentDescription = null)
                                Spacer(Modifier.size(6.dp))
                                Text(if (remote.isRemoteCameraActive) "Stop Cam" else "Camera")
                            }
                        }

                        if (remote.isRemoteCameraActive) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    RemoteSessionService.activeInstance?.sendControlCommand("switch_camera")
                                }) {
                                    Icon(Icons.Default.Cameraswitch, contentDescription = null)
                                    Spacer(Modifier.size(4.dp))
                                    Text("Switch")
                                }
                                OutlinedButton(onClick = {
                                    RemoteSessionService.activeInstance?.sendControlCommand(
                                        "toggle_torch",
                                        mapOf("enabled" to !remote.isTorchOn)
                                    )
                                }) {
                                    Icon(Icons.Default.FlashlightOn, contentDescription = null)
                                    Spacer(Modifier.size(4.dp))
                                    Text(if (remote.isTorchOn) "Torch Off" else "Torch On")
                                }
                            }
                        }

                        // Live Remote Video Renderer (Screen or Camera)
                        remoteVideoTrack?.let { track ->
                            val eglCtx = RemoteSessionService.remoteEglContext
                            if (eglCtx != null) {
                                AndroidView(
                                    factory = { ctx ->
                                        SurfaceViewRenderer(ctx).apply {
                                            init(eglCtx, null)
                                            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                                            setEnableHardwareScaler(true)
                                            track.addSink(this)
                                            tag = track
                                        }
                                    },
                                    update = { view ->
                                        val prev = view.tag as? org.webrtc.VideoTrack
                                        if (prev !== track) {
                                            runCatching { prev?.removeSink(view) }
                                            track.addSink(view)
                                            view.tag = track
                                        }
                                    },
                                    onRelease = { view ->
                                        val prev = view.tag as? org.webrtc.VideoTrack
                                        runCatching { prev?.removeSink(view) }
                                        runCatching { track.removeSink(view) }
                                        view.tag = null
                                        runCatching { view.release() }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(340.dp)
                                )
                            }
                        }

                        // Supported Remote Assistance Guidance Sender
                        OutlinedTextField(
                            value = assistLabelInput,
                            onValueChange = { assistLabelInput = it },
                            label = { Text("Remote Assistance Guidance Note") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                RemoteSessionService.activeInstance?.sendControlCommand(
                                    "assist_pointer",
                                    mapOf(
                                        "x" to 0.5,
                                        "y" to 0.5,
                                        "label" to assistLabelInput.ifBlank { "Please check Wi-Fi settings" },
                                        "actionType" to "open_wifi"
                                    )
                                )
                            }) { Text("Guide: Wi-Fi Settings") }
                            OutlinedButton(onClick = {
                                RemoteSessionService.activeInstance?.sendControlCommand(
                                    "assist_pointer",
                                    mapOf(
                                        "x" to 0.5,
                                        "y" to 0.5,
                                        "label" to assistLabelInput.ifBlank { "Check AirLink permissions" },
                                        "actionType" to "open_app_settings"
                                    )
                                )
                            }) { Text("Guide: App Settings") }
                        }

                        // Active File Transfer Progress
                        remote.activeTransfer?.let { prog ->
                            val frac = if (prog.totalBytes > 0L) {
                                (prog.bytesTransferred.toFloat() / prog.totalBytes.toFloat()).coerceIn(0f, 1f)
                            } else 0f
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("${prog.direction}: ${prog.fileName}", style = MaterialTheme.typography.bodySmall)
                                    IconButton(onClick = {
                                        RemoteSessionService.activeInstance?.cancelActiveTransfer()
                                    }) {
                                        Icon(Icons.Default.Cancel, contentDescription = "Cancel transfer")
                                    }
                                }
                                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                            }
                        }

                        // Remote Files Browser with Categories & Operations
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Remote Files", fontWeight = FontWeight.SemiBold)
                            Row {
                                OutlinedButton(onClick = {
                                    onPickFilesToSend { uris ->
                                        uris.forEach { uri ->
                                            RemoteSessionService.activeInstance?.uploadUriRemotely(uri)
                                        }
                                    }
                                }) {
                                    Icon(Icons.Default.Upload, contentDescription = null)
                                    Spacer(Modifier.size(4.dp))
                                    Text("Send")
                                }
                                IconButton(onClick = {
                                    RemoteSessionService.activeInstance?.sendControlCommand(
                                        "list_files",
                                        mapOf("category" to remote.activeFileCategory)
                                    )
                                }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                            }
                        }

                        val categories = listOf("airlink", "images", "videos", "audio", "documents")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(categories) { cat ->
                                ModeToggleButton(cat.uppercase(), remote.activeFileCategory == cat) {
                                    RemoteSessionService.activeInstance?.sendControlCommand(
                                        "list_files",
                                        mapOf("category" to cat)
                                    )
                                }
                            }
                        }

                        remote.remoteFiles.forEach { rf ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(rf.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                Row {
                                    IconButton(onClick = {
                                        RemoteSessionService.activeInstance?.sendControlCommand(
                                            "download_file",
                                            mapOf("id" to rf.id, "transferId" to UUID.randomUUID().toString())
                                        )
                                    }) { Icon(Icons.Default.Download, contentDescription = "Download") }
                                    if (remote.activeFileCategory == "airlink") {
                                        IconButton(onClick = {
                                            renameTarget = rf
                                            renameNewText = rf.name
                                        }) { Icon(Icons.Default.Edit, contentDescription = "Rename") }
                                        IconButton(onClick = { deleteTarget = rf }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete")
                                        }
                                    }
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Notifications, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("Remote Notifications (${remote.remoteNotifications.size})", fontWeight = FontWeight.SemiBold)
                        }
                        remote.remoteNotifications.take(10).forEach { n ->
                            Text("${n.app}: ${n.title} — ${n.text}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeToggleButton(label: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick) { Text(label) }
    }
}
