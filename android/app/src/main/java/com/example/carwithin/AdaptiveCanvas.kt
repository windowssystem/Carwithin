package com.example.carwithin

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Keep the native aspect inside the phone encoder budget, accounting for the usable panel. */
internal fun instrumentCanvas(
    profile: StreamProfile, area: OutputDisplayArea,
    width: Int = profile.width(), height: Int = profile.height(),
): Pair<Int, Int> {
    val inset = area.bounded(width, height)
    val w = width - inset.left - inset.right
    val h = height - inset.top - inset.bottom
    val scale = min(1920.0 / max(w, h), min(1080.0 / min(w, h), max(1.0, 320.0 / min(w, h))))
    val x = (w * scale).toInt() and -2
    val y = (h * scale).toInt() and -2
    if (min(x, y) < 320) return 848 to 480
    return if (profile.rotation() % 180 == 0) x to y else y to x
}

internal fun needsCanvasChange(current: Pair<Int, Int>, wanted: Pair<Int, Int>): Boolean {
    val (w, h) = current
    val (x, y) = wanted
    val aspect = abs(w * y - h * x) > max(w * y, h * x) * .03
    return aspect || x > w * 1.25 || y > h * 1.25
}

/** Only one visible page drives sizing. Give another page a turn if the owner disappears. */
internal class BrowserScreenOwner {
    private var owner: String? = null
    private var last = 0L
    fun accepts(id: String, now: Long): Boolean {
        if (owner != null && id != owner && now - last < 12_000) return false
        owner = id
        last = now
        return true
    }
}
