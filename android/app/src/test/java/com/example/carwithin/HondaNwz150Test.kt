package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 五羊本田 NWZ150（7 寸，实验档）。沿用 NWG150 的 EasyConn/PXC 配置作为起始画布，
 * 实际尺寸由仪表协商。Wi-Fi Direct 设备名按 NWG150 的同系命名规则匹配，
 * 待实车抓包确认后修正。
 */
class HondaNwz150Test {
    @Test
    fun presetInheritsNwg150EasyConnDialect() {
        val profile = InstrumentModel.HONDA_NWZ150.profile!!
        assertEquals(1024, profile.width())
        assertEquals(600, profile.height())
        assertEquals(30, profile.fps())
        assertEquals(4000000, profile.bitrate())
        assertEquals(StreamProfile.Transport.NS150LA_TCP, profile.transport())
        assertTrue(profile.easyConn())
        assertTrue(InstrumentModel.HONDA_NWZ150.usesNamedAp)
    }

    @Test
    fun matchesBothTheDeviceNameAndTheHotspotSsid() {
        assertTrue(InstrumentModel.HONDA_NWZ150.matches("NWZ150-C885B9"))
        assertTrue(InstrumentModel.HONDA_NWZ150.matches("DIRECT-go-NWZ150-C885B9"))
        assertFalse(InstrumentModel.HONDA_NWZ150.matches("DIRECT-go-NWG150-C885B9"))
        assertFalse(InstrumentModel.HONDA_NWZ150.matches("DIRECT-LA-123456"))
        assertFalse(InstrumentModel.HONDA_NWZ150.matches(null))
    }
}
