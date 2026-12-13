package dev.chargeboard.rules

import dev.chargeboard.gateway.CHG_BASE
import dev.chargeboard.gateway.TelemetrySnapshot
import org.json.JSONObject

data class RuleCommand(
    val op: String,
    val payload: JSONObject,
)

data class EvalResult(
    val commands: List<RuleCommand>,
    val nextLeases: Map<String, RuleLease>,
    val activeRuleIds: Set<String>,
)

/**
 * Pure, deterministic rule evaluator with hysteresis and ownership-tracked leases.
 * Uses `track=false` on automated commands so background rules never deadlock user's manual journal.
 */
object RuleEngine {

    fun isInTimeWindow(hour: Int, startHour: Int, endHour: Int): Boolean =
        if (startHour == endHour) true
        else if (startHour < endHour) hour in startHour until endHour
        else hour >= startHour || hour < endHour

    fun evaluate(
        rules: List<RuleItem>,
        snapshot: TelemetrySnapshot,
        existingLeases: Map<String, RuleLease>,
        automationEnabled: Boolean,
        plugged: Boolean,
        plugEdge: Boolean,
        screenOn: Boolean,
        hourOfDay: Int,
    ): EvalResult {
        val commands = mutableListOf<RuleCommand>()
        val leases = existingLeases.toMutableMap()
        val activeIds = mutableSetOf<String>()

        // 1. Release leases whose rules were removed or disabled, or when automation/charging stopped.
        val ruleMap = rules.associateBy { it.id }
        for ((ruleId, lease) in existingLeases) {
            val rule = ruleMap[ruleId]
            if (rule == null || !rule.enabled || !automationEnabled || !plugged) {
                buildReleaseCommand(lease)?.let { commands += it }
                leases.remove(ruleId)
            }
        }

        if (!automationEnabled || !plugged) {
            return EvalResult(commands, leases, activeIds)
        }

        // 2. Evaluate enabled rules in priority order.
        for (rule in rules) {
            if (!rule.enabled) continue

            // Edge-triggered one-shot rule (e.g., plug-in release all forces).
            if (rule.conditionType == ConditionType.PLUG_IN) {
                if (plugEdge && rule.actionType == ActionType.RELEASE_ALL) {
                    commands += RuleCommand("release_all", JSONObject().put("track", false).put("forceWrite", true))
                    activeIds += rule.id
                }
                continue
            }

            val currentlyLeased = leases.containsKey(rule.id)
            val shouldBeActive = matchCondition(rule, snapshot, currentlyLeased, screenOn, hourOfDay)

            if (shouldBeActive) {
                activeIds += rule.id
                if (!currentlyLeased) {
                    val (cmd, newLease) = buildActivateCommand(rule, snapshot)
                    if (cmd != null) commands += cmd
                    if (newLease != null) leases[rule.id] = newLease
                }
            } else if (currentlyLeased) {
                val lease = leases.remove(rule.id)!!
                buildReleaseCommand(lease)?.let { commands += it }
            }
        }

        return EvalResult(commands, leases, activeIds)
    }

    private fun matchCondition(
        rule: RuleItem,
        s: TelemetrySnapshot,
        wasActive: Boolean,
        screenOn: Boolean,
        hourOfDay: Int,
    ): Boolean = when (rule.conditionType) {
        ConditionType.PLUG_IN -> false
        ConditionType.SOC_HYSTERESIS -> {
            val soc = s.capacity ?: return wasActive
            val upper = maxOf(rule.upperSoc, rule.lowerSoc + 1)
            val lower = minOf(rule.lowerSoc, upper - 1)
            if (wasActive) soc > lower else soc >= upper
        }
        ConditionType.TEMP_HYSTERESIS -> {
            val temp = s.shellTempC ?: s.batteryTempC ?: return wasActive
            val trigger = rule.triggerTempC
            val release = minOf(rule.releaseTempC, trigger - 0.5)
            if (wasActive) temp > release else temp >= trigger
        }
        ConditionType.TIME_WINDOW -> isInTimeWindow(hourOfDay, rule.startHour, rule.endHour)
        ConditionType.SCREEN_STATE -> screenOn == rule.requireScreenOn
        ConditionType.PROTOCOL_MATCH -> {
            val q = rule.protocolQuery.trim()
            q.isNotEmpty() && (
                s.activeProtocolLabel.contains(q, ignoreCase = true) ||
                    (s.protocolType?.contains(q, ignoreCase = true) == true)
                )
        }
    }

