package com.example.carwithin

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.KeyboardType

internal data class EryaPorts(val video: Int = 11111, val control: Int = 11113) {
    init { require(video in 1..65535 && control in 1..65535 && video != control) }

    fun encode() = "$video,$control"

    companion object {
        fun parse(value: String?): EryaPorts? {
            val parts = value?.split(',') ?: return null
            if (parts.size != 2) return null
            val video = parts[0].toIntOrNull() ?: return null
            val control = parts[1].toIntOrNull() ?: return null
            return runCatching { EryaPorts(video, control) }.getOrNull()
        }
    }
}

@Composable
internal fun EryaPortsDialog(initial: EryaPorts, dismiss: () -> Unit, save: (EryaPorts) -> Unit) {
    var video by remember { mutableStateOf(initial.video.toString()) }
    var control by remember { mutableStateOf(initial.control.toString()) }
    val value = EryaPorts.parse("$video,$control")
    AlertDialog(onDismissRequest = dismiss, title = { Text("仪表端口") }, text = {
        Column {
            Text("按仪表互联页填写。没有标注时请保留默认值。")
            OutlinedTextField(video, { video = it.filter(Char::isDigit).take(5) }, singleLine = true,
                label = { Text("视频端口") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(control, { control = it.filter(Char::isDigit).take(5) }, singleLine = true,
                label = { Text("控制端口") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            if (value == null) Text("请输入两个不同的端口，范围 1–65535。")
            TextButton(onClick = { video = "11111"; control = "11113" }) { Text("恢复默认") }
        }
    }, confirmButton = {
        TextButton(enabled = value != null, onClick = { value?.let(save) }) { Text("保存") }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}
