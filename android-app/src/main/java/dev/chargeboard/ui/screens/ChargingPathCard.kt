package dev.chargeboard.ui.screens

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.chargeboard.gateway.*
import dev.chargeboard.ui.components.ActionTone
import dev.chargeboard.ui.components.BoardButton
import dev.chargeboard.ui.components.TonalCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun watts(value: Double?) = value?.takeIf { it.isFinite() }?.let { "%.2f W".format(it) } ?: "—"
internal fun wallTime(ms: Long) = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(ms))

@Composable
internal fun ChargingPathCard(s: TelemetrySnapshot, link: LinkState) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    var all by rememberSaveable { mutableStateOf(false) }
    val group = s.groups[s.currentGroup]
    val clients = group?.enabledClients().orEmpty()
    val path = s.path
    val events = link.events
    val cable = events.lastOrNull { it.cable != null }
    val impedance = events.lastOrNull { it.impedance != null }
    val active = group?.actualSource
    val gap = s.inputDifferenceW
    fun power(mw: Int?) = watts(mw?.takeIf { it > 0 }?.div(1000.0))
    fun client(key: String) = clients[key]?.let { "$it mA · " + if (active == key) "当前生效" else "参与仲裁" }
        ?: if (active == key) "当前生效" else if (group?.status != null) "未见启用票" else "未取得明细"

    TonalCard(
        title = "供电路径与协商",
        subtitle = listOfNotNull(s.adapterKind, s.activeProtocolLabel, active).joinToString(" · "),
        trailing = { BoardButton(tone = ActionTone.Quiet, onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "展开") } },
    ) {
        Reading("输入 → 电池", "${watts(s.usbWatts)} → ${watts(s.netWatts)}")
        Reading("旁路 PLC", plcDescription(s.plcStatus))
        if (!expanded) return@TonalCard
        Reading("适配器 / 设备", "${s.adapterWattsLabel ?: "—"} / ${power(path.deviceMw)}")
        Reading("协议仲裁 / 系统显示", "${power(s.cpaPower?.toIntOrNull())} / ${power(path.uiMw)}")
        Reading("USB 上报电流上限", s.usbCurrentMaxUa?.takeIf { it > 0 }?.let { "${it / 1000} mA" } ?: "—")
        Reading("输入减净充入", watts(gap) + if (gap != null && gap < 0) " · 读数不同步或量程不一致" else "")
        Text("差额包含系统负载、转换损耗和采样误差。电池负值代表净放电。", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Reading("旁路设置 / Buck 票", "${when (s.bypassRequest) { true -> "开"; false -> "关"; null -> "—" }} / ${s.groups["PLC_FORCE_BUCK"]?.actualValue ?: "—"}")
        Reading("电池实测", s.batteryCurrentMa?.let {
            when { it < 0 -> "净充入 ${-it} mA"; it > 0 -> "净放电 $it mA"; else -> "本次读数为零" }
        } ?: "未上报")
        if (s.bypassRequest == true && s.plcStatus != 3)
            Text("已请求旁路，尚未确认驱动启用。", color = MaterialTheme.colorScheme.primary)
        HorizontalDivider()
        Reading("线材标记", cable?.cable ?: "本次观察未捕获 E-Marker")
        Reading("线材上限票", client("CABLE_MAX_VOTER"))
        Reading("路径阻抗票", client("IMP_VOTER"))
        Reading("最近路径阻抗", impedance?.let { "${it.impedance} mΩ · ${wallTime(it.timeMs)}" } ?: "未捕获")
        events.lastOrNull { it.pumpMv != null }?.let {
            Reading("最近 VAC / IIN", "${it.pumpMv} mV / ${it.pumpMa} mA · ${wallTime(it.timeMs)}")
        }
        Reading("插头方向 / 左右热敏", "${path.portDirection ?: "—"} · ${path.leftTemp ?: "—"} / ${path.rightTemp ?: "—"}")
        Reading("左右热敏电压", "${path.leftMv ?: "—"} / ${path.rightMv ?: "—"} mV")
        Text("阻抗包括接口及供电路径。驱动未上报时不估算线阻。", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("本次协商 · ${events.size} 条", style = MaterialTheme.typography.titleSmall)
        link.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (events.isEmpty()) Text("等待有线连接")
        events.takeLast(if (all) 160 else 5).asReversed().forEach { event ->
            Text("${wallTime(event.timeMs)}  ${event.label}", style = MaterialTheme.typography.bodySmall,
                color = if (event.abnormal) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        if (events.size > 5) BoardButton(tone = ActionTone.Quiet, onClick = { all = !all }) { Text(if (all) "仅最近五条" else "展开协商记录") }
    }
}
