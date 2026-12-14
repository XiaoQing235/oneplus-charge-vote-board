package dev.chargeboard.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.gateway.PinnedControl
import dev.chargeboard.gateway.VotableInfo
import dev.chargeboard.gateway.jsonObj
import dev.chargeboard.ui.components.CompactSliderControl
import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.ui.components.PowerTrendChart
import dev.chargeboard.ui.components.StatusPill
import dev.chargeboard.ui.components.TonalCard
import dev.chargeboard.ui.components.VotableDetailSheet
import dev.chargeboard.ui.components.fmtW
import dev.chargeboard.ui.theme.LocalSemanticColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChargingOverview(snap: TelemetrySnapshot) {
    val colors = MaterialTheme.colorScheme
    val semantic = LocalSemanticColors.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val status = when (snap.batteryStatus?.lowercase()) {
        "charging" -> "充电中"
        "discharging" -> "放电中"
        "not charging" -> "未充电"
        "full" -> "已充满"
        "unknown", null -> "状态未知"
        else -> snap.batteryStatus.orEmpty()
    }
    TonalCard {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Bolt, null, tint = colors.primary)
                Text(status, style = MaterialTheme.typography.titleMedium)
            }
            StatusPill(
                text = snap.activeProtocolLabel,
                containerColor = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer,
                dotColor = if (snap.usbOnline) semantic.ok else null,
            )
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column {
                Text("电池净功率", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text(fmtW(snap.netWatts), style = MaterialTheme.typography.displaySmall, color = colors.primary)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("剩余电量", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text(snap.capacity?.let { "$it%" } ?: "—", style = MaterialTheme.typography.headlineMedium)
            }
        }
        snap.capacity?.let { soc ->
            LinearProgressIndicator(
                progress = { (soc / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                strokeCap = StrokeCap.Round,
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val count = when {
                maxWidth >= 336.dp * LocalDensity.current.fontScale -> 4
                maxWidth >= 162.dp * LocalDensity.current.fontScale -> 2
                else -> 1
            }
            val readings = listOf(
                "电池" to (snap.batteryTempC?.let { "%.1f℃".format(it) } ?: "—"),
                "机身" to (snap.shellTempC?.let { "%.1f℃".format(it) } ?: "—"),
                "适配器" to (snap.adapterWattsLabel ?: "—"),
                "USB 输入" to fmtW(snap.usbWatts),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                readings.chunked(count).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { (label, value) ->
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                                val hot = label == "机身" && (snap.shellTempC ?: 0.0) >= 40
                                Text(value, style = MaterialTheme.typography.titleSmall, color = if (hot) semantic.temp else colors.onSurface)
                            }
                        }
                    }
                }
            }
        }
        if (snap.usbReadingInconsistent) {
            Text("USB 电流上报为零，与电池净充入不符，输入功率暂不可用。", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("电气与热控明细", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "收起" else "展开")
        }
        if (expanded) {
            Reading("电池电压 / 电流", listOf(snap.batteryVolts?.let { "%.3f V".format(it) }, snap.batteryAmps?.let { "%.2f A".format(it) }).joinToString("  ·  ") { it ?: "—" })
            Reading("USB 电压 / 电流", listOf(snap.usbVolts?.let { "%.2f V".format(it) }, snap.usbAmps?.let { "%.2f A".format(it) }).joinToString("  ·  ") { it ?: "—" })
            if (snap.efficiencyPct.isFinite()) Reading("净功率 / 输入", "%.0f%%".format(snap.efficiencyPct))
            Reading("USB 类型", snap.selectedUsbType ?: "未识别")
            Reading("协议上报码", snap.protocolType ?: "—")
            Reading("快充分类码", snap.fastChargeClass?.toString() ?: "—")
            val currentGroup = when (snap.activeProtocolLabel) {
                "UFCS" -> "UFCS_CURR"
                "PPS" -> "PPS_CURR"
                "SUPERVOOC", "VOOC" -> "VOOC_CURR"
                else -> "WIRED_FCC"
            }
            snap.groups[currentGroup]?.let { group ->
                Reading("电流投票组", currentGroup)
                if (group.forceActive) {
                    Reading("外部强制", group.forceVal?.let { "$it mA" } ?: "未上报")
                } else {
                    Reading("生效投票", group.effectiveClient ?: "未上报")
                    Reading("仲裁电流", group.effectiveValue?.let { "$it mA" } ?: "未上报")
                }
            }
            Reading("热控场景", snap.policyCategory ?: "—")
            Reading("场景档 / 策略档", "G${snap.policyGear ?: "—"}  ·  ${snap.policyCharge ?: "—"}")
            Reading("CoolDown", snap.coolDown?.toString() ?: "—")
        }
    }
}

