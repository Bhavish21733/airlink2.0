package com.airlink.transfer.remote.rtc

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.airlink.transfer.data.MediaStorageHelper
import com.airlink.transfer.remote.model.RemoteAppInfo
import com.airlink.transfer.remote.model.RemoteFileSummary
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Client-independent encrypted DataChannel protocol shared by PC Browser and Android controllers.
 * Binary file chunks frame: [4-byte big-endian transferId length][UTF-8 transferId][chunk bytes <= 16KB].
 */
object RemoteProtocol {

    const val CHUNK_SIZE = 16 * 1024

    data class TransferProgress(
        val transferId: String,
        val fileName: String,
        val bytesTransferred: Long,
        val totalBytes: Long,
        val direction: String,
        val active: Boolean
    )

    data class IncomingTransfer(
        val transferId: String,
        val name: String,
        val mimeType: String,
        val expectedSize: Long,
        val direction: String,
        val digest: MessageDigest = MessageDigest.getInstance("SHA-256"),
        val pipeOut: PipedOutputStream,
        val writerThread: Thread,
        var bytesReceived: Long = 0L
    )

    class FileTransferCoordinator(
        private val context: Context,
        private val sendFileText: (String) -> Boolean,
        private val sendFileBinary: (ByteArray) -> Boolean,
        private val bufferedAmount: () -> Long,
        private val onProgress: (TransferProgress?) -> Unit = {},
        private val onStatus: (String) -> Unit,
        private val onDownloadComplete: (String, Long) -> Unit
    ) {
        private val incoming = ConcurrentHashMap<String, IncomingTransfer>()
        private val cancelledIds = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

        fun cancelTransfer(transferId: String) {
            cancelledIds.add(transferId)
            val entry = incoming.remove(transferId)
            if (entry != null) {
                runCatching { entry.pipeOut.close() }
                onStatus("Cancelled transfer: ${entry.name}")
            }
            sendFileText(
                JSONObject().apply {
                    put("op", "file_cancel")
                    put("transferId", transferId)
                }.toString()
            )
            onProgress(null)
        }

        suspend fun sendStoredFileToPeer(
            idOrName: String,
            transferId: String,
            direction: String = "download"
        ): Boolean {
            val opened = MediaStorageHelper.openAnyFileStream(context, idOrName) ?: return false
            val (item, stream) = opened
            return stream.use { input ->
                sendStream(
                    transferId = transferId,
                    name = item.name,
                    mimeType = item.mimeType,
                    size = item.size,
                    direction = direction,
                    input = input
                )
            }
        }

        suspend fun sendUriToPeer(uri: Uri, transferId: String, direction: String = "upload"): Boolean {
            val resolver = context.contentResolver
            var name = "shared_file"
            var size = 0L
            resolver.query(uri, null, null, null, null)?.use { c ->
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (c.moveToFirst()) {
                    if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                    if (sizeIdx >= 0) size = c.getLong(sizeIdx)
                }
            }
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            val input = resolver.openInputStream(uri) ?: return false
            return input.use {
                sendStream(transferId, name, mime, size, direction, it)
            }
        }

        private suspend fun sendStream(
            transferId: String,
            name: String,
            mimeType: String,
            size: Long,
            direction: String,
            input: java.io.InputStream
        ): Boolean {
            cancelledIds.remove(transferId)
            val startJson = JSONObject().apply {
                put("op", "file_start")
                put("transferId", transferId)
                put("name", name)
                put("mimeType", mimeType)
                put("size", size)
                put("direction", direction)
            }
            if (!sendFileText(startJson.toString())) return false

            val idBytes = transferId.toByteArray(Charsets.UTF_8)
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(CHUNK_SIZE)
            var sentTotal = 0L

            while (true) {
                if (cancelledIds.contains(transferId)) {
                    cancelledIds.remove(transferId)
                    onProgress(null)
                    return false
                }
                while (bufferedAmount() > 512 * 1024) {
                    if (cancelledIds.contains(transferId)) {
                        cancelledIds.remove(transferId)
                        onProgress(null)
                        return false
                    }
                    delay(15L)
                }
                val read = input.read(buffer)
                if (read <= 0) break

                digest.update(buffer, 0, read)
                sentTotal += read

                val frame = buildBinaryFrame(idBytes, buffer, read)
                if (!sendFileBinary(frame)) {
                    onProgress(null)
                    return false
                }

                onProgress(
                    TransferProgress(
                        transferId = transferId,
                        fileName = name,
                        bytesTransferred = sentTotal,
                        totalBytes = size,
                        direction = direction,
                        active = true
                    )
                )
            }

            val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
            val doneJson = JSONObject().apply {
                put("op", "file_done")
                put("transferId", transferId)
                put("bytes", sentTotal)
                put("sha256", shaHex)
            }
            sendFileText(doneJson.toString())
            onProgress(null)
            onStatus("Sent $name ($sentTotal bytes)")
            return true
        }

        fun onFileText(text: String) {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (json.optString("op")) {
                "file_start" -> {
                    val transferId = json.optString("transferId")
                    val name = json.optString("name", "remote_file")
                    val mime = json.optString("mimeType", "application/octet-stream")
                    val size = json.optLong("size", 0L)
                    val direction = json.optString("direction", "upload")

                    val pipeIn = PipedInputStream(64 * 1024)
                    val pipeOut = PipedOutputStream(pipeIn)

                    val worker = thread(name = "AirLinkRemoteSave-$transferId") {
                        runCatching {
                            MediaStorageHelper.saveUploadedFile(context, name, mime, pipeIn)
                        }.onFailure { err ->
                            onStatus("Save failed ($name): ${err.message}")
                        }
                    }

                    incoming[transferId] = IncomingTransfer(
                        transferId = transferId,
                        name = name,
                        mimeType = mime,
                        expectedSize = size,
                        direction = direction,
                        pipeOut = pipeOut,
                        writerThread = worker
                    )
                    onStatus("Receiving $name...")
                }

                "file_done" -> {
                    val transferId = json.optString("transferId")
                    val expectedSha = json.optString("sha256")
                    val entry = incoming.remove(transferId) ?: return
                    runCatching { entry.pipeOut.close() }
                    entry.writerThread.join(5000)
                    onProgress(null)

                    val actualSha = entry.digest.digest().joinToString("") { "%02x".format(it) }
                    if (expectedSha.isNotBlank() && actualSha != expectedSha) {
                        onStatus("Checksum mismatch for ${entry.name}")
                    } else {
                        onStatus("Received ${entry.name} (${entry.bytesReceived} bytes)")
                        onDownloadComplete(entry.name, entry.bytesReceived)
                    }
                }

                "file_cancel" -> {
                    val transferId = json.optString("transferId")
                    cancelledIds.add(transferId)
                    val entry = incoming.remove(transferId)
                    runCatching { entry?.pipeOut?.close() }
                    onProgress(null)
                    onStatus("Remote peer cancelled transfer.")
                }

                "file_error" -> {
                    val transferId = json.optString("transferId")
                    val entry = incoming.remove(transferId)
                    runCatching { entry?.pipeOut?.close() }
                    onProgress(null)
                    onStatus("Remote transfer error: ${json.optString("error")}")
                }
            }
        }

        fun onFileBinary(frame: ByteArray) {
            val parsed = parseBinaryFrame(frame) ?: return
            val (transferId, payload) = parsed
            val entry = incoming[transferId] ?: return
            entry.digest.update(payload)
            entry.bytesReceived += payload.size
            runCatching { entry.pipeOut.write(payload) }
            onProgress(
                TransferProgress(
                    transferId = transferId,
                    fileName = entry.name,
                    bytesTransferred = entry.bytesReceived,
                    totalBytes = entry.expectedSize,
                    direction = entry.direction,
                    active = true
                )
            )
        }

        fun closeAll() {
            for (entry in incoming.values) {
                runCatching { entry.pipeOut.close() }
            }
            incoming.clear()
            onProgress(null)
        }
    }

