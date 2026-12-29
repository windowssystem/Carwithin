package com.example.carwithin

import android.graphics.Paint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun BatteryOverlay(frame: BatteryCardFrame, modifier: Modifier = Modifier) {
    if (!frame.visible) return
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    Canvas(modifier.semantics {
        contentDescription = frame.reading?.let { reading ->
            frame.name + " " + frame.config.fieldsFor(reading).joinToString("，") { "${it.title} ${it.value(reading)}" }
        } ?: frame.statusLabel
    }) {
        drawIntoCanvas { drawBatteryCard(it.nativeCanvas, paint, frame, 0f, 0f, size.width, size.height) }
    }
}

@Composable
internal fun BatteryCardSettings(config: BatteryCardConfig, live: BmsReading?, profile: StreamProfile?,
                                 onFields: () -> Unit, update: (BatteryCardConfig) -> Unit) {
    Group("布局") {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("显示电池卡片", Modifier.weight(1f))
            Switch(config.enabled, { update(config.copy(enabled = it)) })
        }
        BatteryDivider()
        CardOption("卡片样式", listOf("经典两行", "大字卡片", "竖版"), if (config.vertical) 2 else if (config.prominent) 1 else 0) {
            update(config.copy(prominent = it == 1, vertical = it == 2))
        }
        BatteryDivider()
        androidx.compose.material3.TextButton(onClick = {
            update(config.copy(vertical = true, prominent = false, size = 1, position = 1, anchorX = null, anchorY = null))
        }) {
            Text("使用九号右下角布局")
        }
        BatteryDivider()
        CardOption("卡片大小", listOf("小", "中", "大"), config.size) { update(config.copy(size = it)) }
        BatteryDivider()
        CardOption("无实时数据时", listOf("紧凑提示", "隐藏卡片", "连接状态"), config.loss) { update(config.copy(loss = it)) }
        BatteryDivider()
        CardOption("吸附到角落", listOf("右上角", "右下角", "左上角", "左下角"),
            if (config.anchorX != null && config.anchorY != null) -1 else config.position,
            empty = "自定义") { update(config.copy(position = it, anchorX = null, anchorY = null)) }
        BatteryDivider()
        CardOption("背景", listOf("轻透", "标准", "不透明"), config.background) { update(config.copy(background = it)) }
        BatteryDivider()
        Setting(Icons.AutoMirrored.Outlined.List, MaterialTheme.colorScheme.primary, "字段顺序", onClick = onFields)
    }

    Group("布局预览") {
        BatteryNote(if (live == null) "示例数据 · 当前没有实时读数" else "实时读数")
        BatteryDivider()
        BatteryLayoutPreview(config, live, profile, update)
    }
    BatteryNote("拖动虚线框内的卡片调整位置，松手保存。示例数据仅用于预览。")

    Group("显示模式与场景") {
        CardOption("显示模式", listOf("自动推荐", "自定义"), if (config.automatic) 0 else 1) {
            update(config.copy(automatic = it == 0))
        }
        BatteryDivider()
        CardOption("应用场景", BatteryScene.entries.map { it.title }, -1) {
            update(config.copy(automatic = false, fields = BatteryScene.entries[it].fields, vertical = false, prominent = true))
        }
    }
}

@Composable
internal fun BatteryFieldSettings(config: BatteryCardConfig, update: (BatteryCardConfig) -> Unit) {
    val fields = config.fields
    Group("显示字段") {
        (fields + BatteryField.entries.filterNot(fields::contains)).forEachIndexed { row, field ->
            if (row > 0) BatteryDivider()
            val index = fields.indexOf(field)
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = index >= 0, enabled = index < 0 || fields.size > 1,
                    onCheckedChange = { checked ->
                        update(config.copy(automatic = false, fields = if (checked) fields + field else fields - field))
                    })
                Text(field.title, Modifier.weight(1f))
                if (index > 0) TextButton(onClick = {
                    val ordered = fields.toMutableList()
                    ordered.removeAt(index)
                    ordered.add(index - 1, field)
                    update(config.copy(automatic = false, fields = ordered))
                }) { Text("上移") }
            }
        }
    }
}

