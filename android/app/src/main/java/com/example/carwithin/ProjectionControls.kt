package com.example.carwithin

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
private fun ProjectionDialog(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 440.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    TextButton(onClick = dismiss) { Text("关闭") }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)
            }
        }
    }
}

@Composable
internal fun BrowserResolutionRow(service: ProjectionService, state: ProjectionState, host: LocalCarLifeHost?) {
    var open by rememberSaveable { mutableStateOf(false) }
    val actualHost = if (state.carLifeRunning) state.diagnostics.host else host
    val plan = state.browserPlan(actualHost)
    val editable = !state.carLifeRunning || state.pictureReady
    val label = if (state.browserPreset == BrowserPreset.AUTO) "自动" else state.browserPreset.label
    Setting(ImageVector.vectorResource(R.drawable.ic_output_screen), Color(0xFF167A7D), "分辨率", "$label · ${plan.dimensions}",
        enabled = editable, selector = true) { open = true }
    if (open && editable) BrowserResolutionDialog(service, state, actualHost) { open = false }
}

@Composable
internal fun BrowserResolutionDialog(
    service: ProjectionService, state: ProjectionState, host: LocalCarLifeHost?, dismiss: () -> Unit,
) {
    var selected by rememberSaveable(state.browserPreset) { mutableStateOf(state.browserPreset) }
    val target = state.browserPlan(host, selected)
    val live = state.carLifeRunning
    val applyNow = state.canSwitchBrowserNow(target)
    val colors = MaterialTheme.colorScheme
    ProjectionDialog("浏览器分辨率", dismiss) {
        BrowserPreset.entries.forEach { choice ->
            val active = choice == selected
            Row(Modifier.fillMaxWidth().background(if (active) colors.primaryContainer else colors.surface, RoundedCornerShape(13.dp))
                .clickable { selected = choice }.heightIn(min = 50.dp).padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(choice.label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Text(when (choice) {
                    BrowserPreset.AUTO -> "自动适配"
                    BrowserPreset.QHD -> "2560×1440 · 实验"
                    else -> choice.size!!.dimensions
                }, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (active) Icon(Icons.Outlined.Check, "已选", Modifier.size(20.dp), tint = colors.primary)
                else Spacer(Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(when (selected) {
            BrowserPreset.AUTO -> "首次以 720P 启动，之后记住接收窗口的尺寸。车联组件可能需要重连才能调整。"
            BrowserPreset.QHD -> "2K 会增加发热和带宽占用。车联组件可能降低分辨率，未出画时会尝试恢复。"
            else -> "固定请求此尺寸，浏览器窗口变化时仅缩放显示。实际尺寸由车联组件决定。"
        }, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (live) DetailLine("当前画面", (state.width to state.height).dimensions)
        DetailLine("下次请求", target.dimensions)
        if (applyNow) {
            Text(if (host == LocalCarLifeHost.VIVO_JOVI) "重连后请在 Jovi InCar 点「开始连接」。"
                else "重连会短暂中断画面。", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Button(onClick = { service.selectBrowserPreset(selected, true); dismiss() },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("保存并立即重连") }
        }
        val save = { service.selectBrowserPreset(selected, false); dismiss() }
        if (applyNow) TextButton(onClick = save, modifier = Modifier.fillMaxWidth()) { Text("仅保存，下次启动使用") }
        else Button(onClick = save, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(if (live && target != state.requestedBrowserSize && target != (state.width to state.height)) "保存，下次启动使用" else "保存")
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun DetailSection(title: String) {
    Text(title, Modifier.padding(top = 12.dp, bottom = 5.dp), fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun ConnectionSummary(state: ProjectionState, open: () -> Unit) {
    val sending = if (state.model.isInstrument) state.connected && state.outputRunning &&
        !state.honorStalled && !state.honorRetrying && state.diagnostics.submitted && state.outputFailure == null
        else state.browserVideo != null
    val colors = MaterialTheme.colorScheme
    Group {
        Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(9.dp).background(if (sending) Color(0xFF26A37A) else Color(0xFFE19B2D), CircleShape))
            Column(Modifier.weight(1f)) {
                Text(state.receiverStatus, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(state.imported?.name ?: state.model.title, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Text("连接详情", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(16.dp), tint = colors.primary)
        }
    }
}

@Composable
internal fun ConnectionDetails(
    state: ProjectionState, dismiss: () -> Unit, diagnostics: () -> Unit,
    openHost: (() -> Unit)?, backgroundHelp: () -> Unit,
) {
    val d = state.diagnostics
    ProjectionDialog("连接详情", dismiss) {
        DetailSection("手机画面")
        DetailLine("车联组件", d.host?.title ?: "未指定")
        DetailLine("视频输入", when {
            state.testPattern && !state.carLifeRunning -> "动态测试图"
            !state.carLifeRunning -> "未启动"
            !state.pictureReady -> "等待首帧"
            else -> "已收到画面"
        })
        if (state.carLifeRunning) {
            state.requestedBrowserSize?.let { DetailLine("请求尺寸", it.dimensions) }
            if (state.pictureReady) {
                DetailLine("实际尺寸", (state.width to state.height).dimensions)
                state.receiveFps?.let { DetailLine("接收 / 预览", "$it / ${state.previewFps ?: "—"} FPS") }
            } else Text(state.source, style = MaterialTheme.typography.bodySmall)
        }
        if (d.host == LocalCarLifeHost.HONOR && state.carLifeRunning && state.pictureReady) {
            Text("如果预览一直停在荣耀车联标志，请先停止 CarLife，确认蓝牙已连接，再重新启动投屏。在荣耀车联选择「无线 WLAN 连接」，按提示点「开始连接」。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (openHost != null) TextButton(onClick = openHost) { Text("重新打开车联组件") }
        DetailSection(if (state.model.isInstrument) "车辆仪表" else "浏览器接收")
        DetailLine("当前状态", state.receiverStatus)
        if (state.model.isInstrument) {
            DetailLine("投屏目标", state.imported?.name ?: state.model.title)
            DetailLine("仪表网络", if (state.connected || state.connecting) state.connection else "未连接")
            if (state.connected && !state.outputRunning && state.carLifeRunning) {
                Text(state.output, style = MaterialTheme.typography.bodySmall)
            }
            if (state.outputRunning) {
                DetailLine("仪表回应", if (d.replied) "已收到" else if (d.negotiated) "握手完成" else "未记录")
                DetailLine("视频进度", if (d.submitted) "已提交画面" else d.stage(state))
                if (d.submitted) Text("请在仪表上确认画面是否正常。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.outputFailure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } else {
            DetailLine("访问服务", if (state.browserUrl != null) "HTTP · 已开启" else "未就绪")
            state.browserVideo?.let { DetailLine("最近发送", it) }
            state.browserViewport?.let { DetailLine("最近上报窗口", it.dimensions) }
            Text(when {
                state.browserUrl == null -> "请检查手机热点或 Wi-Fi 连接。"
                state.browserVideo == null -> "在同一网络的设备上打开首页地址。"
                state.browserVideo == "MJPEG" -> "兼容通道的画面最长边为 960 像素，可能低于手机画面尺寸。"
                else -> "已向接收端发送视频，请在浏览器中确认画面。"
            }, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DetailSection("声音")
        DetailLine("输出设置", if (!state.model.isInstrument && state.browserSound) "Wi-Fi 伴音" else "手机或蓝牙")
        DetailLine("蓝牙媒体", d.bluetoothMedia.label)
        if (d.media != "未收到数据") DetailLine("媒体", d.media)
        if (d.navigation != "未收到数据") DetailLine("导航", d.navigation)
        TextButton(onClick = backgroundHelp, modifier = Modifier.fillMaxWidth()) { Text("后台与锁屏设置") }
        FilledTonalButton(onClick = diagnostics, modifier = Modifier.fillMaxWidth()) { Text("反馈与诊断") }
    }
}
