package dev.chargeboard.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.gateway.plcDescription
import dev.chargeboard.history.*
import dev.chargeboard.ui.components.ActionTone
import dev.chargeboard.ui.components.BoardButton
import dev.chargeboard.ui.components.TonalCard
import io.github.suqi8.coui.kmp.basic.Chip
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.Switch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun duration(ms: Long) = "%d:%02d:%02d".format(ms / 3600000, ms / 60000 % 60, ms / 1000 % 60)
private fun energy(wh: Double?) = wh?.let { "%.3f Wh".format(it) } ?: "—"
private fun value(n: Double?) = n?.let { "%.2f".format(it) } ?: "—"

@Composable
fun TraceControls(vm: BoardViewModel, requestNotification: () -> Unit) {
    val tracing by vm.tracing.collectAsState()
    val live by TraceRecorder.live.collectAsState()
    val warning by TraceRecorder.warning.collectAsState()
    val nodes by vm.traceNodes.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(false) }
    TonalCard(
        title = "充电会话记录",
        subtitle = live?.let { (if (tracing) "记录中" else "规则记录中") + " · ${wallTime(it.id)} 开始" }
            ?: if (tracing) "已开启 · 等待供电或首帧" else "按插拔分段 · 本机保留最近 20 段",
        trailing = { Switch(checked = tracing, onCheckedChange = { enabled ->
            if (enabled) requestNotification()
            vm.setTracing(enabled)
        }) },
    ) {
        CompletionSwitch(vm)
        Text("在「工具 → 硬件浏览器」添加数值节点，在「档案 → 会话回放」查看投票与异常。", style = MaterialTheme.typography.bodySmall)
        if (warning.isNotBlank() && (tracing || live != null)) Text(warning, color = MaterialTheme.colorScheme.error)
        BoardButton(tone = ActionTone.Quiet, onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "实时曲线 · 自定义 ${nodes.size}/8") }
        if (expanded) {
            nodes.forEach { key ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(key, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    BoardButton(tone = ActionTone.Quiet, onClick = { vm.toggleTraceNode(key) }) { Text("移除") }
                }
            }
            live?.frames?.takeIf { it.isNotEmpty() }?.let { frames ->
                TracePlot(frames, frames.lastIndex, emptyList(), onSelect = null)
            } ?: Text("打开记录后，有线充电时显示最近 180 帧")
        }
    }
}

@Composable
fun ReplayCard(vm: BoardViewModel) {
    val data by vm.replay.collectAsState()
    val sessions by vm.sessions.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(expanded) { if (expanded && data == null) vm.loadReplay() }
    TonalCard(
        title = "投票与异常回放",
        subtitle = "本机采样记录 · 与厂商历史分开保存",
        trailing = { BoardButton(tone = ActionTone.Quiet, onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "打开") } },
    ) {
        if (!expanded) return@TonalCard
        val current = data
        val index = sessions.indexOf(current?.id)
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            BoardButton(tone = ActionTone.Quiet, enabled = index >= 0 && index < sessions.lastIndex, onClick = { vm.loadReplay(sessions[index + 1]) }) { Text("更早") }
            BoardButton(tone = ActionTone.Quiet, onClick = { vm.loadReplay() }) { Text("刷新到最新") }
            BoardButton(tone = ActionTone.Quiet, enabled = index > 0, onClick = { vm.loadReplay(sessions[index - 1]) }) { Text("更新") }
        }
        if (current == null) Text("暂无本机记录，请前往「概览 → 会话与采样」开启记录。")
        else {
            if (current.unreadable > 0) Text("已跳过 ${current.unreadable} 条损坏或未写完的记录。")
            if (current.frames.isNotEmpty()) key(current.id) {
                CompareLinks(vm, current, sessions)
                ReplayContent(current)
            }
        }
    }
}

