package dev.chargeboard.gateway

import org.json.JSONArray
import org.json.JSONObject

const val CHG_BASE = "/sys/class/oplus_chg/"
const val BATT_BASE = "/sys/class/power_supply/battery/"
const val USB_BASE = "/sys/class/power_supply/usb/"
const val VOTE_BASE = "/proc/oplus-votable/"

data class VotableMeta(
    val group: String,
    val label: String,
    val unit: String,
    val min: Int,
    val max: Int,
    val step: Int = 50,
    val note: String = "",
)

data class ProtocolToggleSpec(
    val group: String,
    val title: String,
    val subtitle: String,
)

data class ChgUpLimitState(
    val enabled: Boolean,
    val limitPct: Int,
    val field2: String,
    val resumePct: Int,
    val field4: String,
) {
    fun withLimit(newLimit: Int): ChgUpLimitState =
        if (newLimit <= 0) copy(enabled = false)
        else copy(enabled = true, limitPct = newLimit, resumePct = minOf(resumePct, newLimit))

    fun toRaw(): String =
        "${if (enabled) 1 else 0},$limitPct,$field2,$resumePct,$field4"
}

data class SlowChgState(
    val percent: Int,
    val watts: Int,
    val enabled: Boolean,
    val extra: String? = null,
) {
    fun toRaw(): String = "$percent,$watts,${if (enabled) 1 else 0}"
}

/**
 * Houses all device/charging domain knowledge on the App side, keeping the KSU gateway pure & generic.
 */
object HardwareRepo {
    fun parseHistory(data: JSONObject): ChargeHistory {
        val sessions = data.getJSONArray("sessions")
        val format = java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd-HH-mm-ss")
        val zone = java.time.ZoneId.systemDefault()
        return ChargeHistory(List(sessions.length()) { index ->
            sessions.getJSONArray(index).objects().map { r ->
                val time = java.time.LocalDateTime.parse(r.getString("Time"), format)
                // Vendor wired type is a different enum from common/protocol_type.
                val type = r.getInt("Type")
                val protocol = when (type) {
                    1 -> "SDP"
                    2 -> "DCP"
                    3 -> "CDP"
                    5 -> "Type-C"
                    6, 7 -> "USB PD"
                    8 -> "PPS"
                    11, 12 -> "QC"
                    13 -> "VOOC"
                    14 -> "SUPERVOOC"
                    15 -> "UFCS"
                    else -> "类型 $type"
                }
                PowerSample(time.atZone(zone).toInstant().toEpochMilli(),
                    -r.getDouble("Voltage") * r.getDouble("Current") / 1e6, Double.NaN,
                    r.getDouble("Shell") / 10, r.getInt("SOC"), protocol,
                    r.getDouble("Battery") / 10, r.getInt("CoolDown"))
            }
        }, data.getInt("skipped"))
    }


    val keyVotables = listOf(
        "UFCS_CURR",
        "VOOC_CURR",
        "PPS_CURR",
        "WIRED_FCC",
        "WIRED_ICL",
        "COOL_DOWN",
        "PLC_FORCE_BUCK",
        "FV_MAX",
        "FV_MIN",
    )

    val votableMetas: Map<String, VotableMeta> = listOf(
        VotableMeta("UFCS_CURR", "UFCS 电流", "mA", 500, 9100, 100, "融合快充目标电流"),
        VotableMeta("VOOC_CURR", "VOOC 电流", "mA", 500, 9500, 100, "SuperVOOC 闪充目标电流"),
        VotableMeta("PPS_CURR", "PPS 电流", "mA", 500, 5000, 100, "PD/PPS 协议目标电流"),
        VotableMeta("WIRED_FCC", "有线电池限流 (FCC)", "mA", 200, 4400, 100, "有线基础充电电流"),
        VotableMeta("WIRED_ICL", "有线输入限流 (ICL)", "mA", 200, 3000, 100, "USB 输入端限流"),
        VotableMeta("COOL_DOWN", "温控档位", "档", 0, 27, 1, "数值越大限流越强，0=不限"),
        VotableMeta("FV_MAX", "浮充上限电压", "mV", 4080, 4480, 10, "高电压请谨慎，建议仅下调"),
        VotableMeta("FV_MIN", "浮充下限电压", "mV", 4080, 4480, 10, "建议仅下调"),
        VotableMeta("PLC_FORCE_BUCK", "旁路 Buck 锁", "", 0, 1, 1, "1=保持旁路供电请求"),
    ).associateBy { it.group }

