package dev.chargeboard.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.ui.components.StatusPill
import dev.chargeboard.ui.components.TonalCard
import dev.chargeboard.ui.theme.LocalSemanticColors
import dev.chargeboard.ui.theme.MonoStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthScreen(vm: BoardViewModel) {
    val snap by vm.snapshot.collectAsState()
    val metrics by vm.healthMetrics.collectAsState()
    val curves by vm.curves.collectAsState()
    val semantic = LocalSemanticColors.current

    LaunchedEffect(Unit) { vm.loadHealth() }

    var branchKey by remember { mutableStateOf("oplus") }
    var pinnedCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var dtCompareResult by remember { mutableStateOf<Triple<Boolean, String, List<Long>>?>(null) }

    val branch = curves[branchKey]
    val liveCell = remember(branch, snap.capacity, snap.shellTempC) {
        branch?.let { HardwareRepo.findActiveCurveCell(it, snap.capacity, snap.shellTempC) }
    }
    val activeCell = pinnedCell ?: liveCell ?: (0 to 4)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "replay") { ReplayCard(vm) }

        item(key = "charge-history") {
            val archive by vm.archive.collectAsState()
            val message by vm.archiveMessage.collectAsState()
            val sessions = archive?.sessions.orEmpty()
            var selected by rememberSaveable { mutableStateOf<Long?>(null) }
            val index = sessions.indexOfFirst { it.first().timeMs == selected }.coerceAtLeast(0)
            TonalCard(title = "充电历史", icon = Icons.Rounded.MonitorHeart, trailing = {
                TextButton(onClick = vm::loadArchive, enabled = message != "读取中…") {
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
                        TextButton(enabled = index < sessions.lastIndex, onClick = { selected = sessions[index + 1].first().timeMs }) { Text("更早") }
                        Text("${index + 1} / ${sessions.size}", style = MaterialTheme.typography.labelLarge)
                        TextButton(enabled = index > 0, onClick = { selected = sessions[index - 1].first().timeMs }) { Text("更新") }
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
        item {
            TonalCard(
                title = "电量计健康与接口档案",
                subtitle = "双电芯、循环次数、SOH、Type-C 热敏与故障码",
                icon = Icons.Rounded.MonitorHeart,
                trailing = {
                    TextButton(onClick = { vm.loadHealth() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("刷新")
                    }
                },
            ) {
                if (metrics.isEmpty()) {
                    Text("正在读取电量计健康数据…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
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

        // 2. UFCS 42-Cell Interactive Heatmap Matrix
        if (branch != null) {
            item {
                val maxCurrentInBranch = remember(branch) {
                    branch.grid.flatten().flatten().maxOfOrNull { it.currentMa }?.coerceAtLeast(1000L) ?: 9100L
                }
                TonalCard(
                    title = "UFCS 充电曲线热力矩阵 (42 格)",
                    subtitle = "每格直显峰值电流 (A)，点选查看步进五元组并与本机设备树比对",
                    icon = Icons.Rounded.GridOn,
                ) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        listOf("oplus" to "原厂充电器", "third" to "第三方 UFCS").forEachIndexed { i, (k, label) ->
                            SegmentedButton(
                                selected = branchKey == k,
                                onClick = {
                                    branchKey = k
                                    dtCompareResult = null
                                },
                                shape = SegmentedButtonDefaults.itemShape(i, 2),
                                label = { Text(label) },
                            )
                        }
                    }
                    FilterChip(
                        selected = pinnedCell == null,
                        onClick = {
                            pinnedCell = null
                            dtCompareResult = null
                        },
                        leadingIcon = { Icon(Icons.Rounded.MyLocation, contentDescription = null, modifier = Modifier.size(15.dp)) },
                        label = { Text("实时") },
                    )

                    Column(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                            .width(348.dp * LocalDensity.current.fontScale),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        // Column header (Temperature bands)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                "SOC\\℃",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.width(48.dp * LocalDensity.current.fontScale),
                            )
                            for (j in 0 until 7) {
                                Text(
                                    "${branch.tempBoundsDeciC[j] / 10}°+",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        // 6x7 Heatmap Grid
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            for (i in 0 until 6) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        "≤${branch.socBounds[i + 1]}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.width(48.dp * LocalDensity.current.fontScale),
                                    )
                                    for (j in 0 until 7) {
                                        val cell = branch.grid[i][j]
                                        val peakMa = cell.maxOfOrNull { it.currentMa } ?: 0L
                                        val ratio = (peakMa.toFloat() / maxCurrentInBranch.toFloat()).coerceIn(0f, 1f)
                                        val isSelected = activeCell == (i to j)
                                        val isLive = liveCell == (i to j)
                                        val heatBg = lerp(
                                            MaterialTheme.colorScheme.surfaceContainerLow,
                                            if (ratio > 0.65f) semantic.temp.copy(alpha = 0.35f)
                                            else MaterialTheme.colorScheme.primary.copy(alpha = 0.32f),
                                            ratio.coerceAtLeast(0.12f),
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else heatBg,
                                            contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                            border = when {
                                                isLive -> BorderStroke(2.dp, semantic.temp)
                                                isSelected -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                                else -> null
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(40.dp * LocalDensity.current.fontScale)
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable {
                                                    pinnedCell = i to j
                                                    dtCompareResult = null
                                                },
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = "%.1f".format(peakMa / 1000.0),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = if (isSelected || isLive) FontWeight.Bold else FontWeight.Medium,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Selected cell structured 5-tuple table
                    val selRows = branch.grid[activeCell.first][activeCell.second]
                    val socText = "${branch.socBounds[activeCell.first]}–${branch.socBounds[activeCell.first + 1]}%"
                    val tempText = "%.0f–%.0f℃".format(branch.tempBoundsDeciC[activeCell.second] / 10.0, branch.tempBoundsDeciC[activeCell.second + 1] / 10.0)

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text("所选格：SOC $socText · 壳温 $tempText", style = MaterialTheme.typography.titleSmall)
                            Text("共 ${selRows.size} 级步进电流台阶（橙框 = 实时温区）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        FilledTonalButton(onClick = {
                            val expected = selRows.flatMap { listOf(it.targetMv, it.cutoffMv, it.currentMa, it.flag, it.holdSec) }
                            vm.compareCurveWithDeviceTree(branchKey, activeCell.first, activeCell.second, expected) { same, rel, actual ->
                                dtCompareResult = Triple(same, rel, actual)
                            }
                        }) {
                            Icon(Icons.Rounded.Compare, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("设备树校验")
                        }
                    }

                    Column(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                            .width(348.dp * LocalDensity.current.fontScale),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        // Structured table header
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                Text("#", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(24.dp))
                                Text("目标 mV", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                                Text("截止 mV", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                                Text("限流 mA", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                                Text("标志", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.6f))
                                Text("保持 s", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.7f))
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            selRows.forEachIndexed { idx, row ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (idx % 2 == 0) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent)
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                ) {
                                    Text("${idx + 1}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(24.dp))
                                    Text("${row.targetMv}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    Text("${row.cutoffMv}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    Text("${row.currentMa}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                                    Text("${row.flag}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.6f))
                                    Text("${row.holdSec}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.7f))
                                }
                            }
                        }
                    }

                    dtCompareResult?.let { (same, relPath, actual) ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (same) semantic.okContainer else semantic.warnContainer,
                            contentColor = if (same) semantic.onOkContainer else semantic.onWarnContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    if (same) "校验一致 · 本机设备树与固件基线完全吻合" else "存在差异 · 本机设备树数值已变更",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(relPath, style = MonoStyle)
                                if (!same) {
                                    Text("本机 u32: ${actual}", style = MonoStyle)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
