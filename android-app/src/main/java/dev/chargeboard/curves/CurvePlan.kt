package dev.chargeboard.curves

import dev.chargeboard.gateway.*
import dev.chargeboard.history.*
import org.json.JSONArray
import org.json.JSONObject

typealias Limits = Map<Pair<Int, Int>, Int>

enum class Area(val label: String) { CELL("单格"), ROW("该电量段"), COLUMN("该温区"), ALL("整表") }

fun CurveBranch.edit(old: Limits, selected: Pair<Int, Int>, area: Area, cap: Int?): Limits {
    require(cap == null || cap > 0)
    val next = old.toMutableMap()
    for (cell in cells) {
        val match = when (area) {
            Area.CELL -> cell == selected
            Area.ROW -> cell.first == selected.first
            Area.COLUMN -> cell.second == selected.second
            Area.ALL -> true
        }
        if (!match) continue
        val peak = peak(cell) ?: continue
        if (cap == null || cap >= peak) next.remove(cell) else next[cell] = cap
    }
    return next
}

data class CurvePlan(val table: String, val digest: String, val created: Long, val name: String, val limits: Limits) {
    fun json() = jsonObj("table" to table, "base" to digest, "created" to created, "name" to name,
        "cells" to JSONArray(limits.map { (cell, ma) -> JSONArray(listOf(cell.first, cell.second, ma)) }))

    companion object {
        fun decode(raw: String?): List<CurvePlan> = if (raw == null) emptyList() else JSONArray(raw).objects().map { o ->
            val cells = o.getJSONArray("cells")
            val limits = (0 until cells.length()).associate { n ->
                val c = cells.getJSONArray(n)
                (c.getInt(0) to c.getInt(1)) to c.getInt(2)
            }
            CurvePlan(o.getString("table"), o.getString("base"), o.getLong("created"), o.getString("name"), limits)
        }
    }
}

data class PreviewInterval(val start: Long, val end: Long, val before: Int, val after: Int, val estimated: Boolean)
data class LimitPreview(val matched: Long, val changes: List<PreviewInterval>, val skipped: Long) {
    val changedMs get() = changes.sumOf { it.end - it.start }
}

fun CurveBranch.preview(limits: Limits, frames: List<TraceFrame>, allowEstimate: Boolean): LimitPreview {
    var matched = 0L
    var skipped = 0L
    val changes = mutableListOf<PreviewInterval>()
    for (i in 0 until frames.lastIndex) {
        val f = frames[i]
        val end = frames[i + 1].time
        val dt = end - f.time
        if (dt <= 0) continue
        val cell = locate(f.values[SOC]?.toInt(), f.values[SHELL], f.values[BATTERY])
        val measured = f.vote?.value?.takeIf { it > 0 && f.vote?.source != "外部强制" }
        val estimated = measured == null || (adapter != null && f.adapter == null)
        if (dt > GAP_MS || cell == null || f.protocol != protocol || f.vote?.source == "外部强制" ||
            (adapter != null && f.adapter != null && f.adapter != adapter) || (estimated && !allowEstimate)) {
            skipped += dt
            continue
        }
        val original = measured ?: peak(cell) ?: continue
        matched += dt
        val capped = minOf(original, limits[cell] ?: original)
        if (capped >= original) continue
        val previous = changes.lastOrNull()
        if (previous != null && previous.end == f.time && previous.before == original &&
            previous.after == capped && previous.estimated == estimated) {
            changes[changes.lastIndex] = previous.copy(end = end)
        } else changes += PreviewInterval(f.time, end, original, capped, estimated)
    }
    return LimitPreview(matched, changes, skipped)
}

fun PowerSample.forPreview(): TraceFrame {
    val readings = buildMap<String, Double> {
        soc?.let { put(SOC, it.toDouble()) }
        shellTempC?.let { put(SHELL, it) }
        batteryTempC?.let { put(BATTERY, it) }
    }
    return TraceFrame(timeMs, protocol.orEmpty(), "", readings)
}
