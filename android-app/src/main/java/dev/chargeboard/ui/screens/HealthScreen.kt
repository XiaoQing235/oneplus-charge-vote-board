package dev.chargeboard.ui.screens

import dev.chargeboard.ui.BoardPage
import dev.chargeboard.ui.components.ActionTone
import dev.chargeboard.ui.components.BoardButton

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import dev.chargeboard.ui.components.PowerTrendChart
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.ui.components.TonalCard
import dev.chargeboard.ui.theme.LocalSemanticColors

@Composable
internal fun HealthScreen(vm: BoardViewModel, page: BoardPage) {
    val metrics by vm.healthMetrics.collectAsState()
    val healthStatus by vm.healthStatus.collectAsState()
    val semantic = LocalSemanticColors.current

    LaunchedEffect(page) {
        if (page == BoardPage.Trends || page == BoardPage.Battery) vm.loadHealth()
        if (page == BoardPage.Vendor && vm.archive.value == null) vm.loadArchive()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (page == BoardPage.Replay) item(key = "replay") { ReplayCard(vm) }

        if (page == BoardPage.Vendor) item(key = "charge-history") {
            val archive by vm.archive.collectAsState()
            val message by vm.archiveMessage.collectAsState()
            val sessions = archive?.sessions.orEmpty()
            var selected by rememberSaveable { mutableStateOf<Long?>(null) }
            val index = sessions.indexOfFirst { it.first().timeMs == selected }.coerceAtLeast(0)
            TonalCard(title = "充电历史", icon = Icons.Rounded.MonitorHeart, trailing = {
                BoardButton(tone = ActionTone.Quiet, onClick = vm::loadArchive, enabled = message != "读取中…") {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                    Text(if (archive == null) "读取" else "刷新")
                }
            }) {
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
                val points = sessions.getOrNull(index)
                if (points == null) {
                    Text(if (archive == null) "厂商电池日志 · 最近 20 段，最多 7200 条采样" else "暂无有线充电记录",
                        style = MaterialTheme.typography.bodySmall)
                } else {
                    val start = points.first()
                    val end = points.last()
                    val date = remember { java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        BoardButton(tone = ActionTone.Quiet, enabled = index < sessions.lastIndex, onClick = { selected = sessions[index + 1].first().timeMs }) { Text("更早") }
                        Text("${index + 1} / ${sessions.size}", style = MaterialTheme.typography.labelLarge)
                        BoardButton(tone = ActionTone.Quiet, enabled = index > 0, onClick = { selected = sessions[index - 1].first().timeMs }) { Text("更新") }
                    }
                    Text("${date.format(java.util.Date(start.timeMs))} 至 ${date.format(java.util.Date(end.timeMs))}",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("${start.soc}% → ${end.soc}%  ·  ${points.mapNotNull { it.protocol }.distinct().joinToString(" / ")}",
                        style = MaterialTheme.typography.titleMedium)
                    Text("最高电池温度 %.1f℃ · 最高壳温 %.1f℃".format(points.maxOf { it.batteryTempC!! }, points.maxOf { it.shellTempC!! }),
                        style = MaterialTheme.typography.bodySmall)
                    androidx.compose.runtime.key(start.timeMs) { PowerTrendChart(points) }
                }
            }
        }
        // 1. Battery Health & Interface Telemetry Bento Grid
        if (page == BoardPage.Battery) item {
            TonalCard(
                title = "电量计健康与接口档案",
                subtitle = "电量计、循环次数、SOH、Type-C 热敏与故障码",
                icon = Icons.Rounded.MonitorHeart,
                trailing = {
                    BoardButton(tone = ActionTone.Quiet, onClick = { vm.loadHealth() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("刷新")
                    }
                },
            ) {
                if (healthStatus.isNotBlank()) {
                    Text(if (healthStatus == "读取中") "正在读取电量计健康数据…" else healthStatus,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (metrics.isNotEmpty()) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns = if (maxWidth >= 370.dp * LocalDensity.current.fontScale) 2 else 1
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            metrics.dropLast(1).chunked(columns).forEach { pair ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    pair.forEach { m ->
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = if (m.isWarning) semantic.warnContainer.copy(alpha = 0.6f)
                                            else MaterialTheme.colorScheme.surfaceContainerLow,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Column(modifier = Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(m.title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                Text(
                                                    m.value,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                                m.progress?.let { p ->
                                                    LinearProgressIndicator(
                                                        progress = { p },
                                                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp)),
                                                        strokeCap = StrokeCap.Round,
                                                    )
                                                }
                                                if (!m.subtitle.isNullOrBlank()) {
                                                    Text(m.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // Full-width Fault Diagnosis Banner
                    metrics.lastOrNull()?.let { fault ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (fault.isWarning) semantic.dangerContainer else semantic.okContainer,
                            contentColor = if (fault.isWarning) semantic.onDangerContainer else semantic.onOkContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    if (fault.isWarning) Icons.Rounded.WarningAmber else Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${fault.title} · ${fault.value}", style = MaterialTheme.typography.titleSmall)
                                    if (!fault.subtitle.isNullOrBlank()) {
                                        Text(fault.subtitle, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (page == BoardPage.Trends) item(key = "health-days") { HealthDaysCard(vm) }
        if (page == BoardPage.Curves) item(key = "curves") { CurveCard(vm) }
    }
}