@Composable
private fun BatteryLayoutPreview(config: BatteryCardConfig, live: BmsReading?, profile: StreamProfile?,
                                 update: (BatteryCardConfig) -> Unit) {
    val latest by rememberUpdatedState(config)
    val save by rememberUpdatedState(update)
    var drag by remember { mutableStateOf<Offset?>(null) }
    val box = remember { android.graphics.RectF() }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val outline = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = android.graphics.Color.rgb(51, 132, 235)
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(7f, 5f), 0f)
        }
    }
    val aspect = profile?.let { (it.width().toFloat() / it.height()).coerceIn(0.65f, 3.2f) } ?: 1.78f
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.fillMaxWidth().padding(16.dp).aspectRatio(aspect)
        .clip(RoundedCornerShape(12.dp)).background(colors.surfaceVariant)
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (!box.contains(down.position.x, down.position.y)) return@awaitEachGesture
                val current = latest
                val margin = minOf(maxOf(6f, size.width * 0.007f), minOf(size.width, size.height) / 4f)
                val travelX = (size.width - 2 * margin - box.width()).coerceAtLeast(1f)
                val travelY = (size.height - 2 * margin - box.height()).coerceAtLeast(1f)
                var position = Offset(current.anchorX ?: if (current.position < 2) 1f else 0f,
                    current.anchorY ?: if (current.position % 2 == 0) 0f else 1f)
                fun move(movement: Offset) {
                    position = Offset((position.x + movement.x / travelX).coerceIn(0f, 1f),
                        (position.y + movement.y / travelY).coerceIn(0f, 1f))
                    drag = position
                }
                val start = awaitTouchSlopOrCancellation(down.id) { change, overSlop ->
                    change.consume()
                    move(overSlop)
                } ?: return@awaitEachGesture
                try {
                    if (drag(start.id) { change ->
                            move(change.position - change.previousPosition)
                            change.consume()
                        }) save(latest.copy(anchorX = position.x, anchorY = position.y))
                } finally {
                    drag = null
                }
            }
        }) {
        repeat(7) { index ->
            val x = index * size.width / 6
            drawLine(colors.outlineVariant, Offset(x - size.width * .06f, 0f),
                Offset(x + size.width * .08f, size.height), 4.dp.toPx())
        }
        repeat(5) { index ->
            val y = (index + .4f) * size.height / 5
            drawLine(colors.outlineVariant, Offset(0f, y), Offset(size.width, y + size.height * .06f), 4.dp.toPx())
        }
        val route = Path().apply {
            moveTo(size.width * .28f, size.height)
            lineTo(size.width * .40f, size.height * .55f)
            lineTo(size.width * .65f, size.height * .55f)
            lineTo(size.width * .71f, 0f)
        }
        drawPath(route, colors.primary.copy(alpha = .75f), style = Stroke(width = 4.dp.toPx()))
        val previewConfig = drag?.let { config.copy(anchorX = it.x, anchorY = it.y) } ?: config
        val example = live ?: BmsReading(78, 82.78, -12.3, 27.4, 35.0,
            cells = listOf(3.816, 3.810), temperature = 14.0, power = -1018)
        drawIntoCanvas {
            val bounds = drawBatteryCard(it.nativeCanvas, paint, BatteryCardFrame(previewConfig.copy(enabled = true),
                example, if (live == null) "蚂蚁" else "BMS"), 0f, 0f, size.width, size.height)
            if (bounds != null) {
                box.set(bounds)
                it.nativeCanvas.drawRoundRect(bounds, 5f, 5f, outline)
            } else box.setEmpty()
        }
    }
}


@Composable
private fun CardOption(title: String, values: List<String>, selected: Int, empty: String = "选择",
                       set: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.heightIn(min = 49.dp).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Box {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val color = MaterialTheme.colorScheme.onSurfaceVariant
                Text(values.getOrNull(selected) ?: empty, color = color)
                Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = color)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                values.forEachIndexed { i, value ->
                    DropdownMenuItem(text = { Text(if (i == selected) "$value ✓" else value) },
                        onClick = { open = false; set(i) })
                }
            }
        }
    }
}


