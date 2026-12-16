package dev.chargeboard.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.history.HealthDay
import dev.chargeboard.history.HealthTrend
import dev.chargeboard.ui.components.ActionTone
import dev.chargeboard.ui.components.BoardButton
import dev.chargeboard.ui.components.TonalCard
import io.github.suqi8.coui.kmp.basic.Chip
import io.github.suqi8.coui.kmp.basic.Slider
import java.time.LocalDate
import kotlin.math.roundToInt

@Composable
fun HealthDaysCard(vm: BoardViewModel) {
    val gauge by vm.gauge.collectAsState()
    val days by vm.healthDays.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(true) }
    var period by rememberSaveable { mutableIntStateOf(30) }
    val trend = remember(days, period) {
        val start = LocalDate.now().minusDays(period.toLong() - 1)
        HealthTrend(days.filter { period == 0 || !it.date.isBefore(start) })
    }
    fun metric(key: String, unit: String = "") = gauge[key]?.let { "$it$unit" } ?: "—"
    fun scaled(key: String) = gauge[key]?.toLongOrNull()?.let { "%.1f".format(it / 1000.0) } ?: "—"
    TonalCard(title = "电量计与长期档案", subtitle = "左为驱动上报，右为系统或 UI 值",
        trailing = { BoardButton(tone = ActionTone.Quiet, onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "展开") } }) {
        Reading("SOC", "${metric("chip_soc", "%")} / ${metric("capacity", "%")}")
        Reading("SOH", "${metric("battery_soh", "%")} / ${metric("battery_ui_soh", "%")}")
        Reading("循环次数", "${metric("battery_cc")} / ${metric("battery_ui_cc")}")
        Reading("满充容量 mAh", "${metric("battery_fcc")} / ${scaled("charge_full")}")
        Reading("剩余容量 mAh", "${metric("battery_rm")} / ${scaled("charge_counter")}")
        Reading("电池电压 mV", "${metric("gauge_vbat")} / ${scaled("voltage_now")}")
        if (!expanded) return@TonalCard
        Reading("生产 / 首用日期", "${metric("battery_manu_date")} / ${metric("battery_first_usage_date")}")
        Reading("化学体系标识", metric("battery_chem_id"))
        Reading("历史 SOH 字段", metric("historic_soh_date"))
        Reading("深度放电计数", metric("deep_dischg_counts"))
        HorizontalDivider()
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(30, 90, 0).forEach { n ->
                Chip(selected = period == n, onClick = { period = n }, label = if (n == 0) "全部" else "近 $n 天")
            }
        }
        Text("有记录 ${trend.days.size} 天 · 打开档案或开启会话记录时按日留存", style = MaterialTheme.typography.bodySmall)
        if (trend.days.isEmpty()) return@TonalCard
        Reading("FCC 变化", trend.delta?.let { "%+d mAh".format(it) } ?: "需要两天以上数据")
        Reading("每百次循环", trend.per100?.let { "%+.1f mAh".format(it) } ?: "不足百次或存在档案变化")
        val e = trend.exposure
        Reading("电池 ≥40℃", "${duration(e.hot)} / ${duration(e.thermalMs)}")
        Reading("电量 ≥80%", "${duration(e.highSoc)} / ${duration(e.socMs)}")
        Reading("充入 / 放出", if (e.energyMs > 0) "%.2f / %.2f Wh".format(e.chargeWh, e.dischargeWh) else "暂无能量采样")
        Text("时长分母为会话中有读数的时间。充放电统计仅覆盖记录时段，最多延迟一分钟更新。",
            style = MaterialTheme.typography.bodySmall)
        trend.changes.takeLast(5).forEach { (date, reason) ->
            Text("$date · $reason", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
        }
        HealthPlot(trend.days)
    }
}

@Composable
private fun HealthPlot(days: List<HealthDay>) {
    var chosen by rememberSaveable { mutableStateOf("FCC") }
    var pos by remember(days) { mutableIntStateOf(days.lastIndex) }
    val point = days[pos]
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("FCC", "SOH", "循环次数", "深放计数").forEach { name ->
            Chip(selected = chosen == name, onClick = { chosen = name }, label = name)
        }
    }
    val samples = remember(days, chosen) { days.map {
        when (chosen) {
            "FCC" -> it.fcc
            "SOH" -> it.soh
            "循环次数" -> it.cycles
            else -> it.values["deep_dischg_counts"]?.toIntOrNull()
        }
    } }
    val valid = samples.filterNotNull()
    if (valid.isNotEmpty()) {
        val lo = valid.min()
        val hi = valid.max()
        val c = MaterialTheme.colorScheme
        Text("$chosen · $lo – $hi", style = MaterialTheme.typography.labelMedium)
        Canvas(Modifier.fillMaxWidth().height(96.dp)) {
            val start = days.first().date.toEpochDay()
            val span = (days.last().date.toEpochDay() - start).coerceAtLeast(1)
            fun x(i: Int) = 4.dp.toPx() + (size.width - 8.dp.toPx()) * (days[i].date.toEpochDay() - start) / span
            var previous: Offset? = null
            samples.forEachIndexed { i, value ->
                if (value == null) { previous = null; return@forEachIndexed }
                val ratio = if (hi == lo) 0.5f else (hi - value).toFloat() / (hi - lo)
                val p = Offset(x(i), 5.dp.toPx() + (size.height - 10.dp.toPx()) * ratio)
                previous?.let { drawLine(c.primary, it, p, 2.dp.toPx()) }
                drawCircle(c.primary, (if (i == pos) 4 else 2).dp.toPx(), p)
                previous = p
            }
            drawLine(c.onSurface, Offset(x(pos),0f), Offset(x(pos),size.height))
        }
    }
    if (days.size > 1) Slider(pos.toFloat(), { pos = it.roundToInt() }, valueRange = 0f..days.lastIndex.toFloat())
    Reading("${point.date}", "$chosen · ${samples[pos] ?: "—"}")
    Reading("当日固件", point.firmware.ifBlank { "未记录" })
    Reading("电量计 / UI 健康", "${point.values["battery_soh"] ?: "—"} / ${point.values["battery_ui_soh"] ?: "—"} %")
    Reading("深放计数", point.values["deep_dischg_counts"] ?: "—")
}
