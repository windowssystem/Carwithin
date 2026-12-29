package com.example.carwithin

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.GetContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*

@Composable
internal fun VehicleProfileDialog(service: ProjectionService, close: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var profiles by remember { mutableStateOf(emptyList<VehicleProfile>()) }
    var assets by remember { mutableStateOf(emptyList<ProfileAsset>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(service.profiles()) }
    var removing by remember { mutableStateOf<VehicleProfile?>(null) }

    fun <T> load(block: () -> T, done: (T) -> Unit) {
        busy = true
        message = ""
        scope.launch {
            try {
                done(withContext(Dispatchers.IO) { block() })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "读取失败。请检查文件内容、网络或仓库发布的预设及校验值。"
            } finally { busy = false }
        }
    }
    val file = rememberLauncherForActivityResult(GetContent()) { uri ->
        if (uri != null) load({
            val data = requireNotNull(resolver.openInputStream(uri)).readBounded()
            readVehicleProfiles(String(data,Charsets.UTF_8))
        }) { profiles = it }
    }
    var link by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<VehicleProfile?>(null) }
    val state by service.state.collectAsState()
    fun back() {
        when {
            removing != null -> removing = null
            selected != null -> selected = null
            profiles.isNotEmpty() -> profiles = emptyList()
            assets.isNotEmpty() -> assets = emptyList()
            link -> link = false
            else -> close()
        }
        message = ""
    }
    fun readCode(text: String) {
        input = text.trim()
        link = true
        if (input.startsWith("{")) load({ readVehicleProfiles(input) }) { profiles = it }
    }
    val image = rememberLauncherForActivityResult(GetContent()) { uri ->
        if (uri != null) load({ readInstrumentQrImage(resolver,uri) }) { readCode(it) }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = { if (busy) close() else back() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(),color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 1f)) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    TextButton({ if (busy) close() else back() }) { Text(if (busy) "取消" else "返回") }
                    Text(when {
                        profiles.isNotEmpty() -> "确认导入"
                        assets.isNotEmpty() -> "选择预设包"
                        link -> "输入 GitHub 链接"
                        else -> "车型预设"
                    }, Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(64.dp))
                }
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                key(link, profiles, assets, selected, removing) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        val item = selected
                        when {
                            !state.canChangeModel -> Text("请先停止投屏，再管理车型预设。")
                            busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            removing != null -> {
                                Text("移除「" + removing?.name + "」？如果正在使用该档位，移除后将切回浏览器。")
                                TextButton({
                                    service.removeProfile(requireNotNull(removing))
                                    saved = service.profiles()
                                    removing = null
                                    selected = null
                                }) { Text("确认移除",color = MaterialTheme.colorScheme.error) }
                            }
                            item != null -> Group("管理车型") {
                                Text(item.name + " · v" + item.revision, Modifier.padding(16.dp))
                                Rule()
                                PresetAction("选用此车型", Icons.Outlined.Check) {
                                    service.selectModel(InstrumentModel.IMPORTED,item)
                                    close()
                                }
                                Rule()
                                PresetAction("移除预设", Icons.Outlined.Delete) { removing = item }
                            }
                            profiles.isNotEmpty() -> {
                                Group("共 " + profiles.size + " 个档位") {
                                    profiles.forEachIndexed { i, profile ->
                                        if (i > 0) Rule()
                                        Column(Modifier.padding(16.dp)) {
                                            Text(profile.name + " · v" + profile.revision)
                                            Text(profile.address + " · " + profile.engine,style = MaterialTheme.typography.bodySmall)
                                            profile.wifi?.let {
                                                Text("含配网信息 · " + it.prefix + if (it.passwordHint != null || it.presetPasswords.isNotEmpty()) " · 含密码提示" else "")
                                            }
                                            if (saved.any { it.id == profile.id }) Text("将替换本机同 ID 预设",color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                                Text("仅导入可信来源。投屏时会向所选仪表发送控制数据和画面。")
                                Button({
                                    runCatching { service.saveProfiles(profiles) }.onSuccess { close() }
                                        .onFailure { message = "保存失败，请检查版本是否降级或超过 48 个档位。" }
                                },Modifier.fillMaxWidth()) { Text(if (profiles.size == 1) "保存并选用" else "全部保存并选用第一项") }
                            }
                            assets.isNotEmpty() -> Group("可用附件") {
                                assets.forEachIndexed { i, asset ->
                                    if (i > 0) Rule()
                                    PresetAction(asset.name, Icons.Outlined.Add) {
                                        load({ readVehicleProfiles(asset.load()) }) { profiles = it }
                                    }
                                }
                            }
                            link -> {
                                OutlinedTextField(input,{ input = it.take(32768) },maxLines = 4,
                                    modifier = Modifier.fillMaxWidth(),label = { Text("GitHub 仓库链接或预设内容") })
                                Button({
                                    val text = input.trim()
                                    if (text.startsWith("{")) load({ readVehicleProfiles(text) }) { profiles = it }
                                    else load({ profileAssets(text) }) { assets = it }
                                },enabled = input.isNotBlank()) { Text(if (input.trim().startsWith("{")) "预览" else "查找预设") }
                            }
                            else -> {
                                Group("导入方式") {
                                    PresetAction("从文件导入", Icons.Outlined.Add) { file.launch("*/*") }
                                    Rule()
                                    PresetAction("输入 GitHub 链接", Icons.Outlined.Share) { input = ""; link = true }
                                    Rule()
                                    ScanQr(preset = true) { readCode(it) }
                                    Rule()
                                    PresetAction("从二维码图片读取", Icons.Outlined.Search) { image.launch("image/*") }
                                }
                                Group("已导入车型") {
                                    if (saved.isEmpty()) Text("暂无车型预设", Modifier.padding(16.dp))
                                    saved.forEachIndexed { i, profile ->
                                        if (i > 0) Rule()
                                        Setting(if (profile.id == state.imported?.id) Icons.Outlined.Check else Icons.Outlined.Info,
                                            androidx.compose.ui.graphics.Color(0xFF584CE2), profile.name,
                                            subtitle = "v" + profile.revision + " · " + (profile.raw.optString("updateRepository").removePrefix("https://github.com/").ifBlank { "本地预设" })) {
                                            selected = profile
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
}

@Composable
internal fun PresetAction(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) {
    Setting(icon, androidx.compose.ui.graphics.Color(0xFF317BE6), title, onClick = action)
}
