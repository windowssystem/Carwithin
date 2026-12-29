/*
 * Protocol facts re-implemented from App/TailingProtocol.swift and
 * App/PxcConnection.swift (GPL-3.0, same repository). No upstream AGPL source copied.
 */
package com.example.carwithin

import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

internal object PxcProtocol {
    const val PORT_CONTROL = 10922
    const val PORT_MEDIA = 10921
    const val PORT_VIDEO = 10920
    const val PORT_PROBE = 10930

    const val CMD_CHANNEL_CONTROL = 0x10000
    const val CMD_CHANNEL_DATA = 0x20000
    const val CMD_CLIENT_INFO = 0x10010
    const val CMD_QUERY_SPEED = 0x10690
    const val CMD_CHECK_SN = 0x103e0
    const val CMD_HEARTBEAT = 0x70000000
    /** Dashboard heartbeat flavour that iOS never answers (would ping-pong). */
    const val CMD_HEARTBEAT_NO_REPLY = 0x70000001
    const val CMD_PROBE = 0x70000010
    const val CMD_PROBE_ACK = 0x70000011
    const val CMD_SN_ACK_LEGACY = 0x201c0

    /** Dashboard asks the phone for wall-clock time; we answer with 0x10451 + JSON. */
    const val CMD_TIME_REQUEST = 0x10450
    const val CMD_TIME_ACK = 0x10451

    /** 0x80000010 as a signed 32-bit value (0x80000010 > Int.MAX_VALUE). */
    const val CMD_UNSUPPORTED_NOTICE = -2147483632

    /**
     * ZEEHO "extension notification" commands. iOS (TailingProtocol.zeehoExtensionReply) answers each
     * with an empty `command + 1` ack that preserves the request identifier.
     */
    val EXTENSION_NOTIFICATION_COMMANDS = intArrayOf(0x103b0, 0x103a0, 0x10470, 0x104a0, 0x10020)

    /**
     * Commands iOS deliberately answers with `continue` (no reply, to avoid a ping-pong loop).
     * 0x80000010 is the "I do not support this" notice: log it, never answer it.
     */
    val NO_REPLY_COMMANDS = intArrayOf(
        0x20021, 0x20031, 0x204c1, 0x20491, 0x20051, 0x20591, 0x205a1, CMD_HEARTBEAT_NO_REPLY, CMD_UNSUPPORTED_NOTICE,
    )

    /** Extra commands iOS acks with an empty payload (App/TailingConnection.swift control switch). */
    val EXTRA_EMPTY_ACK_COMMANDS = intArrayOf(0x10740, 0x10040, 0x10780)

    const val AUX_CONFIG_CAPTURE = 16
    const val AUX_GET_VERSION = 48
    const val AUX_MEDIA_HEARTBEAT = 64
    const val AUX_CONFIG_EXTEND = 96
    const val AUX_DATA_START = 112
    const val AUX_DATA_NEXT = 114

    data class ControlFrame(val command: Int, val identifier: Int, val payload: ByteArray)
    data class AuxFrame(val command: Int, val token: Int, val payload: ByteArray)
    data class CaptureConfig(
        val width: Int, val height: Int, val reportedFps: Int?, val fps: Int,
        val encoder: Int, val extensionFlag: Int,
    )

    fun buildControl(command: Int, identifier: Int = 0, payload: ByteArray = ByteArray(0)): ByteArray {
        val size = 16 + payload.size
        require(size <= 65536) { "control frame too large: $size" }
        val bb = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(command)
        bb.putInt(size)
        bb.putInt(command xor size)
        bb.putInt(identifier)
        bb.put(payload)
        return bb.array()
    }

    fun buildControlJson(command: Int, identifier: Int, obj: JSONObject): ByteArray =
        buildControl(command, identifier, obj.toString().toByteArray(StandardCharsets.UTF_8))

    /**
     * Ack command for a request, using u32 wrap-around semantics (Swift `command &+ 1`).
     * Kotlin Int is signed, so 0xFFFFFFFF + 1 must wrap to 0 rather than overflow.
     */
    fun ackCommand(command: Int): Int = (((command.toLong() and 0xFFFFFFFFL) + 1L) and 0xFFFFFFFFL).toInt()

    /** True when the command belongs to the ZEEHO extension-notification group. */
    fun isExtensionNotification(command: Int): Boolean =
        EXTENSION_NOTIFICATION_COMMANDS.any { it == command }

    /** True when the command must not be answered (iOS `continue` branch). */
    fun isNoReply(command: Int): Boolean = NO_REPLY_COMMANDS.any { it == command }

