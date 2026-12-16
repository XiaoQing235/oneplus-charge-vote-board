package dev.chargeboard.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.curves.*
import dev.chargeboard.gateway.CurveBranch
import dev.chargeboard.ui.components.ActionTone
import dev.chargeboard.ui.components.BoardButton
import dev.chargeboard.ui.components.BoardDialog
import dev.chargeboard.ui.components.BoardField
import io.github.suqi8.coui.kmp.basic.Chip
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CurveEditor(vm: BoardViewModel, b: CurveBranch, digest: String, cell: Pair<Int,Int>, limits: Limits) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf(false) }
    val plans by vm.plans.collectAsState()
    val versions = plans.filter { it.table == b.id }
    BoardButton(tone = ActionTone.Quiet, onClick = { editing = !editing }) {
        Text(if (editing) "收起编辑器" else "离线编辑与预演 · ${limits.size} 格已改 · ${versions.size} 版")
    }
    if (limits.isNotEmpty()) Text("* 为离线上限。台阶表保留原始值，草稿不会写入手机充电控制。", style = MaterialTheme.typography.bodySmall)
    if (!editing) return
    var scope by remember { mutableStateOf(Area.CELL) }
    var input by remember(cell, limits) { mutableStateOf((limits[cell] ?: b.peak(cell)).toString()) }
    var title by rememberSaveable { mutableStateOf("") }
    val limit = input.toIntOrNull()?.takeIf { it > 0 }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Area.entries.forEach { a ->
            Chip(selected = scope == a, onClick = { scope = a }, label = a.label)
        }
    }
    BoardField(value = input, onValueChange = { input = it }, modifier = Modifier.fillMaxWidth(),
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = limit == null,
        label = "电流上限 mA · 本格原值 ${b.peak(cell)}",
        supportingText = "各级取原值与上限中的较小值。修改仅用于本机离线分析。")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BoardButton(onClick = { vm.setDraft(digest, b.edit(limits, cell, scope, limit)) }, enabled = limit != null) {
            Text("修改${scope.label}")
        }
        BoardButton(onClick = { vm.setDraft(digest, b.edit(limits, cell, scope, null)) }) { Text("恢复${scope.label}") }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BoardField(value = title, onValueChange = { title = it.take(48) }, modifier = Modifier.weight(1f),
            singleLine = true, label = "版本名")
        BoardButton(tone = ActionTone.Primary, onClick = { vm.savePlan(b, digest, title, limits) }, enabled = title.isNotBlank()) { Text("保存新版本") }
    }
    val date = remember { SimpleDateFormat("MM-dd HH:mm", Locale.ROOT) }
    var removal by remember { mutableStateOf<CurvePlan?>(null) }
    versions.forEach { plan ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${plan.name} · ${date.format(Date(plan.created))}", style = MaterialTheme.typography.bodyMedium)
                Text(if (plan.digest == digest) "${plan.limits.size} 格" else "基线已变化 · 停止套用", style = MaterialTheme.typography.bodySmall)
            }
            BoardButton(tone = ActionTone.Quiet, enabled = plan.digest == digest, onClick = { vm.setDraft(digest, plan.limits); title = plan.name }) {
                Text("载入")
            }
            BoardButton(tone = ActionTone.Quiet, onClick = { removal = plan }) { Text("删除") }
        }
    }
    removal?.let { target ->
        BoardDialog(onDismissRequest = { removal = null }, title = "删除版本「${target.name}」？",
            confirmButton = { BoardButton(tone = ActionTone.Quiet, onClick = { vm.deletePlan(target); removal = null }) { Text("删除") } },
            dismissButton = { BoardButton(tone = ActionTone.Quiet, onClick = { removal = null }) { Text("取消") } })
    }
    if (!b.indexed) Text("无可核实的温度 / 电量边界，只能逐格预览，无法匹配历史记录。")
    else {
        Chip(selected = preview, onClick = { preview = !preview }, label = "历史预演")
        if (preview) HistoryPreview(vm, b, limits)
    }
}

@Composable
private fun HistoryPreview(vm: BoardViewModel, b: CurveBranch, limits: Limits) {
    val replay by vm.replay.collectAsState()
    val sessions by vm.sessions.collectAsState()
    val archive by vm.archive.collectAsState()
    val message by vm.archiveMessage.collectAsState()
    var vendor by remember { mutableStateOf(false) }
    var selected by remember(archive) { mutableIntStateOf(0) }
    val records = archive?.sessions.orEmpty()
    LaunchedEffect(vendor) {
        if (!vendor && replay == null) vm.loadReplay()
        if (vendor && archive == null) vm.loadArchive()
    }
    val index = if (vendor) selected else sessions.indexOf(replay?.id)
    val count = if (vendor) records.size else sessions.size
    fun choose(i: Int) { if (vendor) selected = i else vm.loadReplay(sessions[i]) }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip(selected = !vendor, onClick = { vendor = false }, label = "会话仲裁值")
        Chip(selected = vendor, onClick = { vendor = true }, label = "厂商历史估算")
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        BoardButton(tone = ActionTone.Quiet, enabled = index >= 0 && index < count - 1, onClick = { choose(index + 1) }) { Text("更早") }
        BoardButton(tone = ActionTone.Quiet, onClick = { if (vendor) vm.loadArchive() else vm.loadReplay() }) { Text("刷新") }
        BoardButton(tone = ActionTone.Quiet, enabled = index > 0, onClick = { choose(index - 1) }) { Text("更新") }
    }
    if (vendor) {
        Text("厂商历史缺少分支和投票，以所选分支原始峰值估算。", style = MaterialTheme.typography.bodySmall)
        if (message.isNotEmpty()) Text(message)
    }
    val frames = remember(vendor, replay, records, selected) {
        if (vendor) records.getOrNull(selected).orEmpty().map { it.forPreview() } else replay?.frames.orEmpty()
    }
    if (frames.size < 2) { Text("至少需要两帧记录。"); return }
    val result = remember(b, limits, frames) { b.preview(limits, frames, vendor) }
    val format = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT) }
    Text("${format.format(Date(frames.first().time))} · ${frames.size} 帧")
    Reading("可比 / 跳过", "${duration(result.matched)} / ${duration(result.skipped)}")
    Reading("触发上限", "${duration(result.changedMs)} · ${result.changes.size} 段")
    if (result.skipped > 0) Text("已跳过断点、强制覆盖、协议或分支不符及缺失数据。", style = MaterialTheme.typography.bodySmall)
    var page by remember(result) { mutableIntStateOf(0) }
    result.changes.drop(6 * page).take(6).forEach {
        Text("${wallTime(it.start)}–${wallTime(it.end)}  ${it.before} → ${it.after} mA", style = MaterialTheme.typography.bodySmall)
    }
    if (result.changes.size > 6) Row {
        BoardButton(tone = ActionTone.Quiet, enabled = page > 0, onClick = { page-- }) { Text("上一页") }
        BoardButton(tone = ActionTone.Quiet, enabled = (page + 1) * 6 < result.changes.size, onClick = { page++ }) { Text("下一页") }
    }
    Text("预演只比较电流目标，未模拟温度反馈、实际充电时间或功率。", style = MaterialTheme.typography.bodySmall)
}
