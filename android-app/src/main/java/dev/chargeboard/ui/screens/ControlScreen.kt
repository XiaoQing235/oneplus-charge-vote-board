package dev.chargeboard.ui.screens

import dev.chargeboard.ui.BoardPage

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ElectricalServices
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.gateway.CHG_BASE
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.ui.components.CompactSliderControl
import dev.chargeboard.ui.components.StatusPill
import dev.chargeboard.ui.components.TextViewerSheet
import dev.chargeboard.ui.components.TonalCard
import dev.chargeboard.ui.theme.LocalSemanticColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ControlScreen(vm: BoardViewModel, page: BoardPage) {
    val snap by vm.snapshot.collectAsState()
    val semantic = LocalSemanticColors.current

    val limitState = remember(snap.chgUpLimit) { HardwareRepo.parseChgUpLimit(snap.chgUpLimit) }
    val slowState = remember(snap.slowChgEn) { HardwareRepo.parseSlowChg(snap.slowChgEn) }

    var customLimit by remember { mutableIntStateOf(90) }
    var rechargePct by remember { mutableIntStateOf(80) }
    var slowWatts by remember { mutableIntStateOf(25) }
    var slowPct by remember { mutableIntStateOf(100) }
    var coolDownLevel by remember { mutableIntStateOf(0) }
    var initializedFromDevice by remember { mutableStateOf(false) }

    LaunchedEffect(limitState, slowState, snap.coolDown) {
        if (!initializedFromDevice && (limitState != null || slowState != null || snap.coolDown != null)) {
            limitState?.let {
                customLimit = it.limitPct.coerceIn(50, 100)
                rechargePct = it.resumePct.coerceIn(0, 99)
            }
            slowState?.let {
                slowWatts = it.watts.coerceIn(1, 100)
                slowPct = it.percent.coerceIn(1, 100)
            }
            snap.coolDown?.let { coolDownLevel = it.coerceIn(0, 27) }
            initializedFromDevice = true
        }
    }

    var selectedGroup by remember { mutableStateOf("UFCS_CURR") }
    val groupMeta = HardwareRepo.votableMetas[selectedGroup]!!
    var groupSliderVal by remember(selectedGroup) {
        mutableIntStateOf(
            snap.forced[selectedGroup]?.coerceIn(groupMeta.min, groupMeta.max)
                ?: snap.groups[selectedGroup]?.effectiveValue?.coerceIn(groupMeta.min, groupMeta.max)
                ?: ((groupMeta.min + groupMeta.max) / 2),
        )
    }
    var groupTextVal by remember(selectedGroup) { mutableStateOf(groupSliderVal.toString()) }
    var journalText by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Charge Limit & Recharge
        if (page == BoardPage.Limit) item {
            TonalCard(
                title = "充电上限保护",
                subtitle = limitState?.let {
                    if (it.enabled) "上限 ${it.limitPct}% · 回充 ${it.resumePct}%（驱动与 Settings 联动）"
                    else "当前未启用上限保护（Settings ${snap.settings["regular_charge_protection_open_power_level"] ?: "—"}%）"
                } ?: "等待读取驱动五字段…",
                icon = Icons.Rounded.BatteryChargingFull,
                trailing = {
                    StatusPill(
                        text = if (limitState?.enabled == true) "${limitState.limitPct}%" else "未开启",
                        containerColor = if (limitState?.enabled == true) semantic.okContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (limitState?.enabled == true) semantic.onOkContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(80, 85, 90, 95, 0).forEach { pct ->
                        val active = if (pct == 0) limitState?.enabled == false else (limitState?.enabled == true && limitState.limitPct == pct)
                        FilterChip(
                            selected = active,
                            onClick = {
                                runCatching { HardwareRepo.buildChgUpLimitOps(snap.chgUpLimit, pct) }
                                    .onSuccess { ops -> vm.sendBatch(if (pct == 0) "关闭充电上限" else "设置上限 $pct%", ops) }
                                    .onFailure { vm.emitMessage(it.message ?: "无法写入") }
                            },
                            label = { Text(if (pct == 0) "关闭" else "$pct%") },
                        )
                    }
                }
                CompactSliderControl("自定义上限", customLimit, 50..100, step = 1, unit = "%", onValueChange = { customLimit = it })
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(onClick = {
                        runCatching { HardwareRepo.buildChgUpLimitOps(snap.chgUpLimit, customLimit) }
                            .onSuccess { vm.sendBatch("应用自定义上限 $customLimit%", it) }
                            .onFailure { vm.emitMessage(it.message ?: "无法写入") }
                    }) { Text("应用上限 $customLimit%") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                CompactSliderControl("回充门限 (rechg_soc)", rechargePct, 0..99, step = 1, unit = "%", onValueChange = { rechargePct = it })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { vm.sendBatch("启用回充门限 $rechargePct%", listOf(HardwareRepo.writeOp(CHG_BASE + "battery/rechg_soc", "1,$rechargePct"))) },
                        modifier = Modifier.weight(1f),
                    ) { Text("启用回充") }
                    OutlinedButton(
                        onClick = { vm.sendBatch("关闭回充门限", listOf(HardwareRepo.writeOp(CHG_BASE + "battery/rechg_soc", "0,$rechargePct"))) },
                        modifier = Modifier.weight(1f),
                    ) { Text("关闭回充") }
                }
            }
        }

        // 2. Slow Charge
        if (page == BoardPage.Slow) item {
            TonalCard(
                title = "定制慢充限功率",
                subtitle = slowState?.let {
                    if (it.enabled) "已开启 · ${it.watts} W（电量触发 ${it.percent}%）" else "当前关闭 · 原始 ${snap.slowChgEn}"
                } ?: "调节 slow_chg_en 功率与比例",
                icon = Icons.Rounded.Speed,
                trailing = {
                    StatusPill(
                        text = if (slowState?.enabled == true) "${slowState.watts} W" else "关闭",
                        containerColor = if (slowState?.enabled == true) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (slowState?.enabled == true) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            ) {
                CompactSliderControl("目标功率", slowWatts, 1..100, step = 1, unit = "W", onValueChange = { slowWatts = it })
                CompactSliderControl("生效电量比例", slowPct, 1..100, step = 5, unit = "%", onValueChange = { slowPct = it })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            vm.sendBatch("启用慢充 ${slowWatts}W", listOf(HardwareRepo.writeOp(CHG_BASE + "battery/slow_chg_en", "$slowPct,$slowWatts,1")))
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("启用慢充") }
                    OutlinedButton(
                        onClick = {
                            vm.sendBatch("关闭慢充", listOf(HardwareRepo.writeOp(CHG_BASE + "battery/slow_chg_en", "$slowPct,$slowWatts,0")))
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("关闭慢充") }
                }
            }
        }

        // 3. Power Path & CoolDown
        if (page == BoardPage.Supply) item {
            val bypassOn = snap.settings["bypass_charge_state"] == "1"
            val plcVal = snap.groups["PLC_FORCE_BUCK"]?.effectiveValue
            TonalCard(
                title = "供电路径与温控档",
                subtitle = "PLC_FORCE_BUCK=${plcVal ?: "—"} · ${snap.plcRaw ?: "—"}",
                icon = Icons.Rounded.ElectricalServices,
            ) {
                ToggleRow(
                    title = "旁路供电 (Bypass + PLC Buck)",
                    subtitle = "联动系统旁路设置与 USER_VOTER Buck 锁",
                    checked = bypassOn,
                    onCheckedChange = { enable ->
                        val v = if (enable) 1 else 0
                        vm.sendBatch(
                            if (enable) "开启旁路供电" else "关闭旁路供电",
                            listOf(
                                HardwareRepo.writeOp("setting:bypass_charge_state", v),
                                HardwareRepo.groupOp("vote", "PLC_FORCE_BUCK", v),
                            ),
                        )
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                ToggleRow(
                    title = "允许电池充电 (MMI)",
                    subtitle = "关闭后将断开电池充入电流（仅保持供电）",
                    checked = snap.mmiEnable != false,
                    onCheckedChange = { enable ->
                        vm.sendBatch(
                            if (enable) "恢复电池充电" else "暂停电池充电 (MMI)",
                            listOf(HardwareRepo.writeOp(CHG_BASE + "battery/mmi_charging_enable", if (enable) 1 else 0)),
                        )
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                ToggleRow(
                    title = "USB OTG 反向供电",
                    subtitle = "控制 /sys/class/oplus_chg/usb/otg_switch",
                    checked = snap.otgSwitch == true,
                    onCheckedChange = { enable ->
                        vm.sendBatch(
                            if (enable) "开启 OTG" else "关闭 OTG",
                            listOf(HardwareRepo.writeOp(CHG_BASE + "usb/otg_switch", if (enable) 1 else 0)),
                            dangerous = true,
                        )
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                CompactSliderControl(
                    label = "即时 CoolDown 温控档（当前 ${snap.coolDown ?: "—"}）",
                    value = coolDownLevel,
                    range = 0..27,
                    step = 1,
                    unit = "档",
                    onValueChange = { coolDownLevel = it },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { vm.sendBatch("设置 CoolDown $coolDownLevel 档", listOf(HardwareRepo.writeOp(CHG_BASE + "battery/cool_down", coolDownLevel))) },
                        modifier = Modifier.weight(1f),
                    ) { Text("下发 $coolDownLevel 档") }
                    OutlinedButton(
                        onClick = {
                            coolDownLevel = 0
                            vm.sendBatch("清除 CoolDown 限档", listOf(HardwareRepo.writeOp(CHG_BASE + "battery/cool_down", 0)))
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("归零 (不限)") }
                }
            }
        }

        // 4. Protocols & Charge Pumps (2-column clear positive grid — zero double negatives!)
        if (page == BoardPage.Protocol) item {
            TonalCard(
                title = "快充协议与电荷泵",
                subtitle = "点击卡片切换「允许 / 已禁用」状态",
                icon = Icons.Rounded.Tune,
            ) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val columns = if (maxWidth < 300.dp * LocalDensity.current.fontScale) 1 else 2
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HardwareRepo.protocolToggles.chunked(columns).forEach { pair ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                pair.forEach { spec ->
                                    val disabled = snap.forced[spec.group] == 1
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (disabled) semantic.dangerContainer.copy(alpha = 0.65f) else MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(
                                            1.dp,
                                            if (disabled) semantic.danger.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable {
                                                val op = if (disabled) "release" else "force"
                                                vm.sendBatch(
                                                    (if (disabled) "恢复 " else "禁用 ") + spec.title,
                                                    listOf(HardwareRepo.groupOp(op, spec.group, 1)),
                                                    dangerous = !disabled,
                                                )
                                            },
                                    ) {
                                        Column(modifier = Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                                Icon(
                                                    imageVector = if (disabled) Icons.Rounded.Block else Icons.Rounded.CheckCircle,
                                                    contentDescription = null,
                                                    tint = if (disabled) semantic.danger else semantic.ok,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                                Text(
                                                    text = if (disabled) "已禁用" else "已允许",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (disabled) semantic.danger else semantic.ok,
                                                )
                                            }
                                            Text(spec.title, style = MaterialTheme.typography.titleSmall)
                                            Text(spec.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                                if (pair.size < columns) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // 5. Dynamic Group Force Control (auto-synced min/max/step + text input!)
        if (page == BoardPage.Force) item {
            val gInfo = snap.groups[selectedGroup]
            TonalCard(
                title = "整组电流与浮充电压强控",
                subtitle = "${groupMeta.label} · 参考 ${groupMeta.min}..${groupMeta.max} ${groupMeta.unit}（${groupMeta.note}）",
                icon = Icons.Rounded.Speed,
                trailing = {
                    if (gInfo?.forceActive == true) {
                        StatusPill("强制 ${gInfo.forceVal}", semantic.dangerContainer, semantic.onDangerContainer)
                    } else {
                        StatusPill("生效 ${gInfo?.effectiveValue ?: "—"}", MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HardwareRepo.tunableGroups.forEach { g ->
                        FilterChip(
                            selected = selectedGroup == g,
                            onClick = { selectedGroup = g },
                            label = { Text(g, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }

                CompactSliderControl(
                    label = "滑块调值",
                    value = groupSliderVal,
                    range = groupMeta.min..groupMeta.max,
                    step = groupMeta.step,
                    unit = groupMeta.unit,
                    onValueChange = {
                        groupSliderVal = it
                        groupTextVal = it.toString()
                    },
                )

                OutlinedTextField(
                    value = groupTextVal,
                    onValueChange = { raw ->
                        groupTextVal = raw
                        raw.toIntOrNull()?.let { groupSliderVal = it.coerceIn(groupMeta.min, groupMeta.max) }
                    },
                    label = { Text("精确目标值（与滑块实时联动）") },
                    suffix = groupMeta.unit.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val target = groupTextVal.trim().ifBlank { groupSliderVal.toString() }
                            vm.sendBatch("强控 $selectedGroup → $target", listOf(HardwareRepo.groupOp("force", selectedGroup, target)), dangerous = true)
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("提交强制") }
                    OutlinedButton(
                        onClick = {
                            vm.sendBatch("释放 $selectedGroup", listOf(HardwareRepo.groupOp("release", selectedGroup)))
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("交还原厂") }
                }
            }
        }

        // 6. Safety Restore & Journal Management
        if (page == BoardPage.Restore) item {
            TonalCard(
                title = "安全恢复与事务日志",
                subtitle = "消除冲突锁、查看回滚记录或一键回归原厂状态",
                icon = Icons.Rounded.Restore,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { vm.fetchJournal { journalText = it } },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("事务日志")
                    }
                    OutlinedButton(
                        onClick = { vm.clearJournal() },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("清除日志锁")
                    }
                }
                Button(
                    onClick = { vm.releaseAndRestoreAll(force = true) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("释放全部强制并恢复初始值")
                }
            }
        }
    }

    journalText?.let { text ->
        TextViewerSheet(
            title = "网关事务日志 (journal)",
            content = text,
            onDismiss = { journalText = null },
            extraActionLabel = "清空全部事务记录（解除冲突锁）",
            onExtraAction = {
                vm.clearJournal()
                journalText = null
            },
        )
    }
}

@Composable
internal fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
