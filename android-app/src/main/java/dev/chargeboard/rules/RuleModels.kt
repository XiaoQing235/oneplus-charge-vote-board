package dev.chargeboard.rules

import dev.chargeboard.gateway.jsonObj
import dev.chargeboard.gateway.objects
import org.json.JSONArray
import org.json.JSONObject

enum class ConditionType(val label: String) {
    PLUG_IN("插线瞬间"),
    SOC_HYSTERESIS("电量滞回区间"),
    TEMP_HYSTERESIS("壳温滞回区间"),
    TIME_WINDOW("定时时间段"),
    SCREEN_STATE("屏幕状态"),
    PROTOCOL_MATCH("充电协议匹配"),
    SOC_RANGE("电量范围"),
    FOREGROUND("前台应用"),
    ADAPTER("适配器类型"),
    TEMP_RISE("壳温上升速率"),
    POWER_CHANGE("净功率变化"),
}

enum class ActionType(val label: String) {
    RELEASE_ALL("释放全部强制"),
    MMI_PAUSE("暂停充电 (MMI)"),
    SLOW_CHARGE("开启慢充限功率"),
    FORCE_GROUP("投票组强控限值"),
    BYPASS_CHARGE("旁路供电"),
    COOL_DOWN("设温控 CoolDown 档"),
    WRITE_NODE("写入指定节点"),
    RECORD("记录会话"),
    OVERLAY("显示悬浮功率"),
}

