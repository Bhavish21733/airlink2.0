package com.airlink.transfer.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.StatFs
import androidx.core.app.NotificationCompat
import com.airlink.transfer.MainActivity
import com.airlink.transfer.data.ClipboardHelper
import com.airlink.transfer.data.MediaStorageHelper
import com.airlink.transfer.model.ServerState
import com.airlink.transfer.network.NearbyDiscoveryManager
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.content.streamProvider
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.random.Random

class LocalServerService : Service() {

    private var server: ApplicationEngine? = null
    private var activePin: String = ""
    private var nearbyManager: NearbyDiscoveryManager? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (server == null) {
            activePin = Random.nextInt(1000, 9999).toString()
            val ip = getLocalIpAddress() ?: "127.0.0.1"
            val url = "http://$ip:$PORT"

            val notification = buildNotification(url, activePin)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }

            acquireWifiLock()
            startKtorServer(activePin)
            nearbyManager = NearbyDiscoveryManager(this).also { it.registerServer(PORT) }
            ServerState.setRunning(running = true, url = url, pin = activePin)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        nearbyManager?.unregisterServer()
        nearbyManager = null
        releaseWifiLock()
        server?.stop(500, 1000)
        server = null
        ServerState.setRunning(running = false)
        super.onDestroy()
    }

    private fun startKtorServer(pin: String) {
        server = embeddedServer(CIO, port = PORT) {
            install(CORS) {
                anyHost()
                allowMethod(HttpMethod.Delete)
                allowHeader("X-AirLink-Pin")
                allowHeader(HttpHeaders.ContentType)
            }

            routing {
                // Static Web Dashboard UI
                get("/") {
                    serveAsset(call, "web/index.html", ContentType.Text.Html)
                }
                get("/style.css") {
                    serveAsset(call, "web/style.css", ContentType.Text.CSS)
                }
                get("/app.js") {
                    serveAsset(call, "web/app.js", ContentType.Application.JavaScript)
                }

                // Device & Connection Status
                get("/api/status") {
                    if (!isAuthorized(call, pin)) return@get
                    val ui = ServerState.state.value
                    val stat = StatFs(Environment.getDataDirectory().path)
                    val json = JSONObject().apply {
                        put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                        put("androidVersion", Build.VERSION.RELEASE)
                        put("batteryPercent", getBatteryPercent())
                        put("freeBytes", stat.availableBytes)
                        put("totalBytes", stat.totalBytes)
                        put("isPro", ui.isPro)
                        put("isScreenMirroring", ui.isScreenMirroring)
                        put("filesTransferredCount", ui.filesTransferredCount)
                        put("bytesTransferredTotal", ui.bytesTransferredTotal)
                    }
                    call.respondText(json.toString(), ContentType.Application.Json)
                }

                // AirLink Folder Files (List / Upload / Download / Delete / Batch ZIP)
                get("/api/files") {
                    if (!isAuthorized(call, pin)) return@get
                    val files = MediaStorageHelper.listAirLinkFiles(this@LocalServerService)
                    val arr = JSONArray()
                    for (f in files) {
                        arr.put(JSONObject().apply {
                            put("id", f.id)
                            put("name", f.name)
                            put("size", f.size)
                            put("mimeType", f.mimeType)
                            put("dateModifiedSec", f.dateModifiedSec)
                        })
                    }
                    call.respondText(arr.toString(), ContentType.Application.Json)
                }

                post("/api/upload") {
                    if (!isAuthorized(call, pin)) return@post
                    var uploadedCount = 0
                    val multipart = call.receiveMultipart()
                    multipart.forEachPart { part ->
                        if (part is PartData.FileItem) {
                            val bytesSaved = part.streamProvider().use { input ->
                                MediaStorageHelper.saveUploadedFile(
                                    context = this@LocalServerService,
                                    originalName = part.originalFileName ?: "upload.bin",
                                    mimeType = part.contentType?.toString(),
                                    input = input
                                )
                            }
                            ServerState.recordTransfer(bytesSaved)
                            uploadedCount++
                        }
                        part.dispose()
                    }
                    call.respondText(
                        """{"ok":true,"uploaded":$uploadedCount}""",
                        ContentType.Application.Json
                    )
                }

                get("/api/download") {
                    if (!isAuthorized(call, pin)) return@get
                    val key = call.request.queryParameters["id"]
                        ?: call.request.queryParameters["name"].orEmpty()
                    val found = MediaStorageHelper.openAirLinkFileStream(this@LocalServerService, key)
                    if (found == null) {
                        call.respondText("File not found", status = HttpStatusCode.NotFound)
                        return@get
                    }
                    val (item, stream) = found
                    call.response.header(
                        HttpHeaders.ContentDisposition,
                        ContentDisposition.Attachment.withParameter(
                            ContentDisposition.Parameters.FileName,
                            item.name
                        ).toString()
                    )
                    call.respondOutputStream(ContentType.Application.OctetStream) {
                        stream.use { it.copyTo(this) }
                    }
                }

                delete("/api/files") {
                    if (!isAuthorized(call, pin)) return@delete
                    val key = call.request.queryParameters["id"]
                        ?: call.request.queryParameters["name"].orEmpty()
                    val deleted = MediaStorageHelper.deleteAirLinkFile(this@LocalServerService, key)
                    if (deleted) {
                        call.respondText("""{"ok":true}""", ContentType.Application.Json)
                    } else {
                        call.respondText("Not found", status = HttpStatusCode.NotFound)
                    }
                }

                get("/api/files/zip") {
                    if (!isAuthorized(call, pin)) return@get
                    if (!ServerState.state.value.isPro) {
                        call.respondText(
                            """{"error":"Batch ZIP download requires AirLink Pro."}""",
                            ContentType.Application.Json,
                            HttpStatusCode.PaymentRequired
                        )
                        return@get
                    }
                    call.response.header(
                        HttpHeaders.ContentDisposition,
                        ContentDisposition.Attachment.withParameter(
                            ContentDisposition.Parameters.FileName,
                            "AirLink_Files.zip"
                        ).toString()
                    )
                    call.respondOutputStream(ContentType.Application.Zip) {
                        MediaStorageHelper.writeZipOfAllFiles(this@LocalServerService, this)
                    }
                }

                // Phone Media Gallery (Photos, Videos, Audio)
                get("/api/media") {
                    if (!isAuthorized(call, pin)) return@get
                    val type = call.request.queryParameters["type"] ?: "image"
                    val items = MediaStorageHelper.listMedia(this@LocalServerService, type)
                    val arr = JSONArray()
                    for (m in items) {
                        arr.put(JSONObject().apply {
                            put("id", m.id)
                            put("name", m.name)
                            put("size", m.size)
                            put("mimeType", m.mimeType)
                            put("dateModifiedSec", m.dateModifiedSec)
                        })
                    }
                    call.respondText(arr.toString(), ContentType.Application.Json)
                }

                get("/api/media/thumb") {
                    if (!isAuthorized(call, pin)) return@get
                    val type = call.request.queryParameters["type"] ?: "image"
                    val id = call.request.queryParameters["id"]?.toLongOrNull()
                    if (id == null) {
                        call.respondText("Invalid id", status = HttpStatusCode.BadRequest)
                        return@get
                    }
                    val bytes = MediaStorageHelper.getMediaThumbnailBytes(this@LocalServerService, type, id)
                    if (bytes == null) {
                        call.respondText("No thumbnail", status = HttpStatusCode.NotFound)
                        return@get
                    }
                    call.respondBytes(bytes, ContentType.Image.JPEG)
                }

                get("/api/media/download") {
                    if (!isAuthorized(call, pin)) return@get
                    val type = call.request.queryParameters["type"] ?: "image"
                    val id = call.request.queryParameters["id"]?.toLongOrNull()
                    if (id == null) {
                        call.respondText("Invalid id", status = HttpStatusCode.BadRequest)
                        return@get
                    }
                    val opened = MediaStorageHelper.openMediaStream(this@LocalServerService, type, id)
                    if (opened == null) {
                        call.respondText("Media not found", status = HttpStatusCode.NotFound)
                        return@get
                    }
                    val (name, mime, stream) = opened
                    call.response.header(
                        HttpHeaders.ContentDisposition,
                        ContentDisposition.Attachment.withParameter(
                            ContentDisposition.Parameters.FileName,
                            name
                        ).toString()
                    )
                    val contentType = runCatching { ContentType.parse(mime) }
                        .getOrDefault(ContentType.Application.OctetStream)
                    call.respondOutputStream(contentType) {
                        stream.use { it.copyTo(this) }
                    }
                }

                // Installed Apps & APK Backup Export
                get("/api/apps") {
                    if (!isAuthorized(call, pin)) return@get
                    val apps = MediaStorageHelper.listInstalledApps(this@LocalServerService)
                    val arr = JSONArray()
                    for (app in apps) {
                        arr.put(JSONObject().apply {
                            put("appName", app.appName)
                            put("packageName", app.packageName)
                            put("versionName", app.versionName)
                            put("apkSizeBytes", app.apkSizeBytes)
                            put("isSystemApp", app.isSystemApp)
                        })
                    }
                    call.respondText(arr.toString(), ContentType.Application.Json)
                }

                get("/api/apps/download") {
                    if (!isAuthorized(call, pin)) return@get
                    val pkg = call.request.queryParameters["package"].orEmpty()
                    val apk = MediaStorageHelper.getApkFile(this@LocalServerService, pkg)
                    if (apk == null) {
                        call.respondText("APK not found", status = HttpStatusCode.NotFound)
                        return@get
                    }
                    val (fileName, file) = apk
                    call.response.header(
                        HttpHeaders.ContentDisposition,
                        ContentDisposition.Attachment.withParameter(
                            ContentDisposition.Parameters.FileName,
                            fileName
                        ).toString()
                    )
                    call.respondFile(file)
                }

                // Live Clipboard Sync
                get("/api/clipboard") {
                    if (!isAuthorized(call, pin)) return@get
                    val text = ClipboardHelper.readClipboardText(this@LocalServerService)
                    val json = JSONObject().put("text", text)
                    call.respondText(json.toString(), ContentType.Application.Json)
                }

                post("/api/clipboard") {
                    if (!isAuthorized(call, pin)) return@post
                    val body = call.receiveText()
                    val text = runCatching { JSONObject(body).optString("text", "") }.getOrDefault(body)
                    ClipboardHelper.setClipboardText(this@LocalServerService, text)
                    call.respondText("""{"ok":true}""", ContentType.Application.Json)
                }

                // Live Notifications Feed
                get("/api/notifications") {
                    if (!isAuthorized(call, pin)) return@get
                    val arr = JSONArray()
                    ServerState.state.value.notifications.forEach { n ->
                        arr.put(JSONObject().apply {
                            put("app", n.app)
                            put("title", n.title)
                            put("text", n.text)
                            put("timestamp", n.timestamp)
                        })
                    }
                    call.respondText(arr.toString(), ContentType.Application.Json)
                }

                delete("/api/notifications") {
                    if (!isAuthorized(call, pin)) return@delete
                    ServerState.clearNotifications()
                    call.respondText("""{"ok":true}""", ContentType.Application.Json)
                }

                // Live Screen Mirroring MJPEG Stream
                get("/api/screen/stream") {
                    if (!isAuthorized(call, pin)) return@get
                    if (!ServerState.state.value.isScreenMirroring) {
                        call.respondText(
                            "Screen mirroring is not active on device.",
                            status = HttpStatusCode.ServiceUnavailable
                        )
                        return@get
                    }

                    call.response.header(HttpHeaders.CacheControl, "no-store, no-cache, must-revalidate")
                    val streamType = ContentType.parse("multipart/x-mixed-replace; boundary=frame")
                    call.respondOutputStream(streamType) {
                        var lastSeq = -1L
                        while (coroutineContext.isActive && ServerState.state.value.isScreenMirroring) {
                            val (seq, frame) = ScreenStreamHub.getLatestFrame()
                            if (frame != null && seq != lastSeq) {
                                lastSeq = seq
                                val header = "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.size}\r\n\r\n"
                                write(header.toByteArray(Charsets.US_ASCII))
                                write(frame)
                                write("\r\n".toByteArray(Charsets.US_ASCII))
                                flush()
                            } else {
                                delay(40L)
                            }
                        }
                    }
                }
            }
        }.start(wait = false)
    }

    private suspend fun isAuthorized(call: ApplicationCall, expectedPin: String): Boolean {
        val headerPin = call.request.headers["X-AirLink-Pin"]
        val queryPin = call.request.queryParameters["pin"]
        if (headerPin == expectedPin || queryPin == expectedPin) return true
        call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized)
        return false
    }

    private suspend fun serveAsset(call: ApplicationCall, path: String, type: ContentType) {
        val bytes = assets.open(path).use { it.readBytes() }
        call.respondBytes(bytes, type)
    }

    private fun getBatteryPercent(): Int {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }

    private fun getLocalIpAddress(): String? {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        val candidates = mutableListOf<String>()
        for (intf in interfaces) {
            if (!intf.isUp || intf.isLoopback) continue
            for (addr in intf.inetAddresses) {
                if (!addr.isLoopbackAddress && addr is Inet4Address) {
                    val host = addr.hostAddress ?: continue
                    if (host.startsWith("192.168.") || host.startsWith("10.")) {
                        return host
                    }
                    candidates.add(host)
                }
            }
        }
        return candidates.firstOrNull()
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "AirLink:ServerLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    private fun buildNotification(url: String, pin: String): Notification {
        val channelId = "airlink_server"
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            channelId,
            "AirLink Wireless Server",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, LocalServerService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("AirLink Active: $url")
            .setContentText("Pairing PIN: $pin")
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop Server", stopIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val PORT = 8080
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.airlink.transfer.STOP_SERVER"
    }
}