    fun buildBinaryFrame(idBytes: ByteArray, chunk: ByteArray, length: Int): ByteArray {
        return ByteBuffer.allocate(4 + idBytes.size + length)
            .putInt(idBytes.size)
            .put(idBytes)
            .put(chunk, 0, length)
            .array()
    }

    fun parseBinaryFrame(frame: ByteArray): Pair<String, ByteArray>? {
        if (frame.size < 4) return null
        val bb = ByteBuffer.wrap(frame)
        val idLen = bb.int
        if (idLen <= 0 || idLen > frame.size - 4) return null
        val idBytes = ByteArray(idLen)
        bb.get(idBytes)
        val transferId = String(idBytes, Charsets.UTF_8)
        val payloadLen = bb.remaining()
        if (payloadLen <= 0) return null
        val payload = ByteArray(payloadLen)
        bb.get(payload)
        return transferId to payload
    }

    fun buildFilesListJson(context: Context, category: String = "airlink"): String {
        val files = MediaStorageHelper.listByCategory(context, category)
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
        return JSONObject().apply {
            put("op", "files_list")
            put("category", category)
            put("files", arr)
        }.toString()
    }

    fun parseFilesList(json: JSONObject): List<RemoteFileSummary> {
        val arr = json.optJSONArray("files") ?: return emptyList()
        val list = mutableListOf<RemoteFileSummary>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            list.add(
                RemoteFileSummary(
                    id = item.optString("id"),
                    name = item.optString("name"),
                    size = item.optLong("size"),
                    mimeType = item.optString("mimeType", "application/octet-stream"),
                    dateModifiedSec = item.optLong("dateModifiedSec", 0L)
                )
            )
        }
        return list
    }

    fun buildAppsListJson(context: Context): String {
        val apps = MediaStorageHelper.listInstalledApps(context)
        val arr = JSONArray()
        for (a in apps) {
            arr.put(JSONObject().apply {
                put("appName", a.appName)
                put("packageName", a.packageName)
                put("versionName", a.versionName)
                put("apkSizeBytes", a.apkSizeBytes)
            })
        }
        return JSONObject().apply {
            put("op", "apps_list")
            put("apps", arr)
        }.toString()
    }

    fun parseAppsList(json: JSONObject): List<RemoteAppInfo> {
        val arr = json.optJSONArray("apps") ?: return emptyList()
        val list = mutableListOf<RemoteAppInfo>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            list.add(
                RemoteAppInfo(
                    appName = item.optString("appName"),
                    packageName = item.optString("packageName"),
                    versionName = item.optString("versionName"),
                    sizeBytes = item.optLong("apkSizeBytes", 0L)
                )
            )
        }
        return list
    }
}
