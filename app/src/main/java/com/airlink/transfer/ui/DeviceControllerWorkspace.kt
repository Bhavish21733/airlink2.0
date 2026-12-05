package com.airlink.transfer.ui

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallMissed
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.network.LocalPeerSessionManager
import com.airlink.transfer.remote.model.RemoteFileSummary
import com.airlink.transfer.remote.model.RemotePhase
import com.airlink.transfer.remote.service.RemoteSessionService
import com.airlink.transfer.service.NotificationSyncService
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Clean AirDroid-style Parent Controller Workspace supporting both Local Wi-Fi (Ktor HTTP + MJPEG + WAV Mic)
 * and Remote Internet Mode (WebRTC Camera/Screen/Files/Notifications).
 */
@Composable
fun DeviceControllerWorkspace(
    initialTool: Int = 0,
    onPickFilesToSend: ((List<android.net.Uri>) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val localState by LocalPeerSessionManager.state.collectAsState()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val isRemoteConnected =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN

    val isLocalMode = localState.isConnected
    var activeTool by remember(initialTool) { mutableIntStateOf(initialTool) } // 0=Mic, 1=Alerts, 2=Calls, 3=Camera, 4=Screen, 5=Files, 6=Apps

    LaunchedEffect(initialTool) {
        activeTool = initialTool
        if (isLocalMode) {
            when (initialTool) {
                1 -> LocalPeerSessionManager.loadNotifications()
                5 -> LocalPeerSessionManager.loadFiles()
                6 -> {
                    LocalPeerSessionManager.loadApps()
                    LocalPeerSessionManager.pullClipboard()
                }
            }
        } else if (isRemoteConnected) {
            when (initialTool) {
                2 -> RemoteSessionService.activeInstance?.sendControlCommand("request_calls_log")
                5 -> RemoteSessionService.activeInstance?.sendControlCommand(
                    "list_files",
                    mapOf("category" to remote.activeFileCategory)
                )
                6 -> {
                    RemoteSessionService.activeInstance?.sendControlCommand("list_apps")
                    RemoteSessionService.activeInstance?.sendControlCommand("get_clipboard")
                }
            }
        }
    }

    val title = if (isLocalMode) localState.deviceName.ifBlank { "Child Phone" } else {
        remote.devices.firstOrNull { it.deviceId == remote.connectedPeerId }?.deviceName ?: remote.connectedPeerId
    }
    val subtitle = if (isLocalMode) {
        val health = if (localState.connectionHealthy) "Wi-Fi Live" else "Reconnecting..."
        "$health · Battery ${localState.batteryPercent}% · ${formatHumanBytes(localState.freeBytes)} free"
    } else {
        val pathSummary = remote.activeIceCandidateType.ifBlank {
            if (remote.isTurnConfigured) "TURN Ready (${remote.turnMode})" else "STUN-only (No TURN)"
        }
        "${remote.phase.label} · $pathSummary"
    }
    val statusNote = if (isLocalMode) localState.statusMessage else remote.statusMessage
    val errorNote = if (isLocalMode) localState.errorMessage else remote.errorMessage

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Connected Device Banner
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF3B5BDB).copy(alpha = 0.12f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF3B5BDB)
                    ) {
                        Icon(
                            Icons.Default.PhoneAndroid,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                    Column {
                        Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Text(subtitle, style = MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedButton(onClick = {
                    if (isLocalMode) {
                        LocalPeerSessionManager.disconnect()
                    } else {
                        RemoteSessionService.activeInstance?.disconnectPeerSession()
                    }
                }) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(4.dp))
                    Text("Disconnect")
                }
            }
        }

        if (statusNote.isNotBlank()) {
            Text(statusNote, style = MaterialTheme.typography.bodySmall, color = Color(0xFF10B981))
        } else if (!isLocalMode && remote.connectionStageDetail.isNotBlank()) {
            Text(remote.connectionStageDetail, style = MaterialTheme.typography.bodySmall, color = Color(0xFF3B5BDB))
        }
        if (errorNote.isNotBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Text(
                    errorNote,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // Focused Tool Selector Strip: Mic, Alerts, Calls first, with optional Camera/Screen/Files/Apps
        val tools = listOf(
            "Mic" to Icons.Default.Mic,
            "Alerts" to Icons.Default.Notifications,
            "Calls" to Icons.Default.Call,
            "Camera" to Icons.Default.Videocam,
            "Screen" to Icons.Default.Cast,
            "Files" to Icons.Default.Folder,
            "Apps" to Icons.Default.Apps
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tools.indices.toList()) { idx ->
                val (label, icon) = tools[idx]
                ToolPill(
                    label = label,
                    icon = icon,
                    selected = activeTool == idx,
                    onClick = {
                        activeTool = idx
                        if (isLocalMode) {
                            when (idx) {
                                1 -> LocalPeerSessionManager.loadNotifications()
                                5 -> LocalPeerSessionManager.loadFiles()
                                6 -> {
                                    LocalPeerSessionManager.loadApps()
                                    LocalPeerSessionManager.pullClipboard()
                                }
                            }
                        } else if (isRemoteConnected) {
                            when (idx) {
                                2 -> RemoteSessionService.activeInstance?.sendControlCommand("request_calls_log")
                                5 -> RemoteSessionService.activeInstance?.sendControlCommand(
                                    "list_files",
                                    mapOf("category" to remote.activeFileCategory)
                                )
                                6 -> {
                                    RemoteSessionService.activeInstance?.sendControlCommand("list_apps")
                                    RemoteSessionService.activeInstance?.sendControlCommand("get_clipboard")
                                }
                            }
                        }
                    }
                )
            }
        }

        when (activeTool) {
            0 -> ControllerMicPanel(isLocalMode = isLocalMode)
            1 -> ControllerAlertsPanel(isLocalMode = isLocalMode)
            2 -> ControllerCallsPanel(isLocalMode = isLocalMode)
            3 -> ControllerCameraPanel(isLocalMode = isLocalMode)
            4 -> ControllerScreenPanel(isLocalMode = isLocalMode)
            5 -> ControllerFilesPanel(isLocalMode = isLocalMode, onPickFilesToSend = onPickFilesToSend)
            6 -> ControllerAppsAndClipboardPanel(isLocalMode = isLocalMode)
        }
    }
}

