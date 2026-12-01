package com.airlink.transfer.remote.signaling

import android.os.Build
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.model.IceConfigBundle
import com.airlink.transfer.remote.model.OnlinePeerInfo
import com.airlink.transfer.remote.model.RemoteRole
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
import kotlin.math.min

class SignalingClient(
    private val scope: CoroutineScope,
    private val tokenProvider: suspend (Boolean) -> String?,
    private val deviceId: String,
    private val listener: Listener
) {
    interface Listener {
        fun onAuthenticated(iceConfig: IceConfigBundle)
        fun onOnlinePeers(peers: List<OnlinePeerInfo>)
        fun onSignalingMessage(type: String, payload: JSONObject)
        fun onPeerOffline(peerDeviceId: String)
        fun onReconnecting(attempt: Int, reason: String)
        fun onError(message: String)
        fun onDisconnected()
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var shouldStayConnected = false
    private var activeUrl: String = ""
    private var activeRole: RemoteRole = RemoteRole.MANAGED
    private var reconnectJob: Job? = null
    private var attemptCount = 0

    @Volatile
    private var isSocketOpen = false

    fun connect(wssUrl: String, role: RemoteRole) {
        activeUrl = wssUrl.trim()
        activeRole = role
        if (activeUrl.isBlank()) {
            listener.onError("Signaling WSS URL is not configured.")
            return
        }
        shouldStayConnected = true
        attemptCount = 0
        openSocket(forceTokenRefresh = false)
    }

    fun disconnect() {
        shouldStayConnected = false
        isSocketOpen = false
        reconnectJob?.cancel()
        reconnectJob = null
        webSocket?.close(1000, "User disconnected")
        webSocket = null
        listener.onDisconnected()
    }

    fun reconnectIfDisconnected() {
        if (!shouldStayConnected || isSocketOpen) return
        reconnectJob?.cancel()
        reconnectJob = null
        attemptCount = 0
        openSocket(forceTokenRefresh = false)
    }

    fun requestOnlinePeers() {
        sendJson(JSONObject().put("type", "list-online-peers"))
    }

    fun sendJson(payload: JSONObject): Boolean {
        val ws = webSocket ?: return false
        return ws.send(payload.toString())
    }

    private fun openSocket(forceTokenRefresh: Boolean) {
        scope.launch(Dispatchers.IO) {
            val token = tokenProvider(forceTokenRefresh)
            if (token.isNullOrBlank()) {
                listener.onError("Missing Firebase authentication token.")
                scheduleReconnect("Missing auth token")
                return@launch
            }

            val req = Request.Builder()
                .url(activeUrl)
                .addHeader("Authorization", "Bearer $token")
                .build()

            webSocket?.cancel()
            webSocket = client.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    isSocketOpen = true
                    val authFrame = JSONObject().apply {
                        put("type", "auth")
                        put("token", token)
                        put("deviceId", deviceId)
                        put("clientType", "android")
                        put("role", activeRole.wireValue)
                        put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                    }
                    ws.send(authFrame.toString())
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    handleIncomingMessage(text)
                }

                override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                    ws.close(1000, null)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    isSocketOpen = false
                    if (shouldStayConnected) {
                        scheduleReconnect("Closed ($code): $reason")
                    } else {
                        listener.onDisconnected()
                    }
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    isSocketOpen = false
                    if (shouldStayConnected) {
                        scheduleReconnect(t.message ?: "Connection failure")
                    } else {
                        listener.onError(t.message ?: "Signaling failed")
                    }
                }
            })
        }
    }

    private fun handleIncomingMessage(text: String) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (val type = json.optString("type")) {
            "auth-ok" -> {
                attemptCount = 0
                val iceObj = json.optJSONObject("iceConfig") ?: JSONObject()
                listener.onAuthenticated(DeviceRegistryRepository.parseIceConfigJson(iceObj))
                requestOnlinePeers()
            }
            "online-peers" -> {
                val arr = json.optJSONArray("peers")
                val peers = mutableListOf<OnlinePeerInfo>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val p = arr.optJSONObject(i) ?: continue
                        peers.add(
                            OnlinePeerInfo(
                                deviceId = p.optString("deviceId"),
                                deviceName = p.optString("deviceName"),
                                clientType = p.optString("clientType"),
                                role = p.optString("role")
                            )
                        )
                    }
                }
                listener.onOnlinePeers(peers)
            }
            "peer-offline" -> {
                listener.onPeerOffline(json.optString("deviceId"))
            }
            "session-revoked" -> {
                shouldStayConnected = false
                listener.onError(json.optString("reason", "Session revoked by account owner."))
                disconnect()
            }
            "error" -> {
                val code = json.optInt("code", 4000)
                val msg = json.optString("error", "Signaling error")
                if (code == 4401 && shouldStayConnected) {
                    scheduleReconnect("Auth expired, refreshing token", forceRefresh = true)
                } else {
                    listener.onError(msg)
                }
            }
            else -> listener.onSignalingMessage(type, json)
        }
    }

    private fun scheduleReconnect(reason: String, forceRefresh: Boolean = false) {
        if (!shouldStayConnected) return
        if (reconnectJob?.isActive == true) return
        attemptCount++
        val delayMs = min(30_000L, 2_000L * (1L shl min(attemptCount - 1, 4)))
        listener.onReconnecting(attemptCount, reason)
        reconnectJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            if (isActive && shouldStayConnected) {
                openSocket(forceTokenRefresh = forceRefresh)
            }
        }
    }
}
