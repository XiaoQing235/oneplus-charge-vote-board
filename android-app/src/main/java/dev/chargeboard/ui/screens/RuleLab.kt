package dev.chargeboard.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.gateway.objects
import dev.chargeboard.rules.*
import dev.chargeboard.ui.components.ActionTone
import dev.chargeboard.ui.components.BoardButton
import dev.chargeboard.ui.components.BoardField
import io.github.suqi8.coui.kmp.basic.Chip
import java.util.Calendar
import org.json.JSONArray

@Composable
internal fun RuleNumber(label: String, input: String, modifier: Modifier = Modifier, update: (String) -> Unit) {
    BoardField(input, update, modifier, label = label, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

@Composable
internal fun RuleLab(vm: BoardViewModel, rules: List<RuleItem>) {
    var simulate by rememberSaveable { mutableStateOf(false) }
    var logs by rememberSaveable { mutableStateOf(false) }
    val history by vm.ruleEvents.collectAsState()
    val conflicts = remember(rules) { possibleConflicts(rules) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (conflicts.isNotEmpty()) {
            Text("可能竞争同一目标 · 同时命中时按以下顺序接管", style = MaterialTheme.typography.titleSmall)
            conflicts.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(selected = simulate, onClick = { simulate = !simulate }, label = "模拟运行")
            Chip(selected = logs, onClick = { vm.refreshRuleEvents(); logs = !logs }, label = "执行历史")
        }
        if (simulate) {
            val s by vm.snapshot.collectAsState()
            Simulation(rules, s)
        }
        if (logs) {
            val entries = remember(history) { JSONArray(history).objects() }
            var count by remember { mutableIntStateOf(8) }
            if (entries.isEmpty()) Text("暂无执行记录")
            val format = remember { java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT) }
            entries.take(count).forEach {
                Text("${format.format(java.util.Date(it.getLong("time")))} · ${it.getString("text")}", style = MaterialTheme.typography.bodySmall)
            }
            if (count < entries.size) BoardButton(tone = ActionTone.Quiet, onClick = { count += 8 }) { Text("更多记录") }
        }
    }
}

@Composable
private fun Simulation(rules: List<RuleItem>, snapshot: TelemetrySnapshot) {
    var soc by remember { mutableStateOf((snapshot.capacity ?: 50).toString()) }
    var temp by remember { mutableStateOf((snapshot.shellTempC ?: 35.0).toString()) }
    var hour by remember { mutableStateOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY).toString()) }
    var app by remember { mutableStateOf("") }
    var power by remember { mutableStateOf("65") }
    var original by remember { mutableStateOf(true) }
    var protocol by remember { mutableStateOf("6") }
    var lit by remember { mutableStateOf(true) }
    var connected by remember { mutableStateOf(false) }
    var change by remember { mutableStateOf("0") }
    var rise by remember { mutableStateOf("0") }
    var wait by remember { mutableStateOf("10") }
    var result by remember(rules) { mutableStateOf<EvalResult?>(null) }
    var time by remember(rules) { mutableLongStateOf(0L) }
    var wasPlugged by remember(rules) { mutableStateOf(false) }
    Text("仅计算已启用规则，不下发指令。连续推进可验证滞回、延迟与接管。", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RuleNumber("SOC %", soc, Modifier.weight(1f)) { soc = it }
        RuleNumber("壳温 ℃", temp, Modifier.weight(1f)) { temp = it }
        RuleNumber("小时", hour, Modifier.weight(1f)) { hour = it }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip(connected, { connected = !connected }, if (connected) "已插线" else "未插线")
        Chip(lit, { lit = !lit }, if (lit) "亮屏" else "息屏")
        Chip(original, { original = !original }, if (original) "原厂" else "第三方")
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("6" to "UFCS","5" to "PPS","2" to "SUPERVOOC","1" to "VOOC","3" to "PD","0" to "USB").forEach { (code, name) ->
            Chip(protocol == code, { protocol = code }, name)
        }
    }
    BoardField(app, { app = it }, Modifier.fillMaxWidth(), singleLine = true, label = "前台应用包名")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RuleNumber("适配器 W", power, Modifier.weight(1f)) { power = it }
        RuleNumber("升温 ℃/分", rise, Modifier.weight(1f)) { rise = it }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RuleNumber("功率变化 ±W", change, Modifier.weight(1f)) { change = it }
        RuleNumber("推进秒数", wait, Modifier.weight(1f)) { wait = it }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BoardButton(tone = ActionTone.Primary, enabled = soc.toIntOrNull() in 0..100 && hour.toIntOrNull() in 0..23 &&
            temp.toDoubleOrNull()?.isFinite() == true && wait.toIntOrNull() in 0..86400 && power.toIntOrNull() in 0..1000,
            onClick = {
                val charger = when (protocol) {
                    "6" -> if (original) 4 else 3
                    "5" -> if (original) 1 else 2
                    "2" -> if (original) 5 else 6
                    else -> null
                }
                val input = TelemetrySnapshot(capacity = soc.toInt(), shellTempMilliC = (temp.toDouble() * 1000).toLong(),
                    protocolType = protocol, fastChargeClass = charger, usbOnline = connected,
                    adapterPower = (power.toInt() * 1000).toString())
                time += wait.toLong() * 1000
                val prev = result
                result = RuleEngine.evaluate(rules, input, prev?.nextLeases.orEmpty(), true, connected,
                    connected && !wasPlugged, lit, hour.toInt(), RuleSignals(time, app.trim(), rise.toDoubleOrNull(), change.toDoubleOrNull()),
                    prev?.runtime.orEmpty())
                wasPlugged = connected
            }) { Text("推进模拟") }
        BoardButton(tone = ActionTone.Quiet, onClick = { result = null; time = 0; wasPlugged = false }) { Text("重置") }
    }
    result?.let { run ->
        Text("模拟 ${time / 1000}s · ${run.commands.size} 个控制操作")
        rules.filter { it.id in run.activeRuleIds }.forEach { Text("命中 · ${it.name}") }
        rules.filter { run.runtime[it.id]?.pendingSince != null }.forEach { Text("延迟中 · ${it.name}") }
        run.conflicts.forEach { Text(it, color = MaterialTheme.colorScheme.primary) }
        run.nextLeases.values.forEach { Reading(it.targetKey, it.activeValue) }
        if (run.recording) Text("启用会话记录")
        if (run.overlay) Text("启用悬浮功率")
    }
}
