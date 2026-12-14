package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EryaBleProtocolTest {
    @Test
    fun macAndActiveKeyFromAaa5() {
        assertEquals("B82D28C32AC1" to "446d82e07", EryaBleProtocol.parseMacAndKey("B82D28C32AC1&446d82e07\u0000"))
        assertEquals("B82D28C32AC1" to "", EryaBleProtocol.parseMacAndKey("B82D28C32AC1"))
        assertNull(EryaBleProtocol.parseMacAndKey(""))
        assertNull(EryaBleProtocol.parseMacAndKey("not-a-mac"))
    }

    @Test
    fun linkModeFromAaa4() {
        assertEquals("-1", EryaBleProtocol.parseMode("-1"))
        assertEquals("-3", EryaBleProtocol.parseMode("-3\u0000"))
        assertEquals("-4", EryaBleProtocol.parseMode(" -4 "))
        assertNull(EryaBleProtocol.parseMode(""))
        assertNull(EryaBleProtocol.parseMode("1"))
    }

    @Test
    fun instrumentIpFromAaa1RingBuffer() {
        assertEquals("192.168.49.187", EryaBleProtocol.extractIpv4("192.168.49.187\u0000\u0000"))
        assertEquals("192.168.49.187", EryaBleProtocol.extractIpv4("192.168.49.187\u0000\u0000192.168.49.187"))
        assertNull(EryaBleProtocol.extractIpv4("0.0.0.0"))
        assertNull(EryaBleProtocol.extractIpv4("999.1.1.1"))
        assertNull(EryaBleProtocol.extractIpv4(""))
        assertEquals("192.168.49.187", EryaBleProtocol.parseIpv4("192.168.49.187")?.hostAddress)
        assertNull(EryaBleProtocol.parseIpv4("192.168.49"))
    }

    @Test
    fun bleTextDecodingAndDeviceNames() {
        assertEquals("192.168.49.187", EryaBleProtocol.decodeText("192.168.49.187\u0000\u0000".toByteArray()))
        assertEquals("192.168.49.187", EryaBleProtocol.decodeText("192.168.49.187   ".toByteArray()))
        assertTrue(EryaBleProtocol.matchesDeviceName("BXEY_C32AC2_LE"))
        assertTrue(EryaBleProtocol.matchesDeviceName("EYB_0001"))
        assertFalse(EryaBleProtocol.matchesDeviceName("Home Wi-Fi"))
        assertFalse(EryaBleProtocol.matchesDeviceName("iPhone"))
    }
}
