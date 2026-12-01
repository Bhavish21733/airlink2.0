package com.airlink.transfer.network

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.airlink.transfer.model.SyncedNotification
import com.airlink.transfer.remote.model.RemoteFileSummary
import com.airlink.transfer.service.LocalCameraService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class LocalRemoteAppInfo(
    val appName: String,
    val packageName: String,
    val versionName: String,
    val sizeBytes: Long
)

data class SavedLocalDevice(
    val deviceName: String,
    val baseUrl: String,
    val pin: String
)

data class LocalPeerSessionState(
    val isConnected: Boolean = false,
    val connectionHealthy: Boolean = false,
    val baseUrl: String = "",
    val pin: String = "",
    val deviceName: String = "",
    val androidVersion: String = "",
    val batteryPercent: Int = 0,
    val freeBytes: Long = 0L,
    val isScreenMirroring: Boolean = false,
    val isCameraActive: Boolean = false,
    val isCameraFront: Boolean = false,
    val isCameraAudioEnabled: Boolean = false,
    val isMicOnlyActive: Boolean = false,
    val isTorchOn: Boolean = false,
    val notificationSyncSupported: Boolean = true,
    val isScreenStreamViewing: Boolean = false,
    val isCameraStreamViewing: Boolean = false,
    val isAudioListening: Boolean = false,
    val files: List<RemoteFileSummary> = emptyList(),
    val mediaItems: List<RemoteFileSummary> = emptyList(),
    val activeMediaType: String = "image",
    val apps: List<LocalRemoteAppInfo> = emptyList(),
    val notifications: List<SyncedNotification> = emptyList(),
    val clipboardText: String = "",
    val statusMessage: String = "",
    val errorMessage: String = ""
)

/**
 * Manages a live Parent-to-Child Local Wi-Fi control session over Ktor HTTP + MJPEG + WAV PCM audio.
 */
object LocalPeerSessionManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val shortClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val streamClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val _state = MutableStateFlow(LocalPeerSessionState())
    val state: StateFlow<LocalPeerSessionState> = _state.asStateFlow()

    private val _cameraBitmap = MutableStateFlow<Bitmap?>(null)
    val cameraBitmap: StateFlow<Bitmap?> = _cameraBitmap.asStateFlow()

    private val _screenBitmap = MutableStateFlow<Bitmap?>(null)
    val screenBitmap: StateFlow<Bitmap?> = _screenBitmap.asStateFlow()

    private val _savedDevices = MutableStateFlow<List<SavedLocalDevice>>(emptyList())
    val savedDevices: StateFlow<List<SavedLocalDevice>> = _savedDevices.asStateFlow()

    private var cameraStreamJob: Job? = null
    private var screenStreamJob: Job? = null
    private var audioStreamJob: Job? = null
    private var heartbeatJob: Job? = null

    @Volatile
    private var shouldStreamCamera: Boolean = false

    @Volatile
    private var shouldStreamScreen: Boolean = false

    fun loadSavedDevices(context: Context) {
        val prefs = context.getSharedPreferences("airlink_saved_local_devices", Context.MODE_PRIVATE)
        val raw = prefs.getString("devices_json", "[]").orEmpty()
        val list = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        SavedLocalDevice(
                            deviceName = o.optString("deviceName", "Android Device"),
                            baseUrl = o.optString("baseUrl", ""),
                            pin = o.optString("pin", "")
                        )
                    )
                }
            }.filter { it.baseUrl.isNotBlank() && it.pin.isNotBlank() }
        }.getOrDefault(emptyList())
        _savedDevices.value = list
    }

    private fun saveDeviceToPrefs(context: Context, item: SavedLocalDevice) {
        val updated = (listOf(item) + _savedDevices.value.filterNot { it.baseUrl == item.baseUrl }).take(10)
        _savedDevices.value = updated
        persistSavedDevices(context, updated)
    }

    fun removeSavedDevice(context: Context, baseUrl: String) {
        val updated = _savedDevices.value.filterNot { it.baseUrl == baseUrl }
        _savedDevices.value = updated
        persistSavedDevices(context, updated)
    }

    private fun persistSavedDevices(context: Context, list: List<SavedLocalDevice>) {
        val arr = JSONArray()
        list.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("deviceName", d.deviceName)
                    put("baseUrl", d.baseUrl)
                    put("pin", d.pin)
                }
            )
        }
        context.getSharedPreferences("airlink_saved_local_devices", Context.MODE_PRIVATE)
            .edit()
            .putString("devices_json", arr.toString())
            .apply()
    }

    fun connect(baseUrl: String, pin: String, context: Context? = null) {
        val cleanBase = normalizeBaseUrl(baseUrl)
        val cleanPin = pin.trim()
        if (cleanBase.isBlank() || cleanPin.isBlank()) {
            _state.update { it.copy(errorMessage = "Enter device address and 4-digit PIN.") }
            return
        }
        if (!com.airlink.transfer.remote.security.NetworkTransportPolicy.isSecureRemoteUrl(cleanBase)) {
            _state.update { it.copy(errorMessage = "Local connection URL must be a LAN address (192.168.x.x / 10.x.x.x) or https://.") }
            return
        }
        scope.launch {
            _state.update { it.copy(statusMessage = "Connecting to $cleanBase...", errorMessage = "") }
            val req = authedGet("$cleanBase/api/status", cleanPin)
            runCatching {
                shortClient.newCall(req).execute().use { resp ->
                    if (resp.code == 401) error("Incorrect 4-digit PIN.")
                    if (!resp.isSuccessful) error("Connection failed (${resp.code})")
                    JSONObject(resp.body?.string().orEmpty())
                }
            }.onSuccess { status ->
                val modelName = status.optString("model", "Android Device")
                if (context != null) {
                    saveDeviceToPrefs(context, SavedLocalDevice(modelName, cleanBase, cleanPin))
                }
                _state.update {
                    LocalPeerSessionState(
                        isConnected = true,
                        connectionHealthy = true,
                        baseUrl = cleanBase,
                        pin = cleanPin,
                        deviceName = modelName,
                        androidVersion = status.optString("androidVersion", ""),
                        batteryPercent = status.optInt("batteryPercent", 0),
                        freeBytes = status.optLong("freeBytes", 0L),
                        isScreenMirroring = status.optBoolean("isScreenMirroring", false),
                        isCameraActive = status.optBoolean("isCameraActive", false),
                        isCameraFront = status.optBoolean("isCameraFront", false),
                        isCameraAudioEnabled = status.optBoolean("isCameraAudioEnabled", false),
                        isMicOnlyActive = status.optBoolean("isMicOnlyActive", false),
                        isTorchOn = status.optBoolean("isTorchOn", false),
                        notificationSyncSupported = status.optBoolean("notificationSyncSupported", true),
                        statusMessage = "Connected over Local Wi-Fi"
                    )
                }
                startHeartbeatLoop(cleanBase, cleanPin)
                loadFilesInternal(cleanBase, cleanPin)
                loadNotificationsInternal(cleanBase, cleanPin)
                loadMediaInternal(cleanBase, cleanPin, "image")
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = err.message ?: "Unable to connect", statusMessage = "") }
            }
        }
    }

    fun disconnect() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        stopCameraStream()
        stopScreenStream()
        stopAudioPlayback()
        _state.value = LocalPeerSessionState()
    }

    private fun startHeartbeatLoop(base: String, pin: String) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _state.value.isConnected) {
                kotlinx.coroutines.delay(5_000L)
                if (!_state.value.isConnected) break
                refreshStatusInternal(base, pin)
            }
        }
    }

    fun refreshStatus() {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch { refreshStatusInternal(s.baseUrl, s.pin) }
    }

    private fun refreshStatusInternal(base: String, pin: String) {
        val callResult = runCatching {
            shortClient.newCall(authedGet("$base/api/status", pin)).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                JSONObject(resp.body?.string().orEmpty())
            }
        }
        callResult.onSuccess { status ->
            val camErr = status.optString("cameraError", "")
            _state.update {
                it.copy(
                    connectionHealthy = true,
                    batteryPercent = status.optInt("batteryPercent", it.batteryPercent),
                    freeBytes = status.optLong("freeBytes", it.freeBytes),
                    isScreenMirroring = status.optBoolean("isScreenMirroring", false),
                    isCameraActive = status.optBoolean("isCameraActive", false),
                    isCameraFront = status.optBoolean("isCameraFront", false),
                    isCameraAudioEnabled = status.optBoolean("isCameraAudioEnabled", false),
                    isMicOnlyActive = status.optBoolean("isMicOnlyActive", false),
                    isTorchOn = status.optBoolean("isTorchOn", false),
                    notificationSyncSupported = status.optBoolean("notificationSyncSupported", true),
                    errorMessage = camErr
                )
            }
        }.onFailure {
            _state.update {
                it.copy(
                    connectionHealthy = false,
                    statusMessage = "Connection interrupted — retrying..."
                )
            }
        }
    }

    fun startOneWayAudio() {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            _state.update { it.copy(statusMessage = "Starting one-way microphone...", errorMessage = "") }
            val req = Request.Builder()
                .url("${s.baseUrl}/api/audio/start")
                .addHeader("X-AirLink-Pin", s.pin)
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            runCatching {
                shortClient.newCall(req).execute().use { JSONObject(it.body?.string().orEmpty()) }
            }.onSuccess { res ->
                if (res.optBoolean("ok", false)) {
                    _state.update { it.copy(isMicOnlyActive = true, statusMessage = "Listening to child microphone") }
                    kotlinx.coroutines.delay(450L)
                    startAudioPlayback()
                } else {
                    _state.update { it.copy(errorMessage = res.optString("error", "Mic unavailable")) }
                }
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = err.message ?: "Failed to start audio") }
            }
        }
    }

    fun stopOneWayAudio() {
        val s = _state.value
        if (!s.isConnected) return
        stopAudioPlayback()
        _state.update {
            it.copy(
                isMicOnlyActive = false,
                isAudioListening = false,
                errorMessage = "",
                statusMessage = "Stopping microphone..."
            )
        }
        scope.launch {
            val req = Request.Builder()
                .url("${s.baseUrl}/api/audio/stop")
                .addHeader("X-AirLink-Pin", s.pin)
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            runCatching { shortClient.newCall(req).execute().close() }
            refreshStatusInternal(s.baseUrl, s.pin)
            _state.update { it.copy(isMicOnlyActive = false, isAudioListening = false, statusMessage = "One-way audio stopped") }
        }
    }

    fun startRemoteCamera(front: Boolean, includeAudio: Boolean) {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            _state.update { it.copy(statusMessage = "Starting ${if (front) "front" else "rear"} camera...", errorMessage = "") }
            val body = JSONObject().apply {
                put("front", front)
                put("audio", includeAudio)
            }.toString()
            val req = Request.Builder()
                .url("${s.baseUrl}/api/camera/start")
                .addHeader("X-AirLink-Pin", s.pin)
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            runCatching {
                shortClient.newCall(req).execute().use { resp -> JSONObject(resp.body?.string().orEmpty()) }
            }.onSuccess { res ->
                if (res.optBoolean("ok", false)) {
                    _state.update {
                        it.copy(
                            isCameraActive = true,
                            isCameraFront = front,
                            isCameraAudioEnabled = includeAudio,
                            errorMessage = "",
                            statusMessage = "Camera streaming live"
                        )
                    }
                    kotlinx.coroutines.delay(500L)
                    startCameraStream()
                    if (includeAudio) startAudioPlayback()
                } else {
                    _state.update { it.copy(errorMessage = res.optString("error", "Camera unavailable on child phone.")) }
                }
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = err.message ?: "Failed to start camera.") }
            }
        }
    }

    fun stopRemoteCamera() {
        val s = _state.value
        if (!s.isConnected) return
        stopCameraStream()
        stopAudioPlayback()
        scope.launch {
            runCatching {
                val req = Request.Builder()
                    .url("${s.baseUrl}/api/camera/stop")
                    .addHeader("X-AirLink-Pin", s.pin)
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build()
                shortClient.newCall(req).execute().close()
            }
            _state.update {
                it.copy(isCameraActive = false, isTorchOn = false, isCameraAudioEnabled = false, statusMessage = "Camera stopped")
            }
        }
    }

    fun switchRemoteCamera() {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            val req = Request.Builder()
                .url("${s.baseUrl}/api/camera/switch")
                .addHeader("X-AirLink-Pin", s.pin)
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            runCatching { shortClient.newCall(req).execute().close() }
            kotlinx.coroutines.delay(350L)
            refreshStatusInternal(s.baseUrl, s.pin)
        }
    }

    fun toggleRemoteTorch() {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            val desired = !s.isTorchOn
            val req = Request.Builder()
                .url("${s.baseUrl}/api/camera/torch?enabled=$desired")
                .addHeader("X-AirLink-Pin", s.pin)
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            runCatching {
                shortClient.newCall(req).execute().use { JSONObject(it.body?.string().orEmpty()) }
            }.onSuccess { res ->
                if (res.optBoolean("ok", false)) {
                    refreshStatusInternal(s.baseUrl, s.pin)
                } else {
                    _state.update { it.copy(errorMessage = res.optString("error", "Torch unavailable")) }
                }
            }
        }
    }

    fun toggleRemoteAudio() {
        val s = _state.value
        if (!s.isConnected) return
        val desired = !s.isCameraAudioEnabled
        if (!desired) {
            stopAudioPlayback()
            _state.update { it.copy(isCameraAudioEnabled = false, isAudioListening = false, errorMessage = "") }
        }
        scope.launch {
            val req = Request.Builder()
                .url("${s.baseUrl}/api/camera/audio?enabled=$desired")
                .addHeader("X-AirLink-Pin", s.pin)
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            runCatching {
                shortClient.newCall(req).execute().use { JSONObject(it.body?.string().orEmpty()) }
            }.onSuccess { res ->
                if (res.optBoolean("ok", false)) {
                    kotlinx.coroutines.delay(250L)
                    refreshStatusInternal(s.baseUrl, s.pin)
                    if (desired) startAudioPlayback() else stopAudioPlayback()
                } else {
                    _state.update { it.copy(errorMessage = res.optString("error", "Failed to toggle microphone")) }
                }
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = err.message ?: "Failed to toggle microphone") }
            }
        }
    }

    fun captureCameraSnapshot(context: Context) {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            runCatching {
                shortClient.newCall(authedGet("${s.baseUrl}/api/camera/snapshot", s.pin)).execute().use { resp ->
                    if (!resp.isSuccessful) error("Snapshot unavailable (${resp.code})")
                    resp.body?.bytes() ?: error("Empty frame")
                }
            }.onSuccess { bytes ->
                val name = "AirLink_Snap_${System.currentTimeMillis()}.jpg"
                saveBytesToAirLinkFolder(context, name, "image/jpeg", bytes)
                _state.update { it.copy(statusMessage = "Saved snapshot: Downloads/AirLink/$name") }
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = err.message ?: "Snapshot failed") }
            }
        }
    }

    fun startCameraStream() {
        val s = _state.value
        if (!s.isConnected) return
        shouldStreamCamera = true
        cameraStreamJob?.cancel()
        _state.update { it.copy(isCameraStreamViewing = true, errorMessage = "") }
        cameraStreamJob = scope.launch {
            streamMjpegLoop(
                url = "${s.baseUrl}/api/camera/stream?pin=${encodeParam(s.pin)}",
                pin = s.pin,
                shouldRetry = { shouldStreamCamera && _state.value.isConnected },
                onFrame = { bmp ->
                    _cameraBitmap.value = bmp
                    if (_state.value.errorMessage.isNotEmpty()) {
                        _state.update { it.copy(errorMessage = "") }
                    }
                },
                onError = { err -> _state.update { it.copy(errorMessage = err, isCameraStreamViewing = false) } }
            )
        }
    }

    fun stopCameraStream() {
        shouldStreamCamera = false
        cameraStreamJob?.cancel()
        cameraStreamJob = null
        _cameraBitmap.value = null
        _state.update { it.copy(isCameraStreamViewing = false) }
    }

    fun startScreenStream() {
        val s = _state.value
        if (!s.isConnected) return
        shouldStreamScreen = true
        screenStreamJob?.cancel()
        _state.update { it.copy(isScreenStreamViewing = true, errorMessage = "") }
        screenStreamJob = scope.launch {
            streamMjpegLoop(
                url = "${s.baseUrl}/api/screen/stream?pin=${encodeParam(s.pin)}",
                pin = s.pin,
                shouldRetry = { shouldStreamScreen && _state.value.isConnected },
                onFrame = { bmp -> _screenBitmap.value = bmp },
                onError = { err ->
                    _state.update {
                        it.copy(
                            isScreenStreamViewing = false,
                            errorMessage = "Screen Mirror not started on child phone yet ($err)."
                        )
                    }
                }
            )
        }
    }

    fun stopScreenStream() {
        shouldStreamScreen = false
        screenStreamJob?.cancel()
        screenStreamJob = null
        _screenBitmap.value = null
        _state.update { it.copy(isScreenStreamViewing = false) }
    }

    fun startAudioPlayback() {
        val s = _state.value
        if (!s.isConnected) return
        audioStreamJob?.cancel()
        _state.update { it.copy(isAudioListening = true, errorMessage = "") }
        audioStreamJob = scope.launch {
            var track: AudioTrack? = null
            try {
                var activeResp: okhttp3.Response? = null
                for (attempt in 1..6) {
                    val req = authedGet("${s.baseUrl}/api/audio/stream?pin=${encodeParam(s.pin)}", s.pin)
                    val resp = streamClient.newCall(req).execute()
                    if (resp.isSuccessful) {
                        activeResp = resp
                        break
                    }
                    val code = resp.code
                    resp.close()
                    if (code != 503 || attempt == 6 || !isActive) {
                        _state.update { it.copy(isAudioListening = false, errorMessage = "Mic stream inactive on child phone.") }
                        return@launch
                    }
                    kotlinx.coroutines.delay(450L)
                }
                (activeResp ?: return@launch).use { resp ->
                    val stream = DataInputStream(BufferedInputStream(resp.body?.byteStream() ?: return@launch))
                    // Consume standard 44-byte WAV header
                    stream.readFully(ByteArray(44))

                    val sampleRate = LocalCameraService.AUDIO_SAMPLE_RATE
                    val minBuf = AudioTrack.getMinBufferSize(
                        sampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    ).coerceAtLeast(3200)

                    track = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(minBuf * 4)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()

                    track?.play()
                    val buf = ByteArray(1600)
                    val alignedBuf = ByteArray(1602)
                    var hasPendingByte = false
                    var pendingByte: Byte = 0
                    while (isActive) {
                        val read = stream.read(buf)
                        if (read <= 0) break
                        var total = 0
                        if (hasPendingByte) {
                            alignedBuf[0] = pendingByte
                            total = 1
                            hasPendingByte = false
                        }
                        System.arraycopy(buf, 0, alignedBuf, total, read)
                        total += read
                        if ((total and 1) == 1) {
                            pendingByte = alignedBuf[total - 1]
                            hasPendingByte = true
                            total -= 1
                        }
                        if (total > 0) {
                            track?.write(alignedBuf, 0, total, AudioTrack.WRITE_BLOCKING)
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { track?.stop() }
                runCatching { track?.release() }
                _state.update { it.copy(isAudioListening = false) }
            }
        }
    }

    fun stopAudioPlayback() {
        audioStreamJob?.cancel()
        audioStreamJob = null
        _state.update { it.copy(isAudioListening = false) }
    }

    fun loadFiles() {
        val s = _state.value
        if (s.isConnected) scope.launch { loadFilesInternal(s.baseUrl, s.pin) }
    }

    private fun loadFilesInternal(base: String, pin: String) {
        runCatching {
            shortClient.newCall(authedGet("$base/api/files", pin)).execute().use { resp ->
                if (!resp.isSuccessful) return
                val arr = JSONArray(resp.body?.string().orEmpty())
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        add(
                            RemoteFileSummary(
                                id = o.getString("id"),
                                name = o.getString("name"),
                                size = o.getLong("size"),
                                mimeType = o.optString("mimeType", "application/octet-stream"),
                                dateModifiedSec = o.optLong("dateModifiedSec", 0L)
                            )
                        )
                    }
                }
            }
        }.onSuccess { list -> _state.update { it.copy(files = list) } }
    }

    fun loadMedia(type: String) {
        val s = _state.value
        if (s.isConnected) scope.launch { loadMediaInternal(s.baseUrl, s.pin, type) }
    }

    private fun loadMediaInternal(base: String, pin: String, type: String) {
        runCatching {
            shortClient.newCall(authedGet("$base/api/media?type=${encodeParam(type)}", pin)).execute().use { resp ->
                if (!resp.isSuccessful) return
                val arr = JSONArray(resp.body?.string().orEmpty())
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        add(
                            RemoteFileSummary(
                                id = o.getString("id"),
                                name = o.getString("name"),
                                size = o.getLong("size"),
                                mimeType = o.optString("mimeType", "application/octet-stream"),
                                dateModifiedSec = o.optLong("dateModifiedSec", 0L)
                            )
                        )
                    }
                }
            }
        }.onSuccess { list -> _state.update { it.copy(mediaItems = list, activeMediaType = type) } }
    }

    fun loadApps() {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            runCatching {
                shortClient.newCall(authedGet("${s.baseUrl}/api/apps", s.pin)).execute().use { resp ->
                    if (!resp.isSuccessful) return@launch
                    val arr = JSONArray(resp.body?.string().orEmpty())
                    buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            add(
                                LocalRemoteAppInfo(
                                    appName = o.getString("appName"),
                                    packageName = o.getString("packageName"),
                                    versionName = o.optString("versionName", ""),
                                    sizeBytes = o.optLong("apkSizeBytes", 0L)
                                )
                            )
                        }
                    }
                }
            }.onSuccess { list -> _state.update { it.copy(apps = list) } }
        }
    }

    fun loadNotifications() {
        val s = _state.value
        if (s.isConnected) scope.launch { loadNotificationsInternal(s.baseUrl, s.pin) }
    }

    private fun loadNotificationsInternal(base: String, pin: String) {
        runCatching {
            shortClient.newCall(authedGet("$base/api/notifications", pin)).execute().use { resp ->
                if (!resp.isSuccessful) return
                val arr = JSONArray(resp.body?.string().orEmpty())
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        add(
                            SyncedNotification(
                                app = o.optString("app"),
                                title = o.optString("title"),
                                text = o.optString("text"),
                                timestamp = o.optLong("timestamp")
                            )
                        )
                    }
                }
            }
        }.onSuccess { list -> _state.update { it.copy(notifications = list) } }
    }

    fun pullClipboard() {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            runCatching {
                shortClient.newCall(authedGet("${s.baseUrl}/api/clipboard", s.pin)).execute().use { resp ->
                    JSONObject(resp.body?.string().orEmpty()).optString("text", "")
                }
            }.onSuccess { text ->
                _state.update { it.copy(clipboardText = text, statusMessage = "Pulled clipboard from phone") }
            }
        }
    }

    fun pushClipboard(text: String) {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            val req = Request.Builder()
                .url("${s.baseUrl}/api/clipboard")
                .addHeader("X-AirLink-Pin", s.pin)
                .post(JSONObject().put("text", text).toString().toRequestBody("application/json".toMediaType()))
                .build()
            runCatching { shortClient.newCall(req).execute().close() }
                .onSuccess { _state.update { it.copy(clipboardText = text, statusMessage = "Sent text to phone clipboard") } }
        }
    }

    fun uploadUri(context: Context, uri: Uri) {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            _state.update { it.copy(statusMessage = "Sending file...") }
            val res = NearbyDiscoveryManager.sendUriToPeer(context, s.baseUrl, s.pin, uri)
            res.onSuccess { name ->
                _state.update { it.copy(statusMessage = "Sent $name") }
                loadFilesInternal(s.baseUrl, s.pin)
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = err.message ?: "Upload failed") }
            }
        }
    }

    fun downloadFile(context: Context, relativeUrlPath: String, fileName: String, mimeType: String) {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            _state.update { it.copy(statusMessage = "Downloading $fileName...") }
            runCatching {
                shortClient.newCall(authedGet("${s.baseUrl}$relativeUrlPath", s.pin)).execute().use { resp ->
                    if (!resp.isSuccessful) error("Download failed (${resp.code})")
                    resp.body?.bytes() ?: error("Empty file")
                }
            }.onSuccess { bytes ->
                saveBytesToAirLinkFolder(context, fileName, mimeType, bytes)
                _state.update { it.copy(statusMessage = "Saved $fileName to Downloads/AirLink") }
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = err.message ?: "Download failed") }
            }
        }
    }

    fun deleteFile(fileId: String) {
        val s = _state.value
        if (!s.isConnected) return
        scope.launch {
            val req = Request.Builder()
                .url("${s.baseUrl}/api/files?id=${encodeParam(fileId)}")
                .addHeader("X-AirLink-Pin", s.pin)
                .delete()
                .build()
            runCatching { shortClient.newCall(req).execute().close() }
            loadFilesInternal(s.baseUrl, s.pin)
        }
    }

    private suspend fun CoroutineScope.streamMjpegLoop(
        url: String,
        pin: String,
        shouldRetry: () -> Boolean,
        onFrame: (Bitmap) -> Unit,
        onError: (String) -> Unit
    ) {
        var failures = 0
        while (isActive && shouldRetry()) {
            try {
                streamClient.newCall(authedGet(url, pin)).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        failures++
                        if (resp.code == 401 || failures >= 8) {
                            onError("HTTP ${resp.code}")
                            return
                        }
                        kotlinx.coroutines.delay(550L)
                        return@use
                    }
                    failures = 0
                    val stream = DataInputStream(BufferedInputStream(resp.body?.byteStream() ?: return@use))
                    while (isActive && shouldRetry()) {
                        var contentLength = -1
                        var sawBoundary = false
                        while (isActive && shouldRetry()) {
                            val line = readAsciiLine(stream) ?: return@use
                            if (line.isEmpty()) {
                                if (sawBoundary || contentLength > 0) break
                                continue
                            }
                            if (line.startsWith("--")) sawBoundary = true
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(":").trim().toIntOrNull() ?: -1
                            }
                        }
                        if (contentLength <= 0 || contentLength > 10 * 1024 * 1024) continue
                        val frameBytes = ByteArray(contentLength)
                        stream.readFully(frameBytes)
                        val bmp = BitmapFactory.decodeByteArray(frameBytes, 0, frameBytes.size)
                        if (bmp != null) onFrame(bmp)
                    }
                }
            } catch (e: Exception) {
                failures++
                if (failures >= 8 || !shouldRetry()) {
                    if (isActive && !shouldRetry()) return
                    if (isActive) onError(e.message ?: "Stream closed")
                    return
                }
            }
            if (isActive && shouldRetry()) {
                kotlinx.coroutines.delay(500L)
            }
        }
    }

    private fun readAsciiLine(stream: DataInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = stream.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun saveBytesToAirLinkFolder(context: Context, name: String, mimeType: String, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AirLink")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AirLink")
            dir.mkdirs()
            FileOutputStream(File(dir, name)).use { it.write(bytes) }
        }
    }

    private fun authedGet(url: String, pin: String): Request = Request.Builder()
        .url(url)
        .addHeader("X-AirLink-Pin", pin)
        .get()
        .build()

    private fun normalizeBaseUrl(raw: String): String {
        val clean = raw.trim().trimEnd('/')
        if (clean.isBlank()) return ""
        return if (clean.startsWith("http://") || clean.startsWith("https://")) clean else "http://$clean"
    }

    private fun encodeParam(value: String): String = URLEncoder.encode(value, "UTF-8")
}
