package com.example.carwithin

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

@Composable
internal fun FirstTargetDialog(finish: (Boolean) -> Unit) {
    AlertDialog(onDismissRequest = { finish(false) },
        title = { Text("想在哪里看画面？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("请停车后操作。首次投屏需要按提示安装或授权 CarLife 车联组件。")
                Button({ finish(true) }, Modifier.fillMaxWidth()) { Text("连接车辆仪表") }
                Text("打开仪表互联，选择车型和尺寸。不确定怎么连，可以查看附近设备。")
                OutlinedButton({ finish(false) }, Modifier.fillMaxWidth()) { Text("手机预览 / 浏览器投屏") }
                Text("无需车辆。接收设备和手机连到同一网络，在浏览器打开首页显示的地址。")
            }
        },
        confirmButton = { TextButton({ finish(false) }) { Text("稍后在首页选择") } })
}

@Composable
internal fun NearbyDevices(
    service: ProjectionService, state: ProjectionState, resumed: Boolean, selecting: Boolean,
    wifi: () -> Unit, dismiss: () -> Unit,
) {
    val context = LocalContext.current
    var station by remember { mutableStateOf(context.currentWifiSummary()) }
    val fine = Manifest.permission.ACCESS_FINE_LOCATION
    val direct = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else fine
    fun allowed(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    val model = if (selecting) InstrumentModel.BROWSER else state.model
    var request by remember { mutableIntStateOf(0) }
    var accessPending by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        accessPending = false
        request++
    }
    fun askFor(permissionName: String) {
        accessPending = true
        permission.launch(if (permissionName == fine) arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, fine)
            else arrayOf(permissionName))
    }
    var confirmAp by remember(model) { mutableStateOf<Hotspot?>(null) }
    var confirm by remember { mutableStateOf<Target?>(null) }
    val canScan = allowed(direct)
    val canRead = allowed(fine)
    val peers = if (canScan) listOfNotNull(state.existingPeer).ifEmpty {
        prioritizedPeers(model, state.discoveredTargets())
    } else emptyList()
    var expanded by remember(model, request) { mutableStateOf(false) }
    DisposableEffect(service) { onDispose { service.stopDiscovery() } }
    LaunchedEffect(state.connecting, state.connected, state.outputRunning) {
        if (state.connecting || state.connected || state.outputRunning) dismiss()
    }
    LaunchedEffect(request, resumed, accessPending) {
        if (!resumed || accessPending) return@LaunchedEffect
        if (canScan) service.discoverNearby(manual = true)
        while (true) {
            station = context.currentWifiSummary()
            if (!selecting && model.quickAp) service.refreshHotspot()
            delay(3000)
        }
    }
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("附近设备", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    TextButton(dismiss) { Text(if (selecting) "返回选车型" else "关闭") }
                }
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(model.discoveryHint())
                        if (state.existingPeer == null) Text("仪表有「安卓互联」选项时，请先选中再重新查找。切换后热点可能消失。",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    item {
                        Text("Wi-Fi 直连 · P2P", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        val info = when {
                            !canScan -> if (direct == fine) "此系统查找直连设备需要精确位置权限。" else "查找直连设备只需附近设备权限。"
                            state.scanning -> "正在查找直连设备…"
                            state.existingPeer != null -> "保留当前直连。要换车，请先断开原连接再查找。"
                            state.scanNotice?.contains("扫描失败") == true -> state.scanNotice
                            peers.isEmpty() -> "未发现直连设备，请检查仪表互联模式。"
                            else -> null
                        }
                        if (info != null) Text(info, style = MaterialTheme.typography.bodySmall)
                        if (!canScan) TextButton({ askFor(direct) }, enabled = !accessPending) {
                            Text("授权查找直连设备")
                        }
                    }
                    items(if (expanded) peers else peers.take(2)) { peer ->
                        val family = instrumentFamily(peer.name())
                        val selectable = !selecting && state.canManuallySelect(peer)
                        OutlinedCard({ if (selecting) dismiss() else confirm = peer },
                            enabled = selecting || selectable, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(if (state.existingPeer == peer) "已直连 · " + peer.name() else peer.name(),
                                    fontWeight = FontWeight.Medium)
                                Text(peer.mac(), style = MaterialTheme.typography.bodySmall)
                                Text(when {
                                    selecting -> (family?.let { "可能是${it.label} · " } ?: "未识别 · ") + "选择车型"
                                    !selectable -> "当前预设不可直连此设备"
                                    !model.matches(peer.name()) -> "名称未匹配，请核对地址后手动连接"
                                    else -> "核对后连接"
                                }, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (peers.size > 2) item {
                        TextButton({ expanded = !expanded }) {
                            Text(if (expanded) "收起其他直连设备" else "查看其余 ${peers.size - 2} 台直连设备")
                        }
                    }
                    item {
                        Text("Wi-Fi 热点 · AP", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        OutlinedCard(onClick = wifi, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(station.title, fontWeight = FontWeight.Medium)
                                Text(if (station.count > 0) "查看或切换系统 Wi-Fi" else "去系统连接 Wi-Fi",
                                    color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        val suggestions = remember(station.name) { station.name?.let(::suggestedApModels).orEmpty() }
                        Text(when {
                            selecting && suggestions.isNotEmpty() -> "名称可能匹配 " +
                                suggestions.take(2).joinToString("、") { it.title } + "，请返回核对车型。"
                            model.p2pOnly -> "当前预设使用直连，无需切换 Wi-Fi。"
                            station.count > 1 -> "请在系统中核对连接，应用不会自动选择网络。"
                            station.count == 1 && station.name == null -> "可直接在系统中连接。核对热点名称才需要精确位置权限和系统定位。"
                            selecting && station.count == 1 -> "已连接仪表热点？返回选择车型，无需重连。"
                            else -> "在系统中连接自己的仪表热点，返回后自动检查。"
                        }, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                        if (!model.p2pOnly && station.count == 1 && station.name == null && !canRead) {
                            TextButton({ askFor(fine) }, enabled = !accessPending) { Text("允许读取热点名称") }
                        }
                        val ap = state.hotspot
                        if (!selecting && ap != null && ap.ssid == station.name && station.count == 1 &&
                            model.quickAddress(ap) != null && !ap.validatedInternet && !state.wakingVehicle && !state.carLifeRunning) {
                            TextButton({ confirmAp = ap }) { Text("使用当前仪表热点") }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (canScan) TextButton({ request++ }, Modifier.fillMaxWidth(), enabled = !accessPending) {
                    Text(if (state.existingPeer != null) "重新检查当前连接" else "重新查找")
                }
            }
        }
    }
    confirmAp?.let { ap ->
        AlertDialog(onDismissRequest = { confirmAp = null }, title = { Text("确认这是仪表热点？") },
            text = { Text(model.title + "\n" + ap.label + "\n请核对是自己的仪表，勿选择家庭或办公网络。") },
            confirmButton = { TextButton({
                service.selectHomeAp(ap)
                dismiss()
            }, enabled = ap.sameNetwork(state.hotspot)) { Text("确认连接") } },
            dismissButton = { TextButton({ confirmAp = null }) { Text("取消") } })
    }
    confirm?.let { peer ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("确认是自己的仪表？") },
            text = { Text(model.title + "\n" + peer.name() + "\n" + peer.mac() +
                "\n请核对完整名称和地址。发现设备不代表支持此车型的投屏协议。") },
            confirmButton = { TextButton({
                service.connectConfirmedPeer(model, peer)
                dismiss()
            }, enabled = state.canManuallySelect(peer)) { Text("确认连接") } },
            dismissButton = { TextButton({ confirm = null }) { Text("取消") } })
    }
}
