package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class PxcPresetTest {
    @Test fun keepaliveAndClockStayWithinTheirDialects() {
        val models = InstrumentModel.values().toList()
        assertEquals(setOf(InstrumentModel.ZONTES_368G, InstrumentModel.ZONTES_703RR_HEARTBEAT, InstrumentModel.CFMOTO_500SR),
            models.filter { it.profile?.transport() == StreamProfile.Transport.PXC_HEARTBEAT_TCP }.toSet())
        assertEquals(setOf(InstrumentModel.QJ_SAI_600_RS, InstrumentModel.KOVE_800X_TRAVEL_2023,
            InstrumentModel.VOGE_DS625X_2026, InstrumentModel.QJ_XIAO_600_2024),
            models.filter { it.profile?.binaryClock() == true }.toSet())
        assertFalse(InstrumentModel.ZONTES_368E.profile!!.controlHeartbeat())
        assertFalse(InstrumentModel.CFMOTO_5.profile!!.controlHeartbeat())
        assertFalse(InstrumentModel.BENELLI_552X_2024.profile!!.controlHeartbeat())
    }

    @Test fun gatewayModelsDoNotSelectArbitraryPeers() {
        val storr = InstrumentModel.GAOKIN_STORR500
        val voge = InstrumentModel.VOGE_DS625X_2026
        assertNull(storr.apGateway)
        assertEquals("192.168.13.1", voge.apGateway)
        for (model in listOf(storr, voge)) {
            assertTrue(model.supportsAp && model.usesManualGateway)
            assertTrue(model.profile!!.easyConn())
            assertFalse(model.matchesP2p("DIRECT-other", false))
            assertTrue(model.matchesP2p("DIRECT-other", true))
            assertFalse(model.is500rr)
        }
        assertEquals("192.168.4.1", InstrumentModel.KOVE_625X.apGateway)
        assertEquals(480 to 624, storr.profile!!.let { it.width() to it.height() })
        assertEquals(800 to 480, voge.profile!!.let { it.width() to it.height() })
    }

    @Test fun manualGatewayCanCoexistWithExplicitP2pSelection() {
        for (model in listOf(InstrumentModel.HAOJUE_UFR150_VVL, InstrumentModel.QJ_SAI_600_RS,
                InstrumentModel.KOVE_800X_TRAVEL_2023)) {
            assertTrue(model.supportsAp && model.usesManualGateway)
            assertNull(model.apGateway)
            assertFalse(model.matchesP2p("DIRECT-unknown", false))
            assertTrue(model.matchesP2p("DIRECT-unknown", true))
        }
    }

    @Test fun malformedClockIsReplacedWithoutChangingHeaderOrTrailingFields() {
        for (stamp in listOf("2026-02-30 10:11:12.000000000", "2026-12-01", "not a clock")) {
            val payload = ByteArray(52)
            payload[1] = 4
            payload[51] = 7
            stamp.toByteArray().copyInto(payload, 16)
            val reply = TailingConnection.easyConnTimeSyncReply(payload)
            assertArrayEquals(payload.copyOf(16), reply.copyOf(16))
            assertArrayEquals(payload.copyOfRange(45, 52), reply.copyOfRange(45, 52))
            val timestamp = String(reply, 16, 29, Charsets.US_ASCII)
            val parsed = java.time.LocalDateTime.parse(timestamp.replace(' ', 'T'))
            assertTrue(parsed.year > 1971)
            assertEquals(0, parsed.nano % 1_000_000)
        }
    }

    @Test fun xiao600FilterDoesNotBroadenOtherModels() {
        val m = InstrumentModel.QJ_XIAO_600_2024
        assertTrue(m.matchesP2p("qj-5G-a012", false))
        assertFalse(m.matchesP2p("qj-5G-a012-extra", false))
        assertFalse(m.matchesP2p("qj_moto_P2P_ABCD", false))
        assertFalse(InstrumentModel.QJ_SAI_600_RS.matchesP2p("qj-5G-a012", false))
    }
}
