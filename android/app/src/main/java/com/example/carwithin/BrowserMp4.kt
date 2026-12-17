package com.example.carwithin

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

/** Live AVC fragments, based on the iOS CarWithin FragmentedMP4 writer. */
internal object BrowserMp4 {
    private fun words(vararg values: Int) = ByteBuffer.allocate(values.size * 4).apply {
        values.forEach { putInt(it) }
    }.array()
    private fun shorts(vararg values: Int) = ByteBuffer.allocate(values.size * 2).apply {
        values.forEach { putShort(it.toShort()) }
    }.array()
    private fun box(type: String, body: ByteArray) = words(body.size + 8) + type.toByteArray(Charsets.US_ASCII) + body
    private fun full(type: String, body: ByteArray, flags: Int = 0) = box(type, words(flags) + body)
    private val matrix = words(65536, 0, 0, 0, 65536, 0, 0, 0, 0x40000000)

    fun initialization(sps: ByteArray, pps: ByteArray, width: Int, height: Int): ByteArray {
        val config = byteArrayOf(1, sps[1], sps[2], sps[3], -1, -31) +
            shorts(sps.size) + sps + byteArrayOf(1) + shorts(pps.size) + pps
        val ftyp = box("ftyp", "isom".toByteArray() + words(0x200) + "isomiso6avc1mp41".toByteArray())
        val mvhd = full("mvhd", words(0, 0, 1000000, 0, 65536) + shorts(256) + ByteArray(10) +
            matrix + ByteArray(24) + words(2))
        val tkhd = full("tkhd", words(0, 0, 1, 0, 0) + ByteArray(16) + matrix + words(width shl 16, height shl 16), 7)
        val mdhd = full("mdhd", words(0, 0, 1000000, 0) + shorts(0x55c4, 0))
        val hdlr = full("hdlr", words(0) + "vide".toByteArray() + ByteArray(12) + "CarWithin\u0000".toByteArray())
        val visual = ByteArray(6) + shorts(1) + ByteArray(16) + shorts(width, height) +
            words(0x00480000, 0x00480000, 0) + shorts(1) + ByteArray(32) + shorts(24, 65535) + box("avcC", config)
        val stbl = box("stbl", full("stsd", words(1) + box("avc1", visual)) +
            full("stts", words(0)) + full("stsc", words(0)) + full("stsz", words(0, 0)) + full("stco", words(0)))
        val dinf = box("dinf", full("dref", words(1) + full("url ", ByteArray(0), 1)))
        val minf = box("minf", full("vmhd", ByteArray(8), 1) + dinf + stbl)
        return ftyp + box("moov", mvhd + box("trak", tkhd + box("mdia", mdhd + hdlr + minf)) +
            box("mvex", full("trex", words(1, 1, 0, 0, 0))))
    }

    fun fragment(sequence: Int, timestamp: Long, duration: Int, sample: ByteArray, key: Boolean): ByteArray {
        fun moof(offset: Int) = box("moof", full("mfhd", words(sequence)) + box("traf",
            full("tfhd", words(1), 0x020000) + full("tfdt", words((timestamp ushr 32).toInt(), timestamp.toInt()), 0x01000000) +
            full("trun", words(1, offset, duration, sample.size, if (key) 0x02000000 else 0x01010000), 0x701)))
        return moof(moof(0).size + 8) + box("mdat", sample)
    }

    fun sample(annexB: ByteArray): ByteArray? {
        val output = ByteArrayOutputStream(annexB.size)
        var start = 0
        var picture = false
        while (start < annexB.size) {
            val prefix = Avc.startLength(annexB, start)
            if (prefix == 0 || start + prefix >= annexB.size) return null
            val nal = start + prefix
            var end = nal + 1
            while (end < annexB.size && Avc.startLength(annexB, end) == 0) end++
            val type = annexB[nal].toInt() and 31
            if (type in 1..5) picture = true
            if (type != 7 && type != 8 && type != 9) {
                output.write(words(end - nal))
                output.write(annexB, nal, end - nal)
            }
            start = end
        }
        return if (picture) output.toByteArray() else null
    }
}

internal class BrowserAvcFeed {
    class Viewer {
        val packets = ArrayBlockingQueue<ByteArray>(24)
        @Volatile var closed = false
        var started = false
    }

    private val viewers = mutableSetOf<Viewer>()
    private var parameters: Pair<ByteArray, ByteArray>? = null
    private var dimensions: Pair<Int, Int>? = null
    private var header: ByteArray? = null
    private var decodeTime = 0L
    private var previous = 0L
    private var sequence = 1

    @Synchronized fun join() = Viewer().also { viewers.add(it) }
    @Synchronized fun leave(viewer: Viewer) { viewers.remove(viewer); viewer.closed = true }

    @Synchronized
    fun offer(bytes: ByteArray, key: Boolean, sps: ByteArray?, pps: ByteArray?, width: Int, height: Int, now: Long) {
        if (viewers.isEmpty() || sps == null || pps == null || bytes.size > 1024 * 1024) return
        val ps = parameters
        val changed = ps == null || !ps.first.contentEquals(sps) || !ps.second.contentEquals(pps) || dimensions != (width to height)
        if (changed) {
            if (!key) return
            val rawSps = sps.copyOfRange(Avc.startLength(sps, 0), sps.size)
            val rawPps = pps.copyOfRange(Avc.startLength(pps, 0), pps.size)
            if (rawSps.size !in 4..65535 || rawPps.size !in 1..65535) return
            viewers.filter { it.started }.forEach {
                // Wake a writer already waiting for the next fragment, without sending old samples.
                it.closed = true
                it.packets.clear()
                it.packets.offer(ByteArray(0))
            }
            parameters = sps to pps
            dimensions = width to height
            val codec = rawSps.sliceArray(1..3).joinToString("") { "%02x".format(it.toInt() and 255) }
            header = codec.toByteArray(Charsets.US_ASCII) + BrowserMp4.initialization(rawSps, rawPps, width, height)
            decodeTime = 0L
            previous = 0L
        }
        if (!key && viewers.none { it.started && !it.closed }) return
        val sample = BrowserMp4.sample(bytes) ?: return
        val duration = (if (previous == 0L) 33333L else now - previous).coerceIn(1000, 3000000).toInt()
        previous = now
        val packet = BrowserMp4.fragment(sequence++, decodeTime, duration, sample, key)
        decodeTime += duration
        for (viewer in viewers) {
            if (viewer.closed) continue
            if (!viewer.started) {
                if (!key) continue
                viewer.packets.offer(checkNotNull(header))
                viewer.started = true
            }
            if (!viewer.packets.offer(packet)) viewer.closed = true
        }
    }
}
