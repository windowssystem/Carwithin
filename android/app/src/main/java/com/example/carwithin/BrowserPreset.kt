package com.example.carwithin

internal enum class BrowserPreset(val label: String, val size: Pair<Int, Int>?) {
    AUTO("跟随浏览器", null),
    SD("480P", 848 to 480),
    HD("720P", DEFAULT_BROWSER_CANVAS),
    FHD("1080P", 1920 to 1080),
    QHD("2K", 2560 to 1440);

    companion object {
        fun load(name: String?) = entries.firstOrNull { it.name == name } ?: AUTO
    }
}

internal val Pair<Int, Int>.dimensions get() = "$first×$second"

// A fixed request never replaces the last automatic viewport. Only Jovi has verified
// automatic QHD negotiation. Other hosts can opt in explicitly via the fixed preset.
internal fun ProjectionState.browserPlan(
    host: LocalCarLifeHost?, preset: BrowserPreset = browserPreset,
): Pair<Int, Int> {
    preset.size?.let { return it }
    val screen = browserViewport?.takeUnless { browserFallback } ?: savedBrowserSize ?: DEFAULT_BROWSER_CANVAS
    return browserCanvasSize(screen.first, screen.second, host == LocalCarLifeHost.VIVO_JOVI)
        ?: DEFAULT_BROWSER_CANVAS
}

internal fun ProjectionState.canSwitchBrowserNow(target: Pair<Int, Int>): Boolean =
    model == InstrumentModel.BROWSER && carLifeRunning && pictureReady &&
        (diagnostics.host == LocalCarLifeHost.BAIDU_CARLIFE || diagnostics.host.reopensBrowser) &&
        target != (width to height) && target != requestedBrowserSize

internal val ProjectionState.receiverStatus: String
    get() = when {
        model.isInstrument -> when {
            outputFailure != null -> "仪表投屏异常"
            connecting -> "正在连接仪表"
            !connected -> "仪表未连接"
            !outputRunning -> "仪表网络已连接"
            honorStalled -> "荣耀车联停在启动页"
            honorRetrying -> "等待荣耀车联重新确认"
            diagnostics.submitted -> "已提交仪表画面"
            else -> "等待仪表画面"
        }
        !carLifeRunning -> "未启动"
        browserUrl == null -> if (output.contains("启动失败")) "访问服务异常" else "等待网络"
        browserVideo != null -> "正在发送视频"
        else -> "等待浏览器接入"
    }
