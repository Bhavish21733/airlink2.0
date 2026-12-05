package com.airlink.transfer.remote.signaling

import android.os.Build
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.model.IceConfigBundle
import com.airlink.transfer.remote.model.OnlinePeerInfo
import com.airlink.transfer.remote.model.RemoteRole
import com.airlink.transfer.remote.security.NetworkTransportPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Resilient WebSocket signaling client with:
 * - Exponential backoff + random jitter on transient disconnects / server restarts.
 * - Forced Firebase ID token refresh on 4401 expired/rejected token responses.
 * - Heartbeat ping/pong tracking (lastHeartbeatAtMs) and silent-timeout watchdog.
 */
class SignalingClient(
    private val scope: CoroutineScope,
    private val tokenProvider: suspend (Boolean) -> String?,
    private val deviceId: String,
    private val listener: Listener
) {
    interface Listener {
        fun onAuthenticated(iceConfig: IceConfigBundle)
        fun onOnlinePeers(peers: List<OnlinePeerInfo>)
        fun onPeerOnline(peer: OnlinePeerInfo) {}
        fun onSignalingMessage(type: String, payload: JSONObject)
        fun onPeerOffline(peerDeviceId: String)
        fun onPeerOfflineDetail(
            peerDeviceId: String,
            reason: String,
            sessionId: String?,
            presenceEpoch: Long,
            lastHeartbeatAtMs: Long
        ) {
            onPeerOffline(peerDeviceId)
        }
        fun onReconnecting(attempt: Int, reason: String)
        fun onError(message: String)
        fun onDisconnected()
        fun onHeartbeat(timestampMs: Long) {}
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var desiredConnected = false

    @Volatile
    private var activeWssUrl = ""

    @Volatile
    private var activeRole = RemoteRole.MANAGED

    @Volatile
    private var lastHeartbeatAtMs = 0L

    private var reconnectAttempt = 0
    private var reconnectJob: Job? = null
    private var heartbeatJob: Job? = null

    fun connect(wssUrl: String, role: RemoteRole) {
        val clean = wssUrl.trim()
        if (clean.isBlank()) {
            listener.onError("Signaling server WSS URL is not configured yet.")
            return
        }
        if (!NetworkTransportPolicy.isSecureRemoteUrl(clean)) {
            listener.onError("Signaling URL must use wss:// for public hosts (ws:// is allowed only on local LAN).")
            return
        }
        activeWssUrl = clean
        activeRole = role
        desiredConnected = true
        reconnectAttempt = 0
        reconnectJob?.cancel()
        openSocket(forceTokenRefresh = false)
    }

    fun disconnect() {
        desiredConnected = false
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        heartbeatJob = null
        reconnectAttempt = 0
        runCatching { webSocket?.close(1000, "Client disconnected") }
        webSocket = null
        listener.onDisconnected()
    }

    fun reconnectIfDisconnected() {
        if (desiredConnected && webSocket == null && activeWssUrl.isNotBlank()) {
            reconnectJob?.cancel()
            reconnectAttempt = 0
            openSocket(forceTokenRefresh = false)
        }
    }

    fun isConnectedOrConnecting(wssUrl: String, role: RemoteRole): Boolean {
        return desiredConnected && webSocket != null &&
            activeWssUrl == wssUrl.trim() && activeRole == role
    }

    fun requestOnlinePeers() {
        sendJson(JSONObject().apply { put("type", "list-online-peers") })
    }

    fun sendJson(payload: JSONObject): Boolean {
        val ws = webSocket ?: return false
        return ws.send(payload.toString())
    }

    private fun openSocket(forceTokenRefresh: Boolean) {
        if (!desiredConnected) return
        scope.launch(Dispatchers.IO) {
            val token = tokenProvider(forceTokenRefresh)
            if (token.isNullOrBlank()) {
                if (desiredConnected) {
                    scheduleReconnect("Waiting for valid Firebase authentication token", forceRefresh = true)
                }
                return@launch
            }

            runCatching { webSocket?.cancel() }
            webSocket = null

            val request = Request.Builder().url(activeWssUrl).build()
            webSocket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    val now = System.currentTimeMillis()
                    lastHeartbeatAtMs = now
                    listener.onHeartbeat(now)
                    ws.send(
                        JSONObject().apply {
                            put("type", "auth")
                            put("token", token)
                            put("deviceId", deviceId)
                            put("clientType", "android")
                            put("role", activeRole.wireValue)
                            put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                            put("supportsPresenceEvents", true)
                        }.toString()
                    )
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    handleIncomingMessage(text, ws)
                }

                override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                    ws.close(code, reason)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    if (webSocket === ws) {
                        webSocket = null
                        heartbeatJob?.cancel()
                    }
                    if (code == 4403) {
                        desiredConnected = false
                        listener.onError(reason.ifBlank { "Access denied or revoked by account owner (4403)." })
                        listener.onDisconnected()
                        return
                    }
                    if (desiredConnected) {
                        scheduleReconnect(reason.ifBlank { "Connection closed ($code)" }, forceRefresh = (code == 4401))
                    } else {
                        listener.onDisconnected()
                    }
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    if (webSocket === ws) {
                        webSocket = null
                        heartbeatJob?.cancel()
                    }
                    if (desiredConnected) {
                        scheduleReconnect(t.message ?: "Network unreachable")
                    }
                }
            })
        }
    }

    private fun startHeartbeatWatchdog(ws: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            while (isActive && desiredConnected && webSocket === ws) {
                delay(25_000L)
                if (!desiredConnected || webSocket !== ws) break
                val sent = ws.send(JSONObject().apply { put("type", "ping") }.toString())
                val elapsed = System.currentTimeMillis() - lastHeartbeatAtMs
                if (!sent || elapsed > 75_000L) {
                    runCatching { ws.cancel() }
                    break
                }
            }
        }
    }

    private fun handleIncomingMessage(text: String, ws: WebSocket) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (val type = json.optString("type")) {
            "auth-ok" -> {
                reconnectAttempt = 0
                val now = System.currentTimeMillis()
                lastHeartbeatAtMs = now
                listener.onHeartbeat(now)
                val iceObj = json.optJSONObject("iceConfig") ?: JSONObject()
                listener.onAuthenticated(DeviceRegistryRepository.parseIceConfigJson(iceObj))
                startHeartbeatWatchdog(ws)
            }

            "pong" -> {
                val now = System.currentTimeMillis()
                lastHeartbeatAtMs = now
                listener.onHeartbeat(now)
            }

            "online-peers" -> {
                val arr = json.optJSONArray("peers")
                val peers = mutableListOf<OnlinePeerInfo>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        peers.add(
                            OnlinePeerInfo(
                                deviceId = obj.optString("deviceId"),
                                deviceName = obj.optString("deviceName"),
                                clientType = obj.optString("clientType"),
                                role = obj.optString("role"),
                                lastHeartbeatAtMs = obj.optLong("lastHeartbeatAtMs", 0L),
                                connectedAtMs = obj.optLong("connectedAtMs", 0L),
                                presenceEpoch = obj.optLong("presenceEpoch", 0L)
                            )
                        )
                    }
                }
                listener.onOnlinePeers(peers)
            }

            "peer-online" -> {
                val peer = OnlinePeerInfo(
                    deviceId = json.optString("deviceId"),
                    deviceName = json.optString("deviceName"),
                    clientType = json.optString("clientType"),
                    role = json.optString("role"),
                    lastHeartbeatAtMs = json.optLong("lastHeartbeatAtMs", 0L),
                    connectedAtMs = json.optLong("connectedAtMs", 0L),
                    presenceEpoch = json.optLong("presenceEpoch", 0L)
                )
                if (peer.deviceId.isNotBlank()) {
                    listener.onPeerOnline(peer)
                }
            }

            "peer-offline" -> {
                val deviceId = json.optString("deviceId")
                val reason = json.optString("reason", "")
                val sid = json.optString("sessionId").takeIf { it.isNotBlank() }
                val epoch = json.optLong("presenceEpoch", 0L)
                val lastHb = json.optLong("lastHeartbeatAtMs", 0L)
                listener.onPeerOfflineDetail(
                    peerDeviceId = deviceId,
                    reason = reason,
                    sessionId = sid,
                    presenceEpoch = epoch,
                    lastHeartbeatAtMs = lastHb
                )
            }

            "session-revoked" -> {
                desiredConnected = false
                heartbeatJob?.cancel()
                listener.onError(json.optString("reason", "Session revoked by account owner."))
                runCatching { ws.close(4403, "Revoked") }
            }

            "error" -> {
                val code = json.optInt("code", 0)
                val msg = json.optString("error", "Signaling error")
                if (code == 4401) {
                    scheduleReconnect("Refreshing expired Firebase token...", forceRefresh = true)
                    runCatching { ws.close(4401, "Refreshing token") }
                } else {
                    listener.onError(msg)
                }
            }

            else -> {
                listener.onSignalingMessage(type, json)
            }
        }
    }

    private fun scheduleReconnect(reason: String, forceRefresh: Boolean = false) {
        if (!desiredConnected) return
        if (reconnectJob?.isActive == true) return
        reconnectAttempt++
        val delayMs = computeReconnectDelayMs(reconnectAttempt, Random.nextLong(150L, 1_000L))
        listener.onReconnecting(reconnectAttempt, reason)
        reconnectJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            if (desiredConnected) {
                openSocket(forceTokenRefresh = forceRefresh)
            }
        }
    }

    companion object {
        fun computeReconnectDelayMs(attempt: Int, jitterMs: Long = 0L): Long {
            val exp = (attempt - 1).coerceIn(0, 4)
            val base = (2_000L shl exp).coerceAtMost(32_000L)
            return (base + jitterMs.coerceIn(0L, 1_500L)).coerceAtMost(33_500L)
        }
    }
}