@Composable
internal fun BatteryRideSettings(history: BatteryRideHistory, id: String?, device: String?, vehicle: String) {
    val current by history.active.collectAsState()
    val records by history.records.collectAsState()
    var selected by remember { mutableStateOf<Long?>(null) }
    var deleting by remember { mutableStateOf<Long?>(null) }
    var period by remember { mutableIntStateOf(0) }
    var status by remember { mutableIntStateOf(0) }
    var car by remember { mutableStateOf<String?>(null) }
    var battery by remember { mutableStateOf<String?>(null) }
    var export by remember { mutableStateOf<String?>(null) }
    var exportError by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val contents = export
        export = null
        if (uri != null && contents != null) scope.launch {
            exportError = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter(Charsets.UTF_8)
                        .use { it.write(contents) }
                }.isFailure
            }
        }
    }
    val all = listOfNotNull(current) + records.filterNot { it.start == current?.start }
    val cars = all.map { it.vehicle }.distinct().sorted()
    val batteries = all.distinctBy { it.batteryId ?: it.device }.sortedBy { it.device }
    val startOfPeriod = if (period == 0) Long.MIN_VALUE else java.time.LocalDate.now()
        .minusDays(listOf(0L, 0L, 6L, 29L)[period])
        .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    val displayed = all.filter { ride ->
        val active = ride.start == current?.start
        ride.start >= startOfPeriod && (car == null || ride.vehicle == car) &&
            (battery == null || (ride.batteryId ?: ride.device) == battery) && when (status) {
                1 -> ride.finished
                2 -> !ride.finished && !active
                3 -> active
                else -> true
            }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            if (current != null) history.stop()
            else if (id != null && device != null) history.start(id, device, vehicle)
        }, enabled = current != null || id != null, modifier = Modifier.fillMaxWidth()) {
            Text(if (current != null) "结束记录" else "开始记录")
        }
        if (id == null && current == null) Text("连接保护板或电量计后可记录。", style = MaterialTheme.typography.bodySmall)
        if (all.isNotEmpty()) {
            CardOption("车辆", listOf("全部车辆") + cars.map { it.ifBlank { "未命名" } },
                cars.indexOf(car) + 1) { car = cars.getOrNull(it - 1) }
            val batteryKeys = batteries.map { it.batteryId ?: it.device }
            CardOption("电池", listOf("全部电池") + batteries.map { it.device },
                batteryKeys.indexOf(battery) + 1) { battery = batteryKeys.getOrNull(it - 1) }
            CardOption("时间", listOf("全部时间", "今天", "最近 7 天", "最近 30 天"), period) { period = it }
            CardOption("记录状态", listOf("全部状态", "已结束", "已保存片段", "记录中"), status) { status = it }
            if (displayed.isEmpty()) Text("没有符合条件的记录")
        }
        displayed.forEach { ride ->
            val active = ride.start == current?.start
            val timestamp = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                .format(java.util.Date(ride.start))
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selected = if (selected == ride.start) null else ride.start },
                    modifier = Modifier.weight(1f)) {
                    Text("${ride.vehicle.ifBlank { ride.device }} · $timestamp")
                }
                Text(if (active) "记录中" else if (ride.finished) "已结束" else "已保存片段", style = MaterialTheme.typography.bodySmall)
            }
            if (active || ride.start == selected) {
                RideSummary(ride)
                if (ride.points.isNotEmpty()) TextButton(onClick = {
                    export = ride.voltageCsv()
                    saveCsv.launch("CarWithin-voltage-${ride.start}.csv")
                }) { Text("导出电压 CSV") }
                if (!active) TextButton(onClick = { deleting = ride.start }) { Text("删除记录") }
            }
        }
    }
    if (exportError) AlertDialog(onDismissRequest = { exportError = false }, title = { Text("CSV 保存失败") },
        confirmButton = { TextButton(onClick = { exportError = false }) { Text("确定") } })
    deleting?.let { key ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除这条骑行记录？") },
            confirmButton = { TextButton(onClick = { history.delete(key); deleting = null; selected = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}

@Composable
private fun RideSummary(ride: BatteryRide) {
    val minutes = ride.duration / 60000
    val seconds = ride.duration / 1000 % 60
    val coverage = if (ride.duration == 0L) 0 else (100 * ride.covered / ride.duration).coerceIn(0, 100)
    Text("${ride.device} · ${minutes}分${seconds}秒 · 数据覆盖 $coverage%")
    ride.firstCharge?.let { Text("电量  $it% → ${ride.charge}%") }
    val peaks = listOfNotNull(
        ride.peakAmps?.let { String.format(java.util.Locale.ROOT, "峰值 %.1f A", it) },
        ride.peakWatts?.let { String.format(java.util.Locale.ROOT, "%.0f W", it) },
        ride.maxTemperature?.let { String.format(java.util.Locale.ROOT, "最高 %.0f °C", it) },
        ride.maxDelta?.let { String.format(java.util.Locale.ROOT, "最大压差 %.0f mV", it * 1000) },
    )
    if (peaks.isNotEmpty()) Text(peaks.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    val low = ride.low ?: return
    val high = ride.high ?: return
    Text(String.format(java.util.Locale.ROOT, "总压  %.2f–%.2f V", low, high))
    if (ride.points.isEmpty()) return
    val line = MaterialTheme.colorScheme.primary
    val background = MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(112.dp).background(background).padding(8.dp)) {
        val start = ride.points.first().second
        val span = (ride.points.last().second - start).coerceAtLeast(1)
        val range = (high - low).coerceAtLeast(0.25)
        fun coordinate(point: BatteryVoltage, voltage: Double) = androidx.compose.ui.geometry.Offset(
            if (ride.points.size == 1) size.width / 2 else (point.second - start) * size.width / span,
            (0.5f + ((low + high) / 2 - voltage).toFloat() / range.toFloat()) * size.height)
        var previous: androidx.compose.ui.geometry.Offset? = null
        ride.points.forEach { point ->
            val next = coordinate(point, point.latest)
            drawLine(line.copy(alpha = 0.4f), coordinate(point, point.low), coordinate(point, point.high), 3.dp.toPx())
            if (!point.gap) previous?.let { drawLine(line, it, next, 1.5.dp.toPx()) }
            drawCircle(line, 1.6.dp.toPx(), next)
            previous = next
        }
    }
}

