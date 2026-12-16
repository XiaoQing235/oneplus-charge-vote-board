package dev.chargeboard.ui.screens

import dev.chargeboard.ui.BoardPage

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import dev.chargeboard.gateway.BootHelper
import dev.chargeboard.gateway.loadedDriver
import androidx.compose.runtime.getValue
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
import dev.chargeboard.gateway.ResourceContent
import dev.chargeboard.gateway.ResourceItem
import dev.chargeboard.thermal.ThermalGearRow
import dev.chargeboard.thermal.ThermalParser
import dev.chargeboard.thermal.ThermalSceneSummary
import dev.chargeboard.ui.components.MetricTile
import dev.chargeboard.ui.components.StatusPill
import dev.chargeboard.ui.components.TonalCard
import dev.chargeboard.ui.theme.LocalSemanticColors
import dev.chargeboard.ui.theme.MonoStyle

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ThermalScreen(
    vm: BoardViewModel,
    onImportXml: () -> Unit,
    onExportXml: (String, String) -> Unit,
    onPickCustomDriver: () -> Unit,
    onPickResourceFile: (String) -> Unit,
    page: BoardPage,
) {
    val snap by vm.snapshot.collectAsState()
    val presets by vm.thermalPresets.collectAsState()
    val resources by vm.resources.collectAsState()
    val semantic = LocalSemanticColors.current
    val boot by vm.boot.collectAsState()
    val busy by vm.bootBusy.collectAsState()
    val message by vm.bootMessage.collectAsState()
    LaunchedEffect(vm, page) { if (page == BoardPage.Boot) vm.refreshBoot() }

    val presetNames = remember(presets) { presets.keys.toList() }
    var selectedPreset by remember(presetNames) {
        mutableStateOf(presetNames.firstOrNull() ?: "")
    }
    if (selectedPreset !in presets && presetNames.isNotEmpty()) {
        selectedPreset = presetNames.first()
    }
    val currentXml = presets[selectedPreset]
    val scenes = remember(currentXml) {
        if (currentXml != null) runCatching { ThermalParser.listScenes(currentXml) }.getOrDefault(emptyList())
        else emptyList()
    }
    var sceneSearch by remember { mutableStateOf("") }
    var selectedScene by remember(selectedPreset, scenes) {
        mutableStateOf(scenes.firstOrNull { it.tagName == "common_config" } ?: scenes.firstOrNull())
    }
    val gearRows = remember(currentXml, selectedScene) {
        val sc = selectedScene
        if (currentXml != null && sc != null) {
            runCatching { ThermalParser.readGears(currentXml, sc.familyName, sc.tagName) }.getOrDefault(emptyList())
        } else emptyList()
    }

    var editingGear by remember { mutableStateOf<ThermalGearRow?>(null) }
    var showRangeEdit by remember { mutableStateOf(false) }
    var showScenePicker by remember { mutableStateOf(false) }
    var sceneActionDialog by remember { mutableStateOf<String?>(null) } // "add" | "copy" | "dupPreset"
    var resourceFilter by remember { mutableStateOf("") }
    var editingResource by remember { mutableStateOf<ResourceContent?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Boot Slots & Driver Status Matrix
        if (page == BoardPage.Boot) item {
            val sl = snap.slots
            TonalCard(
                title = "开机组件与驱动",
                subtitle = boot?.summary ?: "组件状态未知",
                icon = Icons.Rounded.Memory,
                trailing = {
                    TextButton(enabled = !busy, onClick = { vm.refreshBoot(); vm.sampleNow(true) }) { Text("刷新") }
                },
            ) {
                if (busy) Text("正在处理…")
                if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
                boot?.let { state ->
                    Text("内置 #${BootHelper.VERSION} · preinit ${if (state.preinit) "可用" else "不可用"}",
                        style = MaterialTheme.typography.bodySmall)
                    if (state.ksu && state.staged == 0 && !state.removing) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.installed < BootHelper.VERSION) {
                                FilledTonalButton(enabled = !busy, onClick = { vm.manageBoot(false) }) {
                                    Text(if (state.installed == 0) "安装开机组件" else "更新开机组件")
                                }
                            }
                            if (state.installed > 0) {
                                OutlinedButton(enabled = !busy, onClick = { vm.manageBoot(true) }) { Text("卸载组件") }
                            }
                        }
                    }
                }
                if (sl.hasQuarantine) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = semantic.dangerContainer,
                        contentColor = semantic.onDangerContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("检测到上次开机触发自动隔离保护", style = MaterialTheme.typography.titleSmall)
                                val detail = listOfNotNull(
                                    sl.customQuarantined?.let { "自定义驱动($it)" },
                                    sl.thermalQuarantined?.let { "热控XML($it)" },
                                    sl.cfgQuarantined?.let { "charge.cfg($it)" },
                                ).joinToString(" · ")
                                Text(detail, style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { vm.clearQuarantine("all") }) { Text("解除隔离") }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    MetricTile(
                        label = "当前加载 · Build ID",
                        value = sl.loadedDriver,
                        subvalue = sl.driverId,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MetricTile(
                        label = "热控 XML 挂载",
                        value = sl.activePreset ?: "—",
                        subvalue = "只读:${sl.readonlyBind ?: "—"} · 暂存:${if (sl.thermalStaged) "是" else "否"}",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Text("下次启动", style = MaterialTheme.typography.titleSmall)
                val modes = listOf("stock" to "原厂驱动", "led" to ".705 有线 / PPS", "custom" to "自定义")
                val curMode = sl.driverRequested ?: "stock"
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { idx, (code, label) ->
                        SegmentedButton(
                            selected = curMode == code,
                            enabled = !busy && boot?.usable == true && (code == "stock" ||
                                (boot?.preinit == true && (if (code == "led") boot?.ledReady == true else sl.customReady))),
                            onClick = { vm.stageDriverMode(code) },
                            shape = SegmentedButtonDefaults.itemShape(idx, modes.size),
                            label = { Text(label) },
                        )
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(enabled = !busy && boot?.usable == true && boot?.preinit == true, onClick = onPickCustomDriver) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("导入自定义 .erofs")
                    }
                    OutlinedButton(onClick = { vm.callOp("恢复原厂热控", "clear_thermal", confirmPrompt = "清除已暂存的热控 XML，下次开机恢复原厂。") }) {
                        Text("清除开机热控")
                    }
                    OutlinedButton(onClick = {
                        vm.readResourceContent("/odm/etc/charge.cfg") { editingResource = it }
                    }) {
                        Text("查看 charge.cfg")
                    }
                    OutlinedButton(onClick = { onPickResourceFile("/odm/etc/charge.cfg") }) {
                        Text("替换 charge.cfg")
                    }
                }
            }
        }

        // 2. Quick Templates & Import
        if (page == BoardPage.Thermal) item {
            TonalCard(
                title = "热控预设库",
                subtitle = "基于模板、设备当前挂载或外部 XML 创建与编辑",
                icon = Icons.Rounded.Thermostat,
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "原厂基线", 1 to "均衡 12 档", 2 to "0.5.0 方案", 3 to "游戏全速").forEach { (id, name) ->
                        FilledTonalButton(onClick = { vm.createFromTemplate(id, name) }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(3.dp))
                            Text(name)
                        }
                    }
                    OutlinedButton(onClick = { vm.importDeviceThermal("active", "设备当前") }) { Text("读当前挂载") }
                    OutlinedButton(onClick = { vm.importDeviceThermal("staged", "已暂存配置") }) { Text("读开机暂存") }
                    OutlinedButton(onClick = onImportXml) { Text("导入 XML") }
                }

                if (presetNames.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        presetNames.forEach { name ->
                            FilterChip(
                                selected = selectedPreset == name,
                                onClick = { selectedPreset = name },
                                label = { Text(name) },
                            )
                        }
                    }
                    if (currentXml != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = { vm.stageThermalXml(selectedPreset, currentXml) }) { Text("暂存开机生效") }
                            FilledTonalButton(onClick = { vm.applyThermalNow(currentXml) }) { Text("立即请求当前档") }
                            OutlinedButton(onClick = { onExportXml(currentXml, "$selectedPreset.xml") }) { Text("导出 XML") }
                            OutlinedButton(onClick = { sceneActionDialog = "dupPreset" }) { Text("复制") }
                            OutlinedButton(onClick = { vm.deleteThermalPreset(selectedPreset) }) { Text("删除") }
                        }
                    }
                }
            }
        }

        // 3. Visual Thermal Scene & 1-21 Gear Table Editor
        if (page == BoardPage.Thermal && currentXml != null && scenes.isNotEmpty()) {
            item {
                val sc = selectedScene ?: scenes.first()
                TonalCard(
                    title = "场景温区编辑器 · $selectedPreset",
                    subtitle = "${sc.displayName}（共 ${scenes.size} 个场景）",
                    icon = Icons.Rounded.Tune,
                    trailing = {
                        TextButton(onClick = { showScenePicker = true }) { Text("切换场景") }
                    },
                ) {
                    // Quick chips for top known scenes
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        scenes.take(6).forEach { s ->
                            FilterChip(
                                selected = s.tagName == sc.tagName && s.familyName == sc.familyName,
                                onClick = { selectedScene = s },
                                label = { Text(ThermalParser.friendlyName(s.tagName) ?: s.tagName) },
                            )
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(onClick = { showRangeEdit = true }) {
                            Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("区间批量设档")
                        }
                        OutlinedButton(onClick = { sceneActionDialog = "add" }) { Text("新增场景") }
                        OutlinedButton(onClick = { sceneActionDialog = "copy" }) { Text("复制当前场景") }
                        OutlinedButton(onClick = {
                            val updated = ThermalParser.deleteScene(currentXml, sc.familyName, sc.tagName)
                            vm.saveThermalPreset(selectedPreset, updated)
                            selectedScene = null
                        }) { Text("删场景") }
                    }

                    // Compact high-density table header
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                            Text("温区级", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.9f))
                            Text("charge 档", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1.1f))
                            Text("speedChargeAdd", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1.2f))
                            Text("来源", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.8f))
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        gearRows.forEach { row ->
                            val hasExplicit = row.charge != null || row.speedChargeAdd != null
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (hasExplicit) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                else MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { editingGear = row },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "G${row.gear}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (hasExplicit) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(0.9f),
                                    )
                                    Text(
                                        row.charge?.toString() ?: "继承",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (row.charge != null) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.weight(1.1f),
                                    )
                                    Text(
                                        row.speedChargeAdd?.toString() ?: "继承",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1.2f),
                                    )
                                    Text(
                                        if (hasExplicit) "显式" else if (row.existsInXml) "行内" else "默认",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (hasExplicit) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(0.8f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Generic System Config Resource Overlays (/odm/etc, /vendor/etc, /my_product/etc, /system_ext/etc, /product/etc)
        if (page == BoardPage.Resources) item {
            TonalCard(
                title = "系统配置资源槽位",
                subtitle = "浏览 /odm /vendor /my_product /system_ext 等配置文件，支持在线编辑与只读覆盖",
                icon = Icons.Rounded.Layers,
                trailing = {
                    FilledTonalButton(onClick = { vm.loadResources(resourceFilter) }) { Text("扫描") }
                },
            ) {
                OutlinedTextField(
                    value = resourceFilter,
                    onValueChange = { resourceFilter = it },
                    placeholder = { Text("输入路径关键字筛选，例如 thermal / charge / power…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val shown = remember(resources, resourceFilter) {
                    resources.filter { it.key.contains(resourceFilter, ignoreCase = true) }
                }
                var limit by remember(resourceFilter) { mutableIntStateOf(40) }
                if (shown.isEmpty()) {
                    Text("点击右上角「扫描」枚举设备上的配置文件资源。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        shown.take(limit).forEach { res ->
                            ResourceRow(
                                item = res,
                                onEditOnline = { vm.readResourceContent(res.key, if (res.staged) "staged" else "active") { editingResource = it } },
                                onPickFile = { onPickResourceFile(res.key) },
                                onClear = { vm.clearResourceSlot(res.key) },
                            )
                        }
                        if (limit < shown.size) {
                            TextButton(onClick = { limit += 40 }) { Text("显示更多（$limit / ${shown.size}）") }
                        }
                    }
                }
            }
        }
    }

    // Searchable Scene Picker BottomSheet
    if (showScenePicker && scenes.isNotEmpty()) {
        ModalBottomSheet(
            onDismissRequest = { showScenePicker = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("选择热控场景 (${scenes.size})", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = sceneSearch,
                    onValueChange = { sceneSearch = it },
                    placeholder = { Text("搜索游戏名或包名…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val filtered = scenes.filter {
                    sceneSearch.isBlank() || it.displayName.contains(sceneSearch, true) || it.familyName.contains(sceneSearch, true)
                }
                Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    filtered.forEach { s ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (s == selectedScene) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                                selectedScene = s
                                showScenePicker = false
                            },
                        ) {
                            Row(modifier = Modifier.padding(11.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(s.displayName, style = MaterialTheme.typography.titleSmall)
                                    Text("分类: ${s.familyName}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("${s.explicitGearCount} 级", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }

    // Single Gear Row Edit Sheet
    editingGear?.let { row ->
        val sc = selectedScene
        if (currentXml != null && sc != null) {
            var chargeText by remember(row) { mutableStateOf(row.charge?.toString() ?: "") }
            var addText by remember(row) { mutableStateOf(row.speedChargeAdd?.toString() ?: "") }
            ModalBottomSheet(onDismissRequest = { editingGear = null }) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("编辑 ${sc.tagName} · 第 ${row.gear} 级", style = MaterialTheme.typography.titleLarge)
                    Text("留空表示继承上级或默认规则，0 表示不限制充电档位。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = chargeText,
                        onValueChange = { chargeText = it },
                        label = { Text("charge（冷却档位，如 0..27）") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = addText,
                        onValueChange = { addText = it },
                        label = { Text("speedChargeAdd（快充增量，如 0）") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                runCatching {
                                    val updated = ThermalParser.updateGear(
                                        currentXml,
                                        sc.familyName,
                                        sc.tagName,
                                        row.gear,
                                        chargeText.trim().takeIf { it.isNotEmpty() }?.toInt(),
                                        addText.trim().takeIf { it.isNotEmpty() }?.toInt(),
                                    )
                                    vm.saveThermalPreset(selectedPreset, updated)
                                }.onFailure { vm.emitMessage("输入数值无效: ${it.message}") }
                                editingGear = null
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("保存该级") }
                        if (row.existsInXml) {
                            OutlinedButton(
                                onClick = {
                                    val updated = ThermalParser.deleteGearRow(currentXml, sc.familyName, sc.tagName, row.gear)
                                    vm.saveThermalPreset(selectedPreset, updated)
                                    editingGear = null
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("移除整行") }
                        }
                    }
                }
            }
        }
    }

    // Batch Gear Range Editor Dialog
    if (showRangeEdit && currentXml != null && selectedScene != null) {
        val sc = selectedScene!!
        var fromG by remember { mutableStateOf("2") }
        var toG by remember { mutableStateOf("6") }
        var chg by remember { mutableStateOf("0") }
        var add by remember { mutableStateOf("0") }
        AlertDialog(
            onDismissRequest = { showRangeEdit = false },
            title = { Text("区间批量设档 · ${sc.tagName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(fromG, { fromG = it }, label = { Text("起始级") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(toG, { toG = it }, label = { Text("结束级") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(chg, { chg = it }, label = { Text("charge（留空则移除）") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(add, { add = it }, label = { Text("speedChargeAdd（留空则移除）") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    runCatching {
                        val a = fromG.trim().toInt().coerceIn(1, 27)
                        val b = toG.trim().toInt().coerceIn(a, 27)
                        val updated = ThermalParser.updateGearRange(
                            currentXml,
                            sc.familyName,
                            sc.tagName,
                            a..b,
                            chg.trim().takeIf { it.isNotEmpty() }?.toInt(),
                            add.trim().takeIf { it.isNotEmpty() }?.toInt(),
                        )
                        vm.saveThermalPreset(selectedPreset, updated)
                    }.onFailure { vm.emitMessage("参数无效: ${it.message}") }
                    showRangeEdit = false
                }) { Text("批量应用") }
            },
            dismissButton = { TextButton(onClick = { showRangeEdit = false }) { Text("取消") } },
        )
    }

    // Add / Copy Scene or Duplicate Preset Dialog
    sceneActionDialog?.let { action ->
        var input by remember { mutableStateOf(if (action == "dupPreset") "$selectedPreset 副本" else "") }
        val title = when (action) {
            "add" -> "新增场景标签"
            "copy" -> "复制当前场景为"
            else -> "复制当前预设为"
        }
        AlertDialog(
            onDismissRequest = { sceneActionDialog = null },
            title = { Text(title) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text(if (action == "dupPreset") "新预设名称" else "包名或分类标签名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    runCatching {
                        val xml = currentXml ?: error("未选择预设")
                        when (action) {
                            "dupPreset" -> {
                                vm.saveThermalPreset(input, xml)
                                selectedPreset = input.trim()
                            }
                            "add" -> {
                                val fam = selectedScene?.familyName ?: "common"
                                vm.saveThermalPreset(selectedPreset, ThermalParser.addScene(xml, fam, input.trim()))
                            }
                            "copy" -> {
                                val sc = selectedScene ?: error("未选择场景")
                                vm.saveThermalPreset(selectedPreset, ThermalParser.copyScene(xml, sc.familyName, sc.tagName, input.trim()))
                            }
                        }
                    }.onFailure { vm.emitMessage(it.message ?: "操作失败") }
                    sceneActionDialog = null
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { sceneActionDialog = null }) { Text("取消") } },
        )
    }

    // Online System Resource Text Viewer & Editor Sheet
    editingResource?.let { res ->
        var textBody by remember(res.key, res.mode) { mutableStateOf(res.text ?: "") }
        ModalBottomSheet(
            onDismissRequest = { editingResource = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(res.key.substringAfterLast('/'), style = MaterialTheme.typography.titleLarge)
                Text(
                    "${res.key}\n${res.size} B · SHA256 ${res.sha256} · ${if (res.mounted) "已挂载" else "原厂"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (res.text != null) {
                    OutlinedTextField(
                        value = textBody,
                        onValueChange = { textBody = it },
                        textStyle = MonoStyle,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 380.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                vm.stageResourceText(res.key, textBody)
                                editingResource = null
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("暂存开机覆盖") }
                        if (res.staged) {
                            OutlinedButton(
                                onClick = {
                                    vm.clearResourceSlot(res.key)
                                    editingResource = null
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("取消覆盖") }
                        }
                    }
                } else {
                    Text("该文件为二进制内容，请使用「导入文件」进行替换覆盖。", style = MaterialTheme.typography.bodySmall)
                    Button(onClick = {
                        val k = res.key
                        editingResource = null
                        onPickResourceFile(k)
                    }) { Text("选择外部文件替换") }
                }
            }
        }
    }
}

@Composable
private fun ResourceRow(
    item: ResourceItem,
    onEditOnline: () -> Unit,
    onPickFile: () -> Unit,
    onClear: () -> Unit,
) {
    val semantic = LocalSemanticColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            if (item.mounted || item.staged) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
        ),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onEditOnline),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(item.key.substringAfterLast('/'), style = MaterialTheme.typography.titleSmall)
            Text(item.key.substringBeforeLast('/'), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (item.quarantinedDigest != null) {
                    StatusPill("隔离", semantic.dangerContainer, semantic.onDangerContainer)
                } else if (item.mounted) {
                    StatusPill("已挂载", semantic.okContainer, semantic.onOkContainer)
                } else if (item.staged) {
                    StatusPill("待生效", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                }
                IconButton(onClick = onPickFile, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = "导入替换", modifier = Modifier.size(18.dp))
                }
                if (item.staged) {
                    IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "取消覆盖", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}