@Composable
private fun Reading(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(0.4f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(0.6f), style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    vm: BoardViewModel,
    onExportJson: (String, String) -> Unit,
) {
    val snap by vm.snapshot.collectAsState()
    val history by vm.history.collectAsState()
    val connected by vm.connected.collectAsState()
    val pins by vm.pinnedControls.collectAsState()
    val pinValues by vm.pinValues.collectAsState()
    val comparing by vm.comparing.collectAsState()
    val compareStatus by vm.compareStatus.collectAsState()
    val recordLeft by vm.recordingLeftSec.collectAsState()
    val recordedCount by vm.recordedCount.collectAsState()

    val semantic = LocalSemanticColors.current
    val clipboard = LocalClipboardManager.current
    var activeVotable by remember { mutableStateOf<VotableInfo?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Live arbitration & health banner
        item {
            val (bannerText, bannerBg, bannerFg, actionText, onBannerAction) = when {
                !connected -> BannerSpec(
                    "内置网关未连接 · 请检查 Root 授权",
                    semantic.dangerContainer,
                    semantic.onDangerContainer,
                    "重试连接",
                ) { vm.connectAndRefresh() }
                snap.hasFault -> BannerSpec(
                    "驱动故障告警：${HardwareRepo.decodeFaults(snap.notifyCode, false).joinToString("、")}",
                    semantic.dangerContainer,
                    semantic.onDangerContainer,
                    null,
                    null,
                )
                snap.forced.isNotEmpty() -> BannerSpec(
                    "已强制 ${snap.forced.size} 组 · ${snap.forced.keys.joinToString(" / ")}",
                    semantic.warnContainer,
                    semantic.onWarnContainer,
                    "全部释放",
                ) { vm.callOp("释放全部强制", "release_all", jsonObj("forceWrite" to true), "将释放全部投票组的外部强制值，交还原厂仲裁。") }
                snap.isThermalThrottled -> BannerSpec(
                    "温控限流生效中 · CoolDown ${snap.coolDown} 档",
                    semantic.warnContainer,
                    semantic.onWarnContainer,
                    null,
                    null,
                )
                snap.isStepThrottled -> BannerSpec(
                    "曲线步进限流中 · 由电池 SOC 与温度查表控制",
                    semantic.warnContainer,
                    semantic.onWarnContainer,
                    null,
                    null,
                )
                snap.timestampMs == 0L -> BannerSpec(
                    "等待首次硬件采样…",
                    MaterialTheme.colorScheme.surfaceContainerHigh,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    "立即采样",
                ) { vm.sampleNow(true) }
                else -> BannerSpec(
                    "原厂仲裁 · 采样耗时 ${snap.durationMs} ms",
                    semantic.okContainer,
                    semantic.onOkContainer,
                    null,
                    null,
                )
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = bannerBg,
                contentColor = bannerFg,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    if (actionText != null && onBannerAction != null) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = bannerFg.copy(alpha = 0.14f),
                            modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onBannerAction),
                        ) {
                            Text(
                                text = actionText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
        }

        item(key = "overview") {
            ChargingOverview(snap)
        }

        // 3. Interactive Dual-Axis Trend Chart
        item {
            TonalCard(
                title = "功率与壳温",
                icon = Icons.AutoMirrored.Rounded.ShowChart,
                trailing = {
                    TextButton(onClick = { vm.sampleNow(true) }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("刷新")
                    }
                },
            ) {
                PowerTrendChart(samples = history)
            }
        }

        // 4. Interactive Power Attribution (Clickable Votables)
        item {
            val displayGroups = remember(snap.groups, snap.forced) {
                val ordered = (snap.forced.keys + HardwareRepo.keyVotables + snap.groups.keys).distinct()
                ordered.mapNotNull { snap.groups[it] }
            }
            var showAll by rememberSaveable { mutableStateOf(false) }
            val visible = if (showAll) displayGroups else displayGroups.filter {
                it.name in HardwareRepo.keyVotables || it.name in snap.forced
            }
            TonalCard(
                title = "功率归因投票器",
                subtitle = "点击任意行查看所有投票源或调值",
                icon = Icons.Rounded.Equalizer,
                trailing = {
                    Text(
                        "${snap.groups.size} 组",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                },
            ) {
                if (displayGroups.isEmpty()) {
                    Text("等待投票组读数…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        visible.forEachIndexed { idx, info ->
                            val meta = HardwareRepo.votableMetas[info.name]
                            val isBottleneck = info.effectiveClient?.contains("THERM", true) == true ||
                                info.effectiveClient?.contains("STEP", true) == true ||
                                info.effectiveClient?.contains("COOL", true) == true
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        vm.fetchVotableDetail(info.name) { full -> activeVotable = full }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(meta?.label ?: info.name, style = MaterialTheme.typography.titleSmall)
                                    val source = if (info.forceActive) "外部强制" else info.effectiveClient ?: "无生效票"
                                    Text(
                                        listOfNotNull(info.name.takeIf { meta != null }, source).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = when {
                                            info.forceActive -> semantic.danger
                                            isBottleneck -> semantic.temp
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                                val value = if (info.forceActive) info.forceVal ?: info.effectiveValue else info.effectiveValue
                                Text(
                                    text = "${value ?: "—"} ${meta?.unit.orEmpty()}".trim(),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (info.forceActive) semantic.danger else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            if (idx < visible.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            }
                        }
                        if (showAll || visible.size < displayGroups.size) {
                            TextButton(onClick = { showAll = !showAll }, modifier = Modifier.fillMaxWidth()) {
                                Text(if (showAll) "只看关键组" else "查看全部 ${displayGroups.size} 组")
                            }
                        }
                    }
                }

                // Compact boot/driver verification strip
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "驱动 ${snap.slots.driverId ?: "—"}  ·  热控 ${snap.slots.activePreset ?: "—"}  ·  只读绑定 ${snap.slots.readonlyBind ?: "—"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }
        }

        // 5. Pinned quick controls from Workshop
        if (pins.isNotEmpty()) {
            item {
                TonalCard(
                    title = "固定快捷面板",
                    subtitle = "在「规则工坊」可增删与排序",
                    icon = Icons.Rounded.PushPin,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        pins.forEach { pin ->
                            PinnedControlRow(
                                pin = pin,
                                liveValue = resolvePinValue(pin, pinValues, snap.forced),
                                onRun = { value, release -> vm.executePinnedControl(pin, value, release) },
                            )
                        }
                    }
                }
            }
        }

        // 6. Screen-On / Screen-Off Comparison & Timed Recording
        item {
            TonalCard(
                title = "亮屏 / 息屏对照测试",
                subtitle = "亮屏充电 20s → 手动息屏 20s → 自动汇总",
                icon = Icons.AutoMirrored.Rounded.CompareArrows,
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = compareStatus,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.triggerComparison(true) }, enabled = !comparing) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("开始对照")
                    }
                    if (comparing) {
                        FilledTonalButton(onClick = { vm.triggerComparison(false) }) { Text("停止") }
                    }
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString(vm.getComparisonSummary()))
                        vm.emitMessage("已复制摘要文本")
                    }) { Text("复制摘要") }
                    OutlinedButton(onClick = {
                        onExportJson(vm.getComparisonJson(), "charge-compare.json")
                    }) { Text("导出 JSON") }
                }
            }
        }

        item {
            TonalCard(
                title = "限时数据采样",
                subtitle = if (recordLeft > 0) "采集中 · 剩余 ${recordLeft}s（已录 $recordedCount 帧）" else "已录制 $recordedCount 帧",
                icon = Icons.Rounded.Timer,
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 60, 120).forEach { sec ->
                        FilledTonalButton(onClick = { vm.startRecording(sec) }) { Text("${sec}s") }
                    }
                    OutlinedButton(
                        onClick = { onExportJson(vm.getRecordedJson(), "charge-samples.json") },
                        enabled = recordedCount > 0,
                    ) { Text("导出采样") }
                }
            }
        }
    }

    activeVotable?.let { info ->
        VotableDetailSheet(
            info = info,
            onDismiss = { activeVotable = null },
            onForce = { v -> vm.sendBatch("强控 ${info.name}", listOf(HardwareRepo.groupOp("force", info.name, v)), dangerous = true) },
            onRelease = { vm.sendBatch("释放 ${info.name}", listOf(HardwareRepo.groupOp("release", info.name))) },
            onVote = if (info.canVote) { v ->
                if (info.name == "PLC_FORCE_BUCK") {
                    vm.sendBatch("PLC 用户票", listOf(HardwareRepo.groupOp("vote", info.name, v)))
                } else {
                    vm.callOp("普通票 ${info.name}", "vote", jsonObj("group" to info.name, "value" to v, "opaque" to true), "发送原始投票载荷：$v")
                }
            } else null,
            onPin = {
                val cur = vm.pinnedControls.value.toMutableList()
                val meta = HardwareRepo.votableMetas[info.name]
                cur += PinnedControl(
                    id = "pin_${System.currentTimeMillis()}",
                    name = meta?.label ?: info.name,
                    kind = 1,
                    high = (meta?.max ?: 5000).toString(),
                    low = (meta?.min ?: 0).toString(),
                    unit = meta?.unit.orEmpty(),
                    action = HardwareRepo.groupOp("force", info.name, 1),
                )
                vm.savePinnedControls(cur)
                vm.emitMessage("已固定 ${info.name} 到仪表盘")
            },
        )
    }
}

