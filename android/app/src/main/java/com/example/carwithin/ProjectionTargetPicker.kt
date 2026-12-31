package com.example.carwithin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal fun targetKey(model: InstrumentModel, profile: VehicleProfile?) =
    profile?.let { "profile:" + it.id } ?: model.name

internal fun updateRecentTargets(previous: List<String>, selected: String): List<String> =
    (listOf(selected) + previous).filter { it.isNotBlank() && it != InstrumentModel.BROWSER.name }
        .distinct().take(3)

private fun String.searchKey() = filter { it.isLetterOrDigit() }.lowercase()

internal fun targetMatches(query: String, brand: String, title: String): Boolean =
    query.trim().split(Regex("\\s+")).all { word ->
        val term = word.searchKey()
        term in brand.searchKey() || term in title.searchKey() || term in (brand + title).searchKey()
    }

private data class TargetChoice(val model: InstrumentModel, val profile: VehicleProfile? = null) {
    val key = targetKey(model, profile)
    val title = profile?.name ?: model.title
}

@Composable
internal fun ProjectionTargetPicker(
    service: ProjectionService,
    state: ProjectionState,
    brands: List<Pair<String, List<InstrumentModel>>>,
    scan: () -> Unit, showAll: () -> Unit, onManage: () -> Unit,
    dismiss: () -> Unit,
) {
    val imported = remember(service) { service.profiles().map { TargetChoice(InstrumentModel.IMPORTED, it) } }
    val grouped = remember(brands) { brands.map { (name, models) -> name to models.map { TargetChoice(it) } } }
    val recent = remember(service) {
        val available = (imported + grouped.flatMap { it.second }).associateBy { it.key }
        service.recentTargets().mapNotNull(available::get)
    }
    val current = targetKey(state.model, state.imported)
    var query by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    val families = (listOfNotNull(state.existingPeer) + state.discoveredTargets())
        .mapNotNull { instrumentFamily(it.name()) }.distinct()
    val list = rememberLazyListState()
    val matches = remember(query) {
        (listOf("" to (listOf(TargetChoice(InstrumentModel.BROWSER)) + imported)) + grouped)
            .flatMap { (brand, choices) -> choices.filter { targetMatches(query, brand, it.title) } }
    }
    LaunchedEffect(query) { list.scrollToItem(0) }
    val choose: (TargetChoice) -> Unit = { choice ->
        if (choice.key != current) service.selectModel(choice.model, choice.profile)
        dismiss()
    }
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth().fillMaxHeight(.86f),
            shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("投屏目标", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    TextButton(onClick = dismiss) { Text("关闭") }
                }
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    placeholder = { Text("搜索品牌或车型") }, shape = RoundedCornerShape(14.dp))
                if (state.connected || state.connecting) {
                    Text("切换目标会断开当前仪表", Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error)
                }
                LazyColumn(Modifier.weight(1f), state = list) {
                    if (query.isNotBlank()) {
                        if ("820rr" in query.searchKey()) item {
                            Text("820RR 仿赛暂无专用预设，请勿使用 820R 街车档。", color = MaterialTheme.colorScheme.error)
                        } else if (matches.isEmpty()) item { SectionLabel("未找到车型，试试品牌或型号") }
                        items(matches) { TargetRow(it, current, choose) }
                    } else {
                        if (!state.connected && !state.connecting) {
                            item {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    TextButton(onClick = {
                                        searching = true
                                        if (state.scanning) service.cancelDiscovery() else scan()
                                    }) { Text(if (state.scanning) "停止查找" else "查找直连仪表") }
                                    TextButton(onClick = showAll) { Text("查看附近设备") }
                                }
                                Text("原厂应用已连接？在附近设备中核对直连或当前 Wi-Fi。", Modifier.padding(horizontal = 6.dp),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (families.isNotEmpty()) {
                                item { SectionLabel("附近可能有" + families.joinToString("、") { it.label } + "仪表，请选择车型和尺寸") }
                                items(grouped.flatMap { it.second }.filter { choice -> families.any { it.includes(choice.model) } }) {
                                    TargetRow(it, current, choose)
                                }
                            } else if (searching && !state.scanning) item {
                                SectionLabel(state.scanNotice ?: "可直接搜索品牌或车型")
                            }
                        }
                        item { TargetRow(TargetChoice(InstrumentModel.BROWSER), current, choose) }
                        val otherRecent = recent.filterNot { choice -> families.any { it.includes(choice.model) } }
                        if (otherRecent.isNotEmpty()) {
                            item { SectionLabel("最近选择") }
                            items(otherRecent) { TargetRow(it, current, choose) }
                        }
                        if (imported.isNotEmpty()) {
                            item { SectionLabel("已导入") }
                            items(imported) { TargetRow(it, current, choose) }
                        }
                        item { SectionLabel("按品牌选择") }
                        grouped.forEach { (name, choices) ->
                            item(key = name) {
                                Row(Modifier.fillMaxWidth().clickable { expanded = if (expanded == name) null else name }
                                    .heightIn(min = 48.dp).padding(horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                    if (choices.any { it.key == current }) Icon(Icons.Outlined.Check, "当前品牌", tint = MaterialTheme.colorScheme.primary)
                                    Icon(Icons.Outlined.KeyboardArrowDown, if (expanded == name) "收起" else "展开",
                                        Modifier.rotate(if (expanded == name) 180f else 0f))
                                }
                            }
                            if (expanded == name) items(choices) { TargetRow(it, current, choose, Modifier.padding(start = 12.dp)) }
                        }
                    }
                }
                HorizontalDivider()
                TextButton(onClick = onManage, modifier = Modifier.fillMaxWidth()) { Text("导入与管理车型预设") }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, Modifier.padding(start = 6.dp, top = 14.dp, bottom = 6.dp),
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun TargetRow(choice: TargetChoice, current: String, choose: (TargetChoice) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().clickable { choose(choice) }.heightIn(min = 48.dp)
        .padding(horizontal = 6.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(choice.title, Modifier.weight(1f))
        if (choice.key == current) Icon(Icons.Outlined.Check, "当前选中", tint = MaterialTheme.colorScheme.primary)
    }
}
