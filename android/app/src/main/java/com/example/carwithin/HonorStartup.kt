package com.example.carwithin

/** Inspect only the opening seconds of an already decoded instrument stream. Never retain images. */
internal class HonorStartup(private val retried: Boolean) {
    enum class Action { RETRY, REPORT, CLEARED }
    private var firstSample = -1L
    private var lastSample = -1L
    private var logoSince = -1L
    private var reported = false
    private var finished = false

    fun observe(now: Long, matches: () -> Boolean): Action? {
        if (finished || lastSample >= 0 && now - lastSample < 750) return null
        if (firstSample < 0) firstSample = now
        if (now - firstSample > 30_000 && !reported) {
            finished = true
            return null
        }
        if (now - lastSample > 2000) logoSince = -1
        lastSample = now
        if (!matches()) {
            logoSince = -1
            if (reported) {
                finished = true
                return Action.CLEARED
            }
            return null
        }
        if (logoSince < 0) logoSince = now
        if (reported || now - logoSince < 10_000) return null
        if (retried) {
            reported = true
            return Action.REPORT
        }
        finished = true
        return Action.RETRY
    }
}

// A dark field around a blue icon left of centre and white lettering to the right.
// Scale relative to height so that a wide dashboard does not stretch the sampling area.
internal inline fun honorSplash(width: Int, height: Int, pixel: (Int, Int) -> Int): Boolean {
    if (width < height || height < 96) return false
    for (j in 3..24) for (i in 3..28) {
        if (j in 12..19 && kotlin.math.abs(2 * i - 31) * width <= 24 * height) continue
        val color = pixel(width * (2 * i + 1) / 64, height * (2 * j + 1) / 64)
        if ((color and 0xc0c0c0) != 0) return false
    }
    var blue = 0
    var white = 0
    for (i in -18..17) for (j in -5..4) {
        val color = pixel(width / 2 + i * height / 48, height / 2 + j * height / 48)
        val r = color ushr 16 and 255
        val g = color ushr 8 and 255
        val b = color and 255
        if (i < -6 && b > 130 && b - r > 60) blue++
        if (i >= -6 && minOf(r, g, b) > 140) white++
    }
    return blue in 12..78 && white in 12..110
}
