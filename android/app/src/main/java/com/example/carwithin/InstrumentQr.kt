package com.example.carwithin

import java.net.URLDecoder
import java.util.Locale

// Pairing formats documented in PR #92 (EasyConn and MotoFun) and PR #97 (EYLink).
internal class InstrumentQr(
    val ssid: String,
    val password: String,
    val mac: String?,
) {
    companion object {
        private val bareMac = Regex("[0-9a-fA-F]{12}")
        private val separatedMac = Regex("[0-9a-fA-F]{2}([:-])(?:[0-9a-fA-F]{2}\\1){4}[0-9a-fA-F]{2}")
        private val wifiField = Regex("""(?:\\.|[^;\\])+""")

        fun parse(text: String): InstrumentQr {
            require(text.isNotBlank() && text.length <= 8192) { "请输入有效的仪表二维码内容" }
            val input = text.trim()
            return if (input.startsWith("WIFI:", ignoreCase = true)) {
                val fields = mutableMapOf<String, String>()
                wifiField.findAll(input.substring(5)).forEach { match ->
                    val field = match.value
                    val name = field.substringBefore(':').uppercase(Locale.ROOT)
                    val value = field.substringAfter(':', "")
                    if (name in listOf("S", "P")) {
                        val unescaped = value.replace(Regex("""\\([\\;,:"])"""), "$1")
                        putField(fields, name, unescaped)
                    }
                }
                build(fields["S"], fields["P"], null)
            } else {
                val query = input.substringAfter('?', input)
                val motoFun = query.substringBefore('&')
                if (motoFun.startsWith("Wifi=", ignoreCase = true) && '#' in motoFun) {
                    val ssid = motoFun.substringAfter('=').substringBefore('#').decode()
                    val secret = motoFun.substringAfter('#')
                    // SYM appends a BSSID. Keep literal or encoded '#' in the password.
                    val suffix = secret.substringAfterLast('#', "").decode()
                    if (ssid.startsWith("SmartWF-", ignoreCase = true) &&
                        (bareMac.matches(suffix) || separatedMac.matches(suffix))) {
                        build(ssid, secret.substringBeforeLast('#').decode(), suffix)
                    } else build(ssid, secret.decode(), null)
                } else {
                    val fields = mutableMapOf<String, String>()
                    query.substringBefore('#').split('&').forEach { field ->
                        val name = field.substringBefore('=').lowercase(Locale.ROOT)
                        if (name in listOf("ssid", "pwd", "password", "pass", "mac", "bm") && '=' in field) {
                            putField(fields, name, field.substringAfter('=').decode())
                        }
                    }
                    build(fields["ssid"], fields["pwd"] ?: fields["password"] ?: fields["pass"],
                        fields["mac"] ?: fields["bm"])
                }
            }
        }

        private fun putField(fields: MutableMap<String, String>, name: String, value: String) {
            require(fields.put(name, value) == null) { "二维码包含重复的连接字段" }
        }

        private fun String.decode(): String = try {
            URLDecoder.decode(replace("+", "%2B"), "UTF-8")
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("二维码的连接字段编码有误")
        }

        private fun build(ssid: String?, password: String?, mac: String?): InstrumentQr {
            require(!ssid.isNullOrBlank() && ssid.toByteArray().size <= 32 && ssid.none { it.isISOControl() }) {
                "二维码缺少有效的 Wi-Fi 名称"
            }
            val secret = password.orEmpty()
            require(secret.none { it.isISOControl() }) { "二维码的 Wi-Fi 密码包含无效字符" }
            val address = mac?.trim()?.takeIf { bareMac.matches(it) || separatedMac.matches(it) }
                ?.filter { it != ':' && it != '-' }
                ?.lowercase(Locale.ROOT)?.chunked(2)?.joinToString(":")
            return InstrumentQr(ssid, secret, address)
        }
    }
}
