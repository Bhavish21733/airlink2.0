package com.airlink.transfer.model

import com.airlink.transfer.remote.model.RemoteUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SyncedNotification(
    val app: String,
    val title: String,
    val text: String,
    val timestamp: Long,
    val packageName: String = "",
    val key: String = ""
)

data class NearbyPeer(
    val serviceName: String,
    val host: String,
    val port: Int
) {
    val baseUrl: String get() = "http://$host:$port"
}

data class ServerUiState(
    val isRunning: Boolean = false,
    val isScreenMirroring: Boolean = false,
    val isCameraActive: Boolean = false,
    val isCameraFront: Boolean = false,
    val isCameraAudioEnabled: Boolean = false,
    val isMicOnlyActive: Boolean = false,
    val isTorchOn: Boolean = false,
    val cameraError: String = "",
    val serverUrl: String = "",
    val pin: String = "",
    val isProPurchased: Boolean = false,
    val isDebugProEnabled: Boolean = false,
    val notifications: List<SyncedNotification> = emptyList(),
    val clipboardText: String = "",
    val discoveredPeers: List<NearbyPeer> = emptyList(),
    val filesTransferredCount: Int = 0,
    val bytesTransferredTotal: Long = 0L,
    val remote: RemoteUiState = RemoteUiState()
) {
    val isPro: Boolean get() = isProPurchased || isDebugProEnabled
}

object ServerState {
    private val _state = MutableStateFlow(ServerUiState())
    val state: StateFlow<ServerUiState> = _state.asStateFlow()

    fun setRunning(running: Boolean, url: String = "", pin: String = "") {
        _state.update {
            it.copy(
                isRunning = running,
                serverUrl = url,
                pin = pin
            )
        }
    }

    fun setScreenMirroring(active: Boolean) {
        _state.update { it.copy(isScreenMirroring = active) }
    }

    fun setLocalCamera(
        active: Boolean,
        front: Boolean,
        audio: Boolean,
        torch: Boolean,
        error: String = "",
        micOnly: Boolean = false
    ) {
        _state.update {
            it.copy(
                isCameraActive = active,
                isCameraFront = front,
                isCameraAudioEnabled = audio,
                isMicOnlyActive = micOnly,
                isTorchOn = torch,
                cameraError = error
            )
        }
    }

    fun setPro(isPro: Boolean) {
        _state.update { it.copy(isProPurchased = isPro) }
    }

    fun setDebugPro(enabled: Boolean) {
        _state.update { it.copy(isDebugProEnabled = enabled) }
    }

    fun addNotification(item: SyncedNotification) {
        _state.update { current ->
            val updated = (listOf(item) + current.notifications).take(40)
            current.copy(notifications = updated)
        }
    }

    fun clearNotifications() {
        _state.update { it.copy(notifications = emptyList()) }
    }

    fun setClipboardText(text: String) {
        _state.update { it.copy(clipboardText = text) }
    }

    fun addPeer(peer: NearbyPeer) {
        _state.update { current ->
            val filtered = current.discoveredPeers.filterNot { it.serviceName == peer.serviceName }
            current.copy(discoveredPeers = filtered + peer)
        }
    }

    fun removePeer(serviceName: String) {
        _state.update { current ->
            current.copy(
                discoveredPeers = current.discoveredPeers.filterNot { it.serviceName == serviceName }
            )
        }
    }

    fun clearPeers() {
        _state.update { it.copy(discoveredPeers = emptyList()) }
    }

    fun recordTransfer(bytes: Long) {
        _state.update {
            it.copy(
                filesTransferredCount = it.filesTransferredCount + 1,
                bytesTransferredTotal = it.bytesTransferredTotal + bytes
            )
        }
    }

    fun updateRemote(transform: (RemoteUiState) -> RemoteUiState) {
        _state.update { current ->
            current.copy(remote = transform(current.remote))
        }
    }
}
