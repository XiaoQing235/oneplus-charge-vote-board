package dev.chargeboard.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
import dev.chargeboard.gateway.DirEntry
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.gateway.PinnedControl
import dev.chargeboard.gateway.VotableInfo
import dev.chargeboard.gateway.jsonObj
import dev.chargeboard.rules.ActionType
import dev.chargeboard.rules.ConditionType
import dev.chargeboard.rules.RuleItem
import dev.chargeboard.ui.components.StatusPill
import dev.chargeboard.ui.components.TextViewerSheet
import dev.chargeboard.ui.components.TonalCard
import dev.chargeboard.ui.components.VotableDetailSheet
import dev.chargeboard.ui.theme.LocalSemanticColors
import dev.chargeboard.ui.theme.MonoStyle
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WorkshopScreen(
    vm: BoardViewModel,
    onRequestNotificationPerm: () -> Unit,
    onRequestOverlayPerm: () -> Boolean,
    onExportText: (String, String) -> Unit,
) {
    var segment by remember { mutableIntStateOf(0) }
    val segments = listOf("自动化规则", "面板与宏", "硬件浏览器")

    Column(modifier = Modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            segments.forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = segment == idx,
                    onClick = { segment = idx },
                    shape = SegmentedButtonDefaults.itemShape(idx, segments.size),
                    label = { Text(label) },
                )
            }
        }
        when (segment) {
            0 -> AutomationSegment(vm, onRequestNotificationPerm, onRequestOverlayPerm)
            1 -> PinsAndMacrosSegment(vm)
            else -> HardwareBrowserSegment(vm, onExportText)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AutomationSegment(
    vm: BoardViewModel,
    onRequestNotificationPerm: () -> Unit,
    onRequestOverlayPerm: () -> Boolean,
) {
    val rules by vm.rules.collectAsState()
    val autoOn by vm.automationEnabled.collectAsState()
    val overlayOn by vm.overlayEnabled.collectAsState()
    val activeIds by vm.activeRuleIds.collectAsState()
    val status by vm.ruleStatus.collectAsState()
    val semantic = LocalSemanticColors.current

    var editingRule by remember { mutableStateOf<RuleItem?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            TonalCard(
                title = "充电规则引擎与悬浮胶囊",
                subtitle = status,
                icon = Icons.Rounded.AutoAwesome,
                trailing = {
                    StatusPill(
                        text = if (autoOn) "运行中" else "已关闭",
                        containerColor = if (autoOn) semantic.okContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (autoOn) semantic.onOkContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("启用前台规则守护服务", style = MaterialTheme.typography.titleSmall)
                        Text("插电时低耗电按规则自动调控，拔线自动待机并释放租约", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = autoOn,
                        onCheckedChange = { enable ->
                            if (enable) onRequestNotificationPerm()
                            vm.setAutomationEnabled(enable)
                        },
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("充电悬浮功率胶囊（可拖动）", style = MaterialTheme.typography.titleSmall)
                        Text("实时浮窗显示 净功率 · 壳温 · 当前协议", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = overlayOn,
                        onCheckedChange = { enable ->
                            if (enable && !onRequestOverlayPerm()) {
                                vm.emitMessage("请先授予悬浮窗权限后再开启")
                            } else {
                                vm.setOverlayEnabled(enable)
                            }
                        },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            editingRule = RuleItem(
                                id = "rule_${System.currentTimeMillis()}",
                                name = "自定义规则 ${rules.size + 1}",
                                enabled = true,
                                conditionType = ConditionType.TEMP_HYSTERESIS,
                                actionType = ActionType.FORCE_GROUP,
                            )
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("新建自定义规则")
                    }
                    OutlinedButton(
                        onClick = { vm.updateRules(RuleItem.defaultPresets()) },
                    ) { Text("恢复模板") }
                }
            }
        }

        item(key = "rule-lab") { RuleLab(vm, rules) }

        items(rules.size, key = { rules[it].id }) { index ->
            val rule = rules[index]
            val isHit = rule.id in activeIds
            TonalCard(
                containerColor = if (isHit) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                else MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(rule.name, style = MaterialTheme.typography.titleMedium)
                            if (isHit) {
                                StatusPill("命中中", semantic.okContainer, semantic.onOkContainer)
                            }
                        }
                        Text(rule.summary(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = rule.enabled,
                        onCheckedChange = { on ->
                            val next = rules.toMutableList()
                            next[index] = rule.copy(enabled = on)
                            vm.updateRules(next)
                        },
                    )
                }
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { editingRule = rule }) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("编辑条件/动作")
                    }
                    TextButton(onClick = {
                        vm.updateRules(rules.filterNot { it.id == rule.id })
                    }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("删除")
                    }
                }
            }
        }
    }

    editingRule?.let { initial ->
        RuleEditorSheet(
            initial = initial,
            onDismiss = { editingRule = null },
            onSave = { saved ->
                if (ActionType.OVERLAY in saved.actions && !onRequestOverlayPerm()) {
                    vm.emitMessage("规则已保存，悬浮显示需要系统授权")
                }
                val list = rules.toMutableList()
                val idx = list.indexOfFirst { it.id == saved.id }
                if (idx >= 0) list[idx] = saved else list.add(saved)
                vm.updateRules(list)
                editingRule = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RuleEditorSheet(
    initial: RuleItem,
    onDismiss: () -> Unit,
    onSave: (RuleItem) -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var conditions by remember { mutableStateOf(initial.conditions) }
    var any by remember { mutableStateOf(initial.anyCondition) }
    var priority by remember { mutableStateOf(initial.priority.toString()) }
    var entry by remember { mutableStateOf(initial.enterSeconds.toString()) }
    var leave by remember { mutableStateOf(initial.leaveSeconds.toString()) }
    var low by remember { mutableStateOf(initial.rangeLow.toString()) }
    var high by remember { mutableStateOf(initial.rangeHigh.toString()) }
    var app by remember { mutableStateOf(initial.foreground) }
    var adapter by remember { mutableStateOf(initial.adapterKind) }
    var minW by remember { mutableStateOf(initial.minAdapterW.toString()) }
    var rise by remember { mutableStateOf(initial.risePerMinute.toString()) }
    var change by remember { mutableStateOf(initial.powerChangeW.toString()) }
    var falling by remember { mutableStateOf(initial.falling) }
    var upperSoc by remember { mutableStateOf(initial.upperSoc.toString()) }
    var lowerSoc by remember { mutableStateOf(initial.lowerSoc.toString()) }
    var trigT by remember { mutableStateOf(initial.triggerTempC.toString()) }
    var relT by remember { mutableStateOf(initial.releaseTempC.toString()) }
    var startH by remember { mutableStateOf(initial.startHour.toString()) }
    var endH by remember { mutableStateOf(initial.endHour.toString()) }
    var screenOn by remember { mutableStateOf(initial.requireScreenOn) }
    var protoQ by remember { mutableStateOf(initial.protocolQuery) }

    var actions by remember { mutableStateOf(initial.actions) }
    var slowW by remember { mutableStateOf(initial.slowWatts.toString()) }
    var slowP by remember { mutableStateOf(initial.slowPct.toString()) }
    var grp by remember { mutableStateOf(initial.targetGroup) }
    var grpVal by remember { mutableStateOf(initial.targetValue) }
    var cdLvl by remember { mutableStateOf(initial.coolDownLevel.toString()) }
    var nodeK by remember { mutableStateOf(initial.nodeKey) }
    var nodeA by remember { mutableStateOf(initial.nodeActiveVal) }
    var nodeR by remember { mutableStateOf(initial.nodeRestoreVal) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("配置自动化规则", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(name, { name = it }, label = { Text("规则名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            Text("1. 触发条件 (IF)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ConditionType.entries.forEach { c ->
                    FilterChip(selected = c in conditions, onClick = {
                        when {
                            c == ConditionType.PLUG_IN -> {
                                conditions = listOf(c)
                                actions = listOf(ActionType.RELEASE_ALL)
                                entry = "0"; leave = "0"
                            }
                            ConditionType.PLUG_IN in conditions -> conditions = listOf(c)
                            c !in conditions -> conditions = conditions + c
                            conditions.size > 1 -> conditions = conditions - c
                        }
                    }, label = { Text(c.label) })
                }
            }
            if (conditions.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !any, onClick = { any = false }, label = { Text("全部满足 AND") })
                FilterChip(selected = any, onClick = { any = true }, label = { Text("任一满足 OR") })
            }
            conditions.forEach { cond -> when (cond) {
                ConditionType.PLUG_IN -> Text("检测到数据线插入的瞬间执行一次。", style = MaterialTheme.typography.bodySmall)
                ConditionType.SOC_HYSTERESIS -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(upperSoc, { upperSoc = it }, label = { Text("触发电量 %") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(lowerSoc, { lowerSoc = it }, label = { Text("恢复电量 %") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                }
                ConditionType.TEMP_HYSTERESIS -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(trigT, { trigT = it }, label = { Text("触发壳温 ℃") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(relT, { relT = it }, label = { Text("恢复壳温 ℃（滞回）") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.weight(1f))
                }
                ConditionType.TIME_WINDOW -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(startH, { startH = it }, label = { Text("开始小时 (0-23)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(endH, { endH = it }, label = { Text("结束小时 (0-23)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                }
                ConditionType.SCREEN_STATE -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = screenOn, onClick = { screenOn = true }, label = { Text("亮屏时触发") })
                    FilterChip(selected = !screenOn, onClick = { screenOn = false }, label = { Text("息屏时触发") })
                }
                ConditionType.PROTOCOL_MATCH -> OutlinedTextField(protoQ, { protoQ = it }, label = { Text("协议关键词（如 UFCS / PPS / VOOC）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                ConditionType.SOC_RANGE -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuleNumber("电量下界 %", low, Modifier.weight(1f)) { low = it }
                    RuleNumber("电量上界 %", high, Modifier.weight(1f)) { high = it }
                }
                ConditionType.FOREGROUND -> OutlinedTextField(app, { app = it }, label = { Text("前台包名，多个用逗号分隔") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                ConditionType.ADAPTER -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf("原厂","第三方","不限").forEach { k ->
                            FilterChip(selected = adapter == k, onClick = { adapter = k }, label = { Text(k) })
                        }
                    }
                    RuleNumber("适配器上报功率至少 W（0 不限）", minW) { minW = it }
                }
                ConditionType.TEMP_RISE -> RuleNumber("壳温升速 ℃/分钟 · 近 10–60 秒", rise) { rise = it }
                ConditionType.POWER_CHANGE -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        FilterChip(selected = falling, onClick = { falling = true }, label = { Text("下降") })
                        FilterChip(selected = !falling, onClick = { falling = false }, label = { Text("上升") })
                    }
                    RuleNumber("约 10 秒内净功率变化 W", change) { change = it }
                }
            } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RuleNumber("优先级", priority, Modifier.weight(1f)) { priority = it }
                if (ConditionType.PLUG_IN !in conditions) {
                    RuleNumber("持续 s", entry, Modifier.weight(1f)) { entry = it }
                    RuleNumber("退出延迟 s", leave, Modifier.weight(1f)) { leave = it }
                }
            }
            Text("优先级越大越靠前，同级按列表顺序。拔线和停用立即恢复。", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("2. 执行动作 (THEN)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ActionType.entries.forEach { a ->
                    FilterChip(selected = a in actions, enabled = ConditionType.PLUG_IN !in conditions || a == ActionType.RELEASE_ALL,
                        onClick = {
                            actions = when {
                                a == ActionType.RELEASE_ALL || ActionType.RELEASE_ALL in actions -> listOf(a)
                                a !in actions -> actions + a
                                actions.size > 1 -> actions - a
                                else -> actions
                            }
                        }, label = { Text(a.label) })
                }
            }
            actions.forEach { act -> when (act) {
                ActionType.RELEASE_ALL -> Text("命中时一次性释放全部强制，操作本身不自动撤销。")
                ActionType.RECORD -> Text("命中期间记录电参、投票和事件，独立手动记录不受影响。")
                ActionType.OVERLAY -> Text("命中期间显示功率胶囊，需要悬浮窗权限。")
                ActionType.MMI_PAUSE, ActionType.BYPASS_CHARGE ->
                    Text("条件满足时自动施加，条件退出或拔线后自动还原原厂状态。", style = MaterialTheme.typography.bodySmall)
                ActionType.SLOW_CHARGE -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(slowW, { slowW = it }, label = { Text("目标功率 W") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(slowP, { slowP = it }, label = { Text("触发比例 %") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                }
                ActionType.FORCE_GROUP -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("UFCS_CURR", "VOOC_CURR", "PPS_CURR", "WIRED_FCC", "WIRED_ICL", "COOL_DOWN").forEach { g ->
                            FilterChip(selected = grp == g, onClick = { grp = g }, label = { Text(g, style = MaterialTheme.typography.labelSmall) })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(grp, { grp = it }, label = { Text("投票组名") }, singleLine = true, modifier = Modifier.weight(1.2f))
                        OutlinedTextField(grpVal, { grpVal = it }, label = { Text("目标限值") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                    }
                }
                ActionType.COOL_DOWN -> OutlinedTextField(cdLvl, { cdLvl = it }, label = { Text("CoolDown 档位 (0..27)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                ActionType.WRITE_NODE -> {
                    OutlinedTextField(nodeK, { nodeK = it }, label = { Text("节点路径或 setting:键") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(nodeA, { nodeA = it }, label = { Text("触发写入值") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(nodeR, { nodeR = it }, label = { Text("恢复写入值") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                }
            } }
            val error = when {
                priority.toIntOrNull() !in 0..999 || entry.toIntOrNull() !in 0..86400 || leave.toIntOrNull() !in 0..86400 ->
                    "优先级取 0–999，持续和退出延迟取 0–86400 秒"
                ConditionType.SOC_RANGE in conditions && (low.toIntOrNull() !in 0..100 || high.toIntOrNull() !in (low.toIntOrNull() ?: 0)..100) -> "电量范围应在 0–100% 之间"
                ConditionType.SOC_HYSTERESIS in conditions && (upperSoc.toIntOrNull() !in 1..100 || lowerSoc.toIntOrNull() !in 0 until (upperSoc.toIntOrNull() ?: 0)) -> "恢复电量必须小于触发电量"
                ConditionType.TEMP_HYSTERESIS in conditions && (trigT.toDoubleOrNull()?.isFinite() != true || relT.toDoubleOrNull()?.isFinite() != true || trigT.toDouble() - relT.toDouble() < 0.5) -> "恢复壳温须比触发值低至少 0.5℃"
                ConditionType.TIME_WINDOW in conditions && (startH.toIntOrNull() !in 0..23 || endH.toIntOrNull() !in 0..23) -> "小时应在 0–23 之间"
                ConditionType.PROTOCOL_MATCH in conditions && protoQ.isBlank() -> "请输入协议"
                ConditionType.FOREGROUND in conditions && app.isBlank() -> "请输入前台应用包名"
                ConditionType.ADAPTER in conditions && (minW.toIntOrNull() !in 0..1000 || (adapter == "不限" && minW.toIntOrNull() == 0)) -> "请选择类型或指定正功率"
                ConditionType.TEMP_RISE in conditions && rise.toDoubleOrNull()?.let { it.isFinite() && it > 0 } != true -> "请输入正的升温速率"
                ConditionType.POWER_CHANGE in conditions && change.toDoubleOrNull()?.let { it.isFinite() && it > 0 } != true -> "请输入正的变化幅度"
                ActionType.WRITE_NODE in actions && (nodeK.isBlank() || nodeA.isBlank() || nodeR.isBlank()) -> "请填写节点、触发值与恢复值"
                ActionType.FORCE_GROUP in actions && (grp.isBlank() || grpVal.toIntOrNull() == null) -> "请填写投票组和整数目标值"
                ActionType.COOL_DOWN in actions && cdLvl.toIntOrNull() !in 0..27 -> "档位须为 0–27"
                ActionType.SLOW_CHARGE in actions && (slowP.toIntOrNull() !in 1..100 || slowW.toIntOrNull() !in 1..100) -> "慢充功率及比例须为 1–100"
                else -> null
            }
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            Button(
                enabled = error == null,
                onClick = {
                    val trig = trigT.toDoubleOrNull() ?: 40.0
                    val rel = (relT.toDoubleOrNull() ?: (trig - 2.0)).coerceAtMost(trig - 0.5)
                    val hi = (upperSoc.toIntOrNull() ?: 90).coerceIn(2, 100)
                    val lo = (lowerSoc.toIntOrNull() ?: 80).coerceIn(0, hi - 1)
                    onSave(
                        initial.copy(
                            name = name.trim().ifBlank { "未命名规则" },
                            conditionType = conditions.first(), moreConditions = conditions.drop(1),
                            anyCondition = any, priority = priority.toInt(), enterSeconds = entry.toInt(), leaveSeconds = leave.toInt(),
                            rangeLow = low.toIntOrNull() ?: 20, rangeHigh = high.toIntOrNull() ?: 80, foreground = app.trim(),
                            adapterKind = adapter, minAdapterW = minW.toIntOrNull() ?: 0,
                            risePerMinute = rise.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 1.0,
                            powerChangeW = change.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 8.0, falling = falling,
                            upperSoc = hi,
                            lowerSoc = lo,
                            triggerTempC = trig,
                            releaseTempC = rel,
                            startHour = (startH.toIntOrNull() ?: 22).coerceIn(0, 23),
                            endHour = (endH.toIntOrNull() ?: 7).coerceIn(0, 23),
                            requireScreenOn = screenOn,
                            protocolQuery = protoQ.trim(),
                            actionType = actions.first(), moreActions = actions.drop(1),
                            slowWatts = (slowW.toIntOrNull() ?: 25).coerceIn(1, 100),
                            slowPct = (slowP.toIntOrNull() ?: 100).coerceIn(1, 100),
                            targetGroup = grp.trim(),
                            targetValue = grpVal.trim(),
                            coolDownLevel = (cdLvl.toIntOrNull() ?: 8).coerceIn(0, 27),
                            nodeKey = nodeK.trim(),
                            nodeActiveVal = nodeA.trim(),
                            nodeRestoreVal = nodeR.trim(),
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("保存规则") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinsAndMacrosSegment(vm: BoardViewModel) {
    val pins by vm.pinnedControls.collectAsState()
    var showMacroBuilder by remember { mutableStateOf(false) }
    var editingPin by remember { mutableStateOf<PinnedControl?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            TonalCard(
                title = "自定义仪表盘控件与事务宏",
                subtitle = "支持自动同步至 Root 侧 Profile（重装 App 不丢失）",
                icon = Icons.Rounded.PushPin,
                trailing = {
                    FilledTonalButton(onClick = { showMacroBuilder = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("新建组合宏")
                    }
                },
            ) {
                if (pins.isEmpty()) {
                    Text(
                        "还没有固定的快捷控件。可在「仪表盘」投票组或右侧「硬件浏览器」中把任意节点或投票组固定到面板。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        items(pins.size, key = { pins[it].id }) { index ->
            val pin = pins[index]
            val kindLabel = when (pin.kind) {
                0 -> "开关"
                1 -> "滑块"
                3 -> "组合宏 · ${pin.macro.size} 步"
                else -> "一键动作"
            }
            TonalCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(pin.name, style = MaterialTheme.typography.titleMedium)
                        val target = pin.action?.let { it.optString("group").ifBlank { it.optString("key") } }
                            ?: pin.macro.joinToString(" → ") { it.optString("group").ifBlank { it.optString("key").substringAfterLast('/') } }
                        Text("$kindLabel · $target", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { vm.executePinnedControl(pin, pin.high) }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "执行")
                    }
                    IconButton(
                        onClick = {
                            if (index > 0) {
                                val next = pins.toMutableList()
                                java.util.Collections.swap(next, index, index - 1)
                                vm.savePinnedControls(next)
                            }
                        },
                        enabled = index > 0,
                        modifier = Modifier.size(32.dp),
                    ) { Icon(Icons.Rounded.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(18.dp)) }
                    IconButton(
                        onClick = {
                            if (index < pins.lastIndex) {
                                val next = pins.toMutableList()
                                java.util.Collections.swap(next, index, index + 1)
                                vm.savePinnedControls(next)
                            }
                        },
                        enabled = index < pins.lastIndex,
                        modifier = Modifier.size(32.dp),
                    ) { Icon(Icons.Rounded.ArrowDownward, contentDescription = "下移", modifier = Modifier.size(18.dp)) }
                    if (pin.kind != 3) {
                        IconButton(onClick = { editingPin = pin }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Rounded.Edit, contentDescription = "编辑", modifier = Modifier.size(18.dp))
                        }
                    }
                    IconButton(
                        onClick = { vm.savePinnedControls(pins.filterNot { it.id == pin.id }) },
                        modifier = Modifier.size(32.dp),
                    ) { Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", modifier = Modifier.size(18.dp)) }
                }
            }
        }
    }

    editingPin?.let { pin ->
        PinConfigSheet(
            initial = pin,
            onDismiss = { editingPin = null },
            onSave = { updated ->
                val next = pins.map { if (it.id == updated.id) updated else it }
                vm.savePinnedControls(next)
                editingPin = null
            },
        )
    }

    if (showMacroBuilder) {
        val candidates = pins.filter { it.action != null && !it.action.optBoolean("opaque") }
        val steps = remember { mutableStateListOf<Pair<String, JSONObject>>() }
        var macroName by remember { mutableStateOf("自定义组合宏") }
        var stepVal by remember { mutableStateOf("1") }
        ModalBottomSheet(
            onDismissRequest = { showMacroBuilder = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("可视化事务宏编排器", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(macroName, { macroName = it }, label = { Text("宏名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (candidates.isEmpty()) {
                    Text("请先在「硬件浏览器」或「仪表盘」固定至少一个非命令型控件，再在此组合为事务宏。", style = MaterialTheme.typography.bodySmall)
                } else {
                    OutlinedTextField(stepVal, { stepVal = it }, label = { Text("下一步拟写入的值") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("点击下方已固定控件追加步骤：", style = MaterialTheme.typography.labelMedium)
                    candidates.forEach { c ->
                        FilledTonalButton(
                            onClick = {
                                val op = JSONObject(c.action.toString()).put("value", stepVal.ifBlank { c.high })
                                steps.add("${c.name} → ${op.optString("value")}" to op)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("+ 追加：${c.name}") }
                    }
                    if (steps.isNotEmpty()) {
                        HorizontalDivider()
                        Text("已编排步骤 (${steps.size})", style = MaterialTheme.typography.titleSmall)
                        steps.forEachIndexed { i, (desc, _) ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("${i + 1}. $desc", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                IconButton(onClick = { steps.removeAt(i) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        Button(
                            onClick = {
                                val next = pins.toMutableList()
                                next += PinnedControl(
                                    id = "macro_${System.currentTimeMillis()}",
                                    name = macroName.trim().ifBlank { "组合宏" },
                                    kind = 3,
                                    macro = steps.map { it.second },
                                )
                                vm.savePinnedControls(next)
                                showMacroBuilder = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("保存组合宏") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun HardwareBrowserSegment(
    vm: BoardViewModel,
    onExportText: (String, String) -> Unit,
) {
    val snap by vm.snapshot.collectAsState()
    val cap by vm.capabilities.collectAsState()
    val semantic = LocalSemanticColors.current

    var currentDir by remember { mutableStateOf("/sys/class/oplus_chg") }
    var dirFilter by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<DirEntry>>(emptyList()) }
    var loadingDir by remember { mutableStateOf(false) }

    var votableQuery by remember { mutableStateOf("") }
    var activeVotable by remember { mutableStateOf<VotableInfo?>(null) }
    var inspectedEntry by remember { mutableStateOf<DirEntry?>(null) }
    var inspectedValue by remember { mutableStateOf<String?>(null) }
    var logViewer by remember { mutableStateOf<Pair<String, String>?>(null) }
    var customLogFilter by remember { mutableStateOf("oplus_chg,ufcs,vooc,pps,horae") }

    fun openDir(path: String, filter: String = "") {
        currentDir = path
        loadingDir = true
        vm.listDir(path, filter) { list ->
            entries = list
            loadingDir = false
        }
    }

    LaunchedEffect(Unit) { openDir(currentDir) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Diagnostics: Logs & Dumpsys (open filter, not hardcoded!)
        item {
            TonalCard(
                title = "系统诊断日志与 Dumpsys",
                subtitle = "支持自定义关键词查询 dmesg / logcat 及任意 dumpsys 服务",
                icon = Icons.Rounded.BugReport,
            ) {
                OutlinedTextField(
                    value = customLogFilter,
                    onValueChange = { customLogFilter = it },
                    label = { Text("日志过滤关键词（逗号分隔，留空查全部）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(onClick = {
                        vm.fetchLog("dmesg", customLogFilter) { logViewer = "dmesg ($customLogFilter)" to it }
                    }) { Text("dmesg") }
                    FilledTonalButton(onClick = {
                        vm.fetchLog("logcat", customLogFilter) { logViewer = "logcat ($customLogFilter)" to it }
                    }) { Text("logcat") }
                    OutlinedButton(onClick = { vm.fetchDumpsys("battery") { logViewer = "dumpsys battery" to it } }) { Text("Battery") }
                    OutlinedButton(onClick = { vm.fetchDumpsys("power") { logViewer = "dumpsys power" to it } }) { Text("Power") }
                    OutlinedButton(onClick = { vm.fetchDumpsys("thermalservice") { logViewer = "dumpsys thermalservice" to it } }) { Text("Thermal") }
                    OutlinedButton(onClick = {
                        vm.fetchDumpsys("activity", listOf("service", "com.oplus.battery/.OplusBatteryService", "getCurThermalPolicy")) {
                            logViewer = "OplusBatteryService Policy" to it
                        }
                    }) { Text("Oplus 温控策略") }
                }
            }
        }

        // 2. All Votables Searchable Card
        item {
            val allGroups = remember(snap.groups, cap.groups, votableQuery) {
                val names = (snap.groups.keys + cap.groups.keys).distinct().sorted()
                names.filter { votableQuery.isBlank() || it.contains(votableQuery, true) }
            }
            TonalCard(
                title = "全量投票器 (${allGroups.size})",
                subtitle = "点击查看所有投票来源、下发强制或固定到首页",
                icon = Icons.Rounded.Terminal,
            ) {
                OutlinedTextField(
                    value = votableQuery,
                    onValueChange = { votableQuery = it },
                    placeholder = { Text("搜索投票组，如 UFCS / FV / COOL / DISABLE…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Column(
                    modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    allGroups.forEach { g ->
                        val info = snap.groups[g]
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                                vm.fetchVotableDetail(g) { full -> activeVotable = full }
                            },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(g, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                if (info?.forceActive == true) {
                                    StatusPill("FORCE ${info.forceVal}", semantic.dangerContainer, semantic.onDangerContainer)
                                } else {
                                    Text(
                                        "${info?.effectiveClient ?: "—"} → ${info?.effectiveValue ?: "—"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Breadcrumb In-Place Hardware / Settings / Props Browser (ZERO dialog stacking!)
        item {
            val quickRoots = remember(cap.domains) {
                (cap.domains.ifEmpty {
                    listOf("/sys/class/oplus_chg", "/sys/class/power_supply", "/sys/class/thermal", "/proc/oplus-votable", "/sys/module/oplus_chg_v2/parameters", "/sys/firmware/devicetree/base/soc")
                } + listOf("settings:system", "settings:global", "settings:secure", "props")).distinct()
            }
            TonalCard(
                title = "硬件节点与系统设置浏览器",
                subtitle = currentDir,
                icon = Icons.Rounded.Folder,
                trailing = {
                    val parent = currentDir.substringBeforeLast('/', "")
                    if (currentDir.startsWith("/") && parent.isNotEmpty() && (parent == "/sys" || parent == "/proc" || parent.startsWith("/sys/") || parent.startsWith("/proc/"))) {
                        TextButton(onClick = { openDir(parent) }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("上级")
                        }
                    }
                },
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    quickRoots.forEach { r ->
                        val short = r.removePrefix("/sys/class/").removePrefix("/sys/firmware/devicetree/base/")
                        FilterChip(
                            selected = currentDir == r,
                            onClick = {
                                dirFilter = ""
                                openDir(r)
                            },
                            label = { Text(short, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = dirFilter,
                        onValueChange = { dirFilter = it },
                        placeholder = { Text("过滤当前目录项…") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = { openDir(currentDir, dirFilter) }) { Text("筛选") }
                }

                if (loadingDir) {
                    Text("读取目录中…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    val shown = entries.filter {
                        dirFilter.isBlank() || it.name.contains(dirFilter, true) || (it.value?.contains(dirFilter, true) == true)
                    }
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(shown.size) { index ->
                            val entry = shown[index]
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                                    if (entry.directory) {
                                        openDir(entry.key)
                                    } else {
                                        inspectedEntry = entry
                                        inspectedValue = entry.value
                                        if (entry.value == null) {
                                            vm.readSingleNode(entry.key) { inspectedValue = it }
                                        }
                                    }
                                },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = if (entry.directory) Icons.Rounded.Folder else Icons.Rounded.Description,
                                        contentDescription = null,
                                        tint = if (entry.directory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(entry.name, style = MaterialTheme.typography.bodyMedium)
                                        if (!entry.value.isNullOrBlank()) {
                                            Text(entry.value, style = MonoStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    if (!entry.directory) {
                                        Text(
                                            if (entry.write) "R/W" else "RO",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (entry.write) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Node Read/Write/Pin Inspector BottomSheet
    inspectedEntry?.let { entry ->
        var writeVal by remember(entry.key, inspectedValue) { mutableStateOf(inspectedValue ?: "") }
        var opaqueMode by remember(entry.key) { mutableStateOf(false) }
        var showPinSheet by remember { mutableStateOf(false) }

        ModalBottomSheet(
            onDismissRequest = { inspectedEntry = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(entry.name, style = MaterialTheme.typography.titleLarge)
                Text(entry.key, style = MonoStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = inspectedValue ?: "正在读取…",
                        style = MonoStyle,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                OutlinedButton(onClick = { vm.readSingleNode(entry.key) { inspectedValue = it } }) { Text("重新读取") }

                if (dev.chargeboard.history.isTraceNode(entry.key)) {
                    val nodes by vm.traceNodes.collectAsState()
                    val numeric = inspectedValue?.trim()?.toDoubleOrNull()?.isFinite() == true
                    OutlinedButton(onClick = { vm.toggleTraceNode(entry.key) }, enabled = numeric || entry.key in nodes) {
                        Text(when { entry.key in nodes -> "移出会话曲线"; numeric -> "加入会话曲线"; else -> "仅数值节点可加入曲线" })
                    }
                }

                if (entry.write) {
                    HorizontalDivider()
                    OutlinedTextField(
                        value = writeVal,
                        onValueChange = { writeVal = it },
                        label = { Text("目标写入值") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!entry.key.startsWith("setting:") && !entry.key.startsWith("prop:")) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text("命令型写入（opaque，跳过对称回读）", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = opaqueMode, onCheckedChange = { opaqueMode = it })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                vm.writeSingleNode(entry.key, writeVal, opaqueMode)
                                inspectedEntry = null
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("写入") }
                        if (!entry.key.startsWith("prop:")) {
                            OutlinedButton(
                                onClick = { showPinSheet = true },
                                modifier = Modifier.weight(1f),
                            ) { Text("固定到首页") }
                        }
                    }
                }
            }
        }

        if (showPinSheet) {
            PinConfigSheet(
                initial = PinnedControl(
                    id = "pin_${System.currentTimeMillis()}",
                    name = entry.name,
                    kind = 0,
                    high = writeVal.ifBlank { "1" },
                    low = "0",
                    action = HardwareRepo.writeOp(entry.key, "1").put("opaque", opaqueMode),
                ),
                onDismiss = { showPinSheet = false },
                onSave = { created ->
                    vm.savePinnedControls(vm.pinnedControls.value + created)
                    vm.emitMessage("已固定「${created.name}」到仪表盘")
                    showPinSheet = false
                    inspectedEntry = null
                },
            )
        }
    }

    activeVotable?.let { info ->
        VotableDetailSheet(
            info = info,
            onDismiss = { activeVotable = null },
            onForce = { v -> vm.sendBatch("强控 ${info.name}", listOf(HardwareRepo.groupOp("force", info.name, v)), dangerous = true) },
            onRelease = { vm.sendBatch("释放 ${info.name}", listOf(HardwareRepo.groupOp("release", info.name))) },
            onVote = if (info.canVote) { v ->
                if (info.name == "PLC_FORCE_BUCK") vm.sendBatch("PLC 用户票", listOf(HardwareRepo.groupOp("vote", info.name, v)))
                else vm.callOp("普通票 ${info.name}", "vote", jsonObj("group" to info.name, "value" to v, "opaque" to true), "载荷: $v")
            } else null,
            onPin = {
                val meta = HardwareRepo.votableMetas[info.name]
                vm.savePinnedControls(
                    vm.pinnedControls.value + PinnedControl(
                        id = "pin_${System.currentTimeMillis()}",
                        name = meta?.label ?: info.name,
                        kind = 1,
                        high = (meta?.max ?: 5000).toString(),
                        low = (meta?.min ?: 0).toString(),
                        unit = meta?.unit.orEmpty(),
                        action = HardwareRepo.groupOp("force", info.name, 1),
                    ),
                )
                vm.emitMessage("已固定 ${info.name} 到仪表盘")
            },
        )
    }

    logViewer?.let { (title, text) ->
        TextViewerSheet(
            title = title,
            content = text,
            onDismiss = { logViewer = null },
            onExport = { filtered -> onExportText(filtered, "charge-board-log.txt") },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinConfigSheet(
    initial: PinnedControl,
    onDismiss: () -> Unit,
    onSave: (PinnedControl) -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var kind by remember { mutableIntStateOf(initial.kind.coerceIn(0, 2)) }
    var high by remember { mutableStateOf(initial.high) }
    var low by remember { mutableStateOf(initial.low) }
    var unit by remember { mutableStateOf(initial.unit) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("配置快捷控件", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(name, { name = it }, label = { Text("显示名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                listOf("开关", "滑块", "一键动作").forEachIndexed { i, label ->
                    SegmentedButton(
                        selected = kind == i,
                        onClick = { kind = i },
                        shape = SegmentedButtonDefaults.itemShape(i, 3),
                        label = { Text(label) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(high, { high = it }, label = { Text(if (kind == 1) "最大值" else "开启/动作值") }, singleLine = true, modifier = Modifier.weight(1f))
                if (kind != 2) {
                    OutlinedTextField(low, { low = it }, label = { Text(if (kind == 1) "最小值" else "关闭值") }, singleLine = true, modifier = Modifier.weight(1f))
                }
            }
            if (kind == 1) {
                OutlinedTextField(unit, { unit = it }, label = { Text("单位（可选，如 mA / W）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            Button(
                onClick = {
                    onSave(initial.copy(name = name.trim().ifBlank { initial.name }, kind = kind, high = high.trim(), low = low.trim(), unit = unit.trim()))
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("保存控件") }
        }
    }
}
