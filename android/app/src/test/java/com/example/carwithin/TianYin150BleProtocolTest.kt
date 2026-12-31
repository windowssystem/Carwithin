package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TianYin150BleProtocolTest {
    @Test
    fun macAndActiveKeyFromAaa5() {
        assertEquals("B82D28C32AC1" to "446d82e07", TianYin150BleProtocol.parseMacAndKey("B82D28C32AC1&446d82e07\u0000"))
        assertEquals("B82D28C32AC1" to "", TianYin150BleProtocol.parseMacAndKey("B82D28C32AC1"))
        assertNull(TianYin150BleProtocol.parseMacAndKey(""))
        assertNull(TianYin150BleProtocol.parseMacAndKey("not-a-mac"))
    }

    @Test
    fun linkModeFromAaa4() {
        assertEquals("-1", TianYin150BleProtocol.parseMode("-1"))
        assertEquals("-3", TianYin150BleProtocol.parseMode("-3\u0000"))
        assertEquals("-4", TianYin150BleProtocol.parseMode(" -4 "))
        assertNull(TianYin150BleProtocol.parseMode(""))
        assertNull(TianYin150BleProtocol.parseMode("1"))
    }

    @Test
    fun instrumentIpFromAaa1RingBuffer() {
        assertEquals("192.168.49.187", TianYin150BleProtocol.extractIpv4("192.168.49.187\u0000\u0000"))
        assertEquals("192.168.49.187", TianYin150BleProtocol.extractIpv4("192.168.49.187\u0000\u0000192.168.49.187"))
        assertNull(TianYin150BleProtocol.extractIpv4("0.0.0.0"))
        assertNull(TianYin150BleProtocol.extractIpv4("999.1.1.1"))
        assertNull(TianYin150BleProtocol.extractIpv4(""))
        assertEquals("192.168.49.187", TianYin150BleProtocol.parseIpv4("192.168.49.187")?.hostAddress)
        assertNull(TianYin150BleProtocol.parseIpv4("192.168.49"))
    }

    @Test
    fun bleTextDecodingAndDeviceNames() {
        assertEquals("192.168.49.187", TianYin150BleProtocol.decodeText("192.168.49.187\u0000\u0000".toByteArray()))
        assertEquals("192.168.49.187", TianYin150BleProtocol.decodeText("192.168.49.187   ".toByteArray()))
        assertTrue(TianYin150BleProtocol.matchesDeviceName("BXEY_C32AC2_LE"))
        assertTrue(TianYin150BleProtocol.matchesDeviceName("EYB_0001"))
        assertFalse(TianYin150BleProtocol.matchesDeviceName("Home Wi-Fi"))
        assertFalse(TianYin150BleProtocol.matchesDeviceName("iPhone"))
    }
}