    /**
     * Payload for the 0x10451 time answer.
     *
     * iOS (App/TailingConnection.swift) sends {"time", "currentTime", "currentTimeZone"};
     * the 首驱 variant (App/ShouquConnection.swift) additionally carries "dateTime".
     * We send both shapes so either firmware flavour is satisfied.
     * Built as a plain string so the key order is deterministic and unit-testable off-device.
     */
    fun buildTimePayload(nowMs: Long, zone: java.util.TimeZone): ByteArray {
        val offsetMs = zone.getOffset(nowMs).toLong()
        val dateTime = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss:SSS", java.util.Locale.US)
            .apply { timeZone = zone }
            .format(java.util.Date(nowMs))
        val json = StringBuilder()
            .append("{\"time\":").append(nowMs)
            .append(",\"currentTime\":").append(nowMs + offsetMs)
            .append(",\"currentTimeZone\":\"").append(zone.id).append('"')
            .append(",\"dateTime\":\"").append(dateTime).append('"')
            .append('}')
            .toString()
        return json.toByteArray(StandardCharsets.UTF_8)
    }

    fun readControl(input: InputStream): ControlFrame {
        val head = readExact(input, 16)
        val bb = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        val command = bb.int
        val size = bb.int
        val check = bb.int
        val identifier = bb.int
        if (size !in 16..65536 || check != (command xor size)) {
            throw IOException("invalid PXC control frame: cmd=0x${command.toUInt().toString(16)} size=$size check=0x${check.toUInt().toString(16)}")
        }
        val payload = readExact(input, size - 16)
        return ControlFrame(command, identifier, payload)
    }

    fun buildAuxiliary(command: Int, token: Int = 0, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= 8192) { "aux payload too large: ${payload.size}" }
        val bb = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(command.toShort())
        bb.putShort(payload.size.toShort())
        bb.putInt(token)
        bb.put(payload)
        return bb.array()
    }

    fun readAuxiliary(input: InputStream): AuxFrame {
        val head = readExact(input, 8)
        val bb = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        val command = bb.short.toInt() and 0xffff
        val size = bb.short.toInt() and 0xffff
        val token = bb.int
        if (size > 8192) throw IOException("aux payload too large: $size")
        return AuxFrame(command, token, readExact(input, size))
    }

    fun parseCaptureConfig(body: ByteArray): CaptureConfig {
        if (body.size < 4) throw IOException("capture config missing size")
        val bb = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        val rawW = bb.short.toInt() and 0xffff
        val rawH = bb.short.toInt() and 0xffff
        if (rawW !in 240..1920 || rawH !in 240..1080) {
            throw IOException("capture size out of range: ${rawW}x${rawH}")
        }
        val reportedFps = if (body.size >= 8) (ByteBuffer.wrap(body, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int).takeIf { it != 0 } else null
        val fps = reportedFps?.takeIf { it in 1..60 } ?: if (rawW == 800 && rawH == 386) 25 else 30
        val encoderRaw = if (body.size >= 12) ByteBuffer.wrap(body, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int else 2
        val encoder = if (encoderRaw == 0) 2 else encoderRaw
        val ext = if (body.size >= 30) body[29].toInt() and 0xff else 0
        val width = rawW and 1.inv()
        val height = if (rawH % 2 == 0) rawH else rawH + 1
        return CaptureConfig(width, height, reportedFps, fps, encoder, ext)
    }

    fun buildCaptureAck(config: CaptureConfig): ByteArray {
        val bb = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(config.encoder)
        bb.putShort(config.width.toShort())
        bb.putShort(config.height.toShort())
        bb.put(config.extensionFlag.toByte())
        return bb.array()
    }

    fun buildVersionAck(): ByteArray {
        val bb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(3)
        bb.putInt(1)
        return bb.array()
    }

    fun readExact(input: InputStream, size: Int): ByteArray {
        val out = ByteArray(size)
        var off = 0
        while (off < size) {
            val n = input.read(out, off, size - off)
            if (n < 0) throw EOFException("EOF while reading $size bytes at $off")
            off += n
        }
        return out
    }

    fun payloadText(payload: ByteArray): String {
        val s = String(payload, StandardCharsets.UTF_8)
        return s.trimEnd('\u0000')
    }

    fun payloadJson(payload: ByteArray): JSONObject? = try {
        JSONObject(payloadText(payload))
    } catch (_: Exception) {
        null
    }

    fun hex(bytes: ByteArray, limit: Int = 256): String {
        val n = minOf(bytes.size, limit)
        val sb = StringBuilder(n * 2 + 16)
        for (i in 0 until n) sb.append(String.format("%02x", bytes[i]))
        if (bytes.size > limit) sb.append("...(").append(bytes.size).append(")")
        return sb.toString()
    }
}
