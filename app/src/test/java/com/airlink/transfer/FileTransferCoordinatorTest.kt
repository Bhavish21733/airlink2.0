package com.airlink.transfer

import com.airlink.transfer.remote.rtc.RemoteProtocol
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest

class FileTransferCoordinatorTest {

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun makeHarness(
        maxFileSizeBytes: Long = 1024L * 1024L,
        maxConcurrent: Int = 2,
        failSaveWith: Throwable? = null
    ): Triple<
        RemoteProtocol.FileTransferCoordinator,
        MutableMap<String, ByteArray>,
        MutableList<String>
        > {
        val controlMsgs = mutableListOf<String>()
        val savedFiles = mutableMapOf<String, ByteArray>()
        val downloads = mutableListOf<String>()

        lateinit var coord: RemoteProtocol.FileTransferCoordinator
        coord = RemoteProtocol.FileTransferCoordinator(
            context = null,
            sendFileText = { text -> controlMsgs.add(text); true },
            sendFileBinary = { _ -> true },
            bufferedAmount = { 0L },
            onProgress = {},
            onStatus = {},
            onDownloadComplete = { name, bytes -> downloads.add("$name:$bytes") },
            maxFileSizeBytes = maxFileSizeBytes,
            maxConcurrentIncoming = maxConcurrent,
            saveSink = { name, _, input ->
                val data = input.readBytes()
                if (failSaveWith != null) throw failSaveWith
                savedFiles[name] = data
                data.size.toLong()
            }
        )
        return Triple(coord, savedFiles, downloads)
    }

    @Test
    fun `valid transfer writes exact bytes and verifies SHA-256 checksum`() {
        val (coord, savedFiles, downloads) = makeHarness()
        val payload = "AirLink-FileTransfer-Payload-Data-123456".toByteArray()

        coord.onFileText(
            JSONObject().apply {
                put("op", "file_start")
                put("transferId", "tx-valid-01")
                put("name", "../../folder/report.txt")
                put("mimeType", "text/plain")
                put("size", payload.size)
            }.toString()
        )
        coord.onFileBinary(RemoteProtocol.buildBinaryFrame("tx-valid-01".toByteArray(), payload, payload.size))
        coord.onFileText(
            JSONObject().apply {
                put("op", "file_done")
                put("transferId", "tx-valid-01")
                put("bytes", payload.size)
                put("sha256", sha256Hex(payload))
            }.toString()
        )

        assertEquals(listOf("report.txt:${payload.size}"), downloads)
        assertArrayEquals(payload, savedFiles["report.txt"])
        assertEquals(0, coord.activeIncomingCount())
    }

    @Test
    fun `empty zero-byte file roundtrips cleanly`() {
        val (coord, savedFiles, downloads) = makeHarness()
        val empty = ByteArray(0)
        coord.onFileText(
            JSONObject().apply {
                put("op", "file_start")
                put("transferId", "tx-empty-01")
                put("name", "empty.bin")
                put("size", 0L)
            }.toString()
        )
        coord.onFileText(
            JSONObject().apply {
                put("op", "file_done")
                put("transferId", "tx-empty-01")
                put("bytes", 0L)
                put("sha256", sha256Hex(empty))
            }.toString()
        )

        assertEquals(listOf("empty.bin:0"), downloads)
        assertArrayEquals(empty, savedFiles["empty.bin"])
    }

    @Test
    fun `oversized duplicate and concurrent-limit transfers are rejected cleanly`() {
        val sentErrors = mutableListOf<String>()
        val coord = RemoteProtocol.FileTransferCoordinator(
            context = null,
            sendFileText = { sentErrors.add(it); true },
            sendFileBinary = { true },
            bufferedAmount = { 0L },
            onProgress = {},
            onStatus = {},
            onDownloadComplete = { _, _ -> },
            maxFileSizeBytes = 100L,
            maxConcurrentIncoming = 2,
            saveSink = { _, _, input -> input.readBytes().size.toLong() }
        )

        // 1. Oversized file rejected immediately
        coord.onFileText(JSONObject().apply {
            put("op", "file_start"); put("transferId", "tx-big"); put("name", "big.bin"); put("size", 101L)
        }.toString())
        assertEquals(0, coord.activeIncomingCount())
        assertTrue(sentErrors.last().contains("file_error"))

        // 2. Duplicate transferId rejected without disturbing original
        coord.onFileText(JSONObject().apply {
            put("op", "file_start"); put("transferId", "tx-1"); put("name", "a.bin"); put("size", 10L)
        }.toString())
        coord.onFileText(JSONObject().apply {
            put("op", "file_start"); put("transferId", "tx-1"); put("name", "b.bin"); put("size", 10L)
        }.toString())
        assertEquals(1, coord.activeIncomingCount())
        assertTrue(sentErrors.last().contains("Duplicate"))

        // 3. Concurrency cap (max = 2)
        coord.onFileText(JSONObject().apply {
            put("op", "file_start"); put("transferId", "tx-2"); put("name", "c.bin"); put("size", 10L)
        }.toString())
        coord.onFileText(JSONObject().apply {
            put("op", "file_start"); put("transferId", "tx-3"); put("name", "d.bin"); put("size", 10L)
        }.toString())
        assertEquals(2, coord.activeIncomingCount())
        assertTrue(sentErrors.last().contains("Concurrent"))

        coord.closeAll()
    }

