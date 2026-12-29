package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wire-level checks for the PXC control-plane replies added in pxc3.
 *
 * The real dashboard dropped the session ~2s after the picture appeared because the
 * phone never answered 0x10450 (time request) nor the ZEEHO extension notifications
 * (0x103b0/0x103a0/0x10470/0x104a0/0x10020). These tests pin the frame layout.
 */
class PxcControlReplyTest {

    private fun u32(frame: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(frame, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

    @Test
    fun ackCommandWrapsAtU32Boundary() {
        // Swift `command &+ 1` on UInt32: 0xFFFFFFFF + 1 must wrap to 0, not overflow Int.
        assertEquals(0, PxcProtocol.ackCommand(0xFFFFFFFF.toInt()))
        assertEquals(0x00010451, PxcProtocol.ackCommand(0x00010450))
        assertEquals(0x000104A1, PxcProtocol.ackCommand(0x000104A0))
        assertEquals(0x000103B1, PxcProtocol.ackCommand(0x000103B0))
        assertEquals(0x000103A1, PxcProtocol.ackCommand(0x000103A0))
        assertEquals(0x00010471, PxcProtocol.ackCommand(0x00010470))
        assertEquals(0x00010021, PxcProtocol.ackCommand(0x00010020))
    }

    @Test
    fun extensionNotificationsAreClassifiedAsAcked() {
        for (cmd in PxcProtocol.EXTENSION_NOTIFICATION_COMMANDS) {
            assertTrue("0x${cmd.toString(16)} must be acked", PxcProtocol.isExtensionNotification(cmd))
            assertTrue("0x${cmd.toString(16)} must not be a no-reply", !PxcProtocol.isNoReply(cmd))
        }
    }

    @Test
    fun noReplyCommandsAreClassifiedAsSilent() {
        // iOS answers `continue` for these: replying again would ping-pong.
        for (cmd in intArrayOf(0x20021, 0x20031, 0x204c1, 0x20491, 0x20051, 0x20591, 0x205a1, 0x70000001)) {
            assertTrue("0x${cmd.toString(16)} must not be replied", PxcProtocol.isNoReply(cmd))
        }
        // 0x80000010 as a signed Int (-2147483632).
        assertTrue(PxcProtocol.isNoReply(PxcProtocol.CMD_UNSUPPORTED_NOTICE))
        assertEquals(0x80000010L, PxcProtocol.CMD_UNSUPPORTED_NOTICE.toLong() and 0xFFFFFFFFL)
    }

    @Test
    fun timeAckFrameCarriesTheRequestedFields() {
        val now = 1764585600000L
        val zone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        val offsetMs = zone.getOffset(now).toLong()
        val payload = PxcProtocol.buildTimePayload(now, zone)

        val frame = PxcProtocol.buildControl(PxcProtocol.CMD_TIME_ACK, 42, payload)

        assertEquals(PxcProtocol.CMD_TIME_ACK, u32(frame, 0))
        assertEquals(16 + payload.size, u32(frame, 4))
        assertEquals(u32(frame, 0) xor u32(frame, 4), u32(frame, 8))
        assertEquals(42, u32(frame, 12))

        val parsed = PxcProtocol.readControl(ByteArrayInputStream(frame))
        assertEquals(PxcProtocol.CMD_TIME_ACK, parsed.command)
        assertEquals(42, parsed.identifier)
        val json = PxcProtocol.payloadText(parsed.payload)
        assertTrue(json, json.contains("\"time\":$now"))
        assertTrue(json, json.contains("\"currentTime\":${now + offsetMs}"))
        assertTrue(json, json.contains("\"currentTimeZone\":\"Asia/Shanghai\""))
        assertTrue(json, json.contains("\"dateTime\":\""))
    }

    @Test
    fun extensionAckFrameIsEmptyAndKeepsIdentifier() {
        for (cmd in PxcProtocol.EXTENSION_NOTIFICATION_COMMANDS) {
            val ack = PxcProtocol.ackCommand(cmd)
            val frame = PxcProtocol.buildControl(ack, 7, ByteArray(0))
            val parsed = PxcProtocol.readControl(ByteArrayInputStream(frame))
            assertEquals(ack, parsed.command)
            assertEquals(7, parsed.identifier)
            assertEquals(0, parsed.payload.size)
            assertEquals(16, u32(frame, 4))
        }
    }

    @Test
    fun dualChannelKeepaliveFrameIsEmptyHeartbeatCommand() {
        // pxc5: CAR_CTRL (10922) and CAR_DATA (10921) each get an empty 0x70000000 frame
        // every second, so firmwares that time out one channel keep the session alive.
        assertEquals(0x70000000, PxcProtocol.CMD_HEARTBEAT)
        val frame = PxcProtocol.buildControl(PxcProtocol.CMD_HEARTBEAT, 0, ByteArray(0))

        assertEquals(PxcProtocol.CMD_HEARTBEAT, u32(frame, 0))
        assertEquals(16, u32(frame, 4))
        assertEquals(u32(frame, 0) xor u32(frame, 4), u32(frame, 8))
        assertEquals(0, u32(frame, 12))
        assertEquals(16, frame.size)

        val parsed = PxcProtocol.readControl(ByteArrayInputStream(frame))
        assertEquals(PxcProtocol.CMD_HEARTBEAT, parsed.command)
        assertEquals(0, parsed.identifier)
        assertEquals(0, parsed.payload.size)
    }
}
