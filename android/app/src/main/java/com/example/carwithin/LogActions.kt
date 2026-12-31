package com.example.carwithin

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun LogActions(service: ProjectionService?, state: ProjectionState) {
    val logs = state.logs
    val context = LocalContext.current
    val host = state.diagnostics.host
    val hostVersion = remember(context, host) { host?.installedVersion(context.packageManager) }
    val summary = logForSharing(state.diagnostics.summary(state, "Android " + android.os.Build.VERSION.RELEASE +
        " · " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL))
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val snapshot = summary
        val version = hostVersion
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val text = diagnosticLogForSharing(snapshot, version, requireNotNull(service).retainedLog(),
                        "留存日志（含此前会话，记录时间以日志为准）")
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(text) }
                }
                note = "已导出留存日志"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                note = "导出失败，请检查日志和保存位置"
            } finally { busy = false }
        }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(summary, style = MaterialTheme.typography.bodySmall)
        TextButton({
            note = runCatching {
                val clip = ClipData.newPlainText("CarWithin", summary)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                "已复制诊断摘要，不含设备地址或日志原文"
            }.getOrDefault("复制失败")
        }) { Text("复制诊断摘要") }
        Row {
            TextButton({
                note = runCatching {
                    copyConnectionLog(context, summary, hostVersion, logs)
                "已复制 " + logs.size + " 条日志"
                }.getOrDefault("复制失败，请导出文件")
            },enabled = logs.isNotEmpty()) { Text("复制日志") }
            TextButton({
                runCatching { export.launch("CarWithin-" + System.currentTimeMillis() + ".txt") }
                    .onFailure { note = "无法打开文件选择器" }
            },enabled = !busy && service != null) { Text(if (busy) "导出中…" else "导出日志") }
        }
        Text(note.ifBlank { "复制最近日志或导出全部留存日志。两者都附上当前诊断摘要，分享前请检查内容。" },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider()
}

internal fun copyConnectionLog(context: android.content.Context, summary: String, version: String?, logs: List<String>) {
    val clip = ClipData.newPlainText("CarWithin", diagnosticLogForSharing(summary, version,
        logs.asReversed().joinToString("\n"), "最近连接日志"))
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
