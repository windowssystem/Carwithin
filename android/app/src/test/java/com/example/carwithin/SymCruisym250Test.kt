package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class SymCruisym250Test {
    private val model = InstrumentModel.SYM_CRUISYM_250_2026
    private fun ip(value: String) = requireNotNull(Rc401Hotspot.parse(value))
    private val bssid = "02:11:22:33:44:55"

    @Test fun profileUsesYunmoAndOnlyOffersAp() {
        val profile = requireNotNull(model.profile)
        assertEquals(StreamProfile.Transport.YUNMO_TCP, profile.transport())
        assertEquals(StreamProfile.Codec.JPEG, profile.codec())
        assertEquals(StreamProfile.Scale.STRETCH, profile.scale())
        assertEquals(800 to 352, profile.width() to profile.height())
        assertEquals(10, profile.fps())
        assertEquals(90, profile.jpegQuality())
        assertEquals(profile, StreamProfile.decode(profile.encode()))
        assertTrue(model.supportsAp && model.usesNamedAp)
        assertFalse(model.supportsPeer)
        assertEquals("仪表热点（AP）直连", model.connectionMethod)
        assertTrue(model.acceptsHotspot("SmartWF-DEMO", "192.168.4.1", null))
        assertFalse(model.acceptsHotspot("home", "192.168.4.1", null))
    }

    @Test fun fallbackIsLimitedToKnownInstrumentAndSubnet() {
        val local = ip("192.168.4.20")
        fun endpoint(m: InstrumentModel = model, ssid: String = "SmartWF-DEMO",
                     mac: String? = bssid, router: java.net.Inet4Address? = null,
                     dhcp: java.net.Inet4Address? = null, address: java.net.Inet4Address = local) =
            instrumentApEndpoint(m, ssid, mac, address, 24, router, dhcp, null, null)
        assertEquals(ip("192.168.4.1"), endpoint())
        assertEquals(ip("192.168.4.2"), endpoint(router = ip("192.168.4.2")))
        assertEquals(ip("192.168.4.3"), endpoint(dhcp = ip("192.168.4.3")))
        assertNull(endpoint(ssid = "home"))
        assertNull(endpoint(mac = null))
        assertNull(endpoint(address = ip("192.168.5.20")))
        val husky = InstrumentModel.SYM_HUSKY150_2026
        assertEquals(ip("192.168.4.1"), endpoint(m = husky))
        assertNull(endpoint(m = husky, ssid = "Home"))
        assertNull(endpoint(m = husky, mac = null))
        assertNull(endpoint(m = husky, address = ip("192.168.5.20")))
        assertEquals(ip("192.168.4.2"), endpoint(m = husky, router = ip("192.168.4.2")))
        assertNull(endpoint(m = InstrumentModel.KOVE_625X))
        assertNull(endpoint(router = ip("192.168.5.1")))
    }
}
