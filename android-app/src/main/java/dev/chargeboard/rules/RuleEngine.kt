package dev.chargeboard.rules

import dev.chargeboard.gateway.CHG_BASE
import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.gateway.adapterKind
import dev.chargeboard.gateway.enabledClients
import org.json.JSONObject

data class RuleCommand(
    val op: String,
    val payload: JSONObject,
)

data class EvalResult(
    val commands: List<RuleCommand>,
    val nextLeases: Map<String, RuleLease>,
    val activeRuleIds: Set<String>,
    val runtime: Map<String, RuleMemory> = emptyMap(),
    val conflicts: List<String> = emptyList(),
    val recording: Boolean = false,
    val overlay: Boolean = false,
)

data class RuleSignals(
    val nowMs: Long = 0,
    val foreground: String? = null,
    val risePerMinute: Double? = null,
    val netChangeW: Double? = null,
)

data class RuleMemory(
    val matched: Set<ConditionType> = emptySet(),
    val active: Boolean = false,
    val pendingSince: Long? = null,
)

internal fun RuleLease.resource() = when (actionType) {
    ActionType.FORCE_GROUP -> "force:$targetKey"
    ActionType.BYPASS_CHARGE -> "setting:bypass_charge_state"
    else -> targetKey.replaceFirst("setting:system:", "setting:")
}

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
        signals: RuleSignals = RuleSignals(),
        runtime: Map<String, RuleMemory> = emptyMap(),
    ): EvalResult {
        val commands = mutableListOf<RuleCommand>()
        val activeIds = mutableSetOf<String>()
        val states = linkedMapOf<String, RuleMemory>()
        val conflicts = mutableListOf<String>()
        val previous = existingLeases.values.distinctBy { it.resource() }.associateBy { it.resource() }
        val selected = linkedMapOf<String, Pair<RuleCommand,RuleLease>>()
        val eligible = if (automationEnabled && plugged) rules.filter { it.enabled }.sortedByDescending { it.priority }
            else emptyList()
        var record = false
        var overlay = false
        var releaseAll = false
        for (rule in eligible) {
            val leased = existingLeases.values.any { it.ruleId == rule.id }
            val old = runtime[rule.id] ?: RuleMemory(if (leased) rule.conditions.toSet() else emptySet(), leased)
            val matched = rule.conditions.filterTo(mutableSetOf()) { condition ->
                matchCondition(rule, condition, snapshot, condition in old.matched, screenOn, hourOfDay, plugEdge, signals)
            }
            val desired = if (rule.anyCondition) matched.isNotEmpty() else matched.size == rule.conditions.size
            val since = if (desired == old.active) null else old.pendingSince ?: signals.nowMs
            val hold = if (desired) rule.enterSeconds else rule.leaveSeconds
            val active = if (since != null && signals.nowMs - since < hold * 1000L) old.active else desired
            states[rule.id] = RuleMemory(matched, active, since?.takeIf { active != desired })
            if (!active) continue

            for (action in rule.actions) {
                when (action) {
                    ActionType.RECORD -> record = true
                    ActionType.OVERLAY -> overlay = true
                    ActionType.RELEASE_ALL -> {
                        if (!old.active && !releaseAll) {
                            commands += RuleCommand("release_all", JSONObject().put("track", false).put("forceWrite", true))
                            releaseAll = true
                        }
                    }
                    else -> {
                        val (command, lease) = buildActivateCommand(rule.copy(actionType = action), snapshot)
                        if (command == null || lease == null) continue
                        val resource = lease.resource()
                        val winner = selected[resource]?.second
                        if (winner != null) {
                            val name = eligible.first { it.id == winner.ruleId }.name
                            conflicts += "$resource · $name 优先于 ${rule.name}"
                            continue
                        }
                        selected[resource] = command to lease
                    }
                }
                activeIds += rule.id
            }
        }

        // Handoff directly between owners. Restore the original value only when the last owner leaves.
        val leases = linkedMapOf<String, RuleLease>()
        for ((resource, old) in previous) {
            if (releaseAll && old.actionType == ActionType.FORCE_GROUP) continue
            val next = selected[resource]?.second
            if (next == null || (old.actionType == ActionType.BYPASS_CHARGE && next.actionType != old.actionType))
                buildReleaseCommand(old)?.let { commands += it }
        }
        for ((resource, pair) in selected) {
            val (command, requested) = pair
            val old = previous[resource]
            val reset = releaseAll && requested.actionType == ActionType.FORCE_GROUP
            val lease = when {
                reset -> requested.copy(initialValue = "off")
                old == null -> requested
                else -> requested.copy(initialValue = old.initialValue, plcInitial = old.plcInitial ?: requested.plcInitial)
            }
            if (reset || old?.activeValue != lease.activeValue || old.actionType != lease.actionType) commands += command
            val key = if (lease.ruleId in leases) "${lease.ruleId}#${lease.actionType}" else lease.ruleId
            leases[key] = lease
        }
        return EvalResult(commands, leases, activeIds, states, conflicts, record, overlay)
    }

    private fun matchCondition(
        rule: RuleItem,
        condition: ConditionType,
        s: TelemetrySnapshot,
        wasActive: Boolean,
        screenOn: Boolean,
        hourOfDay: Int,
        plugEdge: Boolean,
        signals: RuleSignals,
    ): Boolean = when (condition) {
        ConditionType.PLUG_IN -> plugEdge
        ConditionType.SOC_RANGE -> s.capacity?.let { it in rule.rangeLow..rule.rangeHigh } == true
        ConditionType.FOREGROUND -> signals.foreground != null && signals.foreground in rule.foreground.split(',').map { it.trim() }
        ConditionType.ADAPTER -> (rule.adapterKind == "不限" || s.adapterKind == rule.adapterKind) &&
            (rule.minAdapterW == 0 || (s.adapterPower?.toLongOrNull() ?: -1) >= rule.minAdapterW * 1000L)
        ConditionType.TEMP_RISE -> signals.risePerMinute?.let { it >= rule.risePerMinute } == true
        ConditionType.POWER_CHANGE -> signals.netChangeW?.let {
            (if (rule.falling) -it else it) >= rule.powerChangeW
        } == true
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
                if (q.toIntOrNull() != null) s.protocolType?.trim() == q
                else s.activeProtocolLabel.contains(q, ignoreCase = true)
                )
        }
    }

    private fun buildActivateCommand(rule: RuleItem, s: TelemetrySnapshot): Pair<RuleCommand?, RuleLease?> =
        when (rule.actionType) {
            ActionType.RELEASE_ALL, ActionType.RECORD, ActionType.OVERLAY -> null to null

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
                val restore = prev?.takeIf { it.isNotBlank() } ?: "100,25,0"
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
                ) to RuleLease(rule.id, rule.actionType, "bypass", initial, "1",
                    if (s.groups["PLC_FORCE_BUCK"]?.enabledClients()?.containsKey("USER_VOTER") == true) "1" else "0")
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

    internal fun buildReleaseCommand(lease: RuleLease): RuleCommand? = when (lease.actionType) {
        ActionType.RELEASE_ALL, ActionType.RECORD, ActionType.OVERLAY -> null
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
                .put(JSONObject().put("op", "vote").put("group", "PLC_FORCE_BUCK").put("value", lease.plcInitial ?: v).put("track", false).put("forceWrite", true))
            RuleCommand("batch", JSONObject().put("ops", ops).put("track", false).put("forceWrite", true))
        }
    }
}