data class RuleItem(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val conditionType: ConditionType,
    // Condition params
    val upperSoc: Int = 90,
    val lowerSoc: Int = 80,
    val triggerTempC: Double = 40.0,
    val releaseTempC: Double = 38.0,
    val startHour: Int = 22,
    val endHour: Int = 7,
    val requireScreenOn: Boolean = true,
    val protocolQuery: String = "UFCS",
    // Action params
    val actionType: ActionType,
    val slowWatts: Int = 25,
    val slowPct: Int = 100,
    val targetGroup: String = "UFCS_CURR",
    val targetValue: String = "1500",
    val coolDownLevel: Int = 8,
    val nodeKey: String = "",
    val nodeActiveVal: String = "1",
    val nodeRestoreVal: String = "0",
    val moreConditions: List<ConditionType> = emptyList(),
    val moreActions: List<ActionType> = emptyList(),
    val anyCondition: Boolean = false,
    val priority: Int = 0,
    val enterSeconds: Int = 0,
    val leaveSeconds: Int = 0,
    val rangeLow: Int = 20,
    val rangeHigh: Int = 80,
    val foreground: String = "",
    val adapterKind: String = "原厂",
    val minAdapterW: Int = 0,
    val risePerMinute: Double = 1.0,
    val powerChangeW: Double = 8.0,
    val falling: Boolean = true,
) {
    val conditions get() = (listOf(conditionType) + moreConditions).distinct()
    val actions get() = (listOf(actionType) + moreActions).distinct()

    fun summary(): String {
        val cond = conditions.joinToString(if (anyCondition) " 或 " else " 且 ") { when (it) {
            ConditionType.PLUG_IN -> "插线瞬间"
            ConditionType.SOC_HYSTERESIS -> "电量 ≥$upperSoc% 触发，≤$lowerSoc% 恢复"
            ConditionType.TEMP_HYSTERESIS -> "壳温 ≥${"%.1f".format(triggerTempC)}℃ 触发，≤${"%.1f".format(releaseTempC)}℃ 恢复"
            ConditionType.TIME_WINDOW -> "${"%02d".format(startHour)}:00 – ${"%02d".format(endHour)}:00"
            ConditionType.SCREEN_STATE -> if (requireScreenOn) "充电且亮屏时" else "充电且息屏时"
            ConditionType.PROTOCOL_MATCH -> "协议包含 $protocolQuery"
            ConditionType.SOC_RANGE -> "$rangeLow–$rangeHigh%"
            ConditionType.FOREGROUND -> "前台 $foreground"
            ConditionType.ADAPTER -> "$adapterKind ≥ $minAdapterW W"
            ConditionType.TEMP_RISE -> "升温 ≥ $risePerMinute ℃/分"
            ConditionType.POWER_CHANGE -> "净功率${if (falling) "下降" else "上升"} ≥ $powerChangeW W"
        } }
        val act = actions.joinToString(" + ") { when (it) {
            ActionType.RELEASE_ALL -> "释放全部强制"
            ActionType.MMI_PAUSE -> "暂停充电 (MMI=0)"
            ActionType.SLOW_CHARGE -> "慢充 ${slowWatts}W (${slowPct}%)"
            ActionType.FORCE_GROUP -> "$targetGroup → $targetValue"
            ActionType.BYPASS_CHARGE -> "启用旁路供电"
            ActionType.COOL_DOWN -> "CoolDown → $coolDownLevel 档"
            ActionType.WRITE_NODE -> "${nodeKey.substringAfterLast('/')} ← $nodeActiveVal"
            ActionType.RECORD -> "记录会话"
            ActionType.OVERLAY -> "悬浮功率"
        } }
        val delays = if (enterSeconds + leaveSeconds > 0) " · 持续 ${enterSeconds}s / 延迟恢复 ${leaveSeconds}s" else ""
        return "优先级 $priority · $cond  →  $act$delays"
    }

    fun toJson(): JSONObject = jsonObj(
        "id" to id,
        "name" to name,
        "enabled" to enabled,
        "conditionType" to conditionType.name,
        "upperSoc" to upperSoc,
        "lowerSoc" to lowerSoc,
        "triggerTempC" to triggerTempC,
        "releaseTempC" to releaseTempC,
        "startHour" to startHour,
        "endHour" to endHour,
        "requireScreenOn" to requireScreenOn,
        "protocolQuery" to protocolQuery,
        "actionType" to actionType.name,
        "slowWatts" to slowWatts,
        "slowPct" to slowPct,
        "targetGroup" to targetGroup,
        "targetValue" to targetValue,
        "coolDownLevel" to coolDownLevel,
        "nodeKey" to nodeKey,
        "nodeActiveVal" to nodeActiveVal,
        "nodeRestoreVal" to nodeRestoreVal,
        "moreConditions" to JSONArray(moreConditions.map { it.name }),
        "moreActions" to JSONArray(moreActions.map { it.name }),
        "anyCondition" to anyCondition, "priority" to priority,
        "enterSeconds" to enterSeconds, "leaveSeconds" to leaveSeconds,
        "rangeLow" to rangeLow, "rangeHigh" to rangeHigh, "foreground" to foreground,
        "adapterKind" to adapterKind, "minAdapterW" to minAdapterW,
        "rise" to risePerMinute, "deltaW" to powerChangeW, "falling" to falling,
    )

    companion object {
        fun fromJson(o: JSONObject): RuleItem = RuleItem(
            id = o.optString("id").ifBlank { "rule_${System.nanoTime()}" },
            name = o.optString("name", "未命名规则"),
            enabled = o.optBoolean("enabled", false),
            conditionType = runCatching { ConditionType.valueOf(o.optString("conditionType")) }
                .getOrDefault(ConditionType.TEMP_HYSTERESIS),
            upperSoc = o.optInt("upperSoc", 90),
            lowerSoc = o.optInt("lowerSoc", 80),
            triggerTempC = o.optDouble("triggerTempC", 40.0),
            releaseTempC = o.optDouble("releaseTempC", 38.0),
            startHour = o.optInt("startHour", 22),
            endHour = o.optInt("endHour", 7),
            requireScreenOn = o.optBoolean("requireScreenOn", true),
            protocolQuery = o.optString("protocolQuery", "UFCS"),
            actionType = runCatching { ActionType.valueOf(o.optString("actionType")) }
                .getOrDefault(ActionType.FORCE_GROUP),
            slowWatts = o.optInt("slowWatts", 25),
            slowPct = o.optInt("slowPct", 100),
            targetGroup = o.optString("targetGroup", "UFCS_CURR"),
            targetValue = o.optString("targetValue", "1500"),
            coolDownLevel = o.optInt("coolDownLevel", 8),
            nodeKey = o.optString("nodeKey", ""),
            nodeActiveVal = o.optString("nodeActiveVal", "1"),
            nodeRestoreVal = o.optString("nodeRestoreVal", "0"),
            moreConditions = o.optJSONArray("moreConditions")?.let { a ->
                List(a.length()) { ConditionType.valueOf(a.getString(it)) }
            }.orEmpty(),
            moreActions = o.optJSONArray("moreActions")?.let { a ->
                List(a.length()) { ActionType.valueOf(a.getString(it)) }
            }.orEmpty(),
            anyCondition = o.optBoolean("anyCondition"), priority = o.optInt("priority"),
            enterSeconds = o.optInt("enterSeconds"), leaveSeconds = o.optInt("leaveSeconds"),
            rangeLow = o.optInt("rangeLow",20), rangeHigh = o.optInt("rangeHigh",80),
            foreground = o.optString("foreground"), adapterKind = o.optString("adapterKind","原厂"),
            minAdapterW = o.optInt("minAdapterW"), risePerMinute = o.optDouble("rise",1.0),
            powerChangeW = o.optDouble("deltaW",8.0), falling = o.optBoolean("falling",true),
        )

        fun defaultPresets(): List<RuleItem> = listOf(
            RuleItem(
                id = "preset_plug_release",
                name = "插线自动释放强制",
                enabled = false,
                conditionType = ConditionType.PLUG_IN,
                actionType = ActionType.RELEASE_ALL,
            ),
            RuleItem(
                id = "preset_soc_guard",
                name = "电量滞回保护",
                enabled = false,
                conditionType = ConditionType.SOC_HYSTERESIS,
                upperSoc = 90,
                lowerSoc = 80,
                actionType = ActionType.MMI_PAUSE,
            ),
            RuleItem(
                id = "preset_night_slow",
                name = "夜间定时慢充",
                enabled = false,
                conditionType = ConditionType.TIME_WINDOW,
                startHour = 22,
                endHour = 7,
                actionType = ActionType.SLOW_CHARGE,
                slowWatts = 25,
                slowPct = 100,
            ),
            RuleItem(
                id = "preset_temp_ufcs",
                name = "壳温超限滞回限流",
                enabled = false,
                conditionType = ConditionType.TEMP_HYSTERESIS,
                triggerTempC = 40.0,
                releaseTempC = 38.0,
                actionType = ActionType.FORCE_GROUP,
                targetGroup = "UFCS_CURR",
                targetValue = "1500",
            ),
            RuleItem(
                id = "preset_screen_bypass",
                name = "亮屏游戏旁路供电",
                enabled = false,
                conditionType = ConditionType.SCREEN_STATE,
                requireScreenOn = true,
                actionType = ActionType.BYPASS_CHARGE,
            ),
        )

        fun decodeList(json: String?): List<RuleItem> {
            if (json.isNullOrBlank()) return defaultPresets()
            return runCatching {
                JSONArray(json).objects().map { fromJson(it) }
            }.getOrDefault(defaultPresets())
        }

        fun encodeList(rules: List<RuleItem>): String =
            JSONArray(rules.map { it.toJson() }).toString()
    }
}

data class RuleLease(
    val ruleId: String,
    val actionType: ActionType,
    val targetKey: String,
    val initialValue: String,
    val activeValue: String,
    val plcInitial: String? = null,
) {
    fun toJson(): JSONObject = jsonObj(
        "ruleId" to ruleId,
        "actionType" to actionType.name,
        "targetKey" to targetKey,
        "initialValue" to initialValue,
        "activeValue" to activeValue,
        "plcInitial" to plcInitial,
    )

    companion object {
        fun fromJson(o: JSONObject): RuleLease = RuleLease(
            ruleId = o.optString("ruleId"),
            actionType = runCatching { ActionType.valueOf(o.optString("actionType")) }
                .getOrDefault(ActionType.WRITE_NODE),
            targetKey = o.optString("targetKey"),
            initialValue = o.optString("initialValue"),
            activeValue = o.optString("activeValue"),
            plcInitial = o.optString("plcInitial").ifBlank { null },
        )
    }
}
