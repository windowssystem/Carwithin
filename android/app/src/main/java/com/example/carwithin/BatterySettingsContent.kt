package com.example.carwithin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.Locale

internal data class RememberedBattery(val id: String, val name: String, val protocol: String?)

private val batteryBlue = Color(0xFF317BE6)
private val batteryGreen = Color(0xFF367E49)
private val batteryRed = Color(0xFFBA3650)
private val batteryIndigo = Color(0xFF584CE2)

@Composable
internal fun BatteryOverview(service: ProjectionService, toggle: (Boolean) -> Unit, device: () -> Unit,
                             support: () -> Unit, card: () -> Unit, records: () -> Unit, details: () -> Unit) {
    val enabled by service.batteryEnabled.collectAsState()
    val saved by service.rememberedBattery.collectAsState()
    val connection by service.bms.state.collectAsState()
    val broadcast by service.xiaoha.state.collectAsState()
    val frame by service.batteryCard.frame.collectAsState()
    val config by service.batteryCard.config.collectAsState()
    Group("电池与保护板") {
        BatterySwitch("读取 BMS 数据", enabled, toggle)
        BatteryDivider()
        BatteryNote(batteryConnectionStatus(enabled, saved, connection, broadcast, frame.reading))
        BatteryDivider()
        Setting(Icons.Outlined.Search, batteryBlue, "连接设备", saved?.name ?: "未选择", onClick = device)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Group("实时电池") { BatteryMetrics(frame.reading.takeIf { enabled }) }
        BatteryNote("仅显示近期有效数据。数据过期后显示 --。")
    }
    Group("显示与记录") {
        val protocol = saved?.protocol?.let { key -> ReadOnlyBms.entries.firstOrNull { it.name == key }?.title }
        Setting(Icons.Outlined.Info, batteryBlue, "板型与支持范围",
            protocol ?: if (saved != null) "小哈广播电量" else "未选择", onClick = support)
        Rule()
        Setting(Icons.Outlined.Settings, batteryBlue, "卡片显示",
            "${if (config.automatic) "自动推荐" else "${config.fields.size} 项"} · ${listOf("小", "中", "大")[config.size]}号", onClick = card)
        Rule()
        Setting(Icons.Outlined.DateRange, batteryGreen, "本次统计与记录", onClick = records)
        Rule()
        Setting(Icons.Outlined.Info, batteryIndigo, "电池详情", onClick = details)
    }
}

