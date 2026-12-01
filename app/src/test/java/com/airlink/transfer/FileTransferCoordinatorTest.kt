package com.airlink.transfer

import com.airlink.transfer.remote.rtc.RemoteProtocol
import kotlinx.coroutines.runBlocking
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

        val coord = RemoteProtocol.FileTransferCoordinator(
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

        coord.handleFileStart(
            transferId = "tx-valid-01",
            name = "../../folder/report.txt",
            mimeType = "text/plain",
            size = payload.size.toLong()
        )
        coord.onFileBinary(RemoteProtocol.buildBinaryFrame("tx-valid-01".toByteArray(), payload, payload.size))
        coord.handleFileDone(
            transferId = "tx-valid-01",
            expectedSha = sha256Hex(payload),
            reportedBytes = payload.size.toLong()
        )

        assertEquals(listOf("report.txt:${payload.size}"), downloads)
        assertArrayEquals(payload, savedFiles["report.txt"])
        assertEquals(0, coord.activeIncomingCount())
    }

    @Test
    fun `empty zero-byte file roundtrips cleanly`() {
        val (coord, savedFiles, downloads) = makeHarness()
        val empty = ByteArray(0)
        coord.handleFileStart(
            transferId = "tx-empty-01",
            name = "empty.bin",
            size = 0L
        )
        coord.handleFileDone(
            transferId = "tx-empty-01",
            expectedSha = sha256Hex(empty),
            reportedBytes = 0L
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
        coord.handleFileStart(transferId = "tx-big", name = "big.bin", size = 101L)
        assertEquals(0, coord.activeIncomingCount())
        assertTrue(sentErrors.last().contains("file_error"))

        // 2. Duplicate transferId rejected without disturbing original
        coord.handleFileStart(transferId = "tx-1", name = "a.bin", size = 10L)
        coord.handleFileStart(transferId = "tx-1", name = "b.bin", size = 10L)
        assertEquals(1, coord.activeIncomingCount())
        assertTrue(sentErrors.last().contains("Duplicate"))

        // 3. Concurrency cap (max = 2)
        coord.handleFileStart(transferId = "tx-2", name = "c.bin", size = 10L)
        coord.handleFileStart(transferId = "tx-3", name = "d.bin", size = 10L)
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
        coord.handleFileStart(transferId = "tx-badsha", name = "bad.bin", size = data.size.toLong())
        coord.onFileBinary(RemoteProtocol.buildBinaryFrame("tx-badsha".toByteArray(), data, data.size))
        coord.handleFileDone(transferId = "tx-badsha", expectedSha = "0000", reportedBytes = data.size.toLong())
        assertTrue(downloads.isEmpty())
        assertTrue(errors.last().contains("Checksum"))

        // Truncated stream (missing bytes vs declared expectedSize)
        coord.handleFileStart(transferId = "tx-short", name = "short.bin", size = 50L)
        coord.onFileBinary(RemoteProtocol.buildBinaryFrame("tx-short".toByteArray(), data, data.size))
        coord.handleFileDone(transferId = "tx-short", expectedSha = "", reportedBytes = 50L)
        assertTrue(downloads.isEmpty())
        assertTrue(errors.last().contains("Incomplete"))

        // Cancelled mid-transfer
        coord.handleFileStart(transferId = "tx-cancel", name = "c.bin", size = 50L)
        coord.handleFileCancel("tx-cancel")
        assertEquals(0, coord.activeIncomingCount())
        assertTrue(downloads.isEmpty())

        // Writer exception propagation
        val errDownloads = mutableListOf<String>()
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
        coordFail.handleFileStart(transferId = "tx-ioerr", name = "err.bin", size = data.size.toLong())
        coordFail.onFileBinary(RemoteProtocol.buildBinaryFrame("tx-ioerr".toByteArray(), data, data.size))
        coordFail.handleFileDone(transferId = "tx-ioerr", expectedSha = sha256Hex(data), reportedBytes = data.size.toLong())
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
        val startMsg = sentText.first()
        val doneMsg = sentText.last()
        assertTrue(startMsg.contains("\"op\":\"file_start\""))
        assertTrue(startMsg.contains("\"name\":\"ok.txt\""))
        assertTrue(doneMsg.contains("\"op\":\"file_done\""))
        assertTrue(doneMsg.contains("\"bytes\":${bytes.size}"))
        assertTrue(doneMsg.contains("\"sha256\":\"${sha256Hex(bytes)}\""))
    }
}
