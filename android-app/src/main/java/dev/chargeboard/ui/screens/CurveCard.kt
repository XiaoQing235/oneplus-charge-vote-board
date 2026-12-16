package dev.chargeboard.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.curves.*
import dev.chargeboard.gateway.*
import dev.chargeboard.ui.components.ActionTone
import dev.chargeboard.ui.components.BoardButton
import dev.chargeboard.ui.components.TonalCard
import io.github.suqi8.coui.kmp.basic.Chip
import io.github.suqi8.coui.kmp.basic.Slider

@Composable
fun CurveCard(vm: BoardViewModel) {
    val s by vm.snapshot.collectAsState()
    val stock by vm.curves.collectAsState()
    val device by vm.deviceCurves.collectAsState()
    val status by vm.scanStatus.collectAsState()
    val tables = remember(stock, device) { stock.values.toList() + device }
    val detected = CurveLibrary.choose(tables, s)
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val branch = tables.find { it.id == chosen } ?: detected ?: tables.firstOrNull()
    TonalCard(title = "多协议充电曲线", subtitle = "UFCS · PPS · SuperVOOC · VOOC",
        trailing = { BoardButton(tone = ActionTone.Quiet, onClick = vm::scanCurves, enabled = status != "读取中…") { Text("读取本机") } }) {
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
        if (device.isEmpty()) Text("内置 .705 的 UFCS 两套基线。其他协议由本机设备树提供。", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(selected = chosen == null, onClick = { chosen = null }, label = "跟随协议")
            tables.forEachIndexed { i, t ->
                val label = if (t.path == null) "UFCS · ${t.adapter} 基线" else "${t.label} · 本机 ${i - stock.size + 1}"
                Chip(selected = chosen == t.id, onClick = { chosen = t.id }, label = label)
            }
        }
        if (branch == null) return@TonalCard
        if (chosen == null && detected == null) Text("没有唯一匹配的协议分支，以下仅供浏览。")
        Text("${branch.label} · ${branch.grid.size} × ${branch.grid.first().size} · 峰值 A",
            style = MaterialTheme.typography.titleMedium)
        branch.path?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        if (device.isNotEmpty()) {
            val missing = listOf("UFCS", "PPS", "SUPERVOOC", "VOOC").filter { p -> device.none { it.protocol == p } }
            if (missing.isNotEmpty()) Text("未读到 ${missing.joinToString()} 的曲线", style = MaterialTheme.typography.bodySmall)
            device.filter { it.protocol == "UFCS" }.forEach { t ->
                stock.values.find { it.adapter == t.adapter }?.let { reference ->
                    Text("${t.label} 与 .705 · ${t.differences(reference)}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val live = branch.locate(s.capacity, s.shellTempC, s.batteryTempC)
        key(branch.id, branch.grid) { CurveGrid(vm, branch, tables, live, s) }
    }
}

@Composable
private fun CurveGrid(vm: BoardViewModel, b: CurveBranch, tables: List<CurveBranch>, live: Pair<Int, Int>?, snap: TelemetrySnapshot) {
    var pinned by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val active = pinned ?: live ?: b.cells.first { b.steps(it).isNotEmpty() }
    val digest = remember(b) { b.fingerprint() }
    val drafts by vm.drafts.collectAsState()
    val limits = drafts[digest].orEmpty()
    val colors = MaterialTheme.colorScheme
    val max = remember(b) { b.cells.mapNotNull(b::peak).max().toFloat() }
    if (!b.indexed) Text("缺少可核实的数值边界，按驱动分区名展示，停用自动定位。")
    else {
        Chip(selected = pinned == null, onClick = { pinned = null },
            label = if (live == null) "当前读数缺失或超出表格" else "跟随电量与${if (b.tempType == 0) "电池温度" else "壳温"}")
    }
    val cellWidth = if (b.tempBoundsDeciC.isEmpty()) 136.dp else 88.dp
    val rowWidth = if (b.socBounds.isEmpty()) 120.dp else 76.dp
    Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("SOC", Modifier.width(rowWidth), style = MaterialTheme.typography.labelSmall)
            b.grid.first().indices.forEach { j ->
                Text(b.tempLabel(j), Modifier.width(cellWidth), style = MaterialTheme.typography.labelSmall)
            }
        }
        b.grid.forEachIndexed { i, row ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(b.rowLabel(i), Modifier.width(rowWidth), style = MaterialTheme.typography.labelMedium)
                row.indices.forEach { j ->
                    val cell = i to j
                    val peak = limits[cell] ?: b.peak(cell)
                    val chosen = active == cell
                    Surface(onClick = { pinned = cell }, enabled = peak != null,
                        modifier = Modifier.width(cellWidth).heightIn(min = 44.dp), shape = RoundedCornerShape(10.dp),
                        color = if (chosen) colors.primary else lerp(colors.surfaceContainerLow, colors.primaryContainer, (peak ?: 0) / max),
                        contentColor = if (chosen) colors.onPrimary else colors.onSurface,
                        border = if (live == cell) BorderStroke(2.dp, colors.tertiary) else null) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(6.dp)) {
                            Text(peak?.let { "%.2f".format(it / 1000.0) + if (cell in limits) "*" else "" } ?: "—", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
    Text("${b.rowLabel(active.first)} · ${b.tempLabel(active.second)} · ${b.steps(active).size} 级",
        style = MaterialTheme.typography.titleSmall)
    CurveEditor(vm, b, digest, active, limits)
    if (b.phy) Text("PHY 电流按每单位 100 mA 显示。时间和计数保留驱动原值。", style = MaterialTheme.typography.bodySmall)
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        val header = if (b.phy) listOf("目标 mV", "目标 mA", "退出位", "目标时间", "计数")
            else listOf("母线 mV", "截止 mV", "目标 mA", "标志", "保持 s")
        Row {
            Text("级", Modifier.width(32.dp), style = MaterialTheme.typography.labelSmall)
            header.forEach { Text(it, Modifier.width(78.dp), style = MaterialTheme.typography.labelSmall) }
        }
        b.steps(active).forEachIndexed { i, step ->
            val values = if (b.phy) listOf(step.cutoffMv, step.currentMa, step.flag, step.holdSec, step.counter)
                else listOf(step.targetMv, step.cutoffMv, step.currentMa, step.flag, step.holdSec)
            Row(Modifier.padding(vertical = 3.dp)) {
                Text("${i+1}", Modifier.width(32.dp), style = MaterialTheme.typography.labelSmall)
                values.forEach { Text("$it", Modifier.width(78.dp), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    limits[active]?.let { cap ->
        Text("预演台阶 mA · " + b.steps(active).joinToString(" → ") { minOf(it.currentMa, cap.toLong()).toString() },
            style = MaterialTheme.typography.bodySmall)
    }
    if (b.path == null) key(active) {
        var detail by remember { mutableStateOf("") }
        BoardButton(tone = ActionTone.Quiet, onClick = {
            val flat = b.steps(active).flatMap { listOf(it.targetMv, it.cutoffMv, it.currentMa, it.flag, it.holdSec) }
            vm.compareCurveWithDeviceTree(b.id, active.first, active.second, flat) { same, rel, actual ->
                detail = if (same) "该格与设备树一致" else "$rel · 本机 u32 $actual"
            }
        }) { Text("校验所选格") }
        if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall)
    }
    HorizontalDivider()
    val soc = snap.capacity
    val shell = snap.shellTempC
    val battery = snap.batteryTempC
    var manual by remember { mutableStateOf(false) }
    var pct by remember { mutableFloatStateOf(40f) }
    var temp by remember { mutableFloatStateOf(25f) }
    Chip(selected = manual, onClick = { manual = !manual }, label = "手动设定对比条件")
    if (manual) {
        Text("SOC ${pct.toInt()}% · %.1f℃".format(temp))
        Slider(pct, { pct = it }, valueRange = 0f..100f)
        Slider(temp, { temp = it }, valueRange = -10f..60f)
    } else Text("按当前电量和各自温度来源查表")
    tables.forEach { t ->
        val cell = if (manual) t.locate(pct.toInt(), temp.toDouble(), temp.toDouble()) else t.locate(soc, shell, battery)
        val label = if (t.path == null) "基线 · ${t.adapter}" else t.label
        Reading(label, cell?.let { "${t.peak(it)} mA · ${t.steps(it).size} 级" } ?: "无匹配分区")
    }
}
