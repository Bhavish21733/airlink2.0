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
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Framed WebRTC DataChannel protocol helpers for encrypted control and streaming file transfers.
 */
object RemoteProtocol {

    const val CHUNK_SIZE = 16 * 1024
    const val DEFAULT_MAX_FILE_SIZE_BYTES = 512L * 1024L * 1024L // 512 MiB safety cap
    const val DEFAULT_MAX_CONCURRENT_INCOMING = 3
    private const val BACKPRESSURE_THRESHOLD_BYTES = 512 * 1024L
    private const val BACKPRESSURE_STALL_TIMEOUT_MS = 30_000L
    private const val WRITER_JOIN_TIMEOUT_MS = 10_000L
    private val VALID_TRANSFER_ID_REGEX = Regex("^[a-zA-Z0-9._-]{3,64}$")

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
        val pipeOut: PipedOutputStream,
        val writerThread: Thread,
        val digest: MessageDigest = MessageDigest.getInstance("SHA-256"),
        @Volatile var bytesReceived: Long = 0L,
        @Volatile var bytesWrittenToSink: Long = -1L,
        @Volatile var writeError: Throwable? = null,
        @Volatile var failureReason: String? = null
    )

    class FileTransferCoordinator(
        private val context: Context? = null,
        private val sendFileText: (String) -> Boolean,
        private val sendFileBinary: (ByteArray) -> Boolean,
        private val bufferedAmount: () -> Long,
        private val onProgress: (TransferProgress?) -> Unit,
        private val onStatus: (String) -> Unit,
        private val onDownloadComplete: (String, Long) -> Unit,
        private val maxFileSizeBytes: Long = DEFAULT_MAX_FILE_SIZE_BYTES,
        private val maxConcurrentIncoming: Int = DEFAULT_MAX_CONCURRENT_INCOMING,
        private val saveSink: (name: String, mime: String, input: InputStream) -> Long = { name, mime, input ->
            val ctx = requireNotNull(context) {
                "Android Context is required when using the default MediaStorageHelper sink."
            }
            MediaStorageHelper.saveUploadedFile(ctx, name, mime, input)
        }
    ) {
        private val incoming = ConcurrentHashMap<String, IncomingTransfer>()
        private val cancelledIds = ConcurrentHashMap.newKeySet<String>()

        fun cancelTransfer(transferId: String) {
            cancelledIds.add(transferId)
            val entry = incoming.remove(transferId)
            if (entry != null) {
                entry.failureReason = "Transfer cancelled."
                runCatching { entry.pipeOut.close() }
                runCatching { entry.writerThread.interrupt() }
            }
            sendFileText(
                JSONObject().apply {
                    put("op", "file_cancel")
                    put("transferId", transferId)
                }.toString()
            )
            onProgress(null)
            onStatus("Transfer cancelled.")
        }

        suspend fun sendStoredFileToPeer(
            fileIdOrName: String,
            transferId: String,
            direction: String = "download"
        ): Boolean {
            val ctx = context ?: return false
            val pair = MediaStorageHelper.openAnyFileStream(ctx, fileIdOrName) ?: return false
            val (item, input) = pair
            return input.use {
                sendStream(
                    transferId = transferId,
                    name = item.name,
                    mimeType = item.mimeType,
                    size = item.size,
                    direction = direction,
                    input = it
                )
            }
        }

        suspend fun sendUriToPeer(uri: Uri, transferId: String, direction: String = "upload"): Boolean {
            val ctx = context ?: return false
            val resolver = ctx.contentResolver
            var name = "file_${System.currentTimeMillis()}"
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

        suspend fun sendStream(
            transferId: String,
            name: String,
            mimeType: String,
            size: Long,
            direction: String,
            input: InputStream
        ): Boolean {
            if (!isValidTransferId(transferId)) {
                onStatus("Rejected invalid transferId.")
                return false
            }
            if (size < 0L || size > maxFileSizeBytes) {
                onStatus("File exceeds maximum allowed transfer size ($maxFileSizeBytes bytes).")
                return false
            }
            val safeName = MediaStorageHelper.sanitizeFileName(name)
            cancelledIds.remove(transferId)
            val startJson = JSONObject().apply {
                put("op", "file_start")
                put("transferId", transferId)
                put("name", safeName)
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
                var waitedMs = 0L
                while (bufferedAmount() > BACKPRESSURE_THRESHOLD_BYTES) {
                    if (cancelledIds.contains(transferId)) {
                        cancelledIds.remove(transferId)
                        onProgress(null)
                        return false
                    }
                    if (waitedMs >= BACKPRESSURE_STALL_TIMEOUT_MS) {
                        sendFileError(transferId, "DataChannel backpressure timeout.")
                        onProgress(null)
                        return false
                    }
                    delay(15L)
                    waitedMs += 15L
                }
                val read = input.read(buffer)
                if (read <= 0) break

                if (sentTotal + read > maxFileSizeBytes) {
                    sendFileError(transferId, "Stream exceeded max transfer size limit.")
                    onProgress(null)
                    return false
                }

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
                        fileName = safeName,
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
            val sentDone = sendFileText(doneJson.toString())
            onProgress(null)
            if (sentDone) {
                onStatus("Sent $safeName ($sentTotal bytes)")
            }
            return sentDone
        }

        fun onFileText(text: String) {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (json.optString("op")) {
                "file_start" -> {
                    val transferId = json.optString("transferId").trim()
                    if (!isValidTransferId(transferId)) {
                        onStatus("Ignored transfer with invalid transferId.")
                        return
                    }
                    if (incoming.containsKey(transferId)) {
                        sendFileError(transferId, "Duplicate transferId rejected.")
                        onStatus("Rejected duplicate transferId: $transferId")
                        return
                    }
                    if (incoming.size >= maxConcurrentIncoming) {
                        sendFileError(transferId, "Concurrent transfer limit ($maxConcurrentIncoming) reached.")
                        onStatus("Rejected $transferId: max concurrent transfers reached.")
                        return
                    }

                    val size = json.optLong("size", -1L)
                    if (size < 0L || size > maxFileSizeBytes) {
                        sendFileError(transferId, "Declared size ($size) exceeds limit ($maxFileSizeBytes).")
                        onStatus("Rejected file: invalid or oversized ($size bytes).")
                        return
                    }

                    val safeName = MediaStorageHelper.sanitizeFileName(
                        json.optString("name", "remote_file").ifBlank { "remote_file" }
                    )
                    val mime = json.optString("mimeType", "application/octet-stream")
                        .ifBlank { "application/octet-stream" }
                    val direction = json.optString("direction", "upload")

                    val pipeIn = PipedInputStream(64 * 1024)
                    val pipeOut = PipedOutputStream(pipeIn)

                    lateinit var entryRef: IncomingTransfer
                    val worker = thread(name = "AirLinkRemoteSave-$transferId", start = false) {
                        try {
                            val written = saveSink(safeName, mime, pipeIn)
                            entryRef.bytesWrittenToSink = written
                        } catch (err: Throwable) {
                            entryRef.writeError = err
                            entryRef.failureReason = err.message ?: err.javaClass.simpleName
                        } finally {
                            runCatching { pipeIn.close() }
                        }
                    }

                    entryRef = IncomingTransfer(
                        transferId = transferId,
                        name = safeName,
                        mimeType = mime,
                        expectedSize = size,
                        direction = direction,
                        pipeOut = pipeOut,
                        writerThread = worker
                    )
                    val prev = incoming.putIfAbsent(transferId, entryRef)
                    if (prev != null) {
                        runCatching { pipeOut.close() }
                        runCatching { pipeIn.close() }
                        sendFileError(transferId, "Duplicate concurrent transferId.")
                        return
                    }
                    worker.start()
                    onStatus("Receiving $safeName...")
                }

                "file_done" -> {
                    val transferId = json.optString("transferId").trim()
                    val expectedSha = json.optString("sha256", "").trim()
                    val reportedBytes = if (json.has("bytes")) json.optLong("bytes", -1L) else -1L
                    val entry = incoming.remove(transferId) ?: return

                    runCatching { entry.pipeOut.close() }
                    runCatching { entry.writerThread.join(WRITER_JOIN_TIMEOUT_MS) }
                    onProgress(null)

                    if (entry.writerThread.isAlive) {
                        runCatching { entry.writerThread.interrupt() }
                        val err = "Disk save timed out for ${entry.name}"
                        sendFileError(transferId, err)
                        onStatus(err)
                        return
                    }

                    val writeFailure = entry.writeError ?: entry.failureReason?.let { IllegalStateException(it) }
                    if (writeFailure != null) {
                        val err = "Save failed (${entry.name}): ${writeFailure.message}"
                        sendFileError(transferId, err)
                        onStatus(err)
                        return
                    }

                    if (entry.bytesReceived != entry.expectedSize ||
                        (reportedBytes >= 0L && entry.bytesReceived != reportedBytes)
                    ) {
                        val err = "Incomplete transfer (${entry.name}): received ${entry.bytesReceived} of ${entry.expectedSize} bytes"
                        sendFileError(transferId, err)
                        onStatus(err)
                        return
                    }

                    if (entry.bytesWrittenToSink != entry.bytesReceived) {
                        val err = "Storage write mismatch (${entry.name}): wrote ${entry.bytesWrittenToSink} of ${entry.bytesReceived} bytes"
                        sendFileError(transferId, err)
                        onStatus(err)
                        return
                    }

                    val actualSha = entry.digest.digest().joinToString("") { "%02x".format(it) }
                    if (expectedSha.isNotBlank() && !actualSha.equals(expectedSha, ignoreCase = true)) {
                        val err = "Checksum mismatch for ${entry.name}"
                        sendFileError(transferId, err)
                        onStatus(err)
                        return
                    }

                    onStatus("Received ${entry.name} (${entry.bytesReceived} bytes)")
                    onDownloadComplete(entry.name, entry.bytesReceived)
                }

                "file_cancel" -> {
                    val transferId = json.optString("transferId").trim()
                    cancelledIds.add(transferId)
                    val entry = incoming.remove(transferId)
                    if (entry != null) {
                        entry.failureReason = "Remote peer cancelled transfer."
                        runCatching { entry.pipeOut.close() }
                        runCatching { entry.writerThread.interrupt() }
                    }
                    onProgress(null)
                    onStatus("Remote peer cancelled transfer.")
                }

                "file_error" -> {
                    val transferId = json.optString("transferId").trim()
                    val entry = incoming.remove(transferId)
                    if (entry != null) {
                        entry.failureReason = json.optString("error", "Remote transfer error")
                        runCatching { entry.pipeOut.close() }
                        runCatching { entry.writerThread.interrupt() }
                    }
                    onProgress(null)
                    onStatus("Remote transfer error: ${json.optString("error")}")
                }
            }
        }

        fun onFileBinary(frame: ByteArray) {
            val parsed = parseBinaryFrame(frame) ?: return
            val (transferId, payload) = parsed
            val entry = incoming[transferId] ?: return
            if (entry.writeError != null || entry.failureReason != null) {
                incoming.remove(transferId)
                runCatching { entry.pipeOut.close() }
                onProgress(null)
                return
            }

            val nextTotal = entry.bytesReceived + payload.size
            if (nextTotal > maxFileSizeBytes || nextTotal > entry.expectedSize) {
                incoming.remove(transferId)
                val msg = "Transfer ${entry.name} exceeded declared/maximum size."
                entry.failureReason = msg
                runCatching { entry.pipeOut.close() }
                runCatching { entry.writerThread.interrupt() }
                sendFileError(transferId, msg)
                onProgress(null)
                onStatus(msg)
                return
            }

            entry.digest.update(payload)
            entry.bytesReceived = nextTotal
            try {
                entry.pipeOut.write(payload)
            } catch (io: Throwable) {
                incoming.remove(transferId)
                entry.writeError = io
                entry.failureReason = io.message ?: "Pipe write failed"
                runCatching { entry.pipeOut.close() }
                sendFileError(transferId, entry.failureReason ?: "Storage write failed")
                onProgress(null)
                onStatus("Save failed (${entry.name}): ${entry.failureReason}")
                return
            }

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

        fun activeIncomingCount(): Int = incoming.size

        fun closeAll() {
            for (entry in incoming.values) {
                entry.failureReason = "Transfer session closed before completion."
                runCatching { entry.pipeOut.close() }
                runCatching { entry.writerThread.interrupt() }
            }
            incoming.clear()
            onProgress(null)
        }

        private fun sendFileError(transferId: String, message: String) {
            sendFileText(
                JSONObject().apply {
                    put("op", "file_error")
                    put("transferId", transferId)
                    put("error", message)
                }.toString()
            )
        }
    }

    fun isValidTransferId(transferId: String): Boolean = VALID_TRANSFER_ID_REGEX.matches(transferId)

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
