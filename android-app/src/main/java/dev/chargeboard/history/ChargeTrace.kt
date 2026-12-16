package dev.chargeboard.history

import dev.chargeboard.gateway.*
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

const val NET = "电池 W"
const val USB = "输入 W"
const val SHELL = "壳温 ℃"
const val BATTERY = "电池 ℃"
const val SOC = "SOC %"
const val TARGET = "仲裁 mA"
const val IMP = "路径 mΩ"
const val GAP_MS = 20_000L

data class RecordedVote(val source: String?, val value: Int?, val clients: Map<String, Int> = emptyMap()) {
    fun json() = jsonObj("s" to source, "v" to value, "c" to JSONObject(clients))
    val label: String get() {
        val ties = clients.filterValues { it == value }.keys - source
        return (source ?: "未知") + if (source == null || source == "外部强制" || ties.isEmpty()) "" else "（同值 ${ties.joinToString()}）"
    }
}

data class TraceFrame(
    val time: Long,
    val protocol: String,
    val group: String,
    val values: Map<String, Double>,
    val votes: Map<String, RecordedVote> = emptyMap(),
    val adapter: String? = null,
    val requested: Boolean? = null,
    val plc: Int? = null,
    val screenOn: Boolean? = null,
    val faults: Long = 0L,
    val events: List<LinkEvent> = emptyList(),
    val scene: String? = null,
    val gear: Int? = null,
    val direction: String? = null,
) {
    val vote get() = votes[group]
    fun json() = jsonObj(
        "time" to time, "protocol" to protocol, "group" to group, "values" to JSONObject(values),
        "votes" to JSONObject(votes.mapValues { it.value.json() }), "adapter" to adapter, "request" to requested,
        "plc" to plc, "screen" to screenOn, "faults" to faults, "events" to JSONArray(events.map { it.json() }),
        "scene" to scene, "gear" to gear, "direction" to direction,
    )

    companion object {
        fun parse(o: JSONObject): TraceFrame {
            val values = o.getJSONObject("values")
            val votes = o.getJSONObject("votes")
            return TraceFrame(o.getLong("time"), o.getString("protocol"), o.getString("group"),
                values.keys().asSequence().associateWith { values.getDouble(it) },
                votes.keys().asSequence().associateWith { key ->
                    val v = votes.getJSONObject(key)
                    val clients = v.child("c")
                    RecordedVote(v.optStringOrNull("s"), v.optIntOrNull("v"),
                        clients.keys().asSequence().associateWith { clients.getInt(it) })
                }, o.optStringOrNull("adapter"), o.opt("request") as? Boolean, o.optIntOrNull("plc"),
                o.opt("screen") as? Boolean, o.optLong("faults"),
                o.getJSONArray("events").objects().map(LinkEvent::parse), o.optStringOrNull("scene"), o.optIntOrNull("gear"), o.optStringOrNull("direction"))
        }

        fun capture(s: TelemetrySnapshot, screen: Boolean, events: List<LinkEvent>, custom: Map<String, Double>): TraceFrame {
            val votes = s.groups.filterKeys { it in HardwareRepo.keyVotables || it in HardwareRepo.protocolToggles.map { t -> t.group } }
                .mapValues { (k, vote) ->
                    RecordedVote(vote.actualSource, vote.actualValue, if (k == s.currentGroup) vote.enabledClients() else emptyMap())
                }
            val values = buildMap {
                fun add(key: String, v: Number?) { v?.toDouble()?.takeIf { it.isFinite() }?.let { put(key, it) } }
                add(NET, s.netWatts)
                add(USB, s.usbWatts)
                add(SHELL, s.shellTempC)
                add(BATTERY, s.batteryTempC)
                add(SOC, s.capacity)
                add(TARGET, votes[s.currentGroup]?.value)
                add("电池 mV", s.batteryVoltageUv?.div(1000.0))
                add("电池 mA", s.batteryCurrentMa?.unaryMinus())
                add("USB mA", s.usbCurrentUa?.div(1000.0))
                add("USB mV", s.usbVoltageUv?.div(1000.0))
                add("适配器 W", s.adapterPower?.toDoubleOrNull()?.div(1000))
                add("CPA W", s.cpaPower?.toDoubleOrNull()?.div(1000))
                add("功率差 W", s.inputDifferenceW)
                add("CoolDown", s.coolDown)
                add("左热敏 mV", s.path.leftMv)
                add("右热敏 mV", s.path.rightMv)
                add(IMP, events.lastOrNull { it.impedance != null && it.pumpMv == null }?.impedance)
                events.lastOrNull { it.pumpMv != null }?.let { pump ->
                    add("VAC 路径 mΩ", pump.impedance)
                    add("VAC mV", pump.pumpMv)
                    add("IIN mA", pump.pumpMa)
                }
                custom.forEach { (key, value) -> add(key, value) }
            }
            return TraceFrame(s.timestampMs, s.activeProtocolLabel, s.currentGroup, values, votes, s.adapterKind,
                s.bypassRequest, s.plcStatus, screen, s.notifyCode, events, s.policyCategory, s.policyGear, s.path.portDirection)
        }
    }
}

data class TraceMarker(val index: Int, val event: LinkEvent)

data class TraceReport(
    val durations: Map<String, Long>, val markers: List<TraceMarker>,
    val netWh: Double?, val inputWh: Double?, val bypassMs: Long, val requestedMs: Long,
    val bypassWh: Double?, val socDrift: Double?, val gapsMs: Long,
    val netCoverageMs: Long, val inputCoverageMs: Long,
)