    val tunableGroups = listOf("UFCS_CURR", "VOOC_CURR", "PPS_CURR", "WIRED_FCC", "WIRED_ICL", "COOL_DOWN", "FV_MAX", "FV_MIN")

    val protocolToggles = listOf(
        ProtocolToggleSpec("UFCS_DISABLE", "UFCS 融合快充", "通用高功率快充协议"),
        ProtocolToggleSpec("PPS_DISABLE", "PD / PPS 快充", "第三方 PD 调压快充"),
        ProtocolToggleSpec("VOOC_DISABLE", "SuperVOOC 闪充", "一加/OPPO 私有闪充"),
        ProtocolToggleSpec("PD_BOOST_DISABLE", "PD 升压通道", "高电压档位协商"),
        ProtocolToggleSpec("SC8547D_DISABLE:0", "主充电泵 #0", "SC8547D 电荷泵通道 0"),
        ProtocolToggleSpec("SC8547D_DISABLE:1", "副充电泵 #1", "SC8547D 电荷泵通道 1"),
    )

    private val faultLabels = listOf(
        "", "充电器过压", "充电器低压", "电池过热", "电池低温", "电池未连接",
        "电池过压", "电池已满", "充电电流告警", "充电超时", "高温区满充",
        "低温区满充", "", "", "第三方电池满充", "短路检测 CV 异常",
        "短路检测满充异常 2", "短路检测满充异常 3", "短路动态异常 4", "短路动态异常 5",
        "充电器终止", "电量计 I²C 异常", "", "快充异常结束", "MOS 开路",
        "电流不平衡", "电量计停滞", "SOC 跳变", "防膨胀预警", "防膨胀异常", "快充检测失败",
    )

    val healthKeys: LinkedHashMap<String, List<String>> = linkedMapOf(
        "循环次数" to listOf(BATT_BASE + "cycle_count", CHG_BASE + "battery/battery_cc"),
        "电池健康 SOH" to listOf(CHG_BASE + "battery/battery_soh", CHG_BASE + "battery/battery_ui_soh"),
        "满充容量" to listOf(CHG_BASE + "battery/battery_fcc", BATT_BASE + "charge_full"),
        "设计容量" to listOf(CHG_BASE + "battery/design_capacity", BATT_BASE + "charge_full_design"),
        "双电芯状态" to listOf(CHG_BASE + "battery/dual_cells_batt_health"),
        "Type-C 温度" to listOf(CHG_BASE + "usb/usbtemp_value", USB_BASE + "temp"),
        "接口热敏左/右" to listOf(CHG_BASE + "usb/usbtemp_l", CHG_BASE + "usb/usbtemp_r"),
        "热敏电压左/右" to listOf(CHG_BASE + "usb/usbtemp_volt_l", CHG_BASE + "usb/usbtemp_volt_r"),
        "插头方向" to listOf(CHG_BASE + "usb/typec_cc_orientation", "/sys/class/typec/port0/orientation"),
        "OTG 状态" to listOf(CHG_BASE + "usb/otg_switch", CHG_BASE + "usb/otg_online"),
        "故障码" to listOf(CHG_BASE + "battery/battery_notify_code"),
    )

    fun writeOp(key: String, value: Any, forceWrite: Boolean = true, track: Boolean? = null): JSONObject =
        jsonObj(
            "op" to "write_raw",
            "key" to key,
            "value" to value.toString(),
            "forceWrite" to forceWrite,
            "track" to track,
        )

    fun groupOp(op: String, group: String, value: Any = "", forceWrite: Boolean = true, track: Boolean? = null): JSONObject =
        jsonObj(
            "op" to op,
            "group" to group,
            "value" to value.toString(),
            "forceWrite" to forceWrite,
            "track" to track,
        )

