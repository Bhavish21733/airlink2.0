package com.airlink.transfer

import com.airlink.transfer.network.LocalConnectionCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalConnectionCodeTest {

    @Test
    fun `encode and decode default port roundtrips IPv4 and 4-digit PIN`() {
        val code = LocalConnectionCode.encode("http://192.168.1.42:8080", "4821")
        assertNotNull(code)
        assertTrue(code!!.startsWith("AL-"))

        val decoded = LocalConnectionCode.decode(code)
        assertNotNull(decoded)
        assertEquals("192.168.1.42", decoded!!.host)
        assertEquals(8080, decoded.port)
        assertEquals("4821", decoded.pin)
    }

    @Test
    fun `encode and decode custom port roundtrips accurately`() {
        val code = LocalConnectionCode.encode("10.0.2.15:9090", "9001")
        assertNotNull(code)
        val decoded = LocalConnectionCode.decode(code!!.lowercase().replace("-", " "))
        assertNotNull(decoded)
        assertEquals("10.0.2.15", decoded!!.host)
        assertEquals(9090, decoded.port)
        assertEquals("9001", decoded.pin)
    }

    @Test
    fun `decode also accepts explicit host port and pin formats`() {
        val parsed = LocalConnectionCode.decode("192.168.0.15:8080#5520")
        assertNotNull(parsed)
        assertEquals("http://192.168.0.15:8080", parsed!!.baseUrl)
        assertEquals("5520", parsed.pin)
    }

    @Test
    fun `invalid inputs return null cleanly`() {
        assertNull(LocalConnectionCode.encode("192.168.1.1:8080", "12"))
        assertNull(LocalConnectionCode.decode(""))
        assertNull(LocalConnectionCode.decode("BADCODE"))
    }
}
