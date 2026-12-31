package com.example.carwithin

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal data class OutputDisplayArea(val left: Int = 0, val right: Int = 0, val top: Int = 0, val bottom: Int = 0) {
    fun encode() = "$left,$right,$top,$bottom"

    fun bounded(width: Int, height: Int): OutputDisplayArea {
        val left = left.coerceIn(0, width - MIN_SIZE)
        val top = top.coerceIn(0, height - MIN_SIZE)
        return OutputDisplayArea(left, right.coerceIn(0, width - MIN_SIZE - left),
            top, bottom.coerceIn(0, height - MIN_SIZE - top))
    }

    companion object {
        const val MIN_SIZE = 64
        fun decode(value: String?): OutputDisplayArea {
            val margins = value?.split(",")?.mapNotNull(String::toIntOrNull)
            return if (margins?.size == 4) OutputDisplayArea(margins[0], margins[1], margins[2], margins[3])
            else OutputDisplayArea()
        }
    }
}

internal fun defaultOutputDisplayArea(model: InstrumentModel): OutputDisplayArea = when (model) {
    InstrumentModel.ZEEHO_AE5I -> OutputDisplayArea(top = 58, bottom = 58)
    InstrumentModel.ZONTES_175V_2026 -> OutputDisplayArea(bottom = 32)
    // The 600×800 TFT window starts 112 px down. Leave 16 px above its lower edge.
    InstrumentModel.KOVE_800X_TRAVEL_2024 -> OutputDisplayArea(top = 112, bottom = 128)
    InstrumentModel.KOVE_800X_HARD -> OutputDisplayArea(bottom = 30)
    else -> OutputDisplayArea()
}

// Optional inset based on the 1024×608 SR250GT photo in #410. Never hide vehicle warnings.
internal val sr250GtInset = OutputDisplayArea(left = 144, bottom = 216)

@Composable
internal fun OutputDisplayAreaDialog(
    model: InstrumentModel,
    initial: OutputDisplayArea,
    imported: VehicleProfile? = null,
    dismiss: () -> Unit,
    apply: (OutputDisplayArea) -> Unit,
) {
    val profile = imported?.profile ?: requireNotNull(model.profile)
    val width = profile.width()
    val height = profile.height()
    var area by remember(model, initial) { mutableStateOf(initial) }
    val green = MaterialTheme.colorScheme.tertiary
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("显示区域 · " + (imported?.name ?: model.title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Canvas(Modifier.fillMaxWidth().aspectRatio(width.toFloat() / height)) {
                    val x = size.width / width
                    val y = size.height / height
                    drawRect(Color.Black)
                    drawRect(green, Offset(area.left * x, area.top * y),
                        Size((width - area.left - area.right) * x, (height - area.top - area.bottom) * y))
                }
                if (model == InstrumentModel.VOGE_SR250GT) {
                    Text("如原车指示灯与导航重叠，可缩小导航区域。原车告警仍会显示。", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { area = sr250GtInset.bounded(width, height) }) {
                        Text("避让左侧和底部指示灯")
                    }
                }
                MarginControl("左", area.left, width - area.right - OutputDisplayArea.MIN_SIZE) { area = area.copy(left = it) }
                MarginControl("右", area.right, width - area.left - OutputDisplayArea.MIN_SIZE) { area = area.copy(right = it) }
                MarginControl("上", area.top, height - area.bottom - OutputDisplayArea.MIN_SIZE) { area = area.copy(top = it) }
                MarginControl("下", area.bottom, height - area.top - OutputDisplayArea.MIN_SIZE) { area = area.copy(bottom = it) }
                TextButton(onClick = { area = defaultOutputDisplayArea(model) }) { Text("恢复默认") }
            }
        },
        confirmButton = { TextButton(onClick = { apply(area) }) { Text("应用") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
private fun MarginControl(label: String, value: Int, maximum: Int, set: (Int) -> Unit) {
    Row {
        Text("$label  $value px", Modifier.weight(1f).padding(top = 12.dp))
        TextButton(enabled = value > 0, onClick = { set((value - 8).coerceAtLeast(0)) }) { Text("缩小") }
        TextButton(enabled = value < maximum, onClick = { set((value + 8).coerceAtMost(maximum)) }) { Text("增大") }
    }
}
