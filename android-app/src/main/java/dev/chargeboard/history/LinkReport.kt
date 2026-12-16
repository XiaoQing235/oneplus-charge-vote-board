package dev.chargeboard.history

data class LinkReport(
    val start: Long, val cable: String?, val protocols: List<String>,
    val toFastMs: Long?, val fallbackCount: Int, val resets: Int,
    val pathOhms: Map<String, IntRange>, val cableLimitMs: Long, val resistanceLimitMs: Long,
    val peakInput: Double?, val peakNet: Double?, val tempRise: Double?, val startSoc: Int?,
    val orientation: String?, val leftRange: IntRange?, val rightRange: IntRange?,
)

private fun List<Int>.rangeOrNull() = if (isEmpty()) null else min()..max()

fun linkReport(frames: List<TraceFrame>): LinkReport {
    val events = frames.flatMap { it.events }
    val plugged = events.firstOrNull { it.label == "检测到插线" }?.timeMs
    val firstFast = frames.firstOrNull { it.protocol in setOf("UFCS", "PPS", "SUPERVOOC", "VOOC") }?.time
    val protocols = mutableListOf<String>()
    var fallback = 0
    var cableMs = 0L
    var impMs = 0L
    for ((i,f) in frames.withIndex()) {
        if (f.protocol != "未充电" && f.protocol != protocols.lastOrNull()) {
            if (protocols.lastOrNull() in listOf("UFCS","PPS","SUPERVOOC","VOOC")) fallback++
            protocols += f.protocol
        }
        val next = frames.getOrNull(i + 1) ?: continue
        val dt = next.time - f.time
        if (dt !in 1..GAP_MS) continue
        when (f.vote?.source) {
            "CABLE_MAX_VOTER" -> cableMs += dt
            "IMP_VOTER" -> impMs += dt
        }
    }
    val temperatures = frames.mapNotNull { it.values[BATTERY] }
    val resistance = events.filter { it.impedance != null }.groupBy {
        if (it.pumpMv != null) "VAC 路径" else it.label.substringBefore(" 输入路径")
    }.mapValues { (_, rows) -> rows.minOf { it.impedance!! }..rows.maxOf { it.impedance!! } }
    return LinkReport(frames.first().time, events.lastOrNull { it.cable != null }?.cable, protocols,
        if (plugged != null && firstFast != null && firstFast >= plugged) firstFast - plugged else null, fallback,
        events.count { "硬复位" in it.label }, resistance, cableMs, impMs,
        frames.mapNotNull { it.values[USB] }.maxOrNull(), frames.mapNotNull { it.values[NET] }.maxOrNull(),
        if (temperatures.size > 1) temperatures.max() - temperatures.first() else null, frames.first().values[SOC]?.toInt(),
        frames.firstNotNullOfOrNull { it.direction },
        frames.mapNotNull { it.values["左热敏 mV"]?.toInt() }.rangeOrNull(),
        frames.mapNotNull { it.values["右热敏 mV"]?.toInt() }.rangeOrNull())
}
