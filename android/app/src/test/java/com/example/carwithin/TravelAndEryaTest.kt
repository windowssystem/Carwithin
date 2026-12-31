package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TravelAndEryaTest {
    @Test fun zontes175UsesDedicatedHeartbeatAndRecovery() {
        val model = InstrumentModel.ZONTES_175V_2026
        val profile = model.profile!!
        assertTrue(profile.easyConn() && profile.controlHeartbeat() && profile.retriesPxc())
        assertTrue(model.canProbe && profile.discoversEasyConn())
        assertTrue(InstrumentModel.CFMOTO_800NK_STANDARD.profile!!.discoversEasyConn())
        assertFalse(InstrumentModel.ZONTES_368G.profile!!.discoversEasyConn())
        assertEquals(listOf(800, 368, 30, 3500000), listOf(profile.width(), profile.height(), profile.fps(), profile.bitrate()))
        assertEquals(OutputDisplayArea(bottom = 32), defaultOutputDisplayArea(model))
        assertFalse(InstrumentModel.ZONTES_368G.profile!!.retriesPxc())
        assertFalse(InstrumentModel.ZONTES_703RR.profile!!.controlHeartbeat())
    }

    @Test fun newProfilesRequireExplicitPeerChoice() {
        for (model in listOf(InstrumentModel.ZONTES_175V_2026, InstrumentModel.KOVE_650,
            InstrumentModel.KOVE_450RR_ERYA, InstrumentModel.KOVE_800X_TRAVEL_2024)) {
            assertTrue(model.supportsAp)
            assertFalse(model.matchesP2p("DIRECT-go-NWT150-ABC123", false))
            assertFalse(model.matchesP2p("KOVE-unknown", false))
            assertFalse(model.matchesP2p("", true))
        }
    }

    @Test fun travelUsesItsOwnDeviceAndViewport() {
        val model = InstrumentModel.KOVE_800X_TRAVEL_2024
        val profile = model.profile!!
        assertTrue(model.usesThinkerRide && model.byteCatBLE && profile.kove24())
        assertNotEquals(InstrumentModel.KOVE_800X.thinkerRideKey, model.thinkerRideKey)
        assertEquals("thinkerride", InstrumentModel.KOVE_800X.thinkerRideKey)
        assertEquals(listOf(600,1024,30,1843200), listOf(profile.width(),profile.height(),profile.fps(),profile.bitrate()))
        assertEquals(OutputDisplayArea(top = 112, bottom = 128), defaultOutputDisplayArea(model))
        assertEquals(OutputDisplayArea(), defaultOutputDisplayArea(InstrumentModel.KOVE_800X))
        assertEquals(4, ThinkerRideProtocol.services(true).distinct().size)
        assertEquals(listOf(ThinkerRideProtocol.SERVICE), ThinkerRideProtocol.services(false))
        val packet = ThinkerRideProtocol.ByteCat(0).encode("""{"msg_id":10,"item":2}""".toByteArray()).single()
        val parts = ThinkerRideProtocol.rawChunks(packet,20)
        assertEquals(listOf(20,20,20,20,20,4), parts.map { it.size })
        assertArrayEquals(packet, parts.reduce { left, right -> left + right })
    }

    @Test fun travelProbesBeforeHandshakeAndChecksRawActivation() {
        val probes = ThinkerRideProtocol.initialControl(true)
        assertEquals(6, probes.size)
        assertArrayEquals(byteArrayOf(1,1,0,0,0,0), probes[0])
        assertArrayEquals(byteArrayOf(1,17,0,0,0,0), probes[1])
        assertArrayEquals(ThinkerRideProtocol.navigationQuery(1), probes[2])
        assertArrayEquals(ThinkerRideProtocol.navigationQuery(2), probes[3])
        assertTrue(String(probes[4]).contains("get_car_info"))
        assertArrayEquals(ThinkerRideProtocol.activationQuery(), probes[5])
        assertEquals(290, ThinkerRideProtocol.handshake(true).size)
        assertEquals(1, ThinkerRideProtocol.initialControl(false).size)
        fun input(value: String) = DataInputStream(ByteArrayInputStream(value.toByteArray() + ThinkerRideProtocol.KEEPALIVE))
        val valid = input("""{"func":"TUC","tucs":1}""")
        assertFalse(ThinkerRideProtocol.readControl(valid, true))
        assertTrue(ThinkerRideProtocol.readControl(valid, true))
        assertThrows(IOException::class.java) { ThinkerRideProtocol.readControl(input("""{"func":"TUC","tucs":0}"""),true) }
        assertThrows(IOException::class.java) { ThinkerRideProtocol.readControl(input("{}"),false) }
    }

    @Test fun eryaUsesNegotiatedDimensionsAndRejectsWrongCodec() {
        fun body(w: Int, h: Int, codec: Int) = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0).putShort(w.toShort()).putShort(h.toShort()).put(10).putShort(codec.toShort()).array()
        assertEquals(EryaConnection.Size(640,352), EryaConnection.parameters(body(639,351,420), false))
        assertEquals(EryaConnection.Size(1280,640), EryaConnection.parameters(body(1280,640,2000), true))
        for (invalid in listOf(body(0,640,420), body(48,352,420), body(2560,2560,420), body(640,352,2000), ByteArray(10))) {
            assertThrows(IOException::class.java) { EryaConnection.parameters(invalid, false) }
        }
        assertThrows(IOException::class.java) { EryaConnection.parameters(body(640,352,420), true) }
        assertFalse(InstrumentModel.KOVE_450RR_MAN_ISLAND_2.profile!!.erya())
    }

    @Test fun eryaUsesWholeFrameWithLittleEndianTimeAndLength() {
        assertArrayEquals(byteArrayOf(0x80.toByte(),2,0,5), EryaConnection.request(true).copyOfRange(12,16))
        assertArrayEquals(byteArrayOf(0xe0.toByte(),1,0x80.toByte(),2), EryaConnection.request(false).copyOfRange(12,16))
        val bytes = EryaConnection.packet(byteArrayOf(5,6),0x04030201)
        assertEquals(7, bytes[3].toInt())
        assertArrayEquals(byteArrayOf(6,0,0,0,1,2,3,4,5,6), bytes.copyOfRange(8,18))
        assertThrows(IOException::class.java) { EryaConnection.packet(byteArrayOf(), 0) }
        assertThrows(IOException::class.java) { EryaConnection.packet(ByteArray(2*1024*1024), 0) }
    }

    @Test fun eryaPortsStayDistinctAndInRange() {
        assertEquals("11111,11113", EryaPorts().encode())
        val custom = EryaPorts(1234,5678)
        assertEquals(custom, EryaPorts.parse(custom.encode()))
        for (wrong in listOf(null, "1,1", "1,0", "-1,3", "3,65536", "1,", "3,4,5")) assertNull(EryaPorts.parse(wrong))
    }
}
