package com.example.carwithin

import kotlin.math.roundToInt

/** Read-only companion to Sources/TDSCarKitCore/BMSTrialBoards.swift. One request in flight. */
internal class TrialBoardSession(private val kind: ReadOnlyBms) : BmsReadSession {
    init { require(kind == ReadOnlyBms.DALY || kind == ReadOnlyBms.TIANPOWER) }
    private val daly = kind == ReadOnlyBms.DALY
    private var step = 0
    private var detected: Int? = null
    private var pending: Int? = null
    private var sent = 0L
    private var closed = false
    private var buffer = byteArrayOf()
    private var auxiliary: BmsReading? = null
    private var auxiliaryAt = 0L

    override fun request(now: Long): ByteArray? {
        if (closed) return null
        if (pending != null) {
            if (now - sent < 2000) return null
            step = if (daly) (step + 1) % 3 else 0
        }
        val cmd = if (daly) detected ?: step else if (step == 1) 0x84 else 0x83
        pending = cmd
        sent = now
        buffer = byteArrayOf()
        return when (cmd) {
            0 -> bmsWithCrc(byteArrayOf(-46, 3, 0, 0, 0, 62))
            1 -> bmsWithCrc(byteArrayOf(-127, 3, 0, 0, 0, 64))
            2 -> byteArrayOf(-91, -128, -112, 8, 0, 0, 0, 0, 0, 0, 0, 0, -67)
            else -> byteArrayOf(0x55, 4, cmd.toByte(), -86)
        }
    }

    override fun append(bytes: ByteArray, now: Long): List<BmsReading> {
        val cmd = pending ?: return emptyList()
        if (bytes.size > 512 || now - sent !in 0L..1999L) return emptyList()
        val header = when (cmd) {
            0 -> byteArrayOf(-46, 3, 124)
            1 -> byteArrayOf(0x51, 3, -128)
            2 -> byteArrayOf(-91, 1, -112, 8)
            else -> byteArrayOf(0x55, 20, cmd.toByte())
        }
        val size = when (cmd) { 0 -> 129; 1 -> 133; 2 -> 13; else -> 20 }
        val data = buffer + bytes
        for (i in 0..data.size - size) {
            if (header.indices.any { data[i + it] != header[it] }) continue
            val frame = data.copyOfRange(i, i + size)
            val valid = when (cmd) {
                0, 1 -> bmsCrc(frame) == 0
                2 -> frame.take(12).sum().toByte() == frame.last()
                else -> frame.last() == (-86).toByte()
            }
            if (!valid) continue
            val x = BmsBytes(frame)
            val result = (if (daly) dalyStatus(x, cmd) else tianPower(x, cmd, now)) ?: continue
            pending = null
            buffer = byteArrayOf()
            if (daly) detected = cmd else step = (step + 1) % 4
            if (cmd == 0x84) {
                auxiliary = result
                auxiliaryAt = now
                return emptyList() // Capacity alone never refreshes live status.
            }
            return listOf(result)
        }
        buffer = data.copyOfRange(maxOf(0, data.size - size + 1), data.size)
        return emptyList()
    }

    private fun dalyStatus(x: BmsBytes, cmd: Int): BmsReading? {
        val base = when (cmd) { 0 -> 83; 1 -> 115; else -> 4 }
        val voltage = x.be(base) / 10.0
        val raw = x.be(if (cmd == 2) 8 else base + 2)
        val soc = x.be(if (cmd == 2) 10 else base + 4)
        if (voltage !in 1.0..250.0 || raw > 60000 || soc > 1000) return null
        val details = mutableMapOf("协议" to listOf("D2", "81", "A5")[cmd])
        val amps = (raw - 30000) / 10.0
        val status = BmsReading((soc / 10.0).roundToInt(), voltage, amps, null, null,
            power = (voltage * amps).roundToInt(), details = details)
        if (cmd == 2) return status
        val count = x.be(if (cmd == 0) 101 else 123)
        val sensors = x.be(if (cmd == 0) 103 else 125)
        if (count > (if (cmd == 0) 32 else 48) || sensors > 8) return null
        val cells = List(count) { x.be(3 + it * 2).takeIf { mv -> mv in 500..5500 }?.div(1000.0) }
        val temps = (0 until sensors).mapNotNull {
            val value = x.be((if (cmd == 0) 67 else 99) + it * 2)
            if (value > 190) null else (value - 40).also { temp -> details["温度" + (it + 1)] = "$temp °C" }
        }
        if (cmd == 0 && x.be(105) != 65535) details["循环次数"] = x.be(105).toString()
        return status.copy(cells = cells, temperature = temps.firstOrNull()?.toDouble(),
            remaining = if (cmd == 0 && x.be(99) != 65535) x.be(99) / 10.0 else null)
    }

    private fun tianPower(x: BmsBytes, cmd: Int, now: Long): BmsReading? {
        if (cmd == 0x84) {
            val total = x.be(5)
            if (x.u(3) !in 1..16 || x.u(4) > 6 || total !in 1..65534 || x.be(7) > total) return null
            return BmsReading(null, null, null, x.be(7) / 100.0, total / 100.0,
                details = if (x.be(9) == 65535) emptyMap() else mapOf("循环次数" to x.be(9).toString()))
        }
        val volts = x.be(5) / 100.0
        if (x.be(3) > 100 || volts !in 1.0..250.0) return null
        val amps = x.be(13).toShort() / 100.0
        val aux = auxiliary?.takeIf { now - auxiliaryAt in 0L..5999L }
        val details = aux?.details.orEmpty().toMutableMap()
        fun temp(at: Int) = x.be(at).toShort().toInt().takeIf { it in -500..1500 }?.div(10.0)
        temp(11)?.let { details["MOS 温度"] = "$it °C" }
        if (x.be(17) <= 100) details["健康度"] = x.be(17).toString() + "%"
        return BmsReading(x.be(3), volts, amps, aux?.remaining, aux?.capacity,
            temperature = temp(9), power = (volts * amps).roundToInt(), details = details)
    }

    override fun close() {
        closed = true
        pending = null
        buffer = byteArrayOf()
        auxiliary = null
    }
}
