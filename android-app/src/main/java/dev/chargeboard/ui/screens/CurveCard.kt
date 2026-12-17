package dev.chargeboard.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.curves.*
import dev.chargeboard.gateway.*
import dev.chargeboard.ui.components.ActionTone
import dev.chargeboard.ui.components.BoardButton
import dev.chargeboard.ui.components.TonalCard
import io.github.suqi8.coui.kmp.basic.Chip
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Slider

@Composable
fun CurveCard(vm: BoardViewModel) {
    val s by vm.snapshot.collectAsState()
    val cap by vm.capabilities.collectAsState()
    val reference by vm.curves.collectAsState()
    val observing = cap.gatewayVersion.isNotBlank() && !cap.matched
    val stock = if (observing) emptyMap() else reference
    val device by vm.deviceCurves.collectAsState()
    val status by vm.scanStatus.collectAsState()
    val tables = remember(stock, device) { stock.values.toList() + device }
    val detected = CurveLibrary.choose(tables, s)
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val branch = tables.find { it.id == chosen } ?: detected ?: tables.firstOrNull()
    TonalCard(title = "多协议充电曲线",
        trailing = { BoardButton(tone = ActionTone.Quiet, onClick = vm::scanCurves, enabled = status != "读取中…") { Text("读取本机") } }) {
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
        if (observing) Text("仅展示本机可解析的设备树曲线。分支与单位尚未实机验证，仅供离线查看。", style = MaterialTheme.typography.bodySmall)
        else if (device.isEmpty()) Text("内置 .705 的两套 UFCS 基线，可从本机读取其他协议。", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!observing) Chip(selected = chosen == null, onClick = { chosen = null }, label = "跟随协议")
            tables.forEachIndexed { i, t ->
                val label = if (t.path == null) "${t.adapter}基线" else "${t.label} · 本机 ${i - stock.size + 1}"
                Chip(selected = chosen == t.id, onClick = { chosen = t.id }, label = label)
            }
        }
        if (branch == null) return@TonalCard
        if (!observing && chosen == null && detected == null) Text("未匹配当前协议，正在浏览默认分支。", style = MaterialTheme.typography.bodySmall)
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
    val columns = b.grid.first().size
    var pinnedIndex by rememberSaveable { mutableIntStateOf(-1) }
    val pinned = pinnedIndex.takeIf { it >= 0 }?.let { it / columns to it % columns }
    val active = pinned ?: live ?: b.cells.first { b.steps(it).isNotEmpty() }
    val digest = remember(b) { b.fingerprint() }
    val drafts by vm.drafts.collectAsState()
    val limits = drafts[digest].orEmpty()
    var enlarged by rememberSaveable { mutableStateOf(false) }
    var section by rememberSaveable { mutableIntStateOf(0) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (b.indexed) {
            Chip(selected = pinned == null && live != null, onClick = { pinnedIndex = -1 },
                enabled = live != null, label = if (live == null) "当前读数未匹配" else "定位当前格")
        } else Text("按驱动分区名浏览", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.weight(1f))
        BoardButton(tone = ActionTone.Quiet, onClick = { enlarged = !enlarged }) {
            Text(if (enlarged) "适应宽度" else "放大矩阵")
        }
    }
    Matrix(b, active, live, limits, enlarged) { (row, col) -> pinnedIndex = row * columns + col }
    val peak = b.peak(active)
    val limit = limits[active]
    Text("${b.rowLabel(active.first)} · ${b.tempLabel(active.second)} · ${b.steps(active).size} 级",
        style = MaterialTheme.typography.titleMedium)
    Text(if (limit == null) "原厂峰值 $peak mA" else "原厂 $peak mA → 离线 $limit mA",
        style = MaterialTheme.typography.bodyMedium)
    if (limits.isNotEmpty()) Text("圆点标记 ${limits.size} 个离线修改，仅用于预演。", style = MaterialTheme.typography.bodySmall)
    SegmentButton(listOf("台阶", "离线编辑", "协议对比"), section, { section = it }, Modifier.fillMaxWidth())
    if (section == 1) {
        CurveEditor(vm, b, digest, active, limits)
        return
    }
    if (section == 2) {
        ProtocolComparison(snap, tables)
        return
    }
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
}

