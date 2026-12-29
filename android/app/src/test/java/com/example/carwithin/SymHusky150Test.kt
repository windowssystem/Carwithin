package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class SymHusky150Test {
    private val model = InstrumentModel.SYM_HUSKY150_2026

    @Test fun usesOwnYunmoSettingsAndOnlyMatchingHotspots() {
        val p = requireNotNull(model.profile)
        assertEquals(StreamProfile.Transport.YUNMO_TCP, p.transport())
        assertEquals(StreamProfile.Codec.JPEG, p.codec())
        assertEquals(StreamProfile.Scale.FIT, p.scale())
        assertEquals(800 to 352, p.width() to p.height())
        assertEquals(20, p.fps())
        assertEquals(80, p.jpegQuality())
        assertEquals(p, StreamProfile.decode(p.encode()))
        assertTrue(model.hasInstrumentQr && model.supportsAp)
        assertFalse(model.supportsPeer)
        assertTrue(model.acceptsHotspot("SmartWF-DEMO", "192.168.4.1", null))
        assertFalse(model.acceptsHotspot("Home", "192.168.4.1", null))
        assertFalse(model.matches("SmartWF-"))
    }

    @Test fun separatesBssidWithoutCuttingPasswords() {
        val q = InstrumentQr.parse("https://example.test/?Wifi=SmartWF-DEMO#abc#def%23g#1234567890AB&ProductID=0024")
        assertEquals("SmartWF-DEMO", q.ssid)
        assertEquals("abc#def#g", q.password)
        assertEquals("12:34:56:78:90:ab", q.mac)
        assertEquals("abc#def", InstrumentQr.parse("Wifi=SmartWF-DEMO#abc#def").password)
        assertEquals("abc#1234567890ab", InstrumentQr.parse("Wifi=MOTO-TEST#abc#1234567890ab").password)
    }
}
