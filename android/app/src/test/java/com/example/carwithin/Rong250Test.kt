package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class Rong250Test {
    @Test fun handshakeIsScopedToTheNewPreset() {
        val rong = InstrumentModel.RONG250
        val kove = InstrumentModel.KOVE_450R_2024
        assertTrue(rong.acceptsBleHandshake(0x30))
        assertTrue(rong.acceptsBleHandshake(0x59))
        assertFalse(rong.acceptsBleHandshake(0x50))
        assertFalse(kove.acceptsBleHandshake(0x30))
        assertTrue(kove.acceptsBleHandshake(0x59))
        assertNotEquals(kove.easyConnBleKey, rong.easyConnBleKey)
        assertEquals("easyconn_ble", kove.easyConnBleKey)
        assertFalse(rong.supportsPeer || rong.supportsAp)
        val profile = requireNotNull(rong.profile)
        assertEquals(800, profile.width())
        assertEquals(608, profile.height())
    }

    @Test fun failedCleanupNeedsSameVerifiedGroupAndVehicleOnce() {
        val pending = FailedGroupCleanup()
        val lease = GroupLease()
        lease.created("DIRECT-EC-test", "test")
        pending.remember("one", lease)
        fun claim(vehicle: String = "one", name: String = "DIRECT-EC-test", key: String = "test", iface: String = "p2p0") =
            pending.claim(vehicle, name, key, iface)
        assertFalse(claim())
        assertTrue(lease.confirm("DIRECT-EC-test", "test", "p2p0"))
        assertFalse(claim(vehicle = "two"))
        assertFalse(claim(name = "DIRECT-EC-other"))
        assertFalse(claim(key = "wrong"))
        assertFalse(claim(iface = "other"))
        pending.clear(GroupLease())
        assertTrue(claim())
        assertFalse(claim())
        pending.remember("one", lease)
        pending.clear(lease)
        assertFalse(claim())
    }
}
