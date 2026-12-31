package com.example.carwithin

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal val DEFAULT_BROWSER_CANVAS = 1280 to 720

internal fun Pair<Int, Int>.requiresQhd() = first > 1920 || second > 1080

internal fun savedBrowserCanvas(value: String?, allowQhd: Boolean = true): Pair<Int, Int>? {
    val parts = value?.split('×') ?: return null
    if (parts.size != 2) return null
    return browserCanvasSize(parts[0].toIntOrNull() ?: return null, parts[1].toIntOrNull() ?: return null, allowQhd)
}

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

internal val LocalCarLifeHost?.reopensBrowser: Boolean
    get() = this == LocalCarLifeHost.OPPO || this == LocalCarLifeHost.VIVO_JOVI

// Jovi waits for a manual confirmation on the system page.
internal fun browserRetryDelay(host: LocalCarLifeHost?) =
    if (host == LocalCarLifeHost.VIVO_JOVI) 30_000L else 8_000L

internal fun ProjectionState.canApplyBrowserCanvas(): Boolean =
    model == InstrumentModel.BROWSER && diagnostics.host.reopensBrowser &&
        carLifeRunning && pictureReady && browserUrl != null &&
        nextBrowserCanvas != null && nextBrowserCanvas != (width to height)

internal fun browserCanvasLabel(state: ProjectionState): String? {
    if (state.model != InstrumentModel.BROWSER || !state.pictureReady || state.browserUrl == null) return null
    val current = "CarLife 画面 ${state.width}×${state.height}"
    val target = state.nextBrowserCanvas ?: run {
        val asked = state.adjustedBrowserRequest ?: return current
        return "$current。车联组件调整了请求尺寸 ${asked.dimensions}，当前以实际画面为准。"
    }
    if (target == (state.width to state.height)) return current
    val size = "${target.first}×${target.second}"
    if (state.canApplyBrowserCanvas() && state.diagnostics.host == LocalCarLifeHost.VIVO_JOVI)
        return "$current，浏览器目标 $size。重连后请在 Jovi 点「开始连接」，30 秒未出画会恢复原尺寸。"
    if (state.canApplyBrowserCanvas()) return "$current，浏览器目标 $size。重连时画面会短暂中断。"
    return "$current。已记住浏览器尺寸，停止并重新启动 CarLife 后将尝试 $size。"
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