    fun decodeFaults(notifyCode: Long, includeFullBit: Boolean = true): List<String> {
        val masked = if (includeFullBit) notifyCode else (notifyCode and (1L shl 7).inv())
        if (masked == 0L) return emptyList()
        return (0..31).filter { (masked and (1L shl it)) != 0L }.map { bit ->
            faultLabels.getOrNull(bit)?.ifBlank { "位 $bit" } ?: "位 $bit"
        }
    }

    fun parseChgUpLimit(raw: String?): ChgUpLimitState? {
        val parts = raw?.trim()?.split(",") ?: return null
        if (parts.size != 5) return null
        val en = parts[0].trim() == "1"
        val limit = parts[1].trim().toIntOrNull() ?: return null
        val resume = parts[3].trim().toIntOrNull() ?: (limit - 5).coerceAtLeast(0)
        return ChgUpLimitState(en, limit, parts[2].trim(), resume, parts[4].trim())
    }

    fun buildChgUpLimitOps(currentRaw: String?, targetLimit: Int): List<JSONObject> {
        val cur = parseChgUpLimit(currentRaw) ?: error("尚未读取到五字段充电上限，请等待一次采样")
        val next = cur.withLimit(targetLimit)
        val en = if (next.enabled) "1" else "0"
        return listOf(
            writeOp("setting:regular_charge_protection_open_power_level", next.limitPct),
            writeOp("setting:regular_charge_protection_switch_state", en),
            writeOp(CHG_BASE + "common/chg_up_limit", next.toRaw()),
        )
    }

    fun parseSlowChg(raw: String?): SlowChgState? {
        val parts = raw?.trim()?.split(",") ?: return null
        if (parts.size < 3) return null
        val pct = parts[0].trim().toIntOrNull() ?: 100
        val w = parts[1].trim().toIntOrNull() ?: 25
        val en = parts[2].trim() == "1"
        return SlowChgState(
            percent = if (pct > 0) pct else 100,
            watts = if (w > 0) w else 25,
            enabled = en,
            extra = parts.getOrNull(3)?.trim(),
        )
    }