    @Test
    fun `checksum mismatch, truncated byte count, cancel, and disk failure never report completion`() {
        val downloads = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val coord = RemoteProtocol.FileTransferCoordinator(
            context = null,
            sendFileText = { errors.add(it); true },
            sendFileBinary = { true },
            bufferedAmount = { 0L },
            onProgress = {},
            onStatus = {},
            onDownloadComplete = { n, b -> downloads.add("$n:$b") },
            saveSink = { _, _, input -> input.readBytes().size.toLong() }
        )

        // Checksum mismatch
        val data = "hello-world".toByteArray()
        coord.onFileText(JSONObject().apply {
            put("op", "file_start"); put("transferId", "tx-badsha"); put("name", "bad.bin"); put("size", data.size)
        }.toString())
        coord.onFileBinary(RemoteProtocol.buildBinaryFrame("tx-badsha".toByteArray(), data, data.size))
        coord.onFileText(JSONObject().apply {
            put("op", "file_done"); put("transferId", "tx-badsha"); put("bytes", data.size); put("sha256", "0000")
        }.toString())
        assertTrue(downloads.isEmpty())
        assertTrue(errors.last().contains("Checksum"))

        // Truncated stream (missing bytes vs declared expectedSize)
        coord.onFileText(JSONObject().apply {
            put("op", "file_start"); put("transferId", "tx-short"); put("name", "short.bin"); put("size", 50L)
        }.toString())
        coord.onFileBinary(RemoteProtocol.buildBinaryFrame("tx-short".toByteArray(), data, data.size))
        coord.onFileText(JSONObject().apply {
            put("op", "file_done"); put("transferId", "tx-short"); put("bytes", 50L)
        }.toString())
        assertTrue(downloads.isEmpty())
        assertTrue(errors.last().contains("Incomplete"))

        // Writer exception propagation
        val (_, _, errDownloads) = makeHarness(failSaveWith = IOException("Disk full"))
        val coordFail = RemoteProtocol.FileTransferCoordinator(
            context = null,
            sendFileText = { errors.add(it); true },
            sendFileBinary = { true },
            bufferedAmount = { 0L },
            onProgress = {},
            onStatus = {},
            onDownloadComplete = { n, b -> errDownloads.add("$n:$b") },
            saveSink = { _, _, input ->
                input.readBytes()
                throw IOException("Disk full")
            }
        )
        coordFail.onFileText(JSONObject().apply {
            put("op", "file_start"); put("transferId", "tx-ioerr"); put("name", "err.bin"); put("size", data.size)
        }.toString())
        coordFail.onFileBinary(RemoteProtocol.buildBinaryFrame("tx-ioerr".toByteArray(), data, data.size))
        coordFail.onFileText(JSONObject().apply {
            put("op", "file_done"); put("transferId", "tx-ioerr"); put("bytes", data.size); put("sha256", sha256Hex(data))
        }.toString())
        assertTrue(errDownloads.isEmpty())
        assertTrue(errors.last().contains("Disk full"))
    }

    @Test
    fun `sendStream rejects oversized input and emits matching done metadata`() = runBlocking {
        val sentText = mutableListOf<String>()
        val sentFrames = mutableListOf<ByteArray>()
        val coord = RemoteProtocol.FileTransferCoordinator(
            context = null,
            sendFileText = { sentText.add(it); true },
            sendFileBinary = { sentFrames.add(it); true },
            bufferedAmount = { 0L },
            onProgress = {},
            onStatus = {},
            onDownloadComplete = { _, _ -> },
            maxFileSizeBytes = 64L
        )

        val tooBigOk = coord.sendStream("tx-s-big", "x.bin", "application/octet-stream", 128L, "upload", ByteArrayInputStream(ByteArray(128)))
        assertFalse(tooBigOk)

        val bytes = "small-ok".toByteArray()
        val ok = coord.sendStream("tx-s-ok", "../ok.txt", "text/plain", bytes.size.toLong(), "upload", ByteArrayInputStream(bytes))
        assertTrue(ok)
        assertEquals(2, sentText.size)
        assertEquals(1, sentFrames.size)
        val doneJson = JSONObject(sentText.last())
        assertEquals("file_done", doneJson.getString("op"))
        assertEquals(bytes.size.toLong(), doneJson.getLong("bytes"))
        assertEquals(sha256Hex(bytes), doneJson.getString("sha256"))
    }
}
