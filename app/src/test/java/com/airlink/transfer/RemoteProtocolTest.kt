package com.airlink.transfer

import com.airlink.transfer.data.MediaStorageHelper
import com.airlink.transfer.remote.rtc.RemoteProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteProtocolTest {

    @Test
    fun `binary frame roundtrips transferId and chunk payload cleanly`() {
        val tid = "transfer-abc-123"
        val payload = "hello-encrypted-chunk".toByteArray(Charsets.UTF_8)
        val frame = RemoteProtocol.buildBinaryFrame(tid.toByteArray(Charsets.UTF_8), payload, payload.size)

        val parsed = RemoteProtocol.parseBinaryFrame(frame)
        assertNotNull(parsed)
        assertEquals(tid, parsed?.first)
        assertArrayEquals(payload, parsed?.second)
    }

    @Test
    fun `malformed frame returns null safely`() {
        assertNull(RemoteProtocol.parseBinaryFrame(byteArrayOf(0, 0)))
        assertNull(RemoteProtocol.parseBinaryFrame(byteArrayOf(0, 0, 0, 99, 1, 2)))
    }

    @Test
    fun `sanitizeFileName strips traversal paths and control chars`() {
        assertEquals("secret.txt", MediaStorageHelper.sanitizeFileName("../../etc/secret.txt"))
        assertEquals("winfile.pdf", MediaStorageHelper.sanitizeFileName("..\\..\\winfile.pdf"))
        assertEquals("clean.jpg", MediaStorageHelper.sanitizeFileName("clean\r\n.jpg"))
    }
}