@Composable
private fun Matrix(
    b: CurveBranch, active: Pair<Int,Int>, live: Pair<Int,Int>?, limits: Limits,
    enlarged: Boolean, select: (Pair<Int,Int>) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val max = remember(b) { b.cells.mapNotNull(b::peak).max().coerceAtLeast(1).toFloat() }
    val count = b.grid.first().size
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val rowWidth = (if (b.socBounds.isEmpty()) 96.dp else 43.dp) * scale
    val gap = 3.dp
    val height = (if (enlarged) 52.dp else 39.dp) * scale
    val headerHeight = 32.dp * scale
    fun shortTemp(j: Int) = b.tempLabel(j).removeSuffix("℃").replace(Regex("\\.0(?=–|$)"), "")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minWidth = when {
            b.tempBoundsDeciC.isEmpty() -> 136.dp
            enlarged -> 80.dp
            b.grid.first().indices.any { shortTemp(it).length > 5 } -> 62.dp
            else -> 27.dp
        } * scale
        val width = maxOf(minWidth, (maxWidth - rowWidth - gap * count) / count)
        val small = width < 35.dp * scale
        LaunchedEffect(active, width, scroll.maxValue) {
            if (scroll.maxValue != 0 && scroll.maxValue != Int.MAX_VALUE) {
                val offset = (width + gap) * active.second + width / 2 - (maxWidth - rowWidth - gap) / 2
                scroll.animateScrollTo(with(density) { offset.roundToPx() }.coerceIn(0, scroll.maxValue))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            Column(Modifier.width(rowWidth), verticalArrangement = Arrangement.spacedBy(gap)) {
                Box(Modifier.height(headerHeight), contentAlignment = Alignment.CenterStart) {
                    Text(if (b.indexed) "% / ℃" else "SOC", style = MaterialTheme.typography.labelSmall)
                }
                b.grid.indices.forEach { i ->
                    Box(Modifier.height(height), contentAlignment = Alignment.CenterStart) {
                        Text(b.rowLabel(i).removeSuffix("%"), style = MaterialTheme.typography.labelSmall,
                            color = if (active.first == i) colors.primary else colors.onSurfaceVariant)
                    }
                }
            }
            Column(Modifier.horizontalScroll(scroll), verticalArrangement = Arrangement.spacedBy(gap)) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    repeat(count) { j ->
                        Box(Modifier.width(width).height(headerHeight), contentAlignment = Alignment.Center) {
                            Text(if (small) shortTemp(j).replace("–", "\n–") else shortTemp(j),
                                fontSize = if (small) 10.sp else 11.sp, lineHeight = 13.sp,
                                textAlign = TextAlign.Center, maxLines = 2,
                                color = if (active.second == j) colors.primary else colors.onSurfaceVariant)
                        }
                    }
                }
                b.grid.forEachIndexed { i, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        row.indices.forEach { j ->
                            val cell = i to j
                            val value = limits[cell] ?: b.peak(cell)
                            val current = active == cell
                            val shape = RoundedCornerShape(8.dp)
                            val fill = lerp(colors.surfaceContainerLow, colors.primary, .45f * ((value ?: 0) / max))
                            val text = value?.let { "%.2f".format(it / 1000.0).trimEnd('0').trimEnd('.', ',') } ?: "—"
                            val detail = "${b.rowLabel(i)} · ${b.tempLabel(j)} · $text A"
                            Box(Modifier.size(width, height).clip(shape)
                                .background(if (current) colors.primary else fill)
                                .then(if (cell == live) Modifier.border(2.dp, colors.tertiary, shape) else Modifier)
                                .semantics { contentDescription = detail; selected = current }
                                .clickable(enabled = value != null) { select(cell) },
                                contentAlignment = Alignment.Center) {
                                Text(text, color = if (current) colors.onPrimary else colors.onSurface,
                                    fontSize = if (small) 10.sp else 12.sp, maxLines = 1)
                                if (cell in limits) Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(5.dp)
                                    .background(colors.tertiary, RoundedCornerShape(5.dp)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProtocolComparison(snap: TelemetrySnapshot, tables: List<CurveBranch>) {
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
