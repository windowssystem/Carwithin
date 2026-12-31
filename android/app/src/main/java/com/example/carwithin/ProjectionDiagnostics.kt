package com.example.carwithin

import android.media.AudioDeviceInfo

/** Only fixed labels and counters belong here. Device identifiers and raw errors stay out of the clipboard. */
internal data class ProjectionDiagnostics(
    val host: LocalCarLifeHost? = null,
    val path: String? = null,
    val test: Boolean = false,
    val sourceSize: String? = null,
    val negotiated: Boolean = false,
    val submitted: Boolean = false,
    val replied: Boolean = false,
    val failure: String? = null,
    val pxcSummary: String? = null,
    val media: String = "未收到数据",
    val navigation: String = "未收到数据",
    val bluetoothMedia: BluetoothMedia = BluetoothMedia.UNSEEN,
) {
    fun begin(route: String, pattern: Boolean) = copy(
        path = route, test = pattern, negotiated = false, submitted = false, replied = false, failure = null, pxcSummary = null
    )

    fun stage(state: ProjectionState): String = when {
        !state.model.isInstrument -> "本机 / 浏览器"
        path == null && state.connecting -> "正在建立仪表连接"
        path == null && !state.connected && state.peers.isNotEmpty() -> "已发现附近设备，等待选择并连接仪表"
        path == null && !state.connected -> "等待发现并选择仪表"
        path == null -> "已连接仪表网络，等待启动投屏"
        state.honorStalled -> "荣耀车联停在启动页"
        state.honorRetrying -> "等待荣耀车联重新确认"
        submitted -> "已向仪表输出提交画面，实车显示待确认"
        !negotiated && (state.imported?.profile ?: state.model.profile)?.easyConn() == true -> "等待仪表握手"
        !test && sourceSize == null -> "等待 CarLife 视频首帧"
        else -> "等待提交仪表首帧"
    }

    fun summary(state: ProjectionState, system: String): String = buildString {
        appendLine("CarWithin " + BuildConfig.VERSION_NAME + "（" + BuildConfig.VERSION_CODE + "） · " + system)
        appendLine(state.model.title + " · " + (host?.title ?: "未指定车联组件"))
        if (state.model.isInstrument) {
            appendLine("网络 · " + (path ?: if (state.connected) "已接入" else "尚未接入"))
            val status = when {
                failure != null -> "中断（" + failure + "）"
                path != null && !state.outputRunning -> "已结束"
                else -> "当前"
            }
            appendLine(status + " · " + stage(state))
            appendLine("仪表握手 · " + (if (negotiated) "已完成" else "未记录") +
                "　仪表反馈 · " + (if (replied) "已收到" else "未记录"))
            if (state.model.is703rr && pxcSummary != null) appendLine(pxcSummary)
        }
        appendLine(if (test) "来源 · 动态测试图" else "CarLife 首帧 · " + (sourceSize ?: "未收到"))
        if (!test) {
            appendLine("媒体 · " + media)
            if (bluetoothMedia != BluetoothMedia.UNSEEN) appendLine("蓝牙媒体通道 · " + bluetoothMedia.label)
            append("导航 · " + navigation)
        }
    }.trimEnd()
}

// AudioManager exposes available outputs. Only AudioTrack can confirm actual playback.
internal enum class BluetoothMedia(val label: String) {
    UNSEEN("未检测到"), AVAILABLE("可用"), LOST("已断开"), RESTORED("已恢复");

    fun observe(available: Boolean): BluetoothMedia = when {
        available && (this == LOST || this == RESTORED) -> RESTORED
        available -> AVAILABLE
        this == UNSEEN -> UNSEEN
        else -> LOST
    }
}

// Jovi accepts a call-only connection. This is not evidence of a working music route.
internal fun isJoviBluetoothOutput(type: Int) =
    type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || isBluetoothMedia(type)

internal fun isBluetoothMedia(type: Int) = when (type) {
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
    else -> false
}

internal fun outputProblem(message: String) = when {
    "超时" in message || "Timeout" in message -> "等待超时"
    "关闭" in message || "EOFException" in message -> "连接关闭"
    "配套帧" in message || "拉帧" in message -> "仪表请求格式异常"
    "解码" in message || "转码" in message -> "视频处理失败"
    else -> "会话结束，详见连接日志"
}

internal fun audioDestination(type: Int): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "手机扬声器"
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "手机听筒"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "蓝牙设备"
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET -> "有线耳机"
    else -> "其他设备（类型 " + type + "）"
}