@Composable
private fun ToolPill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) Color(0xFF3B5BDB) else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Text(
                label,
                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
private fun ControllerMicPanel(isLocalMode: Boolean) {
    val localState by LocalPeerSessionManager.state.collectAsState()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val isRemoteConnected =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN
    val micActiveNow = if (isLocalMode) {
        localState.isMicOnlyActive || localState.isAudioListening
    } else {
        remote.isRemoteAudioOnlyActive
    }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Live Child Microphone (One-Way)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                when {
                    micActiveNow -> "Streaming child microphone live (${remote.audioOutputRoute.uppercase()}, ${remote.remoteAudioGain}x gain)."
                    !isLocalMode && remote.childAudioStandbyActive -> "Child Audio Standby is armed ✓ — tap Listen anytime, even if Child app is closed."
                    !isLocalMode && !isRemoteConnected -> "Connecting to Child device — once connected, tap Listen below."
                    else -> "Tap below to listen to the Child phone's microphone clearly in real time."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (!isLocalMode && remote.childAudioStandbyActive) Color(0xFF0CA678) else MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = {
                    if (isLocalMode) {
                        if (micActiveNow) LocalPeerSessionManager.stopOneWayAudio()
                        else LocalPeerSessionManager.startOneWayAudio()
                    } else {
                        RemoteSessionService.activeInstance?.sendControlCommand(
                            if (micActiveNow) "stop_audio_view" else "request_audio_view"
                        )
                    }
                },
                enabled = isLocalMode || isRemoteConnected,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (micActiveNow) Color(0xFFE03131) else Color(0xFF1C7ED6)
                )
            ) {
                Icon(if (micActiveNow) Icons.Default.MicOff else Icons.Default.Mic, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(if (micActiveNow) "Stop Listening" else "Listen to Child Microphone")
            }

            if (!isLocalMode) {
                Text("Speaker Output", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val currentRoute = remote.audioOutputRoute
                    val compactPad = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                    OutlinedButton(
                        onClick = { RemoteSessionService.activeInstance?.setAudioOutputRoute("speaker") },
                        contentPadding = compactPad,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            if (currentRoute == "speaker") "Speaker ✓" else "Speaker",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    OutlinedButton(
                        onClick = { RemoteSessionService.activeInstance?.setAudioOutputRoute("earpiece") },
                        contentPadding = compactPad,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            if (currentRoute == "earpiece") "Earpiece ✓" else "Earpiece",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    OutlinedButton(
                        onClick = { RemoteSessionService.activeInstance?.setAudioOutputRoute("bluetooth") },
                        contentPadding = compactPad,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            if (currentRoute == "bluetooth") "Headset ✓" else "Headset",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    OutlinedButton(
                        onClick = { RemoteSessionService.activeInstance?.setRemoteAudioMuted(!remote.isRemoteAudioMuted) },
                        contentPadding = compactPad,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            if (remote.isRemoteAudioMuted) "Unmute" else "Mute",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Text("Voice Boost (Loudness)", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val boostPad = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                    listOf(1.0f to "1x Normal", 2.0f to "2x Clear", 3.0f to "3x Boost").forEach { (gain, label) ->
                        OutlinedButton(
                            onClick = { RemoteSessionService.activeInstance?.setRemoteAudioGain(gain) },
                            contentPadding = boostPad,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                if (remote.remoteAudioGain == gain) "$label ✓" else label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ControllerCallsPanel(isLocalMode: Boolean) {
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val isRemoteConnected =
        remote.phase == RemotePhase.CONNECTED_P2P || remote.phase == RemotePhase.CONNECTED_TURN
    val calls = remote.remoteCalls
    val callState = remote.childCallState

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Child Calls Data (${calls.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (!isLocalMode && isRemoteConnected) {
                    IconButton(onClick = {
                        RemoteSessionService.activeInstance?.sendControlCommand("request_calls_log")
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh call logs")
                    }
                }
            }

            if (callState.state != "IDLE" && callState.updatedAtMs > 0L) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (callState.state == "RINGING") Color(0xFFFFF3BF) else Color(0xFFD3F9D8)
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            if (callState.state == "RINGING") "Child Phone Ringing Now" else "Child Phone On Call",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF111827)
                        )
                        if (callState.number.isNotBlank()) {
                            Text(callState.number, style = MaterialTheme.typography.bodySmall, color = Color(0xFF111827))
                        }
                    }
                }
            }

            if (!isLocalMode && remote.childCallLogSyncSupported == false) {
                Text(
                    "Calls Data (Call Log) is excluded from the Google Play build on the Child phone per Google Play policy. Install the Sideload APK on the Child phone if you want Call Log sync.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (!isLocalMode && !remote.childCallLogGranted && calls.isEmpty()) {
                Text(
                    "Call Log permission is not granted on the Child phone yet. Allow 'Phone & Call Logs' in Child Setup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (!isLocalMode && !remote.childCallSyncEnabled && calls.isEmpty()) {
                Text(
                    "Calls Data sharing is currently turned OFF on the Child phone. Enable 'Share Calls Data with Parent (Opt-In)' in Child Setup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (calls.isEmpty()) {
                Text(
                    "No call logs synced yet. Calls sync automatically when Child receives/makes a call, even with the app closed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                calls.take(40).forEach { call ->
                    val typeIcon = when (call.type) {
                        "OUTGOING" -> Icons.Default.CallMade
                        "MISSED", "REJECTED" -> Icons.Default.CallMissed
                        else -> Icons.Default.CallReceived
                    }
                    val typeColor = when (call.type) {
                        "MISSED", "REJECTED" -> Color(0xFFE03131)
                        "OUTGOING" -> Color(0xFF1C7ED6)
                        else -> Color(0xFF0CA678)
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(typeIcon, contentDescription = call.type, tint = typeColor, modifier = Modifier.size(20.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    call.name.ifBlank { call.number.ifBlank { "Unknown" } },
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                val sub = buildString {
                                    if (call.name.isNotBlank() && call.number.isNotBlank()) {
                                        append(call.number)
                                        append(" · ")
                                    }
                                    append(call.type)
                                    if (call.durationSeconds > 0L) {
                                        append(" · ")
                                        append(formatCallDuration(call.durationSeconds))
                                    }
                                }
                                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (call.timestamp > 0L) {
                                Text(
                                    formatShortTimestamp(call.timestamp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatCallDuration(totalSec: Long): String {
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return if (mins > 0L) "${mins}m ${secs}s" else "${secs}s"
}

private fun formatShortTimestamp(ms: Long): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(ms))
}

@Composable
private fun ControllerCameraPanel(isLocalMode: Boolean) {
    val context = LocalContext.current
    val localState by LocalPeerSessionManager.state.collectAsState()
    val localBitmap by LocalPeerSessionManager.cameraBitmap.collectAsState()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val remoteVideoTrack by RemoteSessionService.remoteVideoTrackFlow.collectAsState()

    var includeMic by remember { mutableStateOf(true) }

    val camActive = if (isLocalMode) localState.isCameraActive else remote.isRemoteCameraActive
    val isFront = if (isLocalMode) localState.isCameraFront else remote.isCameraFront
    val isTorch = if (isLocalMode) localState.isTorchOn else remote.isTorchOn
    val isAudioOn = if (isLocalMode) localState.isAudioListening || localState.isCameraAudioEnabled else remote.isCameraAudioEnabled

    DisposableEffect(isLocalMode) {
        onDispose {
            if (isLocalMode) {
                LocalPeerSessionManager.stopCameraStream()
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (camActive) {
                        "${if (isFront) "Front" else "Rear"} Camera Live"
                    } else {
                        "Remote Camera & Mic"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (isLocalMode) {
                    IconButton(onClick = { LocalPeerSessionManager.refreshStatus() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh camera state")
                    }
                }
            }

            if (!camActive) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = includeMic, onCheckedChange = { includeMic = it })
                    Text("Listen to child microphone audio", style = MaterialTheme.typography.bodyMedium)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            if (isLocalMode) {
                                LocalPeerSessionManager.startRemoteCamera(front = false, includeAudio = includeMic)
                            } else {
                                RemoteSessionService.activeInstance?.sendControlCommand(
                                    "request_camera_view",
                                    mapOf("front" to false, "includeAudio" to includeMic, "resolution" to "720p")
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B5BDB))
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = null)
                        Spacer(Modifier.size(6.dp))
                        Text("Rear Camera")
                    }
                    OutlinedButton(
                        onClick = {
                            if (isLocalMode) {
                                LocalPeerSessionManager.startRemoteCamera(front = true, includeAudio = includeMic)
                            } else {
                                RemoteSessionService.activeInstance?.sendControlCommand(
                                    "request_camera_view",
                                    mapOf("front" to true, "includeAudio" to includeMic, "resolution" to "720p")
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Cameraswitch, contentDescription = null)
                        Spacer(Modifier.size(6.dp))
                        Text("Front Camera")
                    }
                }
                val micActiveNow = if (isLocalMode) {
                    localState.isMicOnlyActive || localState.isAudioListening
                } else {
                    remote.isRemoteAudioOnlyActive
                }
                OutlinedButton(
                    onClick = {
                        if (isLocalMode) {
                            if (micActiveNow) LocalPeerSessionManager.stopOneWayAudio()
                            else LocalPeerSessionManager.startOneWayAudio()
                        } else {
                            RemoteSessionService.activeInstance?.sendControlCommand(
                                if (micActiveNow) "stop_audio_view" else "request_audio_view"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        if (micActiveNow) Icons.Default.Mic else Icons.Default.MicOff,
                        contentDescription = null
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        when {
                            micActiveNow -> "Stop One-Way Audio"
                            !isLocalMode && remote.childAudioStandbyActive -> "One-Way Audio (Child Standby Armed)"
                            else -> "One-Way Audio Only (Mic Listen)"
                        }
                    )
                }
                if (!isLocalMode && (remote.isRemoteAudioOnlyActive || (remote.isRemoteCameraActive && remote.isCameraAudioEnabled))) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val currentRoute = remote.audioOutputRoute
                        OutlinedButton(
                            onClick = { RemoteSessionService.activeInstance?.setAudioOutputRoute("speaker") },
                            modifier = Modifier.weight(1f)
                        ) { Text(if (currentRoute == "speaker") "Speaker ✓" else "Speaker", style = MaterialTheme.typography.labelSmall) }
                        OutlinedButton(
                            onClick = { RemoteSessionService.activeInstance?.setAudioOutputRoute("earpiece") },
                            modifier = Modifier.weight(1f)
                        ) { Text(if (currentRoute == "earpiece") "Earpiece ✓" else "Earpiece", style = MaterialTheme.typography.labelSmall) }
                        OutlinedButton(
                            onClick = { RemoteSessionService.activeInstance?.setAudioOutputRoute("bluetooth") },
                            modifier = Modifier.weight(1f)
                        ) { Text(if (currentRoute == "bluetooth") "Headset ✓" else "Headset", style = MaterialTheme.typography.labelSmall) }
                        OutlinedButton(
                            onClick = { RemoteSessionService.activeInstance?.setRemoteAudioMuted(!remote.isRemoteAudioMuted) },
                            modifier = Modifier.weight(1f)
                        ) { Text(if (remote.isRemoteAudioMuted) "Unmute" else "Mute", style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }

            // Video Stage
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(290.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF0A0F1D)),
                contentAlignment = Alignment.Center
            ) {
                if (isLocalMode) {
                    val bmp = localBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Live child camera feed",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().height(290.dp)
                        )
                    } else {
                        Text(
                            if (camActive) "Opening camera stream..." else "Tap Rear Camera or Front Camera above",
                            color = Color(0xFF94A3B8),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else {
                    val track = remoteVideoTrack
                    val eglCtx = RemoteSessionService.remoteEglContext
                    if (track != null && eglCtx != null && remote.isRemoteCameraActive) {
                        RemoteWebRtcVideoBox(track = track, eglContext = eglCtx, modifier = Modifier.fillMaxWidth().height(290.dp))
                    } else {
                        Text(
                            "Tap Rear/Front Camera. Child device owner approves while AirLink is open.",
                            color = Color(0xFF94A3B8),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }

            if (camActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            if (isLocalMode) {
                                LocalPeerSessionManager.switchRemoteCamera()
                            } else {
                                RemoteSessionService.activeInstance?.sendControlCommand("switch_camera")
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Cameraswitch, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Flip")
                    }

                    if (!isFront) {
                        OutlinedButton(
                            onClick = {
                                if (isLocalMode) {
                                    LocalPeerSessionManager.toggleRemoteTorch()
                                } else {
                                    RemoteSessionService.activeInstance?.sendControlCommand(
                                        "toggle_torch",
                                        mapOf("enabled" to !isTorch)
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                if (isTorch) Icons.Default.FlashlightOff else Icons.Default.FlashlightOn,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.size(4.dp))
                            Text(if (isTorch) "Flash Off" else "Flash")
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            if (isLocalMode) {
                                LocalPeerSessionManager.toggleRemoteAudio()
                            } else {
                                RemoteSessionService.activeInstance?.sendControlCommand(
                                    "toggle_camera_audio",
                                    mapOf("enabled" to !isAudioOn)
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            if (isAudioOn) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.size(4.dp))
                        Text(if (isAudioOn) "Mic On" else "Mic Off")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (isLocalMode) {
                        OutlinedButton(
                            onClick = { LocalPeerSessionManager.captureCameraSnapshot(context) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Save Snapshot")
                        }
                    }
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            if (isLocalMode) {
                                LocalPeerSessionManager.stopRemoteCamera()
                            } else {
                                RemoteSessionService.activeInstance?.sendControlCommand("stop_camera_view")
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Stop Camera")
                    }
                }
            }
        }
    }
}

@Composable
private fun ControllerScreenPanel(isLocalMode: Boolean) {
    val localBitmap by LocalPeerSessionManager.screenBitmap.collectAsState()
    val localState by LocalPeerSessionManager.state.collectAsState()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val remoteVideoTrack by RemoteSessionService.remoteVideoTrackFlow.collectAsState()
    var assistNote by remember { mutableStateOf("") }

    DisposableEffect(isLocalMode) {
        onDispose {
            if (isLocalMode) LocalPeerSessionManager.stopScreenStream()
        }
    }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Live Screen Mirror", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if ((isLocalMode && localState.isScreenStreamViewing) || (!isLocalMode && remote.isRemoteScreenActive)) {
                            MaterialTheme.colorScheme.error
                        } else Color(0xFF00A884)
                    ),
                    onClick = {
                        if (isLocalMode) {
                            if (localState.isScreenStreamViewing) {
                                LocalPeerSessionManager.stopScreenStream()
                            } else {
                                LocalPeerSessionManager.startScreenStream()
                            }
                        } else {
                            val op = if (remote.isRemoteScreenActive) "stop_screen_view" else "request_screen_view"
                            RemoteSessionService.activeInstance?.sendControlCommand(op)
                        }
                    }
                ) {
                    val active = if (isLocalMode) localState.isScreenStreamViewing else remote.isRemoteScreenActive
                    Text(if (active) "Stop View" else "View Screen")
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF0A0F1D)),
                contentAlignment = Alignment.Center
            ) {
                if (isLocalMode) {
                    val bmp = localBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Child phone live screen",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().height(340.dp)
                        )
                    } else {
                        Text(
                            "Tap 'View Screen' above. Make sure 'Screen Mirror' is enabled on child phone.",
                            color = Color(0xFF94A3B8),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                } else {
                    val track = remoteVideoTrack
                    val eglCtx = RemoteSessionService.remoteEglContext
                    if (track != null && eglCtx != null && remote.isRemoteScreenActive) {
                        RemoteWebRtcVideoBox(track = track, eglContext = eglCtx, modifier = Modifier.fillMaxWidth().height(340.dp))
                    } else {
                        Text(
                            "Tap 'View Screen'. Owner accepts Android capture prompt to view live.",
                            color = Color(0xFF94A3B8),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }

            if (!isLocalMode) {
                OutlinedTextField(
                    value = assistNote,
                    onValueChange = { assistNote = it },
                    label = { Text("Send guidance prompt to phone screen") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        RemoteSessionService.activeInstance?.sendControlCommand(
                            "assist_pointer",
                            mapOf("x" to 0.5, "y" to 0.5, "label" to assistNote.ifBlank { "Open Wi-Fi Settings" }, "actionType" to "open_wifi")
                        )
                    }) { Text("Guide: Wi-Fi") }
                    OutlinedButton(onClick = {
                        RemoteSessionService.activeInstance?.sendControlCommand(
                            "assist_pointer",
                            mapOf("x" to 0.5, "y" to 0.5, "label" to assistNote.ifBlank { "Check AirLink Permissions" }, "actionType" to "open_app_settings")
                        )
                    }) { Text("Guide: Permissions") }
                }
            }
        }
    }
}

@Composable
private fun ControllerFilesPanel(
    isLocalMode: Boolean,
    onPickFilesToSend: ((List<android.net.Uri>) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val localState by LocalPeerSessionManager.state.collectAsState()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote

    var localSubTab by remember { mutableStateOf("airlink") }
    var renameTarget by remember { mutableStateOf<RemoteFileSummary?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<RemoteFileSummary?>(null) }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename File") },
            text = {
                OutlinedTextField(value = renameInput, onValueChange = { renameInput = it }, singleLine = true)
            },
            confirmButton = {
                Button(onClick = {
                    val clean = renameInput.trim()
                    if (clean.isNotBlank()) {
                        RemoteSessionService.activeInstance?.sendControlCommand(
                            "rename_file",
                            mapOf("id" to target.id, "newName" to clean, "category" to remote.activeFileCategory)
                        )
                    }
                    renameTarget = null
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete File?") },
            text = { Text("Delete '${target.name}' from the connected phone?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        if (isLocalMode) {
                            LocalPeerSessionManager.deleteFile(target.id)
                        } else {
                            RemoteSessionService.activeInstance?.sendControlCommand(
                                "delete_file",
                                mapOf("id" to target.id, "category" to remote.activeFileCategory)
                            )
                        }
                        deleteTarget = null
                    }
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }
        )
    }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Device Files & Media", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = {
                        onPickFilesToSend { uris ->
                            uris.forEach { uri ->
                                if (isLocalMode) LocalPeerSessionManager.uploadUri(context, uri)
                                else RemoteSessionService.activeInstance?.uploadUriRemotely(uri)
                            }
                        }
                    }) {
                        Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Send")
                    }
                    IconButton(onClick = {
                        if (isLocalMode) {
                            if (localSubTab == "airlink") LocalPeerSessionManager.loadFiles()
                            else LocalPeerSessionManager.loadMedia(localSubTab)
                        } else {
                            RemoteSessionService.activeInstance?.sendControlCommand(
                                "list_files",
                                mapOf("category" to remote.activeFileCategory)
                            )
                        }
                    }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                }
            }

            if (!isLocalMode) {
                remote.activeTransfer?.let { prog ->
                    val frac = if (prog.totalBytes > 0L) {
                        (prog.bytesTransferred.toFloat() / prog.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${prog.direction}: ${prog.fileName}", style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { RemoteSessionService.activeInstance?.cancelActiveTransfer() }) {
                            Icon(Icons.Default.Cancel, contentDescription = "Cancel")
                        }
                    }
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                }
            }

            val categories = if (isLocalMode) {
                listOf("airlink" to "AirLink", "image" to "Photos", "video" to "Videos", "audio" to "Music")
            } else {
                listOf("airlink" to "AirLink", "images" to "Photos", "videos" to "Videos", "audio" to "Music", "documents" to "Docs")
            }
            val currentCat = if (isLocalMode) localSubTab else remote.activeFileCategory

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(categories) { (key, label) ->
                    val selected = currentCat == key
                    if (selected) {
                        Button(onClick = {}) { Text(label) }
                    } else {
                        OutlinedButton(onClick = {
                            if (isLocalMode) {
                                localSubTab = key
                                if (key == "airlink") LocalPeerSessionManager.loadFiles()
                                else LocalPeerSessionManager.loadMedia(key)
                            } else {
                                RemoteSessionService.activeInstance?.sendControlCommand("list_files", mapOf("category" to key))
                            }
                        }) { Text(label) }
                    }
                }
            }

            val itemsList = if (isLocalMode) {
                if (localSubTab == "airlink") localState.files else localState.mediaItems
            } else {
                remote.remoteFiles
            }

            if (itemsList.isEmpty()) {
                Text("No items in this folder yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                itemsList.take(40).forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.name, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                            Text(formatHumanBytes(item.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row {
                            IconButton(onClick = {
                                if (isLocalMode) {
                                    val path = if (localSubTab == "airlink") {
                                        "/api/download?id=${URLEncoder.encode(item.id, "UTF-8")}"
                                    } else {
                                        "/api/media/download?type=${URLEncoder.encode(localSubTab, "UTF-8")}&id=${URLEncoder.encode(item.id, "UTF-8")}"
                                    }
                                    LocalPeerSessionManager.downloadFile(context, path, item.name, item.mimeType)
                                } else {
                                    RemoteSessionService.activeInstance?.sendControlCommand(
                                        "download_file",
                                        mapOf("id" to item.id, "transferId" to UUID.randomUUID().toString())
                                    )
                                }
                            }) { Icon(Icons.Default.Download, contentDescription = "Download") }

                            if (currentCat == "airlink") {
                                if (!isLocalMode) {
                                    IconButton(onClick = {
                                        renameTarget = item
                                        renameInput = item.name
                                    }) { Icon(Icons.Default.Edit, contentDescription = "Rename") }
                                }
                                IconButton(onClick = { deleteTarget = item }) {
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

@Composable
private fun ControllerAppsAndClipboardPanel(isLocalMode: Boolean) {
    val context = LocalContext.current
    val localState by LocalPeerSessionManager.state.collectAsState()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val initialClip = if (isLocalMode) localState.clipboardText else remote.remoteClipboardText
    var clipInput by remember(initialClip) { mutableStateOf(initialClip) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (isLocalMode) {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Shared Clipboard", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = clipInput,
                        onValueChange = { clipInput = it },
                        label = { Text("Text for child phone clipboard") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { LocalPeerSessionManager.pushClipboard(clipInput) }) {
                            Text("Send to Phone")
                        }
                        OutlinedButton(onClick = { LocalPeerSessionManager.pullClipboard() }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Pull from Phone")
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Installed Apps (${localState.apps.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { LocalPeerSessionManager.loadApps() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh apps")
                        }
                    }
                    if (localState.apps.isEmpty()) {
                        Text("Tap refresh to list installed apps on the child phone.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        localState.apps.take(40).forEach { app ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${app.appName} (v${app.versionName})", fontWeight = FontWeight.Medium)
                                    Text("${app.packageName} · ${formatHumanBytes(app.sizeBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = {
                                    val path = "/api/apps/download?package=${URLEncoder.encode(app.packageName, "UTF-8")}"
                                    LocalPeerSessionManager.downloadFile(context, path, "${app.appName}.apk", "application/vnd.android.package-archive")
                                }) { Icon(Icons.Default.Download, contentDescription = "Export APK") }
                            }
                        }
                    }
                }
            }
        } else {
            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Shared Clipboard", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = clipInput,
                        onValueChange = { clipInput = it },
                        label = { Text("Child phone clipboard text") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            RemoteSessionService.activeInstance?.sendControlCommand(
                                "set_clipboard",
                                mapOf("text" to clipInput)
                            )
                            Toast.makeText(context, "Sent clipboard to child phone", Toast.LENGTH_SHORT).show()
                        }) { Text("Send to Child") }
                        OutlinedButton(onClick = {
                            RemoteSessionService.activeInstance?.sendControlCommand("get_clipboard")
                        }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Pull from Child")
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Installed Apps (${remote.remoteApps.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { RemoteSessionService.activeInstance?.sendControlCommand("list_apps") }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh apps")
                        }
                    }
                    if (remote.remoteApps.isEmpty()) {
                        Text("Tap refresh to load apps installed on your child phone.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        remote.remoteApps.take(50).forEach { app ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${app.appName} (v${app.versionName})", fontWeight = FontWeight.Medium)
                                    Text("${app.packageName} · ${formatHumanBytes(app.sizeBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun ControllerAlertsPanel(isLocalMode: Boolean) {
    val localState by LocalPeerSessionManager.state.collectAsState()
    val uiState by ServerState.state.collectAsState()
    val remote = uiState.remote
    val list = if (isLocalMode) localState.notifications else remote.remoteNotifications
    val childSupported = remote.childNotificationSyncSupported
    val supported = if (isLocalMode) {
        localState.notificationSyncSupported
    } else {
        childSupported != false
    }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Synced Notifications (${list.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (isLocalMode) {
                    IconButton(onClick = { LocalPeerSessionManager.loadNotifications() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh notifications")
                    }
                }
            }
            if (!supported) {
                Text(
                    if (isLocalMode) {
                        "Notification Sync is unavailable on Sideload builds (Play Protect restriction). Install the Play build on Child for live alerts."
                    } else {
                        "The connected Child phone is running the Sideload build (which omits Notification Access). Install the Play build on the Child phone to receive notifications here."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (!isLocalMode && childSupported == true && (!remote.childNotificationSyncEnabled || !remote.childNotificationListenerConnected)) {
                Text(
                    when {
                        !remote.childNotificationSyncEnabled -> "Child notification access or sync toggle is currently disabled on Child phone."
                        else -> "Child Notification Listener is disconnected — tap Rebind in Child Phone -> Device Permissions."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (supported && list.isEmpty()) {
                Text("No synced notifications yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (supported) {
                list.take(50).forEach { n ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    n.app.ifBlank { "App" },
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color(0xFF3B5BDB)
                                )
                                if (n.timestamp > 0L) {
                                    Text(
                                        formatShortTimestamp(n.timestamp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (n.title.isNotBlank()) {
                                Text(n.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                            }
                            if (n.text.isNotBlank()) {
                                Text(n.text, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteWebRtcVideoBox(
    track: org.webrtc.VideoTrack,
    eglContext: org.webrtc.EglBase.Context,
    modifier: Modifier = Modifier
) {
    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(eglContext, null)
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
        modifier = modifier
    )
}

fun formatHumanBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = listOf("B", "KB", "MB", "GB")
    var idx = 0
    var v = bytes.toDouble()
    while (v >= 1024.0 && idx < units.lastIndex) {
        v /= 1024.0
        idx++
    }
    return String.format(java.util.Locale.US, "%.1f %s", v, units[idx])
}
