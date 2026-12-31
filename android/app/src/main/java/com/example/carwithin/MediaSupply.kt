package com.example.carwithin

/**
 * Estimate playable PCM from completed writes and elapsed time. Bluetooth playback
 * head timestamps include device latency, which is not additional PCM in AudioTrack.
 * Only used for local OPPO media. The audio worker owns this state.
 */
internal class MediaSupply(private val bytesPerSecond: Int, bufferBytes: Int) {
    private val capacityMs = bufferBytes * 1000.0 / bytesPerSecond
    private var reserveMs = 0.0
    private var previousMs: Long? = null
    private var previousCount = 0
    private var slowSince: Long? = null
    private var retryAt = 0L

    fun reset() {
        previousMs = null
        reserveMs = 0.0
    }

    /** Returns a change in playback speed only while the track is playing. */
    fun update(now: Long, written: Int, underruns: Int): Float? {
        val slow = slowSince
        val elapsed = now - (previousMs ?: now)
        val starved = previousMs != null && underruns > previousCount
        previousMs = now
        previousCount = underruns
        val remaining = if (starved) 0.0 else reserveMs - elapsed * (if (slow == null) 1.0 else 0.99)
        reserveMs = (remaining.coerceAtLeast(0.0) + written * 1000.0 / bytesPerSecond).coerceAtMost(capacityMs)

        // Two thresholds prevent toggling on each burst. Bound the correction in
        // case a device accepts the speed change but consumes audio at normal speed.
        if (slow != null) {
            if (reserveMs < 300 && now - slow < 25_000) return null
            slowSince = null
            retryAt = now + 3_000
            return 1f
        }
        if (!starved && (reserveMs >= 180 || now < retryAt)) return null
        slowSince = now
        return 0.99f
    }
}
