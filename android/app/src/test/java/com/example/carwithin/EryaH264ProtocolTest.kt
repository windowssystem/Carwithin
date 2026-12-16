package com.example.carwithin

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EryaH264ProtocolTest {
    private val profile = requireNotNull(InstrumentModel.TIANYING_TA150.profile)

    private fun body(pw: Int, ph: Int, lw: Int, lh: Int, raw: Int, tail: Int): ByteArray =
        ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(pw.toShort()).putShort(ph.toShort())
            .putShort(lw.toShort()).putShort(lh.toShort())
            .put(raw.toByte()).putShort(tail.toShort()).array()

    @Test
    fun startPacketMatchesEryaFixtureForPortraitCanvas() {
        assertArrayEquals(
            byteArrayOf(0xaa.toByte(), 0xbb.toByte(), 0xcc.toByte(), 4, 0, 0, 0, 0, 4, 0, 0, 0, 0xe0.toByte(), 1, 0x80.toByte(), 2),
            EryaH264Connection.startPacket(480, 640)
        )
    }

    @Test
    fun widthHeightPacketIsFunction6WithLittleEndianSize() {
        assertArrayEquals(
            byteArrayOf(0xaa.toByte(), 0xbb.toByte(), 0xcc.toByte(), 6, 0, 0, 0, 0, 4, 0, 0, 0,
                0xe0.toByte(), 1, 0x20, 0x03),
            EryaH264Connection.widthHeightPacket(480, 800)
        )
    }

    @Test
    fun videoFramesUseFunction0WithLittleEndianElapsedTimestamp() {
        val packets = EryaH264Connection.videoPackets(byteArrayOf(0, 0, 0, 1, 0x65), 0x12345678)
        assertEquals(1, packets.size)
        assertArrayEquals(
            byteArrayOf(0xaa.toByte(), 0xbb.toByte(), 0xcc.toByte(), 0, 0, 0, 0, 0, 9, 0, 0, 0,
                0x78, 0x56, 0x34, 0x12, 0, 0, 0, 1, 0x65),
            packets[0]
        )
    }

    @Test
    fun accessUnitIsSplitIntoOneFunction0PacketPerNalWithNormalizedStartCode() {
        val annexB = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42,
            0, 0, 1, 0x68, 0x11,
            0, 0, 0, 1, 0x65, 0x22, 0x33
        )
        val packets = EryaH264Connection.videoPackets(annexB, 7)
        assertEquals(3, packets.size)
        for (packet in packets) assertEquals(0, packet[3].toInt())
        assertArrayEquals(byteArrayOf(0, 0, 0, 0, 10, 0, 0, 0), packets[0].copyOfRange(4, 12))
        assertArrayEquals(byteArrayOf(7, 0, 0, 0, 0, 0, 0, 1, 0x67, 0x42), packets[0].copyOfRange(12, 22))
        assertArrayEquals(byteArrayOf(7, 0, 0, 0, 0, 0, 0, 1, 0x68, 0x11), packets[1].copyOfRange(12, 22))
        assertArrayEquals(byteArrayOf(7, 0, 0, 0, 0, 0, 0, 1, 0x65, 0x22, 0x33), packets[2].copyOfRange(12, 23))
    }

    @Test
    fun keyFrameDetectionFindsIdrNalWithThreeOrFourByteStartCode() {
        assertTrue(EryaH264Connection.isKeyFrame(byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0, 0, 0, 1, 0x65, 0x11)))
        assertTrue(EryaH264Connection.isKeyFrame(byteArrayOf(0, 0, 1, 0x65, 0x11)))
        assertFalse(EryaH264Connection.isKeyFrame(byteArrayOf(0, 0, 0, 1, 0x41, 0x11, 0, 0, 1, 0x01, 0x22)))
    }

    @Test
    fun controlActivateFrameIsBigEndianJson() {
        val packet = EryaH264Connection.controlPacket("{\"fun\":\"activate\",\"type\":\"1\"}")
        val json = "{\"fun\":\"activate\",\"type\":\"1\"}".toByteArray()
        val expected = ByteArray(10 + json.size)
        expected[0] = 0x45; expected[1] = 0x59
        ByteBuffer.wrap(expected, 2, 4).putInt(json.size)
        System.arraycopy(json, 0, expected, 10, json.size)
        assertArrayEquals(expected, packet)
    }

    @Test
    fun okParametersRequireEncoding2000AndPreferPortraitForPortraitProfile() {
        assertEquals(
            EryaH264Connection.Geometry(480, 640, 30, 2_000_000),
            EryaH264Connection.parseGeometry(body(480, 640, 640, 480, 10, 2000), profile)
        )
        assertEquals(
            EryaH264Connection.Geometry(480, 640, 30, 2_000_000),
            EryaH264Connection.parseGeometry(body(0, 0, 480, 640, 10, 2000), profile)
        )
        val jpeg = runCatching { EryaH264Connection.parseGeometry(body(480, 640, 640, 480, 10, 420), profile) }
        assertTrue(jpeg.exceptionOrNull() is IOException)
        assertTrue(jpeg.exceptionOrNull()!!.message!!.contains("encoding=420"))
        val huge = runCatching { EryaH264Connection.parseGeometry(body(4000, 4000, 0, 0, 10, 2000), profile) }
        assertTrue(huge.exceptionOrNull() is IOException)
    }
}
