package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class InstrumentEndpointTest {
    private fun ip(s: String) = requireNotNull(Rc401Hotspot.parse(s))
    private val local = ip("10.30.8.9")
    private val router = ip("10.30.8.2")
    private val server = ip("10.30.8.3")
    private val panel = "10.30.8.14"

    @Test fun localOnlyAccessPoint() {
        assertEquals(ip(panel), instrumentEndpoint(local, 24, null, null, panel, null))
        assertEquals(ip(panel), instrumentEndpoint(local, 24, null, server, null, panel))
        assertEquals(server, instrumentEndpoint(local, 24, null, server, null, null))
        assertNull(instrumentEndpoint(local, 24, null, null, null, null))
    }

    @Test fun defaultRouteAndExplicitProfile() {
        assertEquals(router, instrumentEndpoint(local, 24, router, server, null, panel))
        assertEquals(ip(panel), instrumentEndpoint(local, 24, router, server, panel, null))
    }

    @Test fun rejectUnsafeDestinationsWithoutFallback() {
        for (bad in listOf("10.30.8.9","10.30.8.0","10.30.8.15","10.30.8.16","8.8.8.8","example.org"))
            assertNull(instrumentEndpoint(local, 28, router, server, bad, null))
        assertNull(instrumentEndpoint(local, 24, null, ip("10.31.8.3"), null, null))
    }

    @Test fun requireFullOwnerIdentity() {
        val peer = Target("Panel", "12:34:56:78:90:ab")
        assertTrue(peer.matchesOwner("Panel", null, peer.mac()))
        assertTrue(peer.matchesOwner(null, "Panel", peer.mac()))
        assertFalse(peer.matchesOwner("Panel", null, "12:34:56:78:90:ac"))
        assertFalse(peer.matchesOwner("Panel 2", "DIRECT-Panel", peer.mac()))
    }
}
