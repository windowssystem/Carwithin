package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 光阳 H150（25 款，实验档）。完全复用 NS150GX（25 款）的 EasyConn/PXC 输出方案：
 * 1600×700、30 FPS、4 Mbps、NS150GX_TCP。实车 P2P 热点名称为 EASYCONN_5G-XXXXXX。
 */
class KymcoH150Test {
    @Test
    fun presetReusesNs150gxOutputProfile() {
        val profile = InstrumentModel.KYMCO_H150.profile!!
        assertEquals("光阳 H150（25 款，实验）", InstrumentModel.KYMCO_H150.title)
        assertEquals(1600, profile.width())
        assertEquals(700, profile.height())
        assertEquals(30, profile.fps())
        assertEquals(4000000, profile.bitrate())
        assertEquals(StreamProfile.Transport.NS150GX_TCP, profile.transport())
        assertTrue(profile.easyConn())
        assertTrue(profile.hondaWake())
        assertTrue(InstrumentModel.KYMCO_H150.usesNamedAp)
        assertTrue(InstrumentModel.KYMCO_H150.supportsAp)
    }

    @Test
    fun matchesKymcoEasyConnHotspotName() {
        assertTrue(InstrumentModel.KYMCO_H150.matches("EASYCONN_5G-827265"))
        assertTrue(InstrumentModel.KYMCO_H150.matches("easyconn_5g-006789"))
        assertFalse(InstrumentModel.KYMCO_H150.matches("DIRECT-go-SDH-A1B2C3"))
        assertFalse(InstrumentModel.KYMCO_H150.matches("EASYCONN_2G-827265"))
        assertFalse(InstrumentModel.KYMCO_H150.matches(null))
    }

    @Test
    fun guideTextIsSpecificToKymco() {
        assertEquals("P2P 或仪表热点", InstrumentModel.KYMCO_H150.connectionMethod)
        assertTrue(InstrumentModel.KYMCO_H150.setup.contains("光阳原厂应用"))
    }
}
