package dev.chargeboard

import android.app.Application
import dev.chargeboard.gateway.observation
import dev.chargeboard.system.BatteryReading
import dev.chargeboard.system.ChargeWidget
import dev.chargeboard.system.WIDGET_LIVE
import dev.chargeboard.system.ChargeTile
import dev.chargeboard.system.COMPLETION_ENABLED
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.chargeboard.gateway.Capabilities
import dev.chargeboard.gateway.CurveBranch
import dev.chargeboard.gateway.DirEntry
import dev.chargeboard.gateway.GatewayClient
import dev.chargeboard.gateway.BootHelper
import dev.chargeboard.gateway.BootStatus
import dev.chargeboard.gateway.ChargeHistory
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.gateway.LinkMonitor
import dev.chargeboard.gateway.LinkState
import dev.chargeboard.gateway.HealthMetric
import dev.chargeboard.gateway.PinnedControl
import dev.chargeboard.gateway.PowerSample
import dev.chargeboard.gateway.ResourceContent
import dev.chargeboard.gateway.ResourceItem
import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.gateway.VotableInfo
import dev.chargeboard.gateway.child
import dev.chargeboard.gateway.jsonObj
import dev.chargeboard.gateway.objects
import dev.chargeboard.gateway.optStringOrNull
import dev.chargeboard.history.*
import dev.chargeboard.curves.*
import dev.chargeboard.rules.RuleItem
import dev.chargeboard.rules.RuleService
import dev.chargeboard.thermal.ThermalParser
import dev.chargeboard.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class PendingWriteConfirmation(
    val title: String,
    val detail: String,
    val warning: String? = null,
    val onConfirm: () -> Unit,
)

class BoardViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("board", Context.MODE_PRIVATE)
    private val thermalPrefs = app.getSharedPreferences("thermal", Context.MODE_PRIVATE)
    val gateway = GatewayClient(app)
    private val _boot = MutableStateFlow<BootStatus?>(null)
    val boot = _boot.asStateFlow()
    private val _bootBusy = MutableStateFlow(false)
    val bootBusy = _bootBusy.asStateFlow()
    private val _bootMessage = MutableStateFlow("")
    val bootMessage = _bootMessage.asStateFlow()

    fun refreshBoot() = bootTask { }

    private fun bootTask(action: (BootStatus) -> Unit) {
        if (!_bootBusy.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _bootMessage.value = ""
                val current = BootHelper.inspect()
                _boot.value = current
                action(current)
            } catch (e: Exception) {
                _bootMessage.value = e.message ?: "读取组件状态失败"
            } finally {
                _bootBusy.value = false
            }
        }
    }

    fun manageBoot(remove: Boolean) {
        val title = if (remove) "卸载开机组件" else "安装或更新开机组件"
        _pendingConfirm.value = PendingWriteConfirmation(title,
            if (remove) "先将下次驱动设为原厂，再由 KernelSU 标记卸载。重启后停止开机挂载。保留的暂存配置可能在重装组件后重新生效。"
            else "由 KernelSU 安装内置组件，保留已有驱动选择与暂存配置。重启后生效。",
            onConfirm = {
                bootTask { before ->
                    check(before.ksu && before.staged == 0 && !before.removing) { "请检查 KernelSU 或待重启操作" }
                    if (remove) {
                        check(before.installed > 0)
                        gateway.call("stage_driver", jsonObj("value" to "stock"))
                        _bootMessage.value = "下次启动已选择原厂驱动"
                        BootHelper.remove()
                    } else {
                        check(_capabilities.value.matched) { "未验证机型或固件，不能安装开机组件" }
                    check(before.installed <= BootHelper.VERSION) { "不支持降级开机组件" }
                        BootHelper.install(getApplication<Application>())
                    }
                    val after = BootHelper.inspect()
                    _boot.value = after
                    sampleNow(true)
                    check(if (remove) after.removing || after.installed == 0
                          else after.staged == BootHelper.VERSION || after.installed == BootHelper.VERSION) {
                        "KernelSU 已返回，未能核实结果，请刷新状态"
                    }
                    _bootMessage.value = "操作已核实，请手动重启"
                }
            })
    }

    private fun checkBoot(driver: Boolean) {
        check(!_bootBusy.value) { "组件操作进行中" }
        val info = BootHelper.inspect()
        _boot.value = info
        check(info.usable) { "请先在「策略」安装并启用开机组件，重启后再试" }
        if (driver) check(info.preinit) { "KernelSU preinit 不可用" }
    }

    private val _capabilities = MutableStateFlow(Capabilities())
    val capabilities = _capabilities.asStateFlow()

    private val _snapshot = MutableStateFlow(TelemetrySnapshot())
    val snapshot = _snapshot.asStateFlow()

    private val monitor = LinkMonitor()
    private val _link = MutableStateFlow(LinkState())
    val link = _link.asStateFlow()

    private val _history = MutableStateFlow<List<PowerSample>>(emptyList())
    val history = _history.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected = _connected.asStateFlow()

    private val _statusLine = MutableStateFlow("正在连接硬件网关…")
    val statusLine = _statusLine.asStateFlow()

    private val _refreshSec = MutableStateFlow(prefs.getInt("interval", 2))
    val refreshSec = _refreshSec.asStateFlow()

    private val _directMode = MutableStateFlow(prefs.getBoolean("direct", false))
    val directMode = _directMode.asStateFlow()

    private val _themeMode = MutableStateFlow(
        runCatching { ThemeMode.valueOf(prefs.getString("theme_mode", ThemeMode.SYSTEM.name)!!) }
            .getOrDefault(ThemeMode.SYSTEM),
    )
    val themeMode = _themeMode.asStateFlow()

    private val _dynamicColor = MutableStateFlow(prefs.getBoolean("dynamic_color", true))
    val dynamicColor = _dynamicColor.asStateFlow()

    private val _pinnedControls = MutableStateFlow(loadLocalPins())
    val pinnedControls = _pinnedControls.asStateFlow()

    private val _pinValues = MutableStateFlow<Map<String, String>>(emptyMap())
    val pinValues = _pinValues.asStateFlow()

    private val _thermalPresets = MutableStateFlow(loadThermalPresets())
    val thermalPresets = _thermalPresets.asStateFlow()

    private val _resources = MutableStateFlow<List<ResourceItem>>(emptyList())
    val resources = _resources.asStateFlow()

    private val _healthMetrics = MutableStateFlow<List<HealthMetric>>(emptyList())
    val healthMetrics = _healthMetrics.asStateFlow()

    private val _curves = MutableStateFlow<Map<String, CurveBranch>>(emptyMap())
    val curves = _curves.asStateFlow()

    private val _rules = MutableStateFlow(RuleItem.decodeList(prefs.getString("rules_v2", null)))
    val rules = _rules.asStateFlow()

    private val _automationEnabled = MutableStateFlow(prefs.getBoolean("automation", false))
    val automationEnabled = _automationEnabled.asStateFlow()

    private val _overlayEnabled = MutableStateFlow(prefs.getBoolean("overlay", false))
    val overlayEnabled = _overlayEnabled.asStateFlow()

    private val _ruleEvents = MutableStateFlow(prefs.getString("rule_events", "[]") ?: "[]")
    val ruleEvents = _ruleEvents.asStateFlow()
    fun refreshRuleEvents() { _ruleEvents.value = prefs.getString("rule_events", "[]") ?: "[]" }

    private val _activeRuleIds = MutableStateFlow<Set<String>>(emptySet())
    val activeRuleIds = _activeRuleIds.asStateFlow()

    private val _ruleStatus = MutableStateFlow(prefs.getString("rule_status", "守护服务未启动") ?: "")
    val ruleStatus = _ruleStatus.asStateFlow()

    private val _recordingLeftSec = MutableStateFlow(0)
    val recordingLeftSec = _recordingLeftSec.asStateFlow()

    private val _recordedCount = MutableStateFlow(0)
    val recordedCount = _recordedCount.asStateFlow()

    private val _pendingConfirm = MutableStateFlow<PendingWriteConfirmation?>(null)
    val pendingConfirm = _pendingConfirm.asStateFlow()

    private val _snackbar = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbar = _snackbar.asSharedFlow()

    private var recordedFrames = JSONArray()
    private var recordEndElapsed = 0L
    private var pollJob: Job? = null
    private var tickCount = 0

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val raw = getApplication<Application>().assets.open("curves.json")
                    .bufferedReader().use { it.readText() }
                _curves.value = HardwareRepo.parseCurves(raw)
            }
        }
    }

    fun emitMessage(msg: String) {
        _snackbar.tryEmit(msg)
    }

    fun dismissConfirm() {
        _pendingConfirm.value = null
    }

    fun setRefreshSec(sec: Int) {
        _refreshSec.value = sec
        prefs.edit().putInt("interval", sec).apply()
        restartPolling()
    }

    fun setDirectMode(enabled: Boolean) {
        _directMode.value = enabled
        prefs.edit().putBoolean("direct", enabled).apply()
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        prefs.edit().putString("theme_mode", mode.name).apply()
    }

    fun setDynamicColor(enabled: Boolean) {
        _dynamicColor.value = enabled
        prefs.edit().putBoolean("dynamic_color", enabled).apply()
    }

    fun onForegroundChanged(foreground: Boolean) {
        if (foreground) {
            syncServicePrefs()
            connectAndRefresh()
            restartPolling()
        } else {
            pollJob?.cancel()
            pollJob = null
        }
    }

    fun connectAndRefresh() {
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                val capRaw = gateway.call("capabilities") as JSONObject
                HardwareRepo.parseCapabilities(capRaw)
            }
            res.onSuccess { cap ->
                _capabilities.value = cap
                _connected.value = true
                _statusLine.value = "${cap.model.ifBlank { "Device" }} · v${cap.gatewayVersion} (P${cap.protocolVersion})"
                if (cap.matched) {
                    syncPinsFromGateway()
                } else {
                    if (_automationEnabled.value) setAutomationEnabled(false)
                    setDirectMode(false)
                    _statusLine.value = "${cap.model} · 只读观察"
                }
                sampleNow(forceFull = true)
            }.onFailure { err ->
                _connected.value = false
                _capabilities.value = Capabilities()
                _statusLine.value = err.message ?: "网关不可用，请检查 KernelSU 授权"
            }
        }
    }

    private fun restartPolling() {
        pollJob?.cancel()
        val interval = _refreshSec.value
        if (interval <= 0) return
        pollJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                syncServicePrefs()
                val needFull = tickCount == 0 || tickCount % 6 == 0
                tickCount++
                sampleInternal(forceFull = needFull)
                delay(interval * 1000L)
            }
        }
    }

    private fun syncServicePrefs() {
        refreshRuleEvents()
        _tracing.value = prefs.getBoolean(TRACE_ENABLED, false)
        _completion.value = prefs.getBoolean(COMPLETION_ENABLED, false)
        _widgetLive.value = prefs.getBoolean(WIDGET_LIVE, false)
        _automationEnabled.value = prefs.getBoolean("automation", false)
        _overlayEnabled.value = prefs.getBoolean("overlay", false)
        _ruleStatus.value = prefs.getString("rule_status", "守护服务未启动") ?: ""
        _activeRuleIds.value = (prefs.getString("active_rule_ids", "") ?: "")
            .split(",").filter { it.isNotBlank() }.toSet()
    }

    fun sampleNow(forceFull: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            sampleInternal(forceFull)
        }
    }

    private fun sampleInternal(forceFull: Boolean) {
        val result = runCatching {
            val cap = _capabilities.value
            if (cap.gatewayVersion.isBlank()) return
            val next = if (!cap.matched) {
                val battery = checkNotNull(BatteryReading.read(getApplication())) { "没有系统电池读数" }
                val raw = runCatching { gateway.call("votables", jsonObj("detail" to true)) as JSONObject }.getOrNull()
                val groups = raw?.keys()?.asSequence()?.associateWith { HardwareRepo.parseVotable(it, raw.child(it)) }.orEmpty()
                battery.observation(System.currentTimeMillis()).copy(groups = groups)
            } else if (forceFull || _snapshot.value.timestampMs == 0L || cap.protocolVersion < 4) {
                val raw = gateway.call("snapshot") as JSONObject
                val parsed = HardwareRepo.parseSnapshot(raw)
                // Also pull all votables on protocol v4 so Dashboard & Workshop have the complete set.
                if (cap.protocolVersion >= 4) {
                    val allVot = runCatching { gateway.call("votables", jsonObj("detail" to true)) as JSONObject }.getOrNull()
                    if (allVot != null) {
                        val merged = linkedMapOf<String, VotableInfo>()
                        for (k in allVot.keys()) merged[k] = HardwareRepo.parseVotable(k, allVot.child(k))
                        parsed.copy(groups = merged)
                    } else parsed
                } else parsed
            } else {
                HardwareRepo.readFastTelemetry(gateway, _snapshot.value)
            }
            next
        }
        result.onSuccess { snap ->
            _connected.value = true
            _snapshot.value = snap
            ChargeTile.samples.value = snap
            ChargeWidget.update(getApplication(), snap)
            _link.value = if (_capabilities.value.matched) monitor.poll(gateway, snap) else LinkState()
            val sample = PowerSample(snap.timestampMs, snap.netWatts, snap.usbWatts, snap.shellTempC, snap.capacity)
            val list = (_history.value + sample).takeLast(180)
            _history.value = list
            if (recordEndElapsed > SystemClock.elapsedRealtime()) {
                recordedFrames.put(
                    jsonObj(
                        "time" to snap.timestampMs,
                        "netW" to snap.netWatts.takeIf { it.isFinite() },
                        "usbW" to snap.usbWatts.takeIf { it.isFinite() },
                        "soc" to snap.capacity,
                        "battTempC" to snap.batteryTempC,
                        "shellTempC" to snap.shellTempC,
                        "protocol" to snap.activeProtocolLabel,
                        "coolDown" to snap.coolDown,
                        "policyCategory" to snap.policyCategory,
                        "policyGear" to snap.policyGear,
                    ),
                )
                _recordedCount.value = recordedFrames.length()
                _recordingLeftSec.value = ((recordEndElapsed - SystemClock.elapsedRealtime()) / 1000L).toInt().coerceAtLeast(0)
            } else if (recordEndElapsed > 0L) {
                recordEndElapsed = 0L
                _recordingLeftSec.value = 0
                emitMessage("限时采样完成，共 ${_recordedCount.value} 帧")
            }
            refreshPinValues()
        }.onFailure { err ->
            if (_snapshot.value.timestampMs == 0L) {
                _statusLine.value = err.message ?: "采样失败"
            }
        }
    }

    fun startRecording(seconds: Int) {
        recordedFrames = JSONArray()
        _recordedCount.value = 0
        recordEndElapsed = SystemClock.elapsedRealtime() + seconds * 1000L
        _recordingLeftSec.value = seconds
        sampleNow(forceFull = false)
        emitMessage("已开始 $seconds 秒限时采样")
    }

    fun getRecordedJson(): String = recordedFrames.toString(2)

    fun sendBatch(title: String, ops: List<JSONObject>, dangerous: Boolean = false, forceWrite: Boolean = true) {
        if (!_capabilities.value.matched) return emitMessage("设备尚未验证，暂不下发控制")
        val warnings = ops.mapNotNull { op ->
            if (op.optString("op") != "force") return@mapNotNull null
            val g = op.optString("group")
            val meta = HardwareRepo.votableMetas[g] ?: return@mapNotNull null
            val v = op.optString("value").toIntOrNull() ?: return@mapNotNull null
            if (v < meta.min || v > meta.max) "$g=$v 超出参考范围 (${meta.min}..${meta.max} ${meta.unit})" else null
        }
        val needConfirm = dangerous || warnings.isNotEmpty() || !_directMode.value ||
            ops.any { it.optString("op") == "force" || it.optBoolean("opaque") || it.optString("key").endsWith("/otg_switch") }

        val exec: () -> Unit = {
            viewModelScope.launch(Dispatchers.IO) {
                val res = runCatching { gateway.batch(ops, forceWrite = forceWrite) }
                res.onSuccess {
                    emitMessage("已生效 · $title")
                    sampleInternal(forceFull = true)
                }.onFailure { err ->
                    emitMessage("失败 · ${err.message}")
                }
            }
        }
        if (!needConfirm) {
            exec()
        } else {
            val detail = ops.joinToString("\n") { op ->
                val target = op.optString("group").ifBlank { op.optString("key").substringAfterLast('/') }
                val action = op.optString("op")
                val v = op.optString("value")
                if (v.isBlank()) "$action  $target" else "$action  $target  →  $v"
            }
            _pendingConfirm.value = PendingWriteConfirmation(
                title = title,
                detail = detail,
                warning = warnings.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                onConfirm = exec,
            )
        }
    }

    fun callOp(
        title: String,
        op: String,
        payload: JSONObject = JSONObject(),
        confirmPrompt: String? = null,
        onResult: ((Any) -> Unit)? = null,
    ) {
        val exec: () -> Unit = {
            viewModelScope.launch(Dispatchers.IO) {
                val res = runCatching {
                    if (op.startsWith("stage_") && !(op == "stage_driver" && payload.optString("value") == "stock")) {
                        checkBoot(op == "stage_driver")
                    }
                    gateway.call(op, payload)
                }
                res.onSuccess { data ->
                    if (onResult != null) {
                        withContext(Dispatchers.Main) { onResult(data) }
                    } else {
                        emitMessage("完成 · $title")
                    }
                    sampleInternal(forceFull = true)
                }.onFailure { err ->
                    emitMessage("失败 · ${err.message}")
                }
            }
        }
        if (confirmPrompt != null) {
            _pendingConfirm.value = PendingWriteConfirmation(title, confirmPrompt, onConfirm = exec)
        } else {
            exec()
        }
    }

    fun releaseAndRestoreAll(force: Boolean = false) {
        _pendingConfirm.value = PendingWriteConfirmation(
            title = "释放强制并恢复全部",
            detail = "将释放所有投票组的外部强制，并把网关记录的节点与设置恢复为初始状态。",
            onConfirm = {
                viewModelScope.launch(Dispatchers.IO) {
                    val r1 = runCatching { gateway.call("release_all", jsonObj("forceWrite" to true)) }
                    val r2 = runCatching { gateway.call("restore_all", jsonObj("forceWrite" to force)) }
                    val msg = buildString {
                        append("释放: ")
                        append(if (r1.isSuccess) "完成" else r1.exceptionOrNull()?.message)
                        append(" · 恢复: ")
                        append(if (r2.isSuccess) "完成" else r2.exceptionOrNull()?.message)
                    }
                    emitMessage(msg)
                    sampleInternal(forceFull = true)
                }
            },
        )
    }

    fun clearJournal(key: String = "") {
        callOp(if (key.isBlank()) "清空事务日志" else "清除冲突记录", "clear_journal", jsonObj("key" to key))
    }

    fun clearQuarantine(slot: String = "all") {
        callOp("解除开机隔离", "clear_quarantine", jsonObj("name" to slot))
    }

    fun fetchVotableDetail(group: String, onDone: (VotableInfo) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val raw = gateway.call("votable_detail", jsonObj("group" to group)) as JSONObject
                HardwareRepo.parseVotable(group, raw)
            }.onSuccess { info ->
                withContext(Dispatchers.Main) { onDone(info) }
            }.onFailure { emitMessage("读取失败: ${it.message}") }
        }
    }

    fun fetchJournal(onDone: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { gateway.call("journal") }.onSuccess { res ->
                val text = if (res is JSONObject) res.toString(2) else res.toString()
                withContext(Dispatchers.Main) { onDone(text) }
            }.onFailure { emitMessage("读取日志失败: ${it.message}") }
        }
    }

    // ---- Thermal Presets & Boot Slots ----
    private fun loadThermalPresets(): Map<String, String> {
        val map = sortedMapOf<String, String>()
        for ((k, v) in thermalPrefs.all) {
            if (v is String && v.isNotBlank()) map[k] = v
        }
        return map
    }

    fun stockThermalXml(): String =
        getApplication<Application>().assets.open("thermal-stock.xml").bufferedReader().use { it.readText() }

    fun saveThermalPreset(name: String, xml: String) {
        val trimmed = name.trim()
        require(trimmed.isNotBlank() && trimmed.length <= 80) { "预设名长度须为 1..80" }
        ThermalParser.parse(xml)
        thermalPrefs.edit().putString(trimmed, xml).apply()
        _thermalPresets.value = loadThermalPresets()
        emitMessage("已保存预设 · $trimmed")
    }

    fun deleteThermalPreset(name: String) {
        thermalPrefs.edit().remove(name).apply()
        _thermalPresets.value = loadThermalPresets()
        emitMessage("已删除预设 · $name")
    }

    fun createFromTemplate(templateId: Int, defaultName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val xml = ThermalParser.generateFromTemplate(stockThermalXml(), templateId)
                var name = defaultName
                var n = 2
                while (thermalPrefs.contains(name)) {
                    name = "$defaultName $n"
                    n++
                }
                thermalPrefs.edit().putString(name, xml).apply()
                _thermalPresets.value = loadThermalPresets()
                name
            }.onSuccess { emitMessage("已从模板创建「$it」") }
                .onFailure { emitMessage("模板创建失败: ${it.message}") }
        }
    }

    fun importDeviceThermal(source: String, presetName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val xml = if (source == "stock") stockThermalXml()
                    else gateway.call("read_thermal", jsonObj("name" to source)).toString()
                ThermalParser.parse(xml)
                var name = presetName
                var n = 2
                while (thermalPrefs.contains(name)) {
                    name = "$presetName $n"
                    n++
                }
                thermalPrefs.edit().putString(name, xml).apply()
                _thermalPresets.value = loadThermalPresets()
                name
            }.onSuccess { emitMessage("已导入设备配置为「$it」") }
                .onFailure { emitMessage("读取设备配置失败: ${it.message}") }
        }
    }

    fun applyThermalNow(xml: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val fresh = HardwareRepo.parseSnapshot(gateway.call("snapshot") as JSONObject)
                _snapshot.value = fresh
                val charge = ThermalParser.matchCurrentCharge(xml, fresh.policyCategory, fresh.policyGear)
                Triple(fresh.policyCategory ?: "", fresh.policyGear ?: 0, charge)
            }.onSuccess { (cat, gear, charge) ->
                sendBatch(
                    "请求当前场景档 ($cat · ${gear}级 → $charge)",
                    listOf(HardwareRepo.writeOp("/sys/class/oplus_chg/battery/cool_down", charge)),
                )
            }.onFailure { emitMessage(it.message ?: "无法匹配当前场景档位") }
        }
    }

    fun stageThermalXml(name: String, xml: String) {
        callOp(
            title = "暂存开机热控",
            op = "stage_thermal",
            payload = jsonObj("value" to xml),
            confirmPrompt = "将「$name」暂存为下次开机的只读热控覆盖配置（含私有挂载校验与故障自动隔离）。",
        )
    }

    fun stageDriverMode(mode: String) {
        val label = when (mode) {
            "stock" -> "原厂驱动"
            "led" -> ".705 有线与 PPS 亮屏补丁（不修改 UFCS 限流）"
            else -> "自定义 EROFS 驱动"
        }
        callOp(
            title = "切换开机驱动",
            op = "stage_driver",
            payload = jsonObj("value" to mode),
            confirmPrompt = "下次重启时将在 preinit 阶段切换为「$label」。",
        )
    }

    fun importCustomDriver(bytes: ByteArray, activate: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            emitMessage("正在校验自定义 EROFS 镜像与内核 vermagic…")
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            runCatching {
                checkBoot(true)
                gateway.call("stage_driver_file", jsonObj("value" to b64, "activate" to activate), writeChannelHint = true)
            }.onSuccess {
                emitMessage(if (activate) "自定义驱动已验证并设为下次开机生效" else "自定义驱动已导入并验证通过")
                sampleInternal(forceFull = true)
            }.onFailure { err ->
                emitMessage("驱动校验失败: ${err.message}")
            }
        }
    }

    fun loadResources(filter: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val arr = gateway.call("resources", jsonObj("filter" to filter)) as JSONArray
                arr.objects().map { o ->
                    ResourceItem(
                        key = o.optString("key"),
                        id = o.optString("id"),
                        staged = o.optBoolean("staged"),
                        mounted = o.optBoolean("mounted"),
                        quarantinedDigest = o.optStringOrNull("quarantinedDigest"),
                    )
                }
            }.onSuccess { _resources.value = it }
                .onFailure { emitMessage("枚举系统配置失败: ${it.message}") }
        }
    }

    fun readResourceContent(key: String, mode: String = "active", onDone: (ResourceContent) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val o = gateway.call("read_resource", jsonObj("key" to key, "name" to mode)) as JSONObject
                ResourceContent(
                    key = o.optString("key"),
                    mode = o.optString("mode"),
                    size = o.optInt("size"),
                    sha256 = o.optString("sha256"),
                    mounted = o.optBoolean("mounted"),
                    staged = o.optBoolean("staged"),
                    quarantinedDigest = o.optStringOrNull("quarantinedDigest"),
                    text = o.optStringOrNull("text"),
                    base64 = o.optString("base64"),
                )
            }.onSuccess { withContext(Dispatchers.Main) { onDone(it) } }
                .onFailure { emitMessage("读取配置失败: ${it.message}") }
        }
    }

    fun stageResourceText(key: String, content: String) {
        val b64 = Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        stageResourceBase64(key, b64)
    }

    fun stageResourceBase64(key: String, b64: String) {
        val op = if (key == "/odm/etc/charge.cfg") "stage_cfg" else "stage_resource"
        val payload = if (op == "stage_cfg") jsonObj("value" to b64) else jsonObj("key" to key, "value" to b64)
        callOp(
            title = "暂存配置覆盖",
            op = op,
            payload = payload,
            confirmPrompt = "将在下次开机以只读 bind mount 覆盖：\n$key",
            onResult = {
                emitMessage("已暂存开机覆盖 · ${key.substringAfterLast('/')}")
                loadResources()
            },
        )
    }

    fun clearResourceSlot(key: String) {
        val op = if (key == "/odm/etc/charge.cfg") "clear_cfg" else "clear_resource"
        val payload = if (op == "clear_cfg") JSONObject() else jsonObj("key" to key)
        callOp("取消覆盖", op, payload) {
            emitMessage("已取消下次开机覆盖")
            loadResources()
        }
    }

    // ---- Hardware Browser & Diagnostics ----
    fun listDir(key: String, filter: String = "", onDone: (Result<List<DirEntry>>) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val arr = gateway.call("list_dir", jsonObj("key" to key, "filter" to filter)) as JSONArray
                arr.objects().map { o ->
                    val full = o.optString("key")
                    val name = o.optString("name").ifBlank {
                        full.substringAfterLast('/').removePrefix("setting:")
                    }
                    DirEntry(
                        key = full,
                        name = name,
                        value = o.optStringOrNull("value"),
                        directory = o.optBoolean("directory"),
                        mode = o.optStringOrNull("mode"),
                        read = o.optBoolean("read", true),
                        write = o.optBoolean("write", false),
                    )
                }.sortedWith(compareBy({ !it.directory }, { it.name.lowercase() }))
            }
            withContext(Dispatchers.Main) { onDone(result) }
        }
    }

    fun readSingleNode(key: String, onDone: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                when {
                    key.startsWith("/sys/firmware/devicetree/") -> {
                        val o = gateway.call("read_dt", jsonObj("key" to key)) as JSONObject
                        o.toString(2)
                    }
                    key.startsWith("prop:") -> {
                        gateway.call("getprop", jsonObj("key" to key.removePrefix("prop:"))).toString()
                    }
                    else -> {
                        val res = gateway.call("read_batch", jsonObj("keys" to JSONArray(listOf(key)))) as JSONObject
                        val item = res.child(key)
                        item.optStringOrNull("value") ?: item.toString(2)
                    }
                }
            }.onSuccess { v -> withContext(Dispatchers.Main) { onDone(v) } }
                .onFailure { emitMessage("读取失败: ${it.message}") }
        }
    }

    fun writeSingleNode(key: String, value: String, opaque: Boolean) {
        if (key.startsWith("prop:")) {
            callOp(
                "设置系统属性",
                "setprop",
                jsonObj("key" to key.removePrefix("prop:"), "value" to value),
                confirmPrompt = "$key ← $value",
            )
            return
        }
        if (opaque) {
            callOp(
                "发送命令型写入",
                "write_raw",
                jsonObj("key" to key, "value" to value, "opaque" to true, "forceWrite" to true),
                confirmPrompt = "命令型接口（无法自动回读撤销）：\n$key ← $value",
            )
        } else {
            sendBatch(
                "写入 ${key.substringAfterLast('/')}",
                listOf(HardwareRepo.writeOp(key, value)),
            )
        }
    }

    fun fetchLog(source: String, filter: String, lines: Int = 300, onDone: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                if (_capabilities.value.protocolVersion >= 4) {
                    gateway.call("log", jsonObj("source" to source, "filter" to filter, "lines" to lines)).toString()
                } else {
                    gateway.call("dmesg_charge").toString()
                }
            }.onSuccess { text -> withContext(Dispatchers.Main) { onDone(text.ifBlank { "(无匹配日志)" }) } }
                .onFailure { emitMessage("读取日志失败: ${it.message}") }
        }
    }

    fun fetchDumpsys(service: String, args: List<String> = emptyList(), onDone: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                gateway.call("dumpsys", jsonObj("service" to service, "args" to JSONArray(args))).toString()
            }.onSuccess { text -> withContext(Dispatchers.Main) { onDone(text.ifBlank { "(无输出)" }) } }
                .onFailure { emitMessage("Dumpsys 失败: ${it.message}") }
        }
    }

    // ---- Pinned Controls & Macros ----
    private fun loadLocalPins(): List<PinnedControl> {
        val raw = prefs.getString("cards", "[]") ?: "[]"
        return runCatching {
            JSONArray(raw).objects().mapIndexed { idx, obj -> PinnedControl.fromJson(obj, idx) }
        }.getOrDefault(emptyList())
    }

    fun savePinnedControls(list: List<PinnedControl>) {
        _pinnedControls.value = list
        val json = JSONArray(list.map { it.toJson() }).toString()
        prefs.edit().putString("cards", json).putBoolean("cardsDirty", true).apply()
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching {
                gateway.call("save_profile", jsonObj("name" to "board-controls", "value" to json), writeChannelHint = true)
            }
            if (r.isSuccess) prefs.edit().putBoolean("cardsDirty", false).apply()
            refreshPinValues()
        }
    }

    private fun syncPinsFromGateway() {
        val local = prefs.getString("cards", "[]") ?: "[]"
        if (prefs.getBoolean("cardsDirty", false)) {
            runCatching {
                gateway.call("save_profile", jsonObj("name" to "board-controls", "value" to local), writeChannelHint = true)
                prefs.edit().putBoolean("cardsDirty", false).apply()
            }
            return
        }
        runCatching {
            val names = gateway.call("profiles") as JSONArray
            if ((0 until names.length()).any { names.optString(it) == "board-controls" }) {
                val remote = gateway.call("get_profile", jsonObj("name" to "board-controls")).toString()
                val parsed = JSONArray(remote).objects().mapIndexed { i, o -> PinnedControl.fromJson(o, i) }
                if (remote != local) {
                    prefs.edit().putString("cards", remote).apply()
                    _pinnedControls.value = parsed
                }
            } else if (local != "[]") {
                gateway.call("save_profile", jsonObj("name" to "board-controls", "value" to local), writeChannelHint = true)
            }
        }
    }

    private fun refreshPinValues() {
        val keys = _pinnedControls.value
            .mapNotNull { it.action?.optStringOrNull("key") }
            .distinct()
            .take(128)
        if (keys.isEmpty()) return
        runCatching {
            val res = gateway.call("read_batch", jsonObj("keys" to JSONArray(keys))) as JSONObject
            val map = linkedMapOf<String, String>()
            for (k in keys) {
                res.child(k).optStringOrNull("value")?.let { map[k] = it }
            }
            _pinValues.value = map
        }
    }

    fun executePinnedControl(item: PinnedControl, value: String, releaseIfForce: Boolean = false) {
        if (item.kind == 3 && item.macro.isNotEmpty()) {
            sendBatch(item.name, item.macro)
            return
        }
        val baseAction = item.action ?: return
        val opObj = JSONObject(baseAction.toString()).put("value", value).put("forceWrite", true)
        if (releaseIfForce && opObj.optString("op") == "force") {
            opObj.put("op", "release")
        }
        if (opObj.optBoolean("opaque")) {
            callOp(item.name, opObj.optString("op"), opObj, confirmPrompt = "执行命令型动作：\n$opObj")
        } else {
            sendBatch(item.name, listOf(opObj))
        }
    }

    // ---- Automation Rules ----
    fun updateRules(next: List<RuleItem>) {
        _rules.value = next
        val encoded = RuleItem.encodeList(next)
        prefs.edit().putString("rules_v2", encoded).apply()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                gateway.call("save_profile", jsonObj("name" to "board-rules", "value" to encoded), writeChannelHint = true)
            }
        }
        if (_automationEnabled.value) {
            RuleService.sendAction(getApplication(), RuleService.ACTION_RULES)
        }
    }

    fun setAutomationEnabled(enabled: Boolean) {
        if (enabled && !_capabilities.value.matched) return emitMessage("此固件仅支持模拟运行")
        prefs.edit().putBoolean("automation", enabled).apply()
        _automationEnabled.value = enabled
        syncMonitoring()
        emitMessage(if (enabled) "自动化守护已启用" else "自动化守护已停止")
    }

    fun setOverlayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("overlay", enabled).apply()
        _overlayEnabled.value = enabled
        if (_automationEnabled.value) {
            RuleService.sendAction(getApplication(), RuleService.ACTION_RULES)
        }
    }

    private val _widgetLive = MutableStateFlow(prefs.getBoolean(WIDGET_LIVE, false))
    val widgetLive = _widgetLive.asStateFlow()

    fun setWidgetLive(enabled: Boolean) {
        if (enabled && !ChargeWidget.installed(getApplication())) {
            emitMessage("请先在桌面添加「充电速览」")
            return
        }
        prefs.edit().putBoolean(WIDGET_LIVE, enabled).apply()
        _widgetLive.value = enabled
        syncMonitoring()
    }

    private val _completion = MutableStateFlow(prefs.getBoolean(COMPLETION_ENABLED, false))
    val completion = _completion.asStateFlow()

    fun setCompletion(enabled: Boolean) {
        prefs.edit().putBoolean(COMPLETION_ENABLED, enabled).apply()
        _completion.value = enabled
        syncMonitoring()
    }

    private val _tracing = MutableStateFlow(prefs.getBoolean(TRACE_ENABLED, false))
    val tracing = _tracing.asStateFlow()
    private val _traceNodes = MutableStateFlow(prefs.getStringSet(TRACE_NODES, emptySet()).orEmpty().toSortedSet().toSet())
    val traceNodes = _traceNodes.asStateFlow()
    private val _sessions = MutableStateFlow<List<Long>>(emptyList())
    val sessions = _sessions.asStateFlow()
    private val _replay = MutableStateFlow<TraceSession?>(null)
    val replay = _replay.asStateFlow()
    private var replayLoad: Job? = null
    private val _comparisonLink = MutableStateFlow<LinkReport?>(null)
    val comparisonLink = _comparisonLink.asStateFlow()
    private var linkJob: Job? = null

    fun compareLink(id: Long?) {
        linkJob?.cancel()
        _comparisonLink.value = null
        if (id == null) return
        linkJob = viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val frames = traceFiles(getApplication()).read(id).frames
                    require(frames.isNotEmpty()) { "此会话无有效采样" }
                    linkReport(frames)
                }
            }.onSuccess { _comparisonLink.value = it }
                .onFailure { if (isActive) emitMessage("无法读取对比会话 · ${it.message}") }
        }
    }

    fun setTracing(enabled: Boolean) {
        prefs.edit().putBoolean(TRACE_ENABLED, enabled).apply()
        _tracing.value = enabled
        syncMonitoring()
    }

    private fun syncMonitoring() {
        val ctx = getApplication<Application>()
        if (RuleService.monitoringEnabled(prefs)) RuleService.sendAction(ctx, RuleService.ACTION_RULES)
        else ctx.stopService(Intent(ctx, RuleService::class.java))
    }

    fun toggleTraceNode(key: String) {
        if (!isTraceNode(key)) return
        val nodes = _traceNodes.value
        if (key !in nodes && nodes.size >= 8) return emitMessage("最多记录 8 个自定义通道")
        val updated = if (key in nodes) nodes - key else nodes + key
        prefs.edit().putStringSet(TRACE_NODES, updated).apply()
        _traceNodes.value = updated
    }

    fun refreshSessions() {
        viewModelScope.launch(Dispatchers.IO) {
            _sessions.value = traceFiles(getApplication()).sessions()
        }
    }

    fun loadReplay(id: Long? = null) {
        replayLoad?.cancel()
        replayLoad = viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val files = traceFiles(getApplication())
                    val ids = files.sessions()
                    ids to (id?.takeIf { it in ids } ?: ids.firstOrNull())?.let(files::read)
                }
            }
            if (!isActive) return@launch
            result.onSuccess { (ids, data) ->
                _sessions.value = ids
                _replay.value = data
            }.onFailure { emitMessage("读取会话失败 · ${it.message}") }
        }
    }

    // ---- Health & Curves ----
    private val _archive = MutableStateFlow<ChargeHistory?>(null)
    val archive = _archive.asStateFlow()
    private val _archiveMessage = MutableStateFlow("")
    val archiveMessage = _archiveMessage.asStateFlow()

    fun loadArchive() {
        if (_archiveMessage.value == "读取中…") return
        _archiveMessage.value = "读取中…"
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { HardwareRepo.parseHistory(gateway.call("battery_history") as JSONObject) }
                .onSuccess {
                    _archive.value = it
                    _archiveMessage.value = if (it.skipped > 0) "已跳过 ${it.skipped} 条异常记录" else ""
                }.onFailure { _archiveMessage.value = "读取失败 · ${it.message}" }
        }
    }

    private val healthHistory = HealthHistory(app)
    private val _healthDays = MutableStateFlow<List<HealthDay>>(emptyList())
    val healthDays = _healthDays.asStateFlow()
    private val _gauge = MutableStateFlow<Map<String,String>>(emptyMap())
    val gauge = _gauge.asStateFlow()

    private val _healthStatus = MutableStateFlow("")
    val healthStatus = _healthStatus.asStateFlow()

    fun loadHealth() {
        if (_healthStatus.value == "读取中") return
        _healthStatus.value = "读取中"
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                _healthDays.value = healthHistory.load()
                val keys = (HardwareRepo.healthKeys.values.flatten() + gaugeKeys).distinct()
                val raw = gateway.call("read_batch", jsonObj("keys" to JSONArray(keys))) as JSONObject
                _gauge.value = gaugeReading(raw)
                healthHistory.save(raw)
                _healthDays.value = healthHistory.load()
                HardwareRepo.parseHealth(raw, _capabilities.value.model)
            }.onSuccess {
                _healthMetrics.value = it
                _healthStatus.value = if (it.isEmpty()) "设备未提供电池健康数据" else ""
            }.onFailure {
                _healthStatus.value = "电量计读取失败，请检查网关连接和 Root 授权后刷新。"
            }
        }
    }

    private val _plans = MutableStateFlow(CurvePlan.decode(prefs.getString("curve_plans", null)))
    val plans = _plans.asStateFlow()
    private val _drafts = MutableStateFlow<Map<String, Limits>>(emptyMap())
    val drafts = _drafts.asStateFlow()

    fun setDraft(signature: String, limits: Limits) {
        _drafts.value = _drafts.value + (signature to limits)
    }

    fun savePlan(branch: CurveBranch, digest: String, title: String, limits: Limits) {
        val version = CurvePlan(branch.id, digest, System.currentTimeMillis(), title.trim().take(48), limits)
        replacePlans(listOf(version) + _plans.value)
        emitMessage("已保存本机离线版本")
    }

    fun deletePlan(plan: CurvePlan) = replacePlans(_plans.value - plan)

    private fun replacePlans(next: List<CurvePlan>) {
        prefs.edit().putString("curve_plans", JSONArray(next.map { it.json() }).toString()).apply()
        _plans.value = next
    }

    private val _deviceCurves = MutableStateFlow<List<CurveBranch>>(emptyList())
    val deviceCurves = _deviceCurves.asStateFlow()
    private val _scanStatus = MutableStateFlow("")
    val scanStatus = _scanStatus.asStateFlow()

    fun scanCurves() {
        if (_scanStatus.value == "读取中…") return
        _scanStatus.value = "读取中…"
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { CurveLibrary.parse(gateway.call("charge_curves") as JSONObject) }
                .onSuccess { result ->
                    val hashes = JSONObject()
                    result.branches.forEach { hashes.put(it.id, it.fingerprint()) }
                    val previous = JSONObject(prefs.getString("curve_hashes", "{}") ?: "{}")
                    val ids = (previous.keys().asSequence() + hashes.keys().asSequence()).distinct().toList()
                    val changed = ids.filter { previous.optString(it) != hashes.optString(it) }
                    val comparison = when {
                        previous.length() == 0 -> "首次读取"
                        changed.isEmpty() -> "与上次一致"
                        else -> "与上次差异 ${changed.size} 项 · " + changed.joinToString { it.substringAfterLast('/') }
                    }
                    if (result.branches.isNotEmpty() && result.skipped == 0 && result.warnings.isEmpty())
                        prefs.edit().putString("curve_hashes", hashes.toString()).apply()
                    _deviceCurves.value = result.branches
                    _scanStatus.value = (listOf("设备树 ${result.branches.size} 套 · $comparison") +
                        listOfNotNull("跳过 ${result.skipped} 项".takeIf { result.skipped > 0 }) + result.warnings).joinToString("\n")
                }
                .onFailure { _scanStatus.value = "设备树读取失败 · ${it.message}" }
        }
    }

    fun compareCurveWithDeviceTree(
        branchId: String,
        socIdx: Int,
        tempIdx: Int,
        expectedFlat: List<Long>,
        onDone: (Boolean, String, List<Long>) -> Unit,
    ) {
        val dtPath = HardwareRepo.dtPathForCurveCell(branchId, socIdx, tempIdx)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val obj = gateway.call("read_dt", jsonObj("key" to dtPath)) as JSONObject
                val arr = obj.optJSONArray("u32") ?: JSONArray()
                val actual = (0 until arr.length()).map { arr.getLong(it) }
                Triple(actual == expectedFlat, dtPath.substringAfter("soc/"), actual)
            }.onSuccess { (same, rel, actual) ->
                withContext(Dispatchers.Main) { onDone(same, rel, actual) }
            }.onFailure { emitMessage("读取设备树失败: ${it.message}") }
        }
    }

    override fun onCleared() {
        pollJob?.cancel()
        gateway.close()
        super.onCleared()
    }
}