@Composable
private fun CompareLinks(vm: BoardViewModel, session: TraceSession, sessions: List<Long>) {
    var expanded by remember { mutableStateOf(false) }
    val other by vm.comparisonLink.collectAsState()
    val date = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT) }
    Chip(selected = expanded, onClick = { expanded = !expanded }, label = "线材、阻抗与协商对比")
    if (!expanded) return
    val current = remember(session) { linkReport(session.frames) }
    val comparison = other?.takeIf { it.start != current.start }
    if (sessions.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip(comparison == null, { vm.compareLink(null) }, "仅当前")
        sessions.filter { it != session.id }.forEach { id ->
            Chip(comparison?.start == id, { vm.compareLink(id) }, date.format(Date(id)))
        }
    }
    val reports = listOfNotNull(current, comparison)
    fun describe(body: (LinkReport) -> String) = reports.joinToString("\n", transform = body)
    Reading("记录起点", describe { date.format(Date(it.start)) + " · ${it.startSoc ?: "—"}%" })
    Reading("插头方向", describe { it.orientation ?: "—" })
    Reading("线材标记", describe { it.cable ?: "未捕获" })
    Reading("协议变化", describe { it.protocols.take(12).joinToString(" → ") + if (it.protocols.size > 12) " …" else "" })
    Reading("插线到快充采样", describe { row -> row.toFastMs?.let { "%.2f 秒".format(it / 1000.0) } ?: "缺少起点或快充帧" })
    Reading("快充切换 / 复位", describe { "${it.fallbackCount} / ${it.resets} 次" })
    Reading("输入 / 电池峰值", describe { "${watts(it.peakInput)} / ${watts(it.peakNet)}" })
    Reading("电池最高温升", describe { row -> row.tempRise?.let { "%.1f℃".format(it) } ?: "—" })
    Reading("路径阻抗", describe { row -> row.pathOhms.entries.joinToString { "${it.key} ${it.value} mΩ" }.ifBlank { "未捕获" } })
    Reading("左 / 右热敏 mV", describe { "${it.leftRange ?: "—"} / ${it.rightRange ?: "—"}" })
    Reading("线材 / 阻抗主导时长", describe { "${duration(it.cableLimitMs)} / ${duration(it.resistanceLimitMs)}" })
    Text("每项先列当前记录，再列所选对比记录。阻抗包含接口及内部路径，比较时需考虑温度、电量、负载和协议差异。",
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ReplayContent(session: TraceSession) {
    val frames = session.frames
    val report = remember(session) { analyzeTrace(frames) }
    val date = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT) }
    var selected by rememberSaveable(session.id) { mutableIntStateOf(0) }
    val cursor = selected.coerceIn(frames.indices)
    val f = frames[cursor]
    Text("${date.format(Date(frames.first().time))} 至 ${wallTime(frames.last().time)} · ${frames.size} 帧",
        style = MaterialTheme.typography.titleSmall)
    Reading("电池净能量", "${energy(report.netWh)} · 覆盖 ${duration(report.netCoverageMs)}")
    Reading("USB 输入", "${energy(report.inputWh)} · 覆盖 ${duration(report.inputCoverageMs)}")
    Reading("旁路请求 / PLC 启用", "${duration(report.requestedMs)} / ${duration(report.bypassMs)}")
    if (report.bypassMs > 0) Reading("旁路期间电池变化", "${energy(report.bypassWh)} · ${value(report.socDrift)} 个百分点")
    if (report.gapsMs > 0) Text("缺测 ${duration(report.gapsMs)}，超过 20 秒的间隔未积分。")
    HorizontalDivider()
    Text("${wallTime(f.time)} · ${f.protocol} ${f.adapter.orEmpty()} · ${cursor + 1}/${frames.size}", style = MaterialTheme.typography.titleMedium)
    TracePlot(frames, cursor, report.markers, onSelect = { selected = it })
    if (frames.size > 1) {
        Slider(value = cursor.toFloat(), onValueChange = { selected = it.roundToInt() }, valueRange = 0f..frames.lastIndex.toFloat())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            BoardButton(tone = ActionTone.Quiet, enabled = cursor > 0, onClick = { selected = cursor - 1 }) { Text("上一帧") }
            BoardButton(tone = ActionTone.Quiet, enabled = cursor < frames.lastIndex, onClick = { selected = cursor + 1 }) { Text("下一帧") }
        }
    }
    Reading("电量 / 电池 / 壳温", "${value(f.values[SOC])}% / ${value(f.values[BATTERY])}℃ / ${value(f.values[SHELL])}℃")
    Reading("旁路 / 屏幕", "${plcDescription(f.plc)} · ${when (f.screenOn) { true -> "亮屏"; false -> "息屏"; null -> "—" }}")
    f.scene?.let { Reading("热控快照", "$it · G${f.gear ?: "—"}") }
    Reading(f.group, "${f.vote?.label ?: "未上报"} · ${f.vote?.value ?: "—"} mA")
    f.events.forEach { Text(it.label, style = MaterialTheme.typography.bodySmall) }
    var more by rememberSaveable { mutableStateOf(false) }
    BoardButton(tone = ActionTone.Quiet, onClick = { more = !more }) { Text(if (more) "收起投票" else "查看各组与同组投票") }
    if (more) {
        f.vote?.clients?.forEach { (k,v) -> Reading(k, "$v mA") }
        f.votes.filterKeys { it != f.group }.forEach { (k,v) -> Reading(k, "${v.label} · ${v.value ?: "—"}") }
    }
    HorizontalDivider()
    var showTimes by rememberSaveable { mutableStateOf(false) }
    BoardButton(tone = ActionTone.Quiet, onClick = { showTimes = !showTimes }) { Text(if (showTimes) "收起归因统计" else "生效投票时长 · 按采样区间") }
    if (showTimes) report.durations.entries.sortedByDescending { it.value }.forEach { (name, ms) -> Reading(name, duration(ms)) }
    var onlyAbnormal by rememberSaveable { mutableStateOf(true) }
    val markers = remember(report, onlyAbnormal) { report.markers.filter { !onlyAbnormal || it.event.abnormal } }
    var page by remember(onlyAbnormal, session) { mutableIntStateOf(0) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("事件 ${markers.size} 条", Modifier.weight(1f))
        Chip(selected = onlyAbnormal, onClick = { onlyAbnormal = !onlyAbnormal }, label = "仅异常")
    }
    markers.drop(page * 8).take(8).forEach { m ->
        val before = frames.getOrNull(m.index - 1)
        val after = frames.getOrNull(m.index + 1)
        Column(Modifier.fillMaxWidth().clickable { selected = m.index }.padding(vertical = 5.dp)) {
            Text("${wallTime(m.event.timeMs)}.%03d · ".format(m.event.timeMs % 1000) + m.event.label, style = MaterialTheme.typography.bodyMedium,
                color = if (cursor == m.index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            if (m.event.abnormal) Text("前后帧 · ${watts(before?.values?.get(NET))} → ${watts(frames[m.index].values[NET])} → ${watts(after?.values?.get(NET))}",
                style = MaterialTheme.typography.bodySmall)
        }
    }
    if (markers.size > 8) Row {
        BoardButton(tone = ActionTone.Quiet, enabled = page > 0, onClick = { page-- }) { Text("上一页") }
        BoardButton(tone = ActionTone.Quiet, enabled = (page + 1) * 8 < markers.size, onClick = { page++ }) { Text("下一页") }
    }
}

@Composable
private fun TracePlot(frames: List<TraceFrame>, index: Int, markers: List<TraceMarker>, onSelect: ((Int) -> Unit)?) {
    val keys = remember(frames) { frames.flatMap { it.values.keys }.distinct() }
    var selected by remember { mutableStateOf(listOf(NET, USB, SHELL)) }
    val channels = selected.filter { it in keys }
    val ranges = remember(frames, channels) {
        channels.map { key -> frames.mapNotNull { it.values[key] }.let { it.min() to it.max() } }
    }
    val cs = MaterialTheme.colorScheme
    val colors = listOf(cs.primary, cs.tertiary, cs.secondary, cs.error)
    val start = frames.first().time
    val span = (frames.last().time - start).coerceAtLeast(1)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        keys.forEach { key ->
            Chip(selected = key in channels, onClick = {
                selected = if (key in channels) channels - key else (channels + key).takeLast(4)
            }, label = if (key.startsWith('/')) key.split('/').takeLast(2).joinToString("/") else key)
        }
    }
    Text("同一时间轴 · 各通道独立量程，最多四条 · 红点为异常", style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(150.dp).semantics { contentDescription = "按实际时间排列的多通道曲线" }
        .pointerInput(frames) {
            if (onSelect != null) detectTapGestures { point ->
                val t = start + (span * point.x.toDouble() / size.width).toLong()
                onSelect(frames.indices.minBy { abs(frames[it].time - t) })
            }
        }) {
        fun x(i: Int) = size.width * (frames[i].time - start).toFloat() / span
        for (n in 1..3) drawLine(cs.outlineVariant, Offset(0f, size.height * n / 4), Offset(size.width, size.height * n / 4))
        channels.forEachIndexed { c, key ->
            val (lo, hi) = ranges[c]
            val path = Path()
            var last = -1
            var isolated = false
            var previous = Offset.Zero
            frames.forEachIndexed { i, f ->
                val v = f.values[key] ?: return@forEachIndexed
                val y = if (lo == hi) 0.5f else ((hi - v) / (hi - lo)).toFloat()
                val pt = Offset(x(i), 6.dp.toPx() + (size.height - 12.dp.toPx()) * y)
                val starts = last < 0 || last != i - 1 || f.time - frames[last].time > GAP_MS
                if (starts) {
                    if (isolated) drawCircle(colors[c], 2.dp.toPx(), previous)
                    path.moveTo(pt.x, pt.y)
                } else path.lineTo(pt.x, pt.y)
                isolated = starts
                last = i
                previous = pt
                if (i == index) drawCircle(colors[c], 3.dp.toPx(), pt)
            }
            if (isolated) drawCircle(colors[c], 2.dp.toPx(), previous)
            drawPath(path, colors[c], style = Stroke(width = 1.7.dp.toPx()))
        }
        markers.filter { it.event.abnormal }.forEach { drawCircle(cs.error, 3.dp.toPx(), Offset(x(it.index), 3.dp.toPx())) }
        drawLine(cs.onSurface, Offset(x(index), 0f), Offset(x(index), size.height), 1.dp.toPx())
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(wallTime(start), style = MaterialTheme.typography.labelSmall)
        Text(wallTime(frames.last().time), style = MaterialTheme.typography.labelSmall)
    }
    channels.forEachIndexed { i, key ->
        val (lo, hi) = ranges[i]
        Text("$key  ${value(frames[index].values[key])}  [${value(lo)} – ${value(hi)}]", style = MaterialTheme.typography.labelMedium, color = colors[i])
    }
}
