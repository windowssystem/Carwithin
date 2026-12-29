package com.example.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal enum class BatteryField(val title: String) {
    CHARGE("电量"), VOLTAGE("总压"), TEMPERATURE("最高温度"), CURRENT("电流"), POWER("功率"),
    DELTA("单体压差"), BOTH("剩余 / 总容量"), CAPACITY("总容量"), REMAINING("剩余容量");

    fun value(r: BmsReading): String = when (this) {
        CHARGE -> r.percent?.let { "$it%" } ?: "--%"
        VOLTAGE -> number(r.volts, "%.2f", "V")
        TEMPERATURE -> number(r.temperature, "%.0f", "°C")
        CURRENT -> number(r.amps, "%+.1f", "A")
        POWER -> r.watts?.let { "${it}W" } ?: "--W"
        DELTA -> number(r.cellDelta?.times(1000), "%.0f", "mV")
        BOTH -> if (r.remaining != null && r.capacity != null)
            String.format(Locale.ROOT, "%.2f/%.1fAh", r.remaining, r.capacity) else "--/--Ah"
        CAPACITY -> number(r.capacity, "%.2f", "Ah")
        REMAINING -> number(r.remaining, "%.2f", "Ah")
    }

    private fun number(value: Double?, format: String, unit: String) =
        (value?.let { String.format(Locale.ROOT, format, it) } ?: "--") + unit

    fun available(r: BmsReading) = !value(r).startsWith("--")
}

internal enum class BatteryScene(val title: String, val fields: List<BatteryField>) {
    RIDING("骑行简洁", listOf(BatteryField.CHARGE, BatteryField.VOLTAGE, BatteryField.POWER)),
    MONITORING("电池监测", listOf(BatteryField.CHARGE, BatteryField.VOLTAGE, BatteryField.TEMPERATURE, BatteryField.DELTA)),
    CHARGING("充电", listOf(BatteryField.CHARGE, BatteryField.CURRENT, BatteryField.POWER, BatteryField.TEMPERATURE, BatteryField.CAPACITY, BatteryField.REMAINING)),
}

internal data class BatteryCardConfig(
    val enabled: Boolean = true,
    val automatic: Boolean = false,
    val fields: List<BatteryField> = BatteryField.entries.take(6),
    val prominent: Boolean = false,
    val size: Int = 1,
    val position: Int = 0,
    val background: Int = 1,
    val loss: Int = 2,
    val anchorX: Float? = null,
    val anchorY: Float? = null,
    val vertical: Boolean = false,
) {
    fun fieldsFor(reading: BmsReading) =
        if (automatic) BatteryField.entries.take(6).filter { it.available(reading) }.ifEmpty { fields } else fields
}

internal data class BatteryCardFrame(
    val config: BatteryCardConfig,
    val reading: BmsReading?,
    val name: String?,
    val readingEnabled: Boolean = true,
) {
    val visible get() = readingEnabled && config.enabled && (reading != null || config.loss != 1)
    val statusLabel get() = when {
        name == null -> "BMS · 未选择设备"
        config.loss == 0 -> "$name · 未同步"
        else -> "$name · 等待电池数据"
    }
}

internal class BatteryCard(context: Context, private val render: (BatteryCardFrame) -> Unit) {
    private val prefs = context.getSharedPreferences("battery_card", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(BatteryCardConfig(
        enabled = prefs.getBoolean("enabled", true), automatic = prefs.getBoolean("automatic", false),
        fields = prefs.getString("fields", null)?.split(',')?.mapNotNull { id ->
            BatteryField.entries.firstOrNull { it.name == id }
        }?.distinct()?.takeIf { it.isNotEmpty() } ?: BatteryField.entries.take(6),
        vertical = prefs.getBoolean("vertical", false),
        prominent = prefs.getBoolean("prominent", false), size = prefs.getInt("size", 1).coerceIn(0, 2),
        position = prefs.getInt("position", 0).coerceIn(0, 3), background = prefs.getInt("background", 1).coerceIn(0, 2),
        loss = prefs.getInt("loss", 2).coerceIn(0, 2),
        anchorX = prefs.getFloat("x", -1f).takeIf { it in 0f..1f },
        anchorY = prefs.getFloat("y", -1f).takeIf { it in 0f..1f },
    ))
    val config = mutable.asStateFlow()
    private val current = MutableStateFlow(BatteryCardFrame(config.value, null, null, readingEnabled = false))
    val frame = current.asStateFlow()

    fun update(config: BatteryCardConfig) {
        prefs.edit().putBoolean("enabled", config.enabled).putBoolean("automatic", config.automatic)
            .putBoolean("vertical", config.vertical)
            .putString("fields", config.fields.joinToString(",") { it.name }).putBoolean("prominent", config.prominent)
            .putInt("size", config.size).putInt("position", config.position).putInt("background", config.background)
            .putInt("loss", config.loss).putFloat("x", config.anchorX ?: -1f).putFloat("y", config.anchorY ?: -1f).apply()
        mutable.value = config
        publish(current.value.copy(config = config))
    }

    fun setReadingEnabled(enabled: Boolean, name: String?) {
        if (enabled != current.value.readingEnabled) {
            publish(current.value.copy(readingEnabled = enabled, name = name, reading = null))
        }
    }

    fun read(name: String, reading: BmsReading?) {
        if (current.value.readingEnabled) publish(current.value.copy(name = name, reading = reading))
    }

    private fun publish(frame: BatteryCardFrame) {
        current.value = frame
        render(frame)
    }
}

internal class BrowserBatteryCard(private val current: () -> BatteryCardFrame) {
    private data class Rendered(val frame: BatteryCardFrame, val width: Int, val height: Int, val png: ByteArray)
    private var rendered: Rendered? = null

