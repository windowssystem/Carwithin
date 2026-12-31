package com.example.carwithin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val Target.label get() = name() + " · 尾号 " + mac().takeLast(5)

@Composable
internal fun HomeInstrument(
    service: ProjectionService, state: ProjectionState, canScan: Boolean, canReadAp: Boolean,
    scan: () -> Unit, showAll: () -> Unit, choosingPeer: (Boolean) -> Unit, allowAp: () -> Unit, wifi: () -> Unit, location: () -> Unit,
    start: () -> Unit, preview: () -> Unit, settings: () -> Unit, pairing: () -> Unit,
) {
    val model = state.model
    val vehicle by service.vehicleBle.state.collectAsState()
    if (state.wakingVehicle) {
        Text("正在唤醒车辆", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(if (state.connecting || state.connected) state.connection else vehicle.status)
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = { service.cancelWake() }) { Text("取消自动启动") }
        return
    }
    val paired = model.supportsVehicleBle && vehicle.saved != null
    var revision by remember(model) { mutableIntStateOf(0) }
    val saved = remember(model, revision, state.connected, vehicle.saved) { service.rememberedPeer(model)?.takeIf(model::acceptsPeer) }
    val history = remember(model, revision, state.connected) { service.rememberedPeers() }
    var managing by remember(model) { mutableStateOf(false) }
    if (managing) DisposableEffect(Unit) {
        choosingPeer(true)
        onDispose { choosingPeer(false) }
    }
    val existing = state.existingPeer
    val nearby = state.discoveredTargets().filter(model::acceptsPeer)
    val peers = if (existing == null) nearby else listOf(existing).filter(model::acceptsPeer)
    val known = exactPeer(saved, existing, nearby)
    val ap = state.hotspot?.takeIf { model.quickAddress(it) != null }
    val remembered = ap != null && service.rememberedAp(ap)
    val hiddenAp = model.quickAp && state.hotspot != null && state.hotspot.identity == null &&
        !state.hotspot.validatedInternet
    val issue = state.connection.takeIf { it.contains("失败") || it.contains("超时") || it.contains("未找到") ||
        it.contains("已变化") || it.contains("其他 P2P") || it.contains("不符") || it.contains("已断开") }
    val occupied = existing != null && peers.isEmpty()
    val pick = peers.singleOrNull()?.takeIf { saved == null || known != null }
    val target = known ?: pick
    val family = instrumentFamily(target?.name())
    val primaryAp = ap != null && (remembered || (target == null && peers.isEmpty() && saved == null))
    val title = when {
        state.connecting -> "正在连接仪表"
        state.connected -> "仪表网络已连接"
        paired -> "九号车辆 · " + vehicle.saved?.name.orEmpty()
        primaryAp -> if (remembered) "已连接我的仪表热点" else "确认仪表热点"
        existing != null && target == existing -> "手机已直连仪表"
        known != null -> "已发现我的仪表"
        target != null -> "发现" + (family?.label ?: "") + "仪表"
        occupied -> "已有其他直连设备"
        peers.isNotEmpty() -> "选择我的仪表"
        saved != null -> "我的仪表"
        state.scanning -> "正在查找附近仪表…"
        model.quickPeer && !canScan -> "允许查找附近仪表"
        model.quickAp -> "连接仪表热点"
        else -> "查找附近仪表"
    }
    val description = when {
        state.connected || state.connecting -> state.connection
        paired -> if (saved == null) "先唤醒车辆，再在连接设置中确认这辆车的仪表。" else "启动时通过蓝牙唤醒，并连接 " + saved.label
        primaryAp -> ap!!.label + if (remembered) "" else "\n请核对这是自己的仪表热点，勿使用家庭或办公网络。"
        target != null -> target.label + if (known == null) "\n请核对设备和所选车型，名称无法判断尺寸。" else ""
        occupied -> "请先核对当前直连设备，不会自动断开其他连接。"
        peers.isNotEmpty() -> "核对名称、地址尾号和已选车型。连接后将记住这台仪表。"
        saved != null -> saved.label + " · 上次使用"
        state.scanning -> "保持 Wi-Fi 开启，无需加入普通热点。"
        model.quickPeer && !canScan -> "允许附近设备或定位权限后，可直接查找已开启互联的仪表。"
        hiddenAp -> "手机已连接 Wi-Fi。若已连上仪表，可授权核对热点名称。切换网络可直接打开系统 Wi-Fi。"
        model.quickAp -> "在系统 Wi-Fi 中连接对应车型的仪表热点，返回后自动检查。"
        else -> "保持 Wi-Fi 开启，打开仪表互联或原厂导航后重试。"
    }
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    if (!state.connected && !state.connecting && !state.scanning) {
        (issue ?: state.scanNotice?.takeIf { peers.isEmpty() && !primaryAp && (!paired || !it.startsWith("附近未发现")) })?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    if (state.source.contains("首帧超时")) Text(state.source, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error)
    @Composable fun action(label: String, onClick: () -> Unit) {
        Button(onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(14.dp)) {
            Text(label, fontWeight = FontWeight.SemiBold)
        }
    }
    fun join(peer: Target) = if (canScan) service.connectAndLaunch(peer) else scan()
    when {
        state.connecting -> TextButton(onClick = service::disconnect) { Text("取消连接") }
        state.connected -> action("启动投屏", start)
        paired -> action("唤醒车辆并投屏", if (canScan) start else scan)
        primaryAp -> action(if (remembered) "启动投屏" else "使用当前热点并投屏") {
            if (service.selectHomeAp(ap!!)) start()
        }
        occupied -> action("检查当前连接", settings)
        target != null -> action(if (known != null) "启动投屏" else if (existing == target) "使用当前直连并投屏" else "连接并投屏") { join(target) }
        peers.isNotEmpty() -> peers.forEach { peer ->
            FilledTonalButton({ join(peer) }, Modifier.fillMaxWidth()) { Text("连接并投屏 · " + peer.label) }
        }
        saved != null -> action("重连并投屏") { join(saved) }
        state.scanning -> LinearProgressIndicator(Modifier.fillMaxWidth())
        model.quickPeer && !canScan -> action("授权并查找", scan)
        hiddenAp ->
            if (!canReadAp) action("允许读取热点名称", allowAp) else action("检查定位开关", location)
        model.quickAp -> action("打开 Wi-Fi 设置", wifi)
        else -> action("重新查找", scan)
    }
    if (!state.connected && !state.connecting && !paired) {
        if (!state.scanning && target == null && !primaryAp && peers.isEmpty()) {
            TextButton(showAll) { Text("找不到仪表？查看附近设备") }
        }
        if (ap != null && !primaryAp) {
            Text("请确认是自己的仪表热点 · " + ap.label, style = MaterialTheme.typography.bodySmall)
            FilledTonalButton({ if (service.selectHomeAp(ap)) start() }, Modifier.fillMaxWidth()) { Text("使用当前热点并投屏") }
        }
        if (primaryAp || known != null) peers.filter { primaryAp || it != known }.forEach { peer ->
            TextButton({ join(peer) }) { Text("改连直连仪表 · " + peer.label) }
        }
        if (model.quickPeer && !occupied && (state.scanning || model.quickAp || saved != null || peers.isNotEmpty())) {
            Row {
                if (state.scanning) TextButton({ service.cancelDiscovery() }) { Text("停止查找") }
                else TextButton(scan) { Text(if (existing == null) "查找直连仪表" else "重新检查直连") }
                if (history.isNotEmpty()) TextButton({ managing = true }) { Text("已记住的仪表") }
            }
        }
        if (model.quickAp && !primaryAp && (state.scanning || saved != null || target != null || hiddenAp)) TextButton(wifi) { Text("切换 Wi-Fi") }
    }
    if (!state.connecting) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(preview) { Text("仅在手机预览") }
        TextButton(settings) { Text("连接设置与测试") }
    }
    if (model.supportsVehicleBle && !state.connecting && (paired || !state.connected && peers.isEmpty() && !state.scanning)) {
        TextButton(pairing) { Text(if (paired) "管理九号车辆" else "需要唤醒？配对九号车辆") }
    }
    if (managing) AlertDialog(onDismissRequest = { managing = false }, title = { Text("已记住的仪表") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(model.title + " · 按完整名称和地址重连")
                history.forEach { peer ->
                    Row {
                        TextButton({ managing = false; join(peer) }, Modifier.weight(1f), enabled = existing == null || peer == existing) {
                            Text(peer.label)
                        }
                        TextButton({ service.forgetPeer(peer); revision++; if (history.size == 1) managing = false }) { Text("忘记") }
                    }
                }
            }
        }, confirmButton = { TextButton({ managing = false }) { Text("关闭") } })
}
