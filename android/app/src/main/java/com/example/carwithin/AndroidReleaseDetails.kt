package com.example.carwithin

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class AndroidReleaseDetails(
    val release: AndroidUpdates.Release?,
    val update: AndroidUpdates.Update? = null,
    val automatic: Boolean = false,
    val preview: Boolean = false,
    val listing: SharedApk? = null,
) {
    init { require(release != null || (listing != null && update == null)) }
}

internal fun androidReleaseDate(value: String): String = runCatching {
    DateTimeFormatter.ofPattern("yyyy年M月d日").withZone(ZoneId.systemDefault()).format(Instant.parse(value))
}.getOrDefault("")

@Composable
internal fun AndroidReleaseDetailsScreen(
    detail: AndroidReleaseDetails,
    busy: Boolean,
    checking: Boolean,
    error: String?,
    close: () -> Unit,
    open: (String) -> Unit,
    download: () -> Unit,
    snooze: () -> Unit,
    ignore: () -> Unit,
) {
    val release = detail.release
    val update = detail.update
    val listing = detail.listing
    val version = update?.version ?: listing?.version
    val build = update?.build ?: listing?.build
    val warning = "仅核对了夸克目录中的版本信息，未校验安装包。下载可能需要登录夸克。"
    if (detail.automatic && version != null) {
        AlertDialog(
            onDismissRequest = snooze,
            title = { Text("发现新版本 $version") },
            text = {
                Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (detail.preview) Text("界面预览 · 无实际更新", color = MaterialTheme.colorScheme.primary)
                    if (update == null) Text(warning)
                    else ReleaseNotes(update.notes.ifBlank { androidNotes(update.release).ifBlank { "有新版本可供更新" } })
                }
            },
            confirmButton = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        when {
                            detail.preview -> close()
                            update == null -> open(QuarkListing.LINK)
                            else -> download()
                        }
                    }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(if (update == null) "打开夸克网盘" else "现在更新")
                    }
                    OutlinedButton(onClick = snooze,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("下次再说") }
                    TextButton(onClick = ignore,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("此版本不再提醒") }
                }
            },
        )
        return
    }
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val summary = update?.notes.orEmpty().trim()
    val notes = release?.let(::androidNotes).orEmpty()
    val hasFullNotes = summary.isNotBlank() && notes.isNotBlank() && summary != notes
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(release?.tag) { mutableStateOf(false) }
    val incompatible = update != null && update.minSdk > android.os.Build.VERSION.SDK_INT
    val canInstall = update != null && !incompatible && update.build > BuildConfig.VERSION_CODE
    val status = when {
        release == null && build != null -> when {
            build > BuildConfig.VERSION_CODE -> "夸克目录有更高版本"
            build == BuildConfig.VERSION_CODE -> "与夸克目录版本一致"
            else -> "当前安装版本较新"
        }
        update == null -> "历史版本"
        incompatible -> "系统版本不兼容"
        update.build < BuildConfig.VERSION_CODE -> "当前安装版本较新"
        update.build == BuildConfig.VERSION_CODE -> "已是最新发布版本"
        else -> "发现新版本"
    }
    val size = (update?.size ?: release?.apkSize)?.let { Formatter.formatFileSize(context, it) }
    val action = when {
        canInstall -> "下载并安装"
        release?.hasManifest == true -> "下载此版本"
        else -> "在 GitHub 下载"
    }
    val showDownload = release != null && (release.hasManifest || release.apkSize != null)

    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        BackHandler(expanded) { expanded = false }
        Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = 16.dp), contentAlignment = Alignment.BottomCenter) {
            Surface(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxSize(),
                color = colors.background,
                contentColor = colors.onSurface,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            ) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp)) {
                        Text("版本详情", Modifier.align(Alignment.Center).padding(horizontal = 64.dp),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        FilledTonalButton(
                            onClick = close,
                            modifier = Modifier.align(Alignment.CenterEnd).heightIn(min = 48.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.surface,
                                contentColor = colors.onSurface),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                        ) { Text("完成") }
                    }
                    Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Outlined.Info, null, Modifier.size(19.dp), tint = colors.primary)
                                Text(if (detail.preview) "$status · 界面预览" else status,
                                    color = colors.primary, style = MaterialTheme.typography.labelLarge)
                            }
                            Text(version?.let { "CarWithin $it" } ?: release?.name.orEmpty(),
                                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                build?.let { ReleaseMetadata(if (release == null) "夸克目录构建 $it" else "发布构建 $it") }
                                ReleaseMetadata("当前安装 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
                                androidReleaseDate(release?.published.orEmpty()).takeIf { it.isNotBlank() }?.let { ReleaseMetadata(it) }
                                if (incompatible) update?.let { ReleaseMetadata("需要 Android API ${it.minSdk} 或更新版本") }
                            }
                        }
                        if (release == null) {
                            Text("版本来源：夸克网盘", color = colors.primary)
                            if (checking) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text("正在获取完整更新说明…")
                            } else Text("暂时无法获取 GitHub 更新说明。")
                            ReleaseMetadata(warning)
                        } else ReleaseNotes(summary.ifBlank { notes })
                        if (hasFullNotes) {
                            Column {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                                        .clickable { expanded = !expanded },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("完整发布说明", Modifier.weight(1f), color = colors.primary,
                                        style = MaterialTheme.typography.bodyLarge)
                                    Icon(if (expanded) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                        null, tint = colors.primary)
                                }
                                if (expanded) {
                                    Spacer(Modifier.height(6.dp))
                                    ReleaseNotes(notes)
                                }
                            }
                        }
                        if (release != null) TextButton(onClick = { open(release.url) }, enabled = !detail.preview, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                            Text("在 GitHub 查看", style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    if (showDownload || listing != null || !error.isNullOrBlank()) {
                        HorizontalDivider(color = colors.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            error?.let { Text(it, color = colors.error) }
                            if (showDownload) {
                                Button(
                                    onClick = { if (release.hasManifest) download() else open(release.url) },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    enabled = !busy && !detail.preview,
                                ) {
                                    Text(if (busy) "正在验证发布信息…" else if (size == null) action else "$action · $size",
                                        style = MaterialTheme.typography.titleSmall)
                                }
                                when {
                                    incompatible -> ReleaseMetadata("当前系统无法安装，可保存或分享 APK。")
                                    canInstall -> ReleaseMetadata("下载并校验后，由 Android 确认安装。")
                                    !release.hasManifest -> ReleaseMetadata("此版本的安装包由 GitHub 提供。")
                                }
                            }
                            if (listing != null) {
                                val button = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                if (release == null) {
                                    Button(onClick = { open(QuarkListing.LINK) }, modifier = button) { Text("打开夸克网盘") }
                                } else {
                                    OutlinedButton(onClick = { open(QuarkListing.LINK) }, modifier = button) {
                                        Text("夸克备用下载（可能需要登录）")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseMetadata(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun androidNotes(release: AndroidUpdates.Release): String {
    if (release.tag.startsWith("android-")) return release.notes.trim()
    // A shared Release can carry an Android APK but describe only the iOS build.
    val heading = Regex("""^(#{1,6})\s+(.+)$""")
    val lines = release.notes.lines()
    val start = lines.indexOfFirst { line ->
        val title = heading.matchEntire(line.trim())?.groupValues?.get(2).orEmpty()
        Regex("""(?i)\bAndroid\b|安卓""").containsMatchIn(title)
    }
    if (start < 0) return ""
    val level = heading.matchEntire(lines[start].trim())!!.groupValues[1].length
    val end = (start + 1 until lines.size).firstOrNull { index ->
        val match = heading.matchEntire(lines[index].trim())
        match != null && match.groupValues[1].length <= level
    } ?: lines.size
    return lines.subList(start, end).joinToString("\n").trim()
}

private val noteHeading = Regex("""^#{1,6}\s+""")
private val noteBullet = Regex("""^([-*+]|\d+[.)])\s+""")
private val inlineStyle = Regex("""\*\*(.+?)\*\*|`([^`]+)`""")

@Composable
private fun ReleaseNotes(notes: String) {
    val lines = remember(notes) { notes.ifBlank { "暂无发布说明" }.lines().map(String::trim).filter(String::isNotEmpty) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lines.forEach { line ->
            val heading = noteHeading.find(line)
            val bullet = noteBullet.find(line)
            val content = line.removePrefix(heading?.value ?: bullet?.value.orEmpty())
            val text = buildAnnotatedString {
                var index = 0
                inlineStyle.findAll(content).forEach { match ->
                    append(content.substring(index, match.range.first))
                    val bold = match.groups[1]?.value
                    if (bold != null) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
                    else withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(match.groupValues[2]) }
                    index = match.range.last + 1
                }
                append(content.substring(index))
            }
            if (bullet == null) {
                Text(text, style = if (heading == null) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
                    fontWeight = if (heading == null) null else FontWeight.SemiBold)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val marker = bullet.groupValues[1]
                    Text(if (marker.length == 1) "•" else marker, style = MaterialTheme.typography.bodyLarge)
                    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}
