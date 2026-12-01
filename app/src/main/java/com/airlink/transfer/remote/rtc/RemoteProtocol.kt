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
                buildJsonFields(
                    "op" to "file_cancel",
                    "transferId" to transferId
                )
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
            val startJsonText = buildJsonFields(
                "op" to "file_start",
                "transferId" to transferId,
                "name" to safeName,
                "mimeType" to mimeType,
                "size" to size,
                "direction" to direction
            )
            if (!sendFileText(startJsonText)) return false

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
            val doneJsonText = buildJsonFields(
                "op" to "file_done",
                "transferId" to transferId,
                "bytes" to sentTotal,
                "sha256" to shaHex
            )
            val sentDone = sendFileText(doneJsonText)
            onProgress(null)
            if (sentDone) {
                onStatus("Sent $safeName ($sentTotal bytes)")
            }
            return sentDone
        }

        fun onFileText(text: String) {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (json.optString("op")) {
                "file_start" -> handleFileStart(
                    transferId = json.optString("transferId"),
                    name = json.optString("name", "remote_file"),
                    mimeType = json.optString("mimeType", "application/octet-stream"),
                    size = json.optLong("size", -1L),
                    direction = json.optString("direction", "upload")
                )

                "file_done" -> handleFileDone(
                    transferId = json.optString("transferId"),
                    expectedSha = json.optString("sha256", ""),
                    reportedBytes = if (json.has("bytes")) json.optLong("bytes", -1L) else -1L
                )

                "file_cancel" -> handleFileCancel(json.optString("transferId"))

                "file_error" -> handleFileError(
                    transferId = json.optString("transferId"),
                    error = json.optString("error", "Remote transfer error")
                )
            }
        }

        fun handleFileStart(
            transferId: String,
            name: String,
            mimeType: String = "application/octet-stream",
            size: Long,
            direction: String = "upload"
        ) {
            val cleanId = transferId.trim()
            if (!isValidTransferId(cleanId)) {
                onStatus("Ignored transfer with invalid transferId.")
                return
            }
            if (incoming.containsKey(cleanId)) {
                sendFileError(cleanId, "Duplicate transferId rejected.")
                onStatus("Rejected duplicate transferId: $cleanId")
                return
            }
            if (incoming.size >= maxConcurrentIncoming) {
                sendFileError(cleanId, "Concurrent transfer limit ($maxConcurrentIncoming) reached.")
                onStatus("Rejected $cleanId: max concurrent transfers reached.")
                return
            }

            if (size < 0L || size > maxFileSizeBytes) {
                sendFileError(cleanId, "Declared size ($size) exceeds limit ($maxFileSizeBytes).")
                onStatus("Rejected file: invalid or oversized ($size bytes).")
                return
            }

            val safeName = MediaStorageHelper.sanitizeFileName(name.ifBlank { "remote_file" })
            val mime = mimeType.ifBlank { "application/octet-stream" }

            val pipeIn = PipedInputStream(64 * 1024)
            val pipeOut = PipedOutputStream(pipeIn)

            lateinit var entryRef: IncomingTransfer
            val worker = thread(name = "AirLinkRemoteSave-$cleanId", start = false) {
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
                transferId = cleanId,
                name = safeName,
                mimeType = mime,
                expectedSize = size,
                direction = direction,
                pipeOut = pipeOut,
                writerThread = worker
            )
            val prev = incoming.putIfAbsent(cleanId, entryRef)
            if (prev != null) {
                runCatching { pipeOut.close() }
                runCatching { pipeIn.close() }
                sendFileError(cleanId, "Duplicate concurrent transferId.")
                return
            }
            worker.start()
            onStatus("Receiving $safeName...")
        }

        fun handleFileDone(
            transferId: String,
            expectedSha: String = "",
            reportedBytes: Long = -1L
        ) {
            val cleanId = transferId.trim()
            val cleanSha = expectedSha.trim()
            val entry = incoming.remove(cleanId) ?: return

            runCatching { entry.pipeOut.close() }
            runCatching { entry.writerThread.join(WRITER_JOIN_TIMEOUT_MS) }
            onProgress(null)

            if (entry.writerThread.isAlive) {
                runCatching { entry.writerThread.interrupt() }
                val err = "Disk save timed out for ${entry.name}"
                sendFileError(cleanId, err)
                onStatus(err)
                return
            }

            val writeFailure = entry.writeError ?: entry.failureReason?.let { IllegalStateException(it) }
            if (writeFailure != null) {
                val err = "Save failed (${entry.name}): ${writeFailure.message}"
                sendFileError(cleanId, err)
                onStatus(err)
                return
            }

            if (entry.bytesReceived != entry.expectedSize ||
                (reportedBytes >= 0L && entry.bytesReceived != reportedBytes)
            ) {
                val err = "Incomplete transfer (${entry.name}): received ${entry.bytesReceived} of ${entry.expectedSize} bytes"
                sendFileError(cleanId, err)
                onStatus(err)
                return
            }

            if (entry.bytesWrittenToSink != entry.bytesReceived) {
                val err = "Storage write mismatch (${entry.name}): wrote ${entry.bytesWrittenToSink} of ${entry.bytesReceived} bytes"
                sendFileError(cleanId, err)
                onStatus(err)
                return
            }

            val actualSha = entry.digest.digest().joinToString("") { "%02x".format(it) }
            if (cleanSha.isNotBlank() && !actualSha.equals(cleanSha, ignoreCase = true)) {
                val err = "Checksum mismatch for ${entry.name}"
                sendFileError(cleanId, err)
                onStatus(err)
                return
            }

            onStatus("Received ${entry.name} (${entry.bytesReceived} bytes)")
            onDownloadComplete(entry.name, entry.bytesReceived)
        }

        fun handleFileCancel(transferId: String) {
            val cleanId = transferId.trim()
            cancelledIds.add(cleanId)
            val entry = incoming.remove(cleanId)
            if (entry != null) {
                entry.failureReason = "Remote peer cancelled transfer."
                runCatching { entry.pipeOut.close() }
                runCatching { entry.writerThread.interrupt() }
            }
            onProgress(null)
            onStatus("Remote peer cancelled transfer.")
        }

        fun handleFileError(transferId: String, error: String) {
            val cleanId = transferId.trim()
            val entry = incoming.remove(cleanId)
            if (entry != null) {
                entry.failureReason = error
                runCatching { entry.pipeOut.close() }
                runCatching { entry.writerThread.interrupt() }
            }
            onProgress(null)
            onStatus("Remote transfer error: $error")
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
                buildJsonFields(
                    "op" to "file_error",
                    "transferId" to transferId,
                    "error" to message
                )
            )
        }
    }

    private fun buildJsonFields(vararg pairs: Pair<String, Any>): String {
        val sb = StringBuilder("{")
        pairs.forEachIndexed { idx, (key, value) ->
            if (idx > 0) sb.append(',')
            sb.append('"').append(escapeJson(key)).append("\":")
            when (value) {
                is Number, is Boolean -> sb.append(value)
                else -> sb.append('"').append(escapeJson(value.toString())).append('"')
            }
        }
        sb.append('}')
        return sb.toString()
    }

    private fun escapeJson(raw: String): String {
        val out = StringBuilder(raw.length + 8)
        for (ch in raw) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) out.append(String.format("\\u%04x", ch.code)) else out.append(ch)
            }
        }
        return out.toString()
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
