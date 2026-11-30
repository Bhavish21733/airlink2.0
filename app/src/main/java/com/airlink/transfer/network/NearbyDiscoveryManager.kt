package com.airlink.transfer.network

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.OpenableColumns
import com.airlink.transfer.model.NearbyPeer
import com.airlink.transfer.model.ServerState
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.util.UUID

class NearbyDiscoveryManager(private val context: Context) {

    private val nsdManager: NsdManager =
        context.getSystemService(Context.NSD_SERVICE) as NsdManager

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var registeredServiceName: String? = null

    fun registerServer(port: Int) {
        unregisterServer()
        val info = NsdServiceInfo().apply {
            serviceName = "AirLink-${Build.MODEL}".take(32)
            serviceType = SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                registeredServiceName = serviceInfo.serviceName
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        try {
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
        }
    }

    fun unregisterServer() {
        registrationListener?.let { listener ->
            try {
                nsdManager.unregisterService(listener)
            } catch (_: Exception) {
            }
        }
        registrationListener = null
        registeredServiceName = null
    }

    fun startDiscovery() {
        stopDiscovery()
        ServerState.clearPeers()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}

            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("_airlink")) return
                if (service.serviceName == registeredServiceName) return
                resolveService(service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                ServerState.removePeer(service.serviceName)
            }

            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        discoveryListener = listener
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
        }
    }

    fun stopDiscovery() {
        discoveryListener?.let { listener ->
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
        discoveryListener = null
    }

    @Suppress("DEPRECATION")
    private fun resolveService(serviceInfo: NsdServiceInfo) {
        nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceResolved(info: NsdServiceInfo) {
                val host = info.host?.takeIf { it is Inet4Address }?.hostAddress
                    ?: info.host?.hostAddress
                    ?: return
                ServerState.addPeer(
                    NearbyPeer(
                        serviceName = info.serviceName,
                        host = host,
                        port = info.port
                    )
                )
            }
        })
    }

    companion object {
        private const val SERVICE_TYPE = "_airlink._tcp."

        fun sendUriToPeer(
            context: Context,
            baseUrl: String,
            pin: String,
            uri: Uri
        ): Result<String> {
            return try {
                val resolver = context.contentResolver
                val fileName = queryDisplayName(context, uri)
                val mimeType = resolver.getType(uri) ?: "application/octet-stream"
                val boundary = "----AirLinkBoundary${UUID.randomUUID()}"

                val url = URL("${baseUrl.trimEnd('/')}/api/upload")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    useCaches = false
                    setChunkedStreamingMode(64 * 1024)
                    setRequestProperty("X-AirLink-Pin", pin.trim())
                    setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                    connectTimeout = 8000
                    readTimeout = 30000
                }

                DataOutputStream(conn.outputStream).use { out ->
                    val header = buildString {
                        append("--$boundary\r\n")
                        append("Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n")
                        append("Content-Type: $mimeType\r\n\r\n")
                    }
                    out.write(header.toByteArray(Charsets.UTF_8))

                    resolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                        }
                    } ?: throw IllegalStateException("Cannot read selected file")

                    out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                }

                val code = conn.responseCode
                conn.disconnect()
                when (code) {
                    in 200..299 -> Result.success(fileName)
                    401 -> Result.failure(IllegalArgumentException("Wrong PIN on target device"))
                    else -> Result.failure(IllegalStateException("Transfer failed (HTTP $code)"))
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        private fun queryDisplayName(context: Context, uri: Uri): String {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    return cursor.getString(idx) ?: "shared_file"
                }
            }
            return uri.lastPathSegment ?: "shared_file"
        }
    }
}