fun analyzeTrace(frames: List<TraceFrame>): TraceReport {
    val durations = linkedMapOf<String, Long>()
    val markers = mutableListOf<TraceMarker>()
    var bypassMs = 0L
    var requestedMs = 0L
    var gaps = 0L
    var drift: Double? = null
    var bypassWh: Double? = null
    var netWh: Double? = null
    var usbWh: Double? = null
    var netCoverage = 0L
    var usbCoverage = 0L
    frames.forEachIndexed { i, f ->
        fun event(text: String, abnormal: Boolean = false) { markers += TraceMarker(i, LinkEvent(f.time, text, abnormal)) }
        f.events.forEach { markers += TraceMarker(i, it) }
        val a = frames.getOrNull(i - 1)
        val faults = f.faults and (1L shl 7).inv()
        if (faults != 0L && faults != a?.faults?.and((1L shl 7).inv()))
            event(HardwareRepo.decodeFaults(faults).joinToString(), true)
        if (f.plc != a?.plc) event("PLC · ${plcDescription(f.plc)}", f.plc == 5 || f.plc == 1 && f.requested == true)
        if (f.vote?.source != a?.vote?.source || f.vote?.value != a?.vote?.value || f.group != a?.group)
            event("${f.group} · ${f.vote?.label ?: "未上报"} · ${f.vote?.value ?: "—"} mA")
        if (a == null) return@forEachIndexed
        val dt = f.time - a.time
        if (dt !in 1..GAP_MS) {
            gaps += dt.coerceAtLeast(0)
            event("采样中断 ${dt / 1000} 秒", true)
            return@forEachIndexed
        }
        val reason = "${a.group} · ${a.vote?.label ?: "未知"}"
        durations[reason] = (durations[reason] ?: 0) + dt
        if (a.requested == true) requestedMs += dt
        val bypass = a.plc == 3
        if (bypass) bypassMs += dt
        fun delta(key: String): Double? {
            val start = a.values[key] ?: return null
            val end = f.values[key] ?: return null
            return end - start
        }
        fun energy(key: String): Double? {
            val start = a.values[key] ?: return null
            val end = f.values[key] ?: return null
            return (start + end) * 0.5 * dt / 3_600_000
        }
        energy(NET)?.let {
            netWh = (netWh ?: 0.0) + it
            netCoverage += dt
            if (bypass) bypassWh = (bypassWh ?: 0.0) + it
        }
        energy(USB)?.let { usbWh = (usbWh ?: 0.0) + it; usbCoverage += dt }
        if (bypass) delta(SOC)?.let { drift = (drift ?: 0.0) + it }
        val prior = a.values[NET]
        val current = f.values[NET]
        if (prior != null && current != null && prior >= 5) {
            if (current <= 0) event("净充入中断", true)
            else if (prior - current >= 8 && current <= prior * 0.65)
                event("功率突降 %.1f → %.1f W".format(prior, current), true)
        }
        if (a.values[USB] != null && f.values[USB] == null) event("USB 输入读数缺失", true)
        if (a.vote?.source != "IMP_VOTER" && f.vote?.source == "IMP_VOTER") event("阻抗票开始限流", true)
        if (a.vote?.source != "CABLE_MAX_VOTER" && f.vote?.source == "CABLE_MAX_VOTER") event("线材票开始限流")
    }
    return TraceReport(durations, markers.sortedBy { it.event.timeMs }, netWh, usbWh, bypassMs, requestedMs,
        bypassWh, drift, gaps, netCoverage, usbCoverage)
}

fun isTraceNode(key: String) = (key.startsWith("/sys/") || key.startsWith("/proc/")) &&
    key.length <= 256 && key.split('/').none { it == ".." || it == "." } && key.none { it.isISOControl() }

data class TraceSession(val id: Long, val frames: List<TraceFrame>, val unreadable: Int = 0)

// One append-only stream per connection, bounded even for devices connected for days.
class TraceFiles(private val directory: File) {
    private var file: File? = null
    private var last: TraceFrame? = null

    fun sessions(): List<Long> = directory.listFiles().orEmpty().mapNotNull {
        if (it.isFile && it.extension == "jsonl" && it.length() > 0) it.nameWithoutExtension.toLongOrNull() else null
    }.sortedDescending()

    fun read(id: Long): TraceSession {
        var skipped = 0
        val frames = File(directory, "$id.jsonl").useLines { lines ->
            lines.mapNotNull { line ->
                runCatching { TraceFrame.parse(JSONObject(line)) }.getOrElse { skipped++; null }
            }.toList()
        }
        return TraceSession(id, frames, skipped)
    }

    fun append(frame: TraceFrame): Long {
        val old = file
        if (old == null || old.length() >= 8 * 1024 * 1024 || frame.time <= (last?.time ?: 0L)) {
            check(directory.isDirectory || directory.mkdirs()) { "无法创建会话目录" }
            var id = frame.time
            while (File(directory, "$id.jsonl").exists()) id++
            file = File(directory, "$id.jsonl")
            sessions().drop(19).forEach { File(directory, "$it.jsonl").delete() }
        }
        val target = checkNotNull(file)
        target.appendText(frame.json().toString() + "\n")
        last = frame
        return target.nameWithoutExtension.toLong()
    }

    fun finish(time: Long, disconnected: Boolean) {
        val previous = last ?: return
        val end = maxOf(time, previous.time + 1)
        val msg = if (disconnected) "供电断开" else "记录停止"
        val lastFrame = TraceFrame(end, if (disconnected) "未充电" else previous.protocol, previous.group, emptyMap(),
            events = listOf(LinkEvent(end, msg, disconnected)))
        checkNotNull(file).appendText(lastFrame.json().toString() + "\n")
        last = null
        file = null
    }
}