@Composable
internal fun BatteryConnectionSettings(service: ProjectionService, find: () -> Unit) {
    val enabled by service.batteryEnabled.collectAsState()
    val saved by service.rememberedBattery.collectAsState()
    val connection by service.bms.state.collectAsState()
    val broadcast by service.xiaoha.state.collectAsState()
    val frame by service.batteryCard.frame.collectAsState()
    Group("当前设备") {
        BatteryValue("已记住的设备", saved?.name ?: "未选择")
        BatteryDivider()
        BatteryNote(batteryConnectionStatus(enabled, saved, connection, broadcast, frame.reading))
    }
    Group {
        Setting(Icons.Outlined.Search, batteryBlue,
            when {
                !enabled -> "开启读取并查找设备"
                connection.scanning -> "停止搜索"
                else -> "查找设备"
            }, chevron = false, onClick = find)
        if (enabled && connection.connected != null) {
            Rule()
            Setting(Icons.Outlined.Close, batteryRed, "断开连接", chevron = false) {
                service.bms.disconnect()
            }
        }
    }
    if (!enabled) {
        BatteryNote("开启读取后搜索并选择自己的保护板或电量计。")
        return
    }

    connection.trial?.let { kind ->
        Group("核对只读数据") {
            BatteryValue(kind.title, connection.reading?.summary() ?: "等待有效实时数据")
            BatteryNote("请与原厂应用核对电量、电压和电流。确认前不会覆盖已保存的设备。")
            Setting(Icons.Outlined.CheckCircle, batteryGreen, "读数正确，保存设备",
                enabled = connection.reading != null, onClick = service::confirmTrialBoard)
        }
    }
    var shared by remember { mutableStateOf<BmsDevice?>(null) }
    shared?.let { item ->
        AlertDialog(onDismissRequest = { shared = null }, title = { Text(item.label) },
            text = { Text("嘉佰达与天邦达使用相同的蓝牙服务。请按实际板型选择只读协议，并与原厂应用核对读数。") },
            confirmButton = {
                TextButton(onClick = { shared = null; service.rememberBattery(item.copy(protocol = ReadOnlyBms.JBD)) }) {
                    Text("嘉佰达")
                }
            }, dismissButton = {
                TextButton(onClick = { shared = null; service.rememberBattery(item.copy(protocol = ReadOnlyBms.TIANPOWER)) }) {
                    Text("天邦达（实验）")
                }
            })
    }
    fun select(device: BmsDevice) {
        if (device.sharedService) shared = device else service.rememberBattery(device)
    }
    val boards = connection.devices.filterNot { it.protocol.isMeter }
    if (boards.isNotEmpty() || broadcast.readings.isNotEmpty()) Group("保护板") {
        boards.forEachIndexed { index, item ->
            if (index > 0) Rule()
            Setting(Icons.Outlined.CheckCircle, batteryIndigo, item.label,
                if (item.sharedService) "选择嘉佰达或天邦达" else item.protocol.title,
                onClick = { select(item) })
        }
        broadcast.readings.forEachIndexed { index, item ->
            if (boards.isNotEmpty() || index > 0) Rule()
            Setting(Icons.Outlined.CheckCircle, batteryIndigo, item.identity, "小哈 · ${item.percent}%",
                onClick = { service.rememberXiaoha(item.identity) })
        }
    }
    val meters = connection.devices.filter { it.protocol.isMeter }
    if (meters.isNotEmpty()) Group("电量计") {
        meters.forEachIndexed { index, item ->
            if (index > 0) Rule()
            Setting(Icons.Outlined.CheckCircle, batteryIndigo, item.label, item.protocol.title,
                onClick = { select(item) })
        }
    }
    if (boards.isEmpty() && meters.isEmpty() && broadcast.readings.isEmpty() && connection.scanning)
        BatteryNote("正在搜索附近的保护板和电量计…")
    BatteryConnectionCredentials(service, (boards + meters).map { it.protocol.name }.toSet() + setOfNotNull(saved?.protocol))
}

