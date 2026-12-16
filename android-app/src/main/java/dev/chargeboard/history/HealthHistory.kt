package dev.chargeboard.history

import android.content.Context
import android.os.Build
import dev.chargeboard.gateway.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

val gaugeKeys = listOf("chip_soc", "battery_cc", "battery_ui_cc", "battery_soh", "battery_ui_soh", "battery_fcc",
    "battery_rm", "gauge_vbat", "battery_manu_date", "battery_first_usage_date", "historic_soh_date", "battery_chem_id")
    .map { CHG_BASE + "battery/" + it } + listOf(BATT_BASE + "capacity", BATT_BASE + "charge_full",
        BATT_BASE + "cycle_count", BATT_BASE + "charge_counter", BATT_BASE + "voltage_now", CHG_BASE + "common/deep_dischg_counts")

fun gaugeReading(batch: JSONObject): Map<String,String> = buildMap {
    for (key in gaugeKeys) {
        val raw = batch.child(key).optStringOrNull("value")?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: continue
        put(key.substringAfterLast('/'), raw.take(120))
    }
}

data class Exposure(
    val observed: Long = 0, val hot: Long = 0, val highSoc: Long = 0,
    val chargeWh: Double = 0.0, val dischargeWh: Double = 0.0,
    val energyMs: Long = 0, val thermalMs: Long = 0, val socMs: Long = 0,
) {
    operator fun plus(b: Exposure) = Exposure(observed + b.observed, hot + b.hot, highSoc + b.highSoc,
        chargeWh + b.chargeWh, dischargeWh + b.dischargeWh, energyMs + b.energyMs, thermalMs + b.thermalMs, socMs + b.socMs)

    fun json() = jsonObj("t" to observed, "hot" to hot, "soc" to highSoc, "in" to chargeWh, "out" to dischargeWh,
        "powerMs" to energyMs, "tempMs" to thermalMs, "socMs" to socMs)

    companion object {
        fun parse(o: JSONObject) = Exposure(o.optLong("t"), o.optLong("hot"), o.optLong("soc"),
            o.optDouble("in",0.0), o.optDouble("out",0.0), o.optLong("powerMs"), o.optLong("tempMs"), o.optLong("socMs"))

        fun between(a: TraceFrame, b: TraceFrame): Exposure {
            val dt = b.time - a.time
            if (dt !in 1..GAP_MS) return Exposure()
            val temp = a.values[BATTERY]
            val soc = a.values[SOC]
            val p = a.values[NET]
            val q = b.values[NET]
            val energy = if (p != null && q != null) (p + q) * dt / 7_200_000.0 else null
            return Exposure(dt, if (temp != null && temp >= 40) dt else 0, if (soc != null && soc >= 80) dt else 0,
                energy?.coerceAtLeast(0.0) ?: 0.0, -(energy?.coerceAtMost(0.0) ?: 0.0), if (energy == null) 0 else dt,
                if (temp == null) 0 else dt, if (soc == null) 0 else dt)
        }
    }
}

data class HealthDay(
    val date: LocalDate, val firmware: String, val values: Map<String,String>, val exposure: Exposure,
) {
    val fcc get() = values["battery_fcc"]?.toIntOrNull()?.takeIf { it > 0 }
        ?: values["charge_full"]?.toIntOrNull()?.takeIf { it > 0 }?.div(1000)
    val soh get() = values["battery_soh"]?.toIntOrNull()?.takeIf { it in 1..100 }
    val cycles get() = (values["battery_cc"] ?: values["cycle_count"])?.toIntOrNull()?.takeIf { it >= 0 }

    fun changeSince(previous: HealthDay): String? {
        val notes = mutableListOf<String>()
        if (firmware != previous.firmware) notes += "固件变化"
        if (cycles != null && previous.cycles != null && cycles!! < previous.cycles!!) notes += "循环计数回退"
        if (listOf("battery_first_usage_date","battery_manu_date","battery_chem_id").any { key ->
            values[key] != null && previous.values[key] != null && values[key] != previous.values[key]
        }) notes += "电池档案字段变化"
        if (fcc != null && previous.fcc != null && kotlin.math.abs(fcc!! - previous.fcc!!) > previous.fcc!! * 0.05)
            notes += "FCC 单次变化超过 5%"
        return notes.joinToString(" · ").ifEmpty { null }
    }
}

data class HealthTrend(val days: List<HealthDay>) {
    val exposure = days.fold(Exposure()) { sum, d -> sum + d.exposure }
    val changes = days.zipWithNext().mapNotNull { (a, b) -> b.changeSince(a)?.let { b.date to it } }
    val measured = days.filter { it.fcc != null }
    val delta = if (measured.size > 1) measured.last().fcc!! - measured.first().fcc!! else null
    val per100: Double? = run {
        val points = days.filter { it.cycles != null && it.fcc != null }
        if (points.size < 2 || changes.isNotEmpty()) return@run null
        val n = points.last().cycles!! - points.first().cycles!!
        if (n < 100) null else (points.last().fcc!! - points.first().fcc!!) * 100.0 / n
    }
}

private fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

// Snapshots and exposure counters are separate keys, so manual refresh cannot lose an interval.
class HealthHistory(context: Context) {
    private val prefs = context.getSharedPreferences("battery_days", Context.MODE_PRIVATE)
    private var previous: TraceFrame? = null
    private var pending = Exposure()
    private var pendingDay: LocalDate? = null
    private var sampled: LocalDate? = null

    fun save(batch: JSONObject, date: LocalDate = LocalDate.now()) {
        val reading = gaugeReading(batch)
        if (reading.isEmpty()) return
        val key = "day-$date"
        val old = JSONObject(prefs.getString(key, "{}") ?: "{}")
        reading.forEach { (k, v) -> old.put(k, v) }
        old.put("firmware", Build.DISPLAY)
        prefs.edit().putString(key, old.toString()).apply()
    }

    fun capture(frame: TraceFrame, client: GatewayClient) {
        val date = day(frame.time)
        if (date != pendingDay) {
            flush()
            pendingDay = date
            previous = null
        }
        previous?.let { pending += Exposure.between(it, frame) }
        previous = frame
        if (pending.observed >= 60_000) flush()
        if (sampled != date) {
            val batch = client.call("read_batch", jsonObj("keys" to JSONArray(gaugeKeys))) as JSONObject
            save(batch, date)
            sampled = date
        }
    }

    private fun flush() {
        val key = "stats-${pendingDay ?: return}"
        if (pending.observed == 0L) return
        val sum = Exposure.parse(JSONObject(prefs.getString(key, "{}") ?: "{}")) + pending
        prefs.edit().putString(key, sum.json().toString()).apply()
        pending = Exposure()
    }

    fun finish() { flush(); previous = null }

    fun load(): List<HealthDay> = prefs.all.keys.filter { it.startsWith("day-") || it.startsWith("stats-") }
        .map { LocalDate.parse(it.substringAfter('-')) }.distinct().sorted().map { d ->
            val snapshot = JSONObject(prefs.getString("day-$d", "{}") ?: "{}")
            val stats = Exposure.parse(JSONObject(prefs.getString("stats-$d", "{}") ?: "{}"))
            HealthDay(d, snapshot.optString("firmware"), snapshot.keys().asSequence().associateWith { snapshot.getString(it) }, stats)
        }
}
