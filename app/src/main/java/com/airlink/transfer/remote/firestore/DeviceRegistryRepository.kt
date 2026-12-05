package com.airlink.transfer.remote.firestore

import android.content.Context
import android.os.Build
import com.airlink.transfer.data.NotificationOutbox
import com.airlink.transfer.model.SyncedNotification
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.model.CallLogCodec
import com.airlink.transfer.remote.model.ChildCallState
import com.airlink.transfer.remote.model.IceConfigBundle
import com.airlink.transfer.remote.model.RemoteDeviceRecord
import com.airlink.transfer.remote.model.RemoteRole
import com.airlink.transfer.remote.model.SyncedCallRecord
import com.airlink.transfer.remote.model.awaitResult
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.util.concurrent.TimeUnit

class DeviceRegistryRepository(
    context: Context,
    private val authRepo: FirebaseAuthRepository
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(50, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private fun firestoreOrNull(): FirebaseFirestore? {
        if (!authRepo.isFirebaseConfigured()) return null
        return runCatching { FirebaseFirestore.getInstance() }.getOrNull()
    }

    suspend fun registerCurrentDevice(role: RemoteRole, explicitRestore: Boolean = false): Result<Unit> {
        val uid = authRepo.currentUid()
            ?: return Result.failure(IllegalStateException("Sign in first."))
        val db = firestoreOrNull()
            ?: return Result.failure(IllegalStateException("Firestore unavailable."))

        val deviceId = authRepo.getOrCreateDeviceId()
        val fcmToken = fetchOrCachedFcmToken()
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android Device" }
        val childAuth = com.airlink.transfer.remote.security.ChildAuthorizationStore(appContext).load()

        val nowMs = System.currentTimeMillis()
        val payload = hashMapOf<String, Any>(
            "deviceName" to deviceName,
            "role" to role.wireValue,
            "platform" to "android",
            "authorizedUids" to listOf(uid),
            "lastSeenAt" to nowMs,
            "updatedAt" to nowMs.toString()
        )
        if (!fcmToken.isNullOrBlank()) {
            payload["fcmToken"] = fcmToken
        }
        if (role == RemoteRole.MANAGED) {
            payload["allowedControllerIds"] = childAuth.allowedControllerIds
            payload["restrictAllowedControllers"] = childAuth.restrictToAllowedControllers
        }
        if (explicitRestore) {
            payload["revoked"] = false
        }

        val fsResult = runCatching {
            db.collection("users")
                .document(uid)
                .collection("devices")
                .document(deviceId)
                .set(payload, SetOptions.merge())
                .awaitResult()
            Unit
        }

        // Also sync with backend REST signaling registry if configured
        val wssUrl = prefs.getString("wss_url", "").orEmpty().trim()
            .ifBlank { com.airlink.transfer.BuildConfig.REMOTE_SIGNALING_WSS_URL }
        val apiBase = prefs.getString("api_url", "").orEmpty().trim()
            .ifBlank { prefs.getString("api_base_url", "").orEmpty().trim() }
            .ifBlank { deriveApiBaseFromWss(wssUrl) }
        if (apiBase.startsWith("https://")) {
            val token = authRepo.getIdToken()
            if (!token.isNullOrBlank()) {
                val body = JSONObject().apply {
                    put("deviceId", deviceId)
                    put("deviceName", deviceName)
                    put("role", role.wireValue)
                    put("platform", "android")
                    if (!fcmToken.isNullOrBlank()) put("fcmToken", fcmToken)
                    if (role == RemoteRole.MANAGED) {
                        put("allowedControllerIds", org.json.JSONArray(childAuth.allowedControllerIds))
                        put("restrictAllowedControllers", childAuth.restrictToAllowedControllers)
                    }
                    put("explicitRestore", explicitRestore)
                }
                postAuthedJson(apiBase, "/api/devices/register", token, body)
            }
        }

        return fsResult
    }

    private fun deriveApiBaseFromWss(wssUrl: String): String {
        val clean = wssUrl.trim().trimEnd('/')
        return when {
            clean.startsWith("wss://", ignoreCase = true) -> "https://" + clean.substring(6)
            clean.startsWith("ws://", ignoreCase = true) -> "http://" + clean.substring(5)
            else -> ""
        }
    }

    suspend fun updateFcmToken(token: String) {
        prefs.edit().putString("fcm_token", token).apply()
        val uid = authRepo.currentUid() ?: return
        val db = firestoreOrNull() ?: return
        val deviceId = authRepo.getOrCreateDeviceId()
        val nowMs = System.currentTimeMillis()
        runCatching {
            db.collection("users").document(uid)
                .collection("devices").document(deviceId)
                .set(
                    mapOf(
                        "fcmToken" to token,
                        "lastSeenAt" to nowMs,
                        "updatedAt" to nowMs.toString()
                    ),
                    SetOptions.merge()
                )
                .awaitResult()
        }
    }

    suspend fun touchLastSeen(role: RemoteRole) {
        val uid = authRepo.currentUid() ?: return
        val db = firestoreOrNull() ?: return
        val deviceId = authRepo.getOrCreateDeviceId()
        val nowMs = System.currentTimeMillis()
        runCatching {
            db.collection("users").document(uid)
                .collection("devices").document(deviceId)
                .set(
                    mapOf(
                        "role" to role.wireValue,
                        "lastSeenAt" to nowMs,
                        "updatedAt" to nowMs.toString()
                    ),
                    SetOptions.merge()
                )
                .awaitResult()
        }
    }

    data class ChildCloudTelemetry(
        val notifications: List<SyncedNotification> = emptyList(),
        val calls: List<SyncedCallRecord> = emptyList(),
        val callState: ChildCallState = ChildCallState(),
        val notificationSyncSupported: Boolean? = null,
        val notificationSyncEnabled: Boolean = false,
        val notificationListenerConnected: Boolean = false,
        val callLogSupported: Boolean? = null,
        val callLogGranted: Boolean = false,
        val callSyncEnabled: Boolean = false,
        val audioStandbyActive: Boolean = false
    )

    /**
     * Pushes explicitly opted-in Child notifications, call history, live call state, and permission health to Firestore
     * so the Parent receives updates even when the Child app UI is closed or WebRTC isn't active yet.
     */
    suspend fun syncChildTelemetryToCloud(
        notifications: List<SyncedNotification>? = null,
        calls: List<SyncedCallRecord>? = null,
        callState: ChildCallState? = null,
        notificationSyncSupported: Boolean? = null,
        notificationSyncEnabled: Boolean? = null,
        notificationListenerConnected: Boolean? = null,
        callLogSupported: Boolean? = null,
        callLogGranted: Boolean? = null,
        callSyncEnabled: Boolean? = null,
        audioStandbyActive: Boolean? = null
    ): Result<Unit> {
        val uid = authRepo.currentUid()
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val db = firestoreOrNull()
            ?: return Result.failure(IllegalStateException("Firestore unavailable."))
        val deviceId = authRepo.getOrCreateDeviceId()
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android Device" }
        val nowMs = System.currentTimeMillis()
        val payload = hashMapOf<String, Any>(
            "deviceName" to deviceName,
            "role" to RemoteRole.MANAGED.wireValue,
            "platform" to "android",
            "authorizedUids" to listOf(uid),
            "lastSeenAt" to nowMs,
            "updatedAt" to nowMs.toString()
        )
        if (notifications != null) {
            payload["recentNotifications"] = NotificationOutbox.toWireMaps(notifications, maxItems = 40)
        }
        if (calls != null) {
            payload["recentCalls"] = CallLogCodec.toWireMaps(calls, maxItems = 40)
        }
        if (callState != null) {
            payload["activeCallState"] = CallLogCodec.callStateToWireMap(callState)
        }
        if (notificationSyncSupported != null) {
            payload["notificationSyncSupported"] = notificationSyncSupported
        }
        if (notificationSyncEnabled != null) {
            payload["notificationSyncEnabled"] = notificationSyncEnabled
        }
        if (notificationListenerConnected != null) {
            payload["notificationListenerConnected"] = notificationListenerConnected
        }
        if (callLogSupported != null) {
            payload["callLogSupported"] = callLogSupported
        }
        if (callLogGranted != null) {
            payload["callLogGranted"] = callLogGranted
        }
        if (callSyncEnabled != null) {
            payload["callSyncEnabled"] = callSyncEnabled
        }
        if (audioStandbyActive != null) {
            payload["audioStandbyActive"] = audioStandbyActive
        }
        return runCatching {
            db.collection("users").document(uid)
                .collection("devices").document(deviceId)
                .set(payload, SetOptions.merge())
                .awaitResult()
            Unit
        }
    }

    fun observeChildTelemetry(
        childOwnerUid: String,
        childDeviceId: String,
        onTelemetry: (ChildCloudTelemetry) -> Unit
    ): ListenerRegistration? {
        val db = firestoreOrNull() ?: return null
        val owner = childOwnerUid.ifBlank { authRepo.currentUid().orEmpty() }
        if (owner.isBlank() || childDeviceId.isBlank()) return null
        return db.collection("users").document(owner)
            .collection("devices").document(childDeviceId)
            .addSnapshotListener { snap, err ->
                if (err != null || snap == null || !snap.exists()) return@addSnapshotListener
                val rawNotifs = snap.get("recentNotifications") as? List<*>
                val rawCalls = snap.get("recentCalls") as? List<*>
                val callState = CallLogCodec.callStateFromWireMap(snap.get("activeCallState"))
                val notifSupported = snap.getBoolean("notificationSyncSupported")
                val notifEnabled = snap.getBoolean("notificationSyncEnabled") ?: false
                val notifBound = snap.getBoolean("notificationListenerConnected") ?: false
                val callSupported = snap.getBoolean("callLogSupported")
                val callGranted = snap.getBoolean("callLogGranted") ?: false
                val callEnabled = snap.getBoolean("callSyncEnabled") ?: false
                val audioStandby = snap.getBoolean("audioStandbyActive") ?: false
                onTelemetry(
                    ChildCloudTelemetry(
                        notifications = NotificationOutbox.fromWireMaps(rawNotifs),
                        calls = CallLogCodec.fromWireMaps(rawCalls),
                        callState = callState,
                        notificationSyncSupported = notifSupported,
                        notificationSyncEnabled = notifEnabled,
                        notificationListenerConnected = notifBound,
                        callLogSupported = callSupported,
                        callLogGranted = callGranted,
                        callSyncEnabled = callEnabled,
                        audioStandbyActive = audioStandby
                    )
                )
            }
    }

    suspend fun listAuthorizedDevices(): List<RemoteDeviceRecord> =
        listAuthorizedDevicesResult().getOrDefault(emptyList())

    suspend fun listAuthorizedDevicesResult(): Result<List<RemoteDeviceRecord>> {
        val uid = authRepo.currentUid()
            ?: return Result.failure(IllegalStateException("Sign in required to load saved devices."))
        val db = firestoreOrNull()
            ?: return Result.failure(IllegalStateException("Firestore unavailable."))
        val localId = authRepo.getOrCreateDeviceId()
        val list = mutableListOf<RemoteDeviceRecord>()

        val ownRes = runCatching {
            val ownSnap = db.collection("users").document(uid)
                .collection("devices")
                .get()
                .awaitResult()
            for (doc in ownSnap.documents) {
                if (doc.id == localId) continue
                if (doc.getBoolean("revoked") == true) continue
                val lastSeen = doc.getLong("lastSeenAt")
                    ?: doc.getString("updatedAt")?.toLongOrNull()
                    ?: 0L
                list.add(
                    RemoteDeviceRecord(
                        deviceId = doc.id,
                        deviceName = doc.getString("deviceName") ?: doc.id,
                        role = doc.getString("role") ?: "managed",
                        platform = doc.getString("platform") ?: "android",
                        ownerUid = uid,
                        lastSeenAtMs = lastSeen,
                        revoked = false
                    )
                )
            }
        }

        val grantsRes = runCatching {
            val grantsSnap = db.collection("pairingGrants")
                .whereEqualTo("controllerUid", uid)
                .whereEqualTo("active", true)
                .get()
                .awaitResult()
            for (doc in grantsSnap.documents) {
                val managedId = doc.getString("managedDeviceId") ?: continue
                if (list.any { it.deviceId == managedId }) continue
                val lastSeen = doc.getLong("lastSeenAt")
                    ?: doc.getLong("createdAtMs")
                    ?: 0L
                list.add(
                    RemoteDeviceRecord(
                        deviceId = managedId,
                        deviceName = doc.getString("managedDeviceName") ?: managedId,
                        role = "managed",
                        platform = "android",
                        ownerUid = doc.getString("ownerUid") ?: uid,
                        lastSeenAtMs = lastSeen,
                        revoked = false
                    )
                )
            }
        }

        if (ownRes.isFailure && grantsRes.isFailure) {
            return Result.failure(ownRes.exceptionOrNull() ?: IllegalStateException("Unable to load cloud devices."))
        }
        return Result.success(list)
    }

    suspend fun listAuthorizedControllerIds(): Result<Pair<List<String>, Set<String>>> {
        val uid = authRepo.currentUid()
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val db = firestoreOrNull()
            ?: return Result.failure(IllegalStateException("Firestore unavailable."))
        val localId = authRepo.getOrCreateDeviceId()
        val authorized = mutableSetOf<String>()
        val revoked = mutableSetOf<String>()

        return runCatching {
            val ownSnap = db.collection("users").document(uid)
                .collection("devices")
                .get()
                .awaitResult()
            for (doc in ownSnap.documents) {
                if (doc.id == localId) continue
                val docRole = doc.getString("role") ?: ""
                if (docRole == RemoteRole.CONTROLLER.wireValue) {
                    if (doc.getBoolean("revoked") == true) {
                        revoked.add(doc.id)
                    } else {
                        authorized.add(doc.id)
                    }
                }
            }
            runCatching {
                val grantsSnap = db.collection("pairingGrants")
                    .whereEqualTo("ownerUid", uid)
                    .whereEqualTo("managedDeviceId", localId)
                    .whereEqualTo("active", true)
                    .get()
                    .awaitResult()
                for (doc in grantsSnap.documents) {
                    val cid = doc.getString("controllerDeviceId")?.trim().orEmpty()
                    if (cid.isNotBlank() && cid !in revoked) {
                        authorized.add(cid)
                    }
                }
            }
            authorized.toList() to revoked
        }
    }

    suspend fun createPairingCode(apiBaseUrl: String, role: RemoteRole): Result<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            val token = authRepo.getIdToken()
                ?: return@withContext Result.failure(IllegalStateException("Authentication required."))
            val bodyJson = JSONObject().apply {
                put("deviceId", authRepo.getOrCreateDeviceId())
                put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                put("role", role.wireValue)
            }
            postAuthedJson(apiBaseUrl, "/api/pairing/create", token, bodyJson).map { json ->
                json.getString("code") to json.optString("expiresAt", "")
            }
        }

    suspend fun claimPairingCode(apiBaseUrl: String, code: String): Result<String> =
        withContext(Dispatchers.IO) {
            val token = authRepo.getIdToken()
                ?: return@withContext Result.failure(IllegalStateException("Authentication required."))
            val bodyJson = JSONObject().apply {
                put("code", code.trim())
                put("controllerDeviceId", authRepo.getOrCreateDeviceId())
                put("clientType", "android")
            }
            postAuthedJson(apiBaseUrl, "/api/pairing/claim", token, bodyJson).map { json ->
                val grant = json.optJSONObject("grant")
                grant?.optString("managedDeviceName").orEmpty().ifBlank { "Paired device" }
            }
        }

    suspend fun sendBestEffortWake(apiBaseUrl: String, targetDeviceId: String): Result<String> =
        withContext(Dispatchers.IO) {
            val token = authRepo.getIdToken()
                ?: return@withContext Result.failure(IllegalStateException("Authentication required."))
            val bodyJson = JSONObject().apply {
                put("fromDeviceId", authRepo.getOrCreateDeviceId())
                put("targetDeviceId", targetDeviceId)
            }
            postAuthedJson(apiBaseUrl, "/api/devices/wake", token, bodyJson).map { json ->
                json.optString("note", "Best-effort FCM wake sent.")
            }
        }

    suspend fun revokeDeviceAccess(apiBaseUrl: String, targetDeviceId: String): Result<Int> =
        withContext(Dispatchers.IO) {
            val token = authRepo.getIdToken()
                ?: return@withContext Result.failure(IllegalStateException("Authentication required."))
            val bodyJson = JSONObject().apply {
                put("targetDeviceId", targetDeviceId)
            }
            postAuthedJson(apiBaseUrl, "/api/pairing/revoke", token, bodyJson).map { json ->
                json.optInt("revokedCount", 0)
            }
        }

    suspend fun fetchIceConfig(apiBaseUrl: String): Result<IceConfigBundle> =
        withContext(Dispatchers.IO) {
            val token = authRepo.getIdToken()
                ?: return@withContext Result.failure(IllegalStateException("Authentication required."))
            val cleanBase = apiBaseUrl.trimEnd('/')
            if (!com.airlink.transfer.remote.security.NetworkTransportPolicy.isSecureRemoteUrl(cleanBase)) {
                return@withContext Result.failure(IllegalStateException("Remote API URL must use https:// for public hosts."))
            }
            val req = Request.Builder()
                .url("$cleanBase/api/ice-config")
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()
            try {
                http.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(IllegalStateException("ICE config failed (${resp.code})"))
                    }
                    val json = JSONObject(raw)
                    Result.success(parseIceConfigJson(json))
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun postAuthedJson(
        apiBaseUrl: String,
        path: String,
        token: String,
        body: JSONObject
    ): Result<JSONObject> {
        val cleanBase = apiBaseUrl.trimEnd('/')
        if (cleanBase.isBlank()) {
            return Result.failure(IllegalStateException("Signaling API URL is empty."))
        }
        if (!com.airlink.transfer.remote.security.NetworkTransportPolicy.isSecureRemoteUrl(cleanBase)) {
            return Result.failure(IllegalStateException("Remote API URL must use https:// for public hosts."))
        }
        val req = Request.Builder()
            .url("$cleanBase$path")
            .addHeader("Authorization", "Bearer $token")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
                if (!resp.isSuccessful) {
                    val msg = json.optString("error", "Request failed (${resp.code})")
                    Result.failure(IllegalStateException(msg))
                } else {
                    Result.success(json)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun fetchOrCachedFcmToken(): String? {
        if (!authRepo.isFirebaseConfigured()) return null
        val fresh = runCatching { FirebaseMessaging.getInstance().token.awaitResult() }.getOrNull()
        if (!fresh.isNullOrBlank()) {
            prefs.edit().putString("fcm_token", fresh).apply()
            return fresh
        }
        return prefs.getString("fcm_token", null)
    }

    companion object {
        fun parseIceConfigJson(json: JSONObject): IceConfigBundle {
            val servers = mutableListOf<PeerConnection.IceServer>()
            val arr = json.optJSONArray("iceServers")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val urlsArr = item.optJSONArray("urls")
                    val urls = mutableListOf<String>()
                    if (urlsArr != null) {
                        for (j in 0 until urlsArr.length()) {
                            urlsArr.optString(j)?.takeIf { it.isNotBlank() }?.let { urls.add(it) }
                        }
                    } else {
                        item.optString("urls").takeIf { it.isNotBlank() }?.let { urls.add(it) }
                    }
                    if (urls.isEmpty()) continue
                    val builder = PeerConnection.IceServer.builder(urls)
                    val user = item.optString("username")
                    val cred = item.optString("credential")
                    if (user.isNotBlank() && cred.isNotBlank()) {
                        builder.setUsername(user).setPassword(cred)
                    }
                    servers.add(builder.createIceServer())
                }
            }
            if (servers.isEmpty()) {
                servers.add(
                    PeerConnection.IceServer.builder(
                        listOf(
                            "stun:stun.l.google.com:19302",
                            "stun:stun1.l.google.com:19302",
                            "stun:stun.cloudflare.com:3478"
                        )
                    ).createIceServer()
                )
            }
            val hasTurn = servers.any { server ->
                server.urls.any { u -> u.startsWith("turn:", ignoreCase = true) || u.startsWith("turns:", ignoreCase = true) }
            }
            return IceConfigBundle(
                iceServers = servers,
                ttlSeconds = json.optInt("ttlSeconds", 900),
                expiresAt = json.optString("expiresAt", ""),
                turnConfigured = json.optBoolean("turnConfigured", hasTurn),
                turnMode = json.optString("turnMode", if (hasTurn) "configured" else "stun-only")
            )
        }
    }
}
