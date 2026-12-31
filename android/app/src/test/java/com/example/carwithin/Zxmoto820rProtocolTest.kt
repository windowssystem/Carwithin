package com.example.carwithin

import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Zxmoto820rProtocolTest {
    private fun reply(pw: Int, ph: Int, lw: Int, lh: Int, fps: Int, bitrate: Int): ByteArray =
        ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(pw.toShort()).putShort(ph.toShort())
            .putShort(lw.toShort()).putShort(lh.toShort())
            .put(fps.toByte()).putShort(bitrate.toShort()).array()

    @Test
    fun tianyingTa150UsesEryaH264PortraitProfileAndConfiguredGateway() {
        val model = InstrumentModel.TIANYING_TA150
        val profile = requireNotNull(model.profile)
        assertEquals(480 to 800, profile.width() to profile.height())
        assertEquals(StreamProfile.Transport.ERYA_H264_TCP, profile.transport())
        assertFalse(model.supportsAp)
        assertFalse(model.supportsPeer)
        assertFalse(model.usesNamedAp)
        assertTrue(model.usesEryaBle)
        assertEquals("192.168.1.1", model.apGateway)
    }

    @Test
    fun mirrorUsesMeasuredLandscapeWindowAndKeepsSourcePresetSeparate() {
        val profile = requireNotNull(InstrumentModel.ZXMOTO_820R.profile)
        assertEquals(1600 to 736, profile.width() to profile.height())
        assertEquals(ZxmotoConnection.Geometry(800, 368, 30, 3_000_000),
            ZxmotoConnection.parseGeometry(reply(368, 800, 800, 368, 30, 3000), profile))
        assertEquals(ZxmotoConnection.Geometry(368, 800, 25, 4_000_000),
            ZxmotoConnection.parseGeometry(reply(367, 800, 0, 0, 25, 0), profile))
    }

    @Test
    fun mirrorNegotiatesAndSendsVideoOverOneBoundTcpChannel() {
        val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
        val route = P2pController.Route(null, "lo", loopback, loopback, null)
        val executor = Executors.newSingleThreadExecutor()
        val frame = byteArrayOf(0, 0, 0, 1, 0x65, 0x01)
        try {
            ServerSocket(0, 1, loopback).use { server ->
                server.soTimeout = 4000
                val remote = executor.submit {
                    server.accept().use { peer ->
                        peer.soTimeout = 4000
                        val input = DataInputStream(peer.getInputStream())
                        val start = ByteArray(16).also { input.readFully(it) }
                        assertArrayEquals(ZxmotoConnection.dimensions(4, 736, 1600), start)
                        peer.getOutputStream().write(byteArrayOf(0x4f, 0x4b) + reply(368, 800, 800, 368, 30, 3000))
                        val report = ByteArray(16).also { input.readFully(it) }
                        assertArrayEquals(ZxmotoConnection.dimensions(6, 1600, 736), report)
                        val video = ByteArray(16 + frame.size).also { input.readFully(it) }
                        assertArrayEquals(Kove450RRConnection.hardVideoPacket(frame, 10), video)
                    }
                }
                ZxmotoConnection(StreamProfile.zxmoto820r()).use { session ->
                    assertEquals(ZxmotoConnection.Geometry(800, 368, 30, 3_000_000),
                        session.start(route, server.localPort))
                    session.send(frame, 10, 1000)
                    remote.get(5, TimeUnit.SECONDS)
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test(expected = IOException::class)
    fun unsafeResolutionIsRejectedBeforeEncoderCreation() {
        ZxmotoConnection.parseGeometry(reply(0, 0, 65535, 368, 30, 3000), StreamProfile.zxmoto820r())
    }

    @Test
    fun mirrorStartHasLittleEndianDimensionsAndDoesNotAlterExistingProfiles() {
        assertArrayEquals(byteArrayOf(0xaa.toByte(), 0xbb.toByte(), 0xcc.toByte(), 4,
            0, 0, 0, 0, 4, 0, 0, 0, 0xe0.toByte(), 2, 0x40, 6),
            ZxmotoConnection.dimensions(4, 736, 1600))
        assertTrue(InstrumentModel.ZXMOTO_820R.usesNamedAp)
        assertTrue(InstrumentModel.ZXMOTO_820R.matches("iteAP"))
        assertTrue(InstrumentModel.ZXMOTO_820R.matches("ZXMOTO-1234"))
        assertFalse(InstrumentModel.ZXMOTO_820R.matches("Home-Wi-Fi"))
        assertEquals(592 to 800, StreamProfile.kove800XHard().let { it.width() to it.height() })
    }
}