private data class BannerSpec(
    val text: String,
    val bg: androidx.compose.ui.graphics.Color,
    val fg: androidx.compose.ui.graphics.Color,
    val actionLabel: String?,
    val onAction: (() -> Unit)?,
)

private fun resolvePinValue(pin: PinnedControl, pinValues: Map<String, String>, forced: Map<String, Int>): String {
    val act = pin.action ?: return "宏 (${pin.macro.size} 步)"
    val key = act.optString("key")
    if (key.isNotBlank()) return pinValues[key] ?: "—"
    val grp = act.optString("group")
    return forced[grp]?.toString() ?: "原厂"
}

@Composable
private fun PinnedControlRow(
    pin: PinnedControl,
    liveValue: String,
    onRun: (String, Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(pin.name, style = MaterialTheme.typography.titleSmall)
                    Text("当前: $liveValue", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when (pin.kind) {
                    0 -> Switch(
                        checked = liveValue == pin.high,
                        onCheckedChange = { checked -> onRun(if (checked) pin.high else pin.low, !checked) },
                    )
                    3 -> FilledTonalButton(onClick = { onRun("", false) }) { Text("执行组合") }
                    2 -> FilledTonalButton(onClick = { onRun(pin.high, false) }) { Text("执行") }
                }
            }
            if (pin.kind == 1) {
                val lo = pin.low.toIntOrNull() ?: 0
                val hi = (pin.high.toIntOrNull() ?: 100).coerceAtLeast(lo + 1)
                var current by remember(pin.id, liveValue) { mutableStateOf(liveValue.toIntOrNull()?.coerceIn(lo, hi) ?: lo) }
                CompactSliderControl(
                    label = "目标值",
                    value = current,
                    range = lo..hi,
                    step = ((hi - lo) / 40).coerceAtLeast(1),
                    unit = pin.unit,
                    onValueChange = { current = it },
                )
                FilledTonalButton(onClick = { onRun(current.toString(), false) }, modifier = Modifier.align(Alignment.End)) {
                    Text("应用")
                }
            }
        }
    }
}
