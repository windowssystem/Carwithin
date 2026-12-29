package com.example.carwithin

import android.app.Activity
import android.content.Intent
import android.net.MacAddress
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject

internal data class PanelAp(val ssid: String, val bssid: String)

internal fun validWpa2(value: String) = value.length in 8..63 && value.all { it in ' '..'~' }

internal fun validPasswordPrefill(value: String) = value.length in 1..63 && value.all { it in ' '..'~' }

internal class WifiOption(val label: String, val password: String, val ssid: String?, val bssid: String?) {
    fun matches(ap: PanelAp) = (ssid == null || ssid == ap.ssid) &&
        (bssid == null || bssid.equals(ap.bssid, true))
}

internal class ProfileWifi(json: JSONObject) {
    private fun JSONObject.text(key: String, limit: Int): String {
        val s = get(key) as String
        require(s.isNotBlank() && s.toByteArray().size <= limit && s.none { it.isISOControl() })
        return s
    }

    val prefix = json.text("ssidPrefix", 32)
    val qr = if (json.has("qr")) json.get("qr") as Boolean else false
    val passwordHint = if (json.has("passwordHint")) json.text("passwordHint", 120) else null
    val defaultPassword = if (json.has("defaultPassword")) (json.get("defaultPassword") as String).also { require(validPasswordPrefill(it)) } else null
    val defaultPasswords: List<String>
    val autoFillPassword = if (json.has("autoFillPassword")) json.get("autoFillPassword") as Boolean else false
    val presetPasswords: List<String>
    private val options: List<WifiOption>

    init {
        require(json.get("version") == 1 && json.keys().asSequence().all {
            it in setOf("version", "ssidPrefix", "qr", "passwordHint", "defaultPassword", "defaultPasswords", "autoFillPassword", "configurations")
        })
        val passArray = if (json.has("defaultPasswords")) json.getJSONArray("defaultPasswords") else null
        val passCount = passArray?.length() ?: 0
        require(passCount in 0..6)
        defaultPasswords = (0 until passCount).map { i ->
            val p = requireNotNull(passArray).get(i) as String
            require(validPasswordPrefill(p))
            p
        }
        require(defaultPasswords.distinct().size == defaultPasswords.size)
        presetPasswords = (listOfNotNull(defaultPassword) + defaultPasswords).distinct()
        require(!autoFillPassword || presetPasswords.isNotEmpty())
        val items = if (json.has("configurations")) json.getJSONArray("configurations") else null
        val count = items?.length() ?: 0
        require(count in 0..4)
        options = (0 until count).map { i ->
            val item = requireNotNull(items).getJSONObject(i)
            require(item.keys().asSequence().all { it in setOf("label","password","ssid","bssid") })
            val ssid = if (item.has("ssid")) item.text("ssid",32).also { require(it.startsWith(prefix)) } else null
            val mac = if (item.has("bssid")) Target(prefix,item.text("bssid",17)).mac() else null
            val pass = item.get("password") as String
            require(validWpa2(pass))
            WifiOption(item.text("label",60), pass, ssid, mac)
        }
        require(options.distinctBy { it.label }.size == options.size)
    }

    fun matchesPrefix(ap: PanelAp): Boolean =
        ap.ssid.startsWith(prefix) && runCatching { Target(ap.ssid, ap.bssid) }.isSuccess

    fun matchesHotspot(ssid: String?, bssid: String?): Boolean =
        ssid != null && bssid != null && ssid.startsWith(prefix) &&
            runCatching { Target(ssid, bssid) }.isSuccess &&
            (options.isEmpty() || options.any { it.matches(PanelAp(ssid, bssid)) })

    fun choices(ap: PanelAp): List<WifiOption> {
        if (!matchesPrefix(ap)) return emptyList()
        return options.filter { it.matches(ap) }
    }
}

// Only hand an explicitly selected configuration to Android. Saving does not prove association.
@Composable
internal fun SavePanelNetwork(
    ssid: String,
    bssid: String?,
    password: String,
    label: String,
    prominent: Boolean = false,
    onSaved: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var note by remember(ssid, bssid, label) { mutableStateOf("") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val code = if (Build.VERSION.SDK_INT >= 30)
            result.data?.getIntegerArrayListExtra(Settings.EXTRA_WIFI_NETWORK_RESULT_LIST)?.singleOrNull() else null
        note = when {
            result.resultCode != Activity.RESULT_OK -> "已取消或系统未接受，请在系统 Wi-Fi 中连接。"
            Build.VERSION.SDK_INT >= 30 && code == Settings.ADD_WIFI_RESULT_SUCCESS -> {
                onSaved?.invoke()
                "已保存到系统 Wi-Fi。确认系统连上该热点后，返回点击「使用当前热点」。"
            }
            Build.VERSION.SDK_INT >= 30 && code == Settings.ADD_WIFI_RESULT_ALREADY_EXISTS -> {
                onSaved?.invoke()
                "系统已保存过此网络，请在系统 Wi-Fi 中确认连接后返回点击「使用当前热点」。"
            }
            else -> "请在系统 Wi-Fi 中检查连接。"
        }
    }
    if (Build.VERSION.SDK_INT >= 30) {
        val trigger: () -> Unit = {
            runCatching {
                val config = WifiNetworkSuggestion.Builder().setSsid(ssid).setWpa2Passphrase(password)
                if (bssid != null) config.setBssid(MacAddress.fromString(bssid))
                save.launch(Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
                    .putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(config.build())))
            }.onFailure { note = "此系统不支持添加，请打开 Wi-Fi 设置。" }
        }
        if (prominent) {
            Button(
                onClick = trigger,
                enabled = validWpa2(password),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(label) }
        } else if (validWpa2(password)) {
            TextButton(trigger) { Text(label) }
        }
        if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
    }
}
