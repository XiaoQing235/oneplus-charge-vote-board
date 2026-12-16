package dev.chargeboard.rules

import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.gateway.objects
import org.json.JSONObject

private val resumed = Regex("""(?:topResumedActivity|mResumedActivity|ResumedActivity)[^\r\n]*?\s([a-zA-Z0-9_.]+)/""")
fun resumedPackage(raw: String) = resumed.find(raw)?.groupValues?.get(1)

// Use actual elapsed time. A missing or old sample cannot become a power or thermal event.
class RuleInputs {
    private data class Point(val time: Long, val temp: Double?, val power: Double)
    private val recent = ArrayDeque<Point>()
    fun clear() = recent.clear()
    fun sample(now: Long, snap: TelemetrySnapshot, foreground: String?): RuleSignals {
        if (recent.isNotEmpty() && now - recent.last().time !in 0..20_000) recent.clear()
        while (recent.isNotEmpty() && recent.first().time < now - 60_000) recent.removeFirst()
        val p = recent.firstOrNull { now - it.time >= 10_000 }
        val rise = if (p?.temp != null && snap.shellTempC != null)
            (snap.shellTempC!! - p.temp) * 60_000 / (now - p.time) else null
        val powerPoint = recent.lastOrNull { now - it.time >= 10_000 }
        val change = powerPoint?.let { snap.netWatts - it.power }?.takeIf { it.isFinite() }
        recent.addLast(Point(now, snap.shellTempC, snap.netWatts))
        return RuleSignals(now, foreground, rise, change)
    }
}

// One gateway transaction for the entire ownership handoff, including both bypass operations.
// A global one-shot release has its own gateway command and must precede the transaction.
fun EvalResult.batchOps(): List<JSONObject> = commands.flatMap { cmd ->
    when (cmd.op) {
        "release_all" -> emptyList()
        "batch" -> cmd.payload.getJSONArray("ops").objects()
        else -> listOf(JSONObject(cmd.payload.toString()).put("op", cmd.op))
    }
}

// Never guess a baseline on the actual write path. Simulations do not require hardware.
internal fun EvalResult.checkBaselines(previous: Map<String, RuleLease>, snap: TelemetrySnapshot) {
    for (lease in nextLeases.values) {
        if (previous.values.any { it.resource() == lease.resource() && it.actionType == lease.actionType }) continue
        val canRestore = when (lease.actionType) {
            ActionType.FORCE_GROUP -> snap.groups[lease.targetKey]?.let { !it.forceActive || it.forceVal != null } == true
            ActionType.MMI_PAUSE -> snap.mmiEnable != null
            ActionType.SLOW_CHARGE -> snap.slowChgEn?.split(",")?.take(3)?.let { v ->
                v.size == 3 && v.all { it.trim().toIntOrNull() != null }
            } == true
            ActionType.COOL_DOWN -> snap.coolDown != null
            ActionType.BYPASS_CHARGE -> snap.settings["bypass_charge_state"] in listOf("0","1") &&
                snap.groups["PLC_FORCE_BUCK"]?.status?.contains("PLC_FORCE_BUCK:") == true
            ActionType.WRITE_NODE -> lease.initialValue.isNotBlank()
            else -> true
        }
        check(canRestore) { "未读到 ${lease.targetKey} 的可恢复状态，已跳过下发" }
    }
}

// A rejected activation must not keep unrelated expired controls alive. Release each expired target
// independently after gateway rollback and retain ownership only where restoration still failed.
internal fun EvalResult.recoverExpired(
    previous: Map<String, RuleLease>, restore: (List<JSONObject>) -> Unit,
): Map<String, RuleLease> {
    val needed = nextLeases.values.map { it.resource() }.toSet()
    val remaining = previous.toMutableMap()
    for ((id, old) in previous) {
        if (old.resource() in needed) continue
        val cmd = RuleEngine.buildReleaseCommand(old) ?: continue
        val ops = EvalResult(listOf(cmd), emptyMap(), emptySet()).batchOps()
        if (runCatching { restore(ops) }.isSuccess) remaining.remove(id)
    }
    return remaining
}

fun RuleItem.targetNames(): Set<String> = actions.map { action ->
    when (action) {
        ActionType.BYPASS_CHARGE -> "setting:bypass_charge_state"
        ActionType.SLOW_CHARGE -> dev.chargeboard.gateway.CHG_BASE + "battery/slow_chg_en"
        ActionType.MMI_PAUSE -> dev.chargeboard.gateway.CHG_BASE + "battery/mmi_charging_enable"
        ActionType.COOL_DOWN -> dev.chargeboard.gateway.CHG_BASE + "battery/cool_down"
        ActionType.WRITE_NODE -> nodeKey.trim().replaceFirst("setting:system:", "setting:")
        ActionType.FORCE_GROUP -> "force:${targetGroup.trim()}"
        else -> ""
    }
}.filter { it.isNotEmpty() }.toSet()

fun possibleConflicts(rules: List<RuleItem>): List<String> {
    val contenders = rules.filter { it.enabled }.sortedByDescending { it.priority }
    return contenders.flatMap { rule -> rule.targetNames().map { it to rule.name } }.groupBy({ it.first }, { it.second })
        .filterValues { it.size > 1 }.map { (target, names) -> "$target · ${names.joinToString(" ＞ ")}" }
}