    private fun buildActivateCommand(rule: RuleItem, s: TelemetrySnapshot): Pair<RuleCommand?, RuleLease?> =
        when (rule.actionType) {
            ActionType.RELEASE_ALL -> RuleCommand(
                "release_all",
                JSONObject().put("track", false).put("forceWrite", true),
            ) to null

            ActionType.MMI_PAUSE -> {
                val initial = if (s.mmiEnable == false) "0" else "1"
                val key = CHG_BASE + "battery/mmi_charging_enable"
                RuleCommand(
                    "write_raw",
                    JSONObject().put("key", key).put("value", "0").put("track", false).put("forceWrite", true),
                ) to RuleLease(rule.id, rule.actionType, key, initial, "0")
            }

            ActionType.SLOW_CHARGE -> {
                val key = CHG_BASE + "battery/slow_chg_en"
                val prev = s.slowChgEn?.split(",")?.take(3)?.joinToString(",")
                val restore = if (prev.isNullOrBlank() || prev == "0,0,0") "100,25,0" else prev
                val active = "${rule.slowPct.coerceIn(1, 100)},${rule.slowWatts.coerceIn(1, 100)},1"
                RuleCommand(
                    "write_raw",
                    JSONObject().put("key", key).put("value", active).put("track", false).put("forceWrite", true),
                ) to RuleLease(rule.id, rule.actionType, key, restore, active)
            }

            ActionType.FORCE_GROUP -> {
                val g = rule.targetGroup.trim()
                val cur = s.groups[g]
                val initial = if (cur?.forceActive == true && cur.forceVal != null) cur.forceVal.toString() else "off"
                RuleCommand(
                    "force",
                    JSONObject().put("group", g).put("value", rule.targetValue).put("track", false).put("forceWrite", true),
                ) to RuleLease(rule.id, rule.actionType, g, initial, rule.targetValue)
            }

            ActionType.BYPASS_CHARGE -> {
                val initial = s.settings["bypass_charge_state"] ?: "0"
                val ops = org.json.JSONArray()
                    .put(JSONObject().put("op", "write_raw").put("key", "setting:bypass_charge_state").put("value", "1").put("track", false).put("forceWrite", true))
                    .put(JSONObject().put("op", "vote").put("group", "PLC_FORCE_BUCK").put("value", "1").put("track", false).put("forceWrite", true))
                RuleCommand(
                    "batch",
                    JSONObject().put("ops", ops).put("track", false).put("forceWrite", true),
                ) to RuleLease(rule.id, rule.actionType, "bypass", initial, "1")
            }

            ActionType.COOL_DOWN -> {
                val key = CHG_BASE + "battery/cool_down"
                val initial = (s.coolDown ?: 0).toString()
                val active = rule.coolDownLevel.coerceIn(0, 27).toString()
                RuleCommand(
                    "write_raw",
                    JSONObject().put("key", key).put("value", active).put("track", false).put("forceWrite", true),
                ) to RuleLease(rule.id, rule.actionType, key, initial, active)
            }

            ActionType.WRITE_NODE -> {
                if (rule.nodeKey.isBlank()) null to null
                else RuleCommand(
                    "write_raw",
                    JSONObject().put("key", rule.nodeKey).put("value", rule.nodeActiveVal).put("track", false).put("forceWrite", true),
                ) to RuleLease(rule.id, rule.actionType, rule.nodeKey, rule.nodeRestoreVal, rule.nodeActiveVal)
            }
        }

    private fun buildReleaseCommand(lease: RuleLease): RuleCommand? = when (lease.actionType) {
        ActionType.RELEASE_ALL -> null
        ActionType.MMI_PAUSE, ActionType.SLOW_CHARGE, ActionType.COOL_DOWN, ActionType.WRITE_NODE ->
            RuleCommand(
                "write_raw",
                JSONObject()
                    .put("key", lease.targetKey)
                    .put("value", lease.initialValue)
                    .put("track", false)
                    .put("forceWrite", true),
            )
        ActionType.FORCE_GROUP ->
            if (lease.initialValue == "off") {
                RuleCommand(
                    "release",
                    JSONObject().put("group", lease.targetKey).put("track", false).put("forceWrite", true),
                )
            } else {
                RuleCommand(
                    "force",
                    JSONObject().put("group", lease.targetKey).put("value", lease.initialValue).put("track", false).put("forceWrite", true),
                )
            }
        ActionType.BYPASS_CHARGE -> {
            val v = if (lease.initialValue == "1") "1" else "0"
            val ops = org.json.JSONArray()
                .put(JSONObject().put("op", "write_raw").put("key", "setting:bypass_charge_state").put("value", v).put("track", false).put("forceWrite", true))
                .put(JSONObject().put("op", "vote").put("group", "PLC_FORCE_BUCK").put("value", v).put("track", false).put("forceWrite", true))
            RuleCommand("batch", JSONObject().put("ops", ops).put("track", false).put("forceWrite", true))
        }
    }
}
