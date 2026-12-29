/*
 * v9: keeps high-frequency PXC frames out of the per-line diagnostic log.
 *
 * The dashboard polls media command 114 at 60-70 Hz and sends control heartbeats every
 * second. Logging every occurrence used to write ~28k lines / 3 MB in 8 minutes on the
 * phone's main workload. Aux 114 and the 0x70000000/0x70000001 heartbeats are therefore
 * sampled to one line per [SAMPLE_EVERY] occurrences (the running counts also appear in
 * the PXC_PUMP / PXC_KEEPALIVE lines); aux 64 (media heartbeat) is never logged per
 * frame. Everything else - 0x10000/0x10010/0x103e0/0x104a0/0x10450 and friends - keeps
 * its per-line record.
 *
 * v12: PxcKeepaliveLogPolicy suppresses unchanged PXC_KEEPALIVE lines (log on state
 * change, or every 30s when unchanged) to avoid 60 lines/minute noise when dashboard
 * is absent.
 */
package com.example.carwithin

import java.util.concurrent.ConcurrentHashMap

internal class PxcLogSampler(private val sampleEvery: Long = SAMPLE_EVERY) {

    /** Outcome of counting one frame. [count] is the occurrence index (-1 when not counted). */
    internal data class Sample(val log: Boolean, val count: Long)

    private val counters = ConcurrentHashMap<Int, Long>()

    /** Count one occurrence of [command] and decide whether it deserves a log line. */
    fun onFrame(command: Int): Sample = when (command) {
        PxcProtocol.AUX_DATA_NEXT,
        PxcProtocol.CMD_HEARTBEAT,
        PxcProtocol.CMD_HEARTBEAT_NO_REPLY -> {
            val n = seen(command)
            Sample(n % sampleEvery == 0L, n)
        }
        PxcProtocol.AUX_MEDIA_HEARTBEAT -> Sample(false, seen(command))
        else -> Sample(true, -1L)
    }

    private fun seen(command: Int): Long = counters.merge(command, 1L) { a, b -> a + b }!!

    companion object {
        const val SAMPLE_EVERY = 300L
    }
}

/**
 * v12: suppresses identical PXC_KEEPALIVE status lines.
 * Logs immediately on state change (ctrl/data ok<->fail), otherwise at most once per
 * [intervalMs]. [suppressed] in the returned decision reports lines dropped since the
 * last emitted line, so diagnostics can still infer steady-state duration.
 */
internal class PxcKeepaliveLogPolicy(private val intervalMs: Long = 30_000L) {
    internal data class Decision(val shouldLog: Boolean, val suppressed: Long)

    private var lastCtrl: String? = null
    private var lastData: String? = null
    private var lastLogAtMs: Long = Long.MIN_VALUE
    private var suppressed: Long = 0L

    fun onStatus(ctrl: String, data: String, nowMs: Long): Decision {
        val changed = ctrl != lastCtrl || data != lastData
        val due = lastLogAtMs == Long.MIN_VALUE || nowMs - lastLogAtMs >= intervalMs
        if (changed || due) {
            val dropped = suppressed
            suppressed = 0L
            lastCtrl = ctrl
            lastData = data
            lastLogAtMs = nowMs
            return Decision(shouldLog = true, suppressed = dropped)
        }
        suppressed += 1
        return Decision(shouldLog = false, suppressed = suppressed)
    }
}