    @Synchronized
    fun png(videoWidth: Int, videoHeight: Int): ByteArray? {
        val frame = current()
        if (!frame.visible) {
            rendered = null
            return null
        }
        val scale = minOf(1f, 960f / maxOf(videoWidth, videoHeight))
        val width = (videoWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (videoHeight * scale).roundToInt().coerceAtLeast(1)
        rendered?.let { if (it.frame == frame && it.width == width && it.height == height) return it.png }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            drawBatteryCard(Canvas(bitmap), Paint(Paint.ANTI_ALIAS_FLAG), frame, 0f, 0f, width.toFloat(), height.toFloat())
            val buffer = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, buffer)) return null
            return buffer.toByteArray().also { rendered = Rendered(frame, width, height, it) }
        } finally {
            bitmap.recycle()
        }
    }
}

internal fun drawBatteryCard(canvas: Canvas, paint: Paint, frame: BatteryCardFrame, left: Float, top: Float,
                             width: Float, height: Float): android.graphics.RectF? {
    if (!frame.visible || width <= 0 || height <= 0) return null
    val cfg = frame.config
    val lines: List<Pair<String, Float>>
    val r = frame.reading
    if (r == null) {
        lines = listOf(frame.statusLabel to 1f)
    } else {
        val fields = cfg.fieldsFor(r)
        val name = frame.name ?: "BMS"
        val title = if (r.hasAlarm) "$name · 告警" else name
        if (cfg.vertical) {
            lines = listOf(title to 0.85f) + fields.map { (it.title + "  " + it.value(r)) to 1f }
        } else if (cfg.prominent) {
            lines = listOf(title to 0.85f, fields.first().value(r) to 1.9f) +
                fields.drop(1).chunked(2).map { row ->
                    row.joinToString("   ") { "${it.title} ${it.value(r)}" } to 0.9f
                }
        } else {
            val split = (if (fields.size <= 3) fields.size else (fields.size + 1) / 2)
            val values = fields.map { it.value(r) }
            lines = listOf((title + "   " + values.take(split).joinToString("   ")) to 1f) +
                values.drop(split).takeIf { it.isNotEmpty() }.orEmpty().let { rest ->
                    if (rest.isEmpty()) emptyList() else listOf(rest.joinToString("   ") to 1f)
                }
        }
    }
    val margin = minOf(maxOf(6f, width * 0.007f), minOf(width, height) / 4)
    paint.typeface = Typeface.DEFAULT
    val referenceWidth = lines.maxOf { (line, scale) -> paint.textSize = 18f * scale; paint.measureText(line) } + 28
    val referenceHeight = lines.sumOf { (it.second * 25).toDouble() }.toFloat() + 20
    val availableWidth = width - 2 * margin
    val availableHeight = height - 2 * margin
    val cardScale = minOf(width * listOf(0.36f, 0.46f, 0.58f)[cfg.size] / referenceWidth,
        availableWidth / referenceWidth, availableHeight / referenceHeight, height / 190f)
    val cardWidth = referenceWidth * cardScale
    val cardHeight = referenceHeight * cardScale
    val x = left + margin + (availableWidth - cardWidth) * (cfg.anchorX ?: if (cfg.position < 2) 1f else 0f)
    val y = top + margin + (availableHeight - cardHeight) * (cfg.anchorY ?: if (cfg.position % 2 == 0) 0f else 1f)
    canvas.save()
    canvas.translate(x, y)
    canvas.scale(cardScale, cardScale)
    paint.color = Color.argb(listOf(115, 219, 255)[cfg.background], 18, 29, 42)
    canvas.drawRoundRect(0f, 0f, referenceWidth, referenceHeight, 12f, 12f, paint)
    var baseline = 10f
    lines.forEach { (line, scale) ->
        paint.color = Color.WHITE
        paint.textSize = 18f * scale
        baseline += 18f * scale
        canvas.drawText(line, 14f, baseline, paint)
        baseline += 7f * scale
    }
    canvas.restore()
    return android.graphics.RectF(x, y, x + cardWidth, y + cardHeight)
}