@Composable
private fun BatteryConnectionCredentials(service: ProjectionService, available: Set<String>) {
    if (ReadOnlyBms.LANBAO.name !in available && ReadOnlyBms.JBD.name !in available) return
    var code by remember(service) { mutableStateOf(service.bms.lanbaoCode) }
    var password by remember(service) { mutableStateOf(service.bms.jbdPassword) }
    var mac by remember(service) { mutableStateOf(service.bms.jbdMac) }
    Group("设备凭据") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (ReadOnlyBms.LANBAO.name in available) OutlinedTextField(code, { input ->
                code = input.filter { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }.take(12)
                service.bms.lanbaoCode = code
            }, Modifier.fillMaxWidth(), label = { Text("蓝宝匹配码") }, singleLine = true,
                supportingText = { Text("6 位数字或 12 位十六进制字符。") })
            if (ReadOnlyBms.JBD.name in available) {
                OutlinedTextField(password, { input ->
                    password = input.filter { it in ' '..'~' }.take(6)
                    service.bms.jbdPassword = password
                }, Modifier.fillMaxWidth(), label = { Text("嘉佰达设备密码") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                if (password.length == 6) OutlinedTextField(mac, { input ->
                    mac = input.filter { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' || it == ':' }.take(17)
                    service.bms.jbdMac = mac
                }, Modifier.fillMaxWidth(), label = { Text("旧模块 MAC") }, singleLine = true,
                    supportingText = { Text("旧模块可填写真实 MAC，修改后重新连接。") })
            }
        }
    }
}

@Composable
internal fun BatterySupportSettings(service: ProjectionService) {
    val saved by service.rememberedBattery.collectAsState()
    val enabled by service.batteryEnabled.collectAsState()
    Group("当前设备") {
        BatteryValue("设备", saved?.name ?: "未选择")
        BatteryDivider()
        BatteryValue("协议型号", saved?.protocol?.let { key -> ReadOnlyBms.entries.firstOrNull { it.name == key }?.title }
            ?: if (saved != null) "小哈 · BLE 广播" else "--")
        BatteryDivider()
        BatteryNote(if (enabled) "只读连接" else "BMS 读取已关闭")
    }
    Group("保护板") {
        BatterySupportLine("蚂蚁保护板", "ANT 实时数据与保护、告警状态。")
        BatteryDivider()
        BatterySupportLine("极空保护板", "JK02 24S / 32S；JK04 提供单体与总压。")
        BatteryDivider()
        BatterySupportLine("彦阳保护板", "B 代及旧 A 布局。旧 A 缺少已确认的电流方向与电量。")
        BatteryDivider()
        BatterySupportLine("嘉佰达保护板", "经典 DD 只读。旧模块可填写设备原有密码与真实 MAC。")
        BatteryDivider()
        BatterySupportLine("达锂 / 百衡（实验）", "只读轮询 D2、81、A5，确认有效协议后固定使用。")
        BatteryDivider()
        BatterySupportLine("天邦达（实验）", "读取实时状态与容量。与嘉佰达共用 FF00，请按实际板型选择。")
        BatteryDivider()
        BatterySupportLine("小哈锂电", "读取 BLE 广播电量。")
    }
    Group("电量计") {
        BatterySupportLine("蓝宝电量计", "FA50 双表协议，支持自定义匹配码。")
        BatteryDivider()
        BatterySupportLine("陆行电量计", "EM2APP / EM02，剩余容量由电量与额定容量计算。")
        BatteryDivider()
        BatterySupportLine("电岭电量计", "DL FC17 加密会话，只读遥测数据。")
    }
}

@Composable
internal fun BatteryDetailSettings(service: ProjectionService) {
    val frame by service.batteryCard.frame.collectAsState()
    Group("实时电池") { BatteryMetrics(frame.reading) }
    val reading = frame.reading
    if (reading == null) {
        BatteryNote("暂无实时读数")
        return
    }
    if (reading.hasAlarm || reading.details.isNotEmpty()) Group("设备详情") {
        if (reading.hasAlarm) Text("电池告警", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        reading.details.entries.forEachIndexed { index, (key, value) ->
            if (index > 0) BatteryDivider()
            BatteryValue(key, value)
        }
    }
    if (reading.cells.isNotEmpty()) Group("单体电压") {
        reading.cells.forEachIndexed { index, voltage ->
            if (index > 0) BatteryDivider()
            BatteryValue("单体 ${index + 1}", voltage?.let { String.format(Locale.ROOT, "%.3f V", it) } ?: "--")
        }
    }
}

@Composable
private fun BatteryMetrics(reading: BmsReading?) {
    val fields = listOf(BatteryField.CHARGE, BatteryField.VOLTAGE, BatteryField.CURRENT, BatteryField.POWER,
        BatteryField.CAPACITY, BatteryField.REMAINING, BatteryField.TEMPERATURE, BatteryField.DELTA)
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        fields.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { field ->
                    val value = reading?.takeIf { field.available(it) }?.let(field::value)
                    Column(Modifier.weight(1f).heightIn(min = 58.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(13.dp)).padding(11.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(field.title, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value ?: "--", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            color = if (value == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

private fun batteryConnectionStatus(enabled: Boolean, saved: RememberedBattery?, gatt: BmsState,
                                    broadcast: XiaohaState, reading: BmsReading?): String = when {
    !enabled -> "BMS 读取已关闭"
    reading != null -> "正在读取 BMS 数据"
    gatt.status.isNotBlank() -> gatt.status
    saved?.protocol == null && broadcast.message.isNotBlank() -> broadcast.message
    saved == null -> "等待选择设备"
    else -> "等待设备连接"
}

@Composable
private fun BatterySwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, onChange)
    }
}

@Composable
internal fun BatteryDivider() = HorizontalDivider(Modifier.padding(horizontal = 18.dp),
    color = MaterialTheme.colorScheme.outlineVariant)

@Composable
internal fun BatteryNote(text: String) {
    Text(text, Modifier.padding(horizontal = 18.dp, vertical = 10.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BatteryValue(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun BatterySupportLine(title: String, subtitle: String) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