    fun parseCapabilities(obj: JSONObject): Capabilities {
        val groupsObj = obj.child("groups")
        val groups = linkedMapOf<String, GroupCapability>()
        for (k in groupsObj.keys()) {
            val g = groupsObj.child(k)
            groups[k] = GroupCapability(
                force = g.optBoolean("force", true),
                release = g.optBoolean("release", true),
                vote = g.optBoolean("vote", false),
            )
        }
        fun strList(key: String): List<String> {
            val a = obj.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).map { a.optString(it) }
        }
        return Capabilities(
            gatewayVersion = obj.optString("gatewayVersion"),
            protocolVersion = obj.optInt("protocolVersion"),
            matched = obj.optBoolean("matched") && !obj.optBoolean("readOnly"),
            interfaces = obj.child("interfaces").let { data ->
                interfaceLabels.keys.filter(data::has).associateWith { data.optBoolean(it) }
            },
            model = obj.optString("model"),
            firmware = obj.optString("firmware"),
            kernel = obj.optString("kernel"),
            persistentServe = obj.optBoolean("persistentServe"),
            domains = strList("domains"),
            openRoots = strList("openRoots"),
            overlayRoots = strList("overlayRoots"),
            groups = groups,
            commands = strList("commands").toSet(),
        )
    }

    fun parseVotable(name: String, o: JSONObject): VotableInfo {
        val eff = o.optJSONObject("effective")
        return VotableInfo(
            name = name,
            effectiveClient = eff?.optStringOrNull("client"),
            effectiveType = eff?.optStringOrNull("type"),
            effectiveValue = eff?.optIntOrNull("value"),
            forceActive = o.optInt("force_active", 0) != 0,
            forceVal = o.optIntOrNull("force_val"),
            canVote = o.optBoolean("can_vote", false),
            status = o.optStringOrNull("status"),
        )
    }

    fun parseSnapshot(o: JSONObject): TelemetrySnapshot {
        val b = o.child("battery")
        val u = o.child("usb")
        val c = o.child("control")
        val p = o.child("policy")
        val sObj = o.child("settings")
        val settings = linkedMapOf<String, String?>()
        for (k in sObj.keys()) settings[k] = sObj.optStringOrNull(k)

        val gObj = o.child("groups")
        val groups = linkedMapOf<String, VotableInfo>()
        for (k in gObj.keys()) groups[k] = parseVotable(k, gObj.child(k))

        val fObj = o.child("forced")
        val forced = linkedMapOf<String, Int>()
        for (k in fObj.keys()) fObj.optIntOrNull(k)?.let { forced[k] = it }

        val sl = o.child("slots")
        val slots = SlotStatus(
            driverId = o.optStringOrNull("driver_id"),
            xmlHash = o.optStringOrNull("xml_hash"),
            activePreset = o.optStringOrNull("active_preset"),
            readonlyBind = if (o.has("readonly_bind") && !o.isNull("readonly_bind")) o.optBoolean("readonly_bind") else null,
            thermalStaged = sl.optBoolean("thermalStaged", o.optBoolean("staged_thermal", false)),
            cfgStaged = sl.optBoolean("cfgStaged", false),
            cfgMounted = sl.optBoolean("cfgMounted", false),
            driverRequested = sl.optStringOrNull("driverRequested"),
            customReady = sl.optBoolean("customReady", false),
            customPending = sl.optStringOrNull("customPending"),
            customQuarantined = sl.optStringOrNull("customQuarantined"),
            thermalPending = sl.optStringOrNull("thermalPending"),
            thermalQuarantined = sl.optStringOrNull("thermalQuarantined"),
            cfgPending = sl.optStringOrNull("cfgPending"),
            cfgQuarantined = sl.optStringOrNull("cfgQuarantined"),
        )

        return TelemetrySnapshot(
            timestampMs = o.optLong("time", System.currentTimeMillis()),
            durationMs = o.optLong("duration_ms", 0L),
            batteryVoltageUv = b.optLongOrNull("voltage_now"),
            batteryCurrentMa = b.optLongOrNull("current_now"),
            capacity = b.optIntOrNull("capacity"),
            batteryTempDeciC = b.optIntOrNull("temp"),
            batteryStatus = b.optStringOrNull("status"),
            usbOnline = u.optInt("online", 0) != 0,
            usbVoltageUv = u.optLongOrNull("voltage_now"),
            usbCurrentUa = u.optLongOrNull("current_now"),
            usbCurrentMaxUa = u.optLongOrNull("current_max"),
            usbType = u.optStringOrNull("usb_type"),
            shellTempMilliC = o.optLongOrNull("shell_mC"),
            protocolType = c.optStringOrNull("protocol_type"),
            adapterPower = c.optStringOrNull("adapter_power"),
            cpaPower = c.optStringOrNull("cpa_power"),
            voocIng = c.optInt("voocchg_ing", 0) != 0,
            fastChargeClass = c.optIntOrNull("ppschg_ing"),
            coolDown = c.optIntOrNull("cool_down"),
            chgUpLimit = c.optStringOrNull("chg_up_limit"),
            slowChgEn = c.optStringOrNull("slow_chg_en"),
            mmiEnable = c.optIntOrNull("mmi_charging_enable")?.let { it != 0 },
            otgSwitch = c.optIntOrNull("otg_switch")?.let { it != 0 },
            plcRaw = c.optStringOrNull("plc"),
            path = PathReadings.parse(JSONObject().also { out ->
                PathReadings.keys.forEach { key -> out.put(key, jsonObj("value" to c.optStringOrNull(key.substringAfterLast('/')))) }
            }),
            notifyCode = c.optStringOrNull("battery_notify_code")?.let { runCatching { java.lang.Long.decode(it) }.getOrNull() } ?: 0L,
            policyCategory = p.optStringOrNull("category"),
            policyGear = p.optIntOrNull("gear"),
            policyCharge = p.optIntOrNull("charge"),
            settings = settings,
            groups = groups,
            forced = forced,
            slots = slots,
        )
    }

    /**
     * Ultra-fast pure sysfs/proc telemetry frame (0 subprocesses!) used for 1s-3s UI refresh and background rules.
     * Merges with slow fields (policy, settings, slots) from the last full snapshot.
     */
    fun readFastTelemetry(client: GatewayClient, base: TelemetrySnapshot): TelemetrySnapshot {
        val start = System.currentTimeMillis()
        val keys = listOf(
            BATT_BASE + "voltage_now",
            BATT_BASE + "current_now",
            BATT_BASE + "capacity",
            BATT_BASE + "temp",
            BATT_BASE + "status",
            USB_BASE + "online",
            USB_BASE + "voltage_now",
            USB_BASE + "current_now",
            USB_BASE + "current_max",
            USB_BASE + "usb_type",
            "/proc/shell-temp",
            CHG_BASE + "usb/otg_switch",
            CHG_BASE + "battery/battery_notify_code",
            CHG_BASE + "common/chg_up_limit",
            CHG_BASE + "battery/mmi_charging_enable",
            CHG_BASE + "battery/slow_chg_en",
            CHG_BASE + "battery/cool_down",
            CHG_BASE + "common/plc",
            CHG_BASE + "common/protocol_type",
            CHG_BASE + "common/adapter_power",
            CHG_BASE + "common/cpa_power",
            CHG_BASE + "battery/voocchg_ing",
            CHG_BASE + "battery/ppschg_ing",
        ) + PathReadings.keys
        val batchRes = client.call("read_batch", jsonObj("keys" to JSONArray(keys))) as JSONObject
        val votes = runCatching { client.call("votables", jsonObj("detail" to true)) as JSONObject }.getOrNull()
        return parseFastTelemetry(batchRes, votes, base, start)
    }

    internal fun parseFastTelemetry(batchRes: JSONObject, votRaw: JSONObject?, base: TelemetrySnapshot, start: Long): TelemetrySnapshot {
        fun str(k: String): String? = batchRes.child(k).optStringOrNull("value")
        fun lng(k: String): Long? = str(k)?.toLongOrNull()
        fun intVal(k: String): Int? = str(k)?.toIntOrNull()

        val groups = linkedMapOf<String, VotableInfo>()
        val forced = linkedMapOf<String, Int>()
        if (votRaw != null) {
            for (k in votRaw.keys()) {
                val info = parseVotable(k, votRaw.child(k))
                groups[k] = info
                if (info.forceActive && info.forceVal != null) forced[k] = info.forceVal
            }
        }

        val notifyRaw = str(CHG_BASE + "battery/battery_notify_code")
        val notify = notifyRaw?.let { runCatching { java.lang.Long.decode(it) }.getOrNull() } ?: 0L

        return base.copy(
            timestampMs = System.currentTimeMillis(),
            durationMs = System.currentTimeMillis() - start,
            batteryVoltageUv = lng(BATT_BASE + "voltage_now"),
            batteryCurrentMa = lng(BATT_BASE + "current_now"),
            capacity = intVal(BATT_BASE + "capacity"),
            batteryTempDeciC = intVal(BATT_BASE + "temp"),
            batteryStatus = str(BATT_BASE + "status"),
            usbOnline = intVal(USB_BASE + "online") == 1,
            usbVoltageUv = lng(USB_BASE + "voltage_now"),
            usbCurrentUa = lng(USB_BASE + "current_now"),
            usbCurrentMaxUa = lng(USB_BASE + "current_max"),
            usbType = str(USB_BASE + "usb_type"),
            shellTempMilliC = lng("/proc/shell-temp"),
            protocolType = str(CHG_BASE + "common/protocol_type"),
            adapterPower = str(CHG_BASE + "common/adapter_power"),
            cpaPower = str(CHG_BASE + "common/cpa_power"),
            voocIng = intVal(CHG_BASE + "battery/voocchg_ing") == 1,
            fastChargeClass = intVal(CHG_BASE + "battery/ppschg_ing"),
            coolDown = intVal(CHG_BASE + "battery/cool_down"),
            chgUpLimit = str(CHG_BASE + "common/chg_up_limit"),
            slowChgEn = str(CHG_BASE + "battery/slow_chg_en"),
            mmiEnable = intVal(CHG_BASE + "battery/mmi_charging_enable")?.let { it != 0 },
            otgSwitch = intVal(CHG_BASE + "usb/otg_switch")?.let { it != 0 },
            plcRaw = str(CHG_BASE + "common/plc"),
            path = PathReadings.parse(batchRes),
            notifyCode = notify,
            groups = groups,
            forced = forced,
        )
    }

    fun parseHealth(data: JSONObject, model: String = ""): List<HealthMetric> {
        fun firstVal(keys: List<String>): Pair<String, String>? {
            for (k in keys) {
                val v = data.child(k).optStringOrNull("value")
                if (v != null) return k to v
            }
            return null
        }

        val metrics = mutableListOf<HealthMetric>()
        val cycle = firstVal(healthKeys["循环次数"]!!)?.second
        metrics += HealthMetric("循环次数", cycle?.let { "$it 次" } ?: "未上报")

        val sohRaw = firstVal(healthKeys["电池健康 SOH"]!!)?.second
        val sohNum = sohRaw?.toFloatOrNull()
        metrics += HealthMetric(
            title = "电池健康度 SOH",
            value = sohRaw?.let { "$it%" } ?: "未上报",
            progress = sohNum?.let { (it / 100f).coerceIn(0f, 1f) },
            isWarning = sohNum != null && sohNum < 80f,
        )

        val fccPair = firstVal(healthKeys["满充容量"]!!)
        val designPair = firstVal(healthKeys["设计容量"]!!)
        fun toMah(pair: Pair<String, String>?): Int? {
            pair ?: return null
            val n = pair.second.toIntOrNull() ?: return null
            return if (pair.first.contains("charge_full")) n / 1000 else n
        }
        val fccMah = toMah(fccPair)
        val designMah = toMah(designPair)
        val capRatio = if (fccMah != null && designMah != null && designMah > 0) {
            (fccMah.toFloat() / designMah.toFloat()).coerceIn(0f, 1.2f)
        } else null
        metrics += HealthMetric(
            title = "满充 / 设计容量",
            value = if (fccMah != null && designMah != null) "$fccMah / $designMah mAh"
            else if (fccMah != null) "$fccMah mAh" else "未上报",
            subtitle = capRatio?.let { "实际容量比 %.1f%%".format(it * 100f) },
            progress = capRatio?.coerceIn(0f, 1f),
        )

        val dual = firstVal(healthKeys["双电芯状态"]!!)?.second
        if (model == "PLR110") {
            metrics += HealthMetric("单电芯 · Ace 6T", "8300 mAh 典型", "额定 8070 mAh · 以电量计实测为准")
        } else if (!dual.isNullOrBlank()) {
            metrics += HealthMetric("双电芯状态上报", dual)
        }

        val usbTemp = firstVal(healthKeys["Type-C 温度"]!!)?.second
        val usbTempFmt = usbTemp?.toDoubleOrNull()?.let {
            if (it > 100) "%.1f ℃".format(it / 10.0) else "%.1f ℃".format(it)
        } ?: usbTemp ?: "未上报"
        val leftT = data.child(CHG_BASE + "usb/usbtemp_l").optStringOrNull("value")
        val rightT = data.child(CHG_BASE + "usb/usbtemp_r").optStringOrNull("value")
        val leftV = data.child(CHG_BASE + "usb/usbtemp_volt_l").optStringOrNull("value")
        val rightV = data.child(CHG_BASE + "usb/usbtemp_volt_r").optStringOrNull("value")
        val sub = listOfNotNull(
            if (leftT != null || rightT != null) "左 ${leftT ?: "—"} / 右 ${rightT ?: "—"}" else null,
            if (leftV != null || rightV != null) "ADC ${leftV ?: "—"} / ${rightV ?: "—"} mV" else null,
        ).joinToString(" · ").ifBlank { null }
        metrics += HealthMetric("Type-C 接口温控", usbTempFmt, subtitle = sub)

        val orient = firstVal(healthKeys["插头方向"]!!)?.second
        val otgSw = data.child(CHG_BASE + "usb/otg_switch").optStringOrNull("value")
        val otgOn = data.child(CHG_BASE + "usb/otg_online").optStringOrNull("value")
        metrics += HealthMetric(
            "接口方向 / OTG",
            orient ?: "未上报",
            subtitle = "OTG 开关 ${otgSw ?: "—"} · 在线 ${otgOn ?: "—"}",
        )

        val notifyRaw = firstVal(healthKeys["故障码"]!!)?.second
        val notifyVal = notifyRaw?.let { runCatching { java.lang.Long.decode(it) }.getOrNull() }
        val faultList = notifyVal?.let { decodeFaults(it) }.orEmpty()
        metrics += HealthMetric(
            title = "驱动故障状态",
            value = when {
                notifyVal == null -> "未上报"
                faultList.isEmpty() -> "正常 · 无告警"
                else -> faultList.joinToString("、")
            },
            subtitle = notifyRaw?.let { "原始位 $it" },
            isWarning = notifyVal != null && (notifyVal and (1L shl 7).inv()) != 0L,
        )

        return metrics
    }

    fun parseCurves(jsonText: String): Map<String, CurveBranch> {
        val root = JSONObject(jsonText)
        val out = linkedMapOf<String, CurveBranch>()
        for ((key, label) in listOf("oplus" to "原厂充电器", "third" to "第三方 UFCS")) {
            val d = root.optJSONObject(key) ?: continue
            val socArr = d.getJSONArray("soc")
            val tempArr = d.getJSONArray("temp")
            val rowsArr = d.getJSONArray("rows")
            val soc = (0 until socArr.length()).map { socArr.getInt(it) }
            val temp = (0 until tempArr.length()).map { tempArr.getInt(it) }
            val grid = (0 until rowsArr.length()).map { i ->
                val row = rowsArr.getJSONArray(i)
                (0 until row.length()).map { j ->
                    val cell = row.getJSONArray(j)
                    (0 until cell.length()).map { k ->
                        val t = cell.getJSONArray(k)
                        CurveTuple(
                            targetMv = t.optLong(0),
                            cutoffMv = t.optLong(1),
                            currentMa = t.optLong(2),
                            flag = t.optLong(3),
                            holdSec = t.optLong(4),
                        )
                    }
                }
            }
            out[key] = CurveBranch(key, label, soc, temp, grid)
        }
        return out
    }

    fun findActiveCurveCell(branch: CurveBranch, socPct: Int?, shellTempC: Double?): Pair<Int, Int>? {
        if (socPct == null || shellTempC == null) return null
        val deciC = shellTempC * 10.0
        val i = (0 until branch.socBounds.size - 1).firstOrNull {
            socPct >= branch.socBounds[0] && socPct <= branch.socBounds[it + 1]
        } ?: return null
        val j = (0 until branch.tempBoundsDeciC.size - 1).firstOrNull {
            deciC >= branch.tempBoundsDeciC[it] && deciC < branch.tempBoundsDeciC[it + 1]
        } ?: return null
        return (i to j).takeIf { !branch.grid.getOrNull(i)?.getOrNull(j).isNullOrEmpty() }
    }

    fun dtPathForCurveCell(branchId: String, socIdx: Int, tempIdx: Int): String {
        val socNames = listOf("min", "low", "mid_low", "mid", "mid_high", "high")
        val tempNames = listOf("little_cold", "cool", "little_cool", "little_cool_high", "normal_low", "normal_high", "warm")
        return "/sys/firmware/devicetree/base/soc/oplus,ufcs_charge/ufcs_charge_${branchId}_strategy/" +
            "strategy_soc_range_${socNames[socIdx]}/strategy_temp_${tempNames[tempIdx]}"
    }
}
