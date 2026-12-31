package com.example.carwithin

private val hardwareAddress = Regex("""(?i)\b(?:[a-f0-9]{2}[:-]){5}[a-f0-9]{2}\b""")
private val ipv4 = Regex("""(?<![\w.])(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?![\w.])""")
// Accept both compressed and full addresses, including interface scopes.
private val ipv6 = Regex("""(?i)(?<![0-9a-f:])(?:[0-9a-f]{0,4}:){2,8}[0-9a-f]{0,4}(?:%[\w.-]+)?(?![0-9a-f:])""")
private val url = Regex("""(?i)https?://[^\s<>"，。；]+""")
private val secret = Regex("""(?i)(?:password|passphrase|psk|token|authorization|密码|密钥|WIFI:S:).*""")
private val namedDevice = Regex(
    """(?i)(\b(?:ssid|bssid|device(?:Name)?|peerName|HUName|HUID)\s*[:=：]\s*|""" +
        """(?:仪表热点已连接|仪表热点就绪|设备名称|能力已核对)[：:]\s*|""" +
        """(?:亿连 BLE：开始连接|亿连 P2P：创建 5GHz 组主|已为当前车辆保存仪表|正在连接仪表蓝牙|正在自动通过蓝牙重连|正在自动连接已记住的仪表热点 ·|已建热点)\s+).+"""
)

internal fun logForSharing(text: String): String = text.lineSequence().joinToString("\n") { line ->
    var result = line.replace(secret, "[敏感内容已隐藏]").replace(url, "[链接]")
    result = result.replace(namedDevice) { it.groupValues[1] + "[设备信息]" }
        .replace(hardwareAddress, "[MAC]")
    result = result.replace(ipv6) { match ->
        // Leave clock timestamps intact.
        val address = match.value
        if (address.count { it == ':' } > 2 || "::" in address) "[IP]" else address
    }
    result.replace(ipv4) { match ->
        if (match.value.split('.').all { it.toInt() <= 255 }) "[IP]" else match.value
    }
}

internal fun diagnosticLogForSharing(summary: String, version: String?, log: String, logLabel: String): String =
    buildString {
        appendLine("导出时环境与会话摘要")
        appendLine(logForSharing(summary))
        version?.takeIf { it.matches(Regex("""[A-Za-z0-9_.+ -]{1,100}""")) }
            ?.let { appendLine("当前安装的车联组件版本 · $it") }
        appendLine()
        appendLine(logLabel)
        append(logForSharing(log.trimEnd()).ifBlank { "暂无日志" })
        appendLine()
    }
