package dev.chargeboard.gateway

import android.os.SystemClock
import org.json.JSONObject

val TelemetrySnapshot.currentGroup: String
    get() = when (activeProtocolLabel) {
        "UFCS" -> "UFCS_CURR"
        "PPS" -> "PPS_CURR"
        "SUPERVOOC", "VOOC" -> "VOOC_CURR"
        else -> "WIRED_FCC"
    }

val TelemetrySnapshot.adapterKind: String?
    get() = when (activeProtocolLabel) {
        "UFCS" -> when (fastChargeClass) { 3 -> "第三方"; 4 -> "原厂"; else -> null }
        "PPS" -> when (fastChargeClass) { 1 -> "原厂"; 2 -> "第三方"; else -> null }
        "SUPERVOOC" -> when (fastChargeClass) { 5 -> "原厂"; 6 -> "第三方"; else -> null }
        else -> null
    }

val TelemetrySnapshot.inputDifferenceW: Double?
    get() = (usbWatts - netWatts).takeIf { usbOnline && usbWatts > 0 && it.isFinite() }

val VotableInfo.actualValue get() = if (forceActive) forceVal else effectiveValue
val VotableInfo.actualSource get() = if (forceActive) "外部强制" else effectiveClient?.takeUnless { it == "none" }

private val clientLine = Regex("""^\S+:\s+([\w.:-]+):\s*en=1\s+v=(-?\d+)""")
fun VotableInfo.enabledClients(): Map<String, Int> = buildMap {
    status?.lineSequence()?.forEach { line ->
        val m = clientLine.find(line.trim()) ?: return@forEach
        m.groupValues[2].toIntOrNull()?.let { put(m.groupValues[1], it) }
    }
}

// These are observations at different points in the power path. Keep unsupported values absent.
data class PathReadings(
    val deviceMw: Int? = null,
    val uiMw: Int? = null,
    val leftMv: Int? = null,
    val rightMv: Int? = null,
    val portDirection: String? = null,
    val leftTemp: String? = null,
    val rightTemp: String? = null,
) {
    companion object {
        val keys = listOf("common/device_power", "common/ui_power", "usb/usbtemp_volt_l", "usb/usbtemp_volt_r",
            "usb/typec_cc_orientation", "usb/usbtemp_l", "usb/usbtemp_r").map { CHG_BASE + it }
        fun parse(batch: JSONObject): PathReadings {
            fun read(n: Int) = batch.child(keys[n]).optStringOrNull("value")
            return PathReadings(read(0)?.toIntOrNull(), read(1)?.toIntOrNull(), read(2)?.toIntOrNull(),
                read(3)?.toIntOrNull(), read(4), read(5), read(6))
        }
    }
}

data class LinkEvent(
    val timeMs: Long,
    val label: String,
    val abnormal: Boolean = false,
    val impedance: Int? = null,
    val cable: String? = null,
    val pumpMv: Int? = null,
    val pumpMa: Int? = null,
) {
    fun json() = jsonObj("time" to timeMs, "label" to label, "abnormal" to abnormal, "imp" to impedance,
        "cable" to cable, "pumpMv" to pumpMv, "pumpMa" to pumpMa)

    companion object {
        fun parse(o: JSONObject) = LinkEvent(o.getLong("time"), o.getString("label"), o.optBoolean("abnormal"),
            o.optIntOrNull("imp"), o.optStringOrNull("cable"), o.optIntOrNull("pumpMv"), o.optIntOrNull("pumpMa"))
    }
}

// Keep only decoded charging events. Kernel logs can also contain unrelated personal information.
object DriverMessages {
    private val stamp = Regex("""^\s*(?:<\d+>)?\[\s*(\d+)(?:\.(\d+))?\]""")
    private val mark = Regex("""emark:\s*cable_type=([^,\r\n]{1,64}),\s*hw_ver=(\d+),\s*curr_max=(\d+)\s*mA,\s*vol_max=(\d+)\s*mV""", RegexOption.IGNORE_CASE)
    private val resistance = Regex("""(ufcs_input_node|pps_input_node):\s*r_mohm\s*=\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val pump = Regex("""r_mohm\s*=\s*(\d+),\s*vchg\s*=\s*(\d+),\s*vac\s*=\s*(\d+),\s*iin\s*=\s*(\d+)""")
    private val protocol = Regex("""switch (to )?([a-z0-9_+./-]{2,24}) protocol( error)?""", RegexOption.IGNORE_CASE)
    private val plc = Regex("""\bplc_status=([A-Za-z_]+)""")
    private val errorCode = Regex("""\brc=(-?\d+)""")
    const val FILTER = "emark:,emark info,r_mohm,hard reset, protocol,plc_status=,exit ufcs,exit pps,handshake,cp offline,impedance current"

    fun parse(line: String, bootEpochMs: Long): LinkEvent? {
        val ts = stamp.find(line) ?: return null
        val sec = ts.groupValues[1].toLongOrNull()?.takeIf { it in 0..Int.MAX_VALUE } ?: return null
        val ms = bootEpochMs + sec * 1000 + ts.groupValues[2].take(3).padEnd(3, '0').toInt()
        if (!line.contains("OPLUS_CHG", true)) return null
        mark.find(line)?.destructured?.let { (kind, version, ma, mv) ->
            val description = "$kind · 硬件 $version · $ma mA / $mv mV"
            if (ma.toIntOrNull()?.let { it > 0 } != true || mv.toIntOrNull()?.let { it > 0 } != true)
                return LinkEvent(ms, "线材能力无有效上报", true)
            return LinkEvent(ms, "E-Marker · $description", cable = description)
        }
        resistance.find(line)?.destructured?.let { (name, value) ->
            val r = value.toIntOrNull() ?: return null
            return LinkEvent(ms, "${name.substringBefore('_').uppercase()} 输入路径 $r mΩ", impedance = r)
        }
        pump.find(line)?.destructured?.let { (r, vchg, vac, iin) ->
            return LinkEvent(ms, "路径 $r mΩ · 充电端 $vchg mV · VAC $vac mV · IIN $iin mA",
                impedance = r.toIntOrNull(), pumpMv = vac.toIntOrNull(), pumpMa = iin.toIntOrNull())
        }
        protocol.find(line)?.destructured?.let { (_, name, error) ->
            return LinkEvent(ms, if (error.isEmpty()) "协议切换至 $name" else "$name 协议切换失败", error.isNotEmpty())
        }
        plc.find(line)?.let {
            val value = it.groupValues[1]
            return LinkEvent(ms, "PLC · $value", value.equals("timeout", true) || value.equals("not_allow", true))
        }
        val cause = when {
            "can't get emark info" in line -> "读取 E-Marker 失败"
            "cable hard reset" in line -> "线材硬复位"
            "source hard reset" in line -> "电源硬复位"
            "impedance current" in line && "exit" in line -> "路径阻抗检查导致协议退出"
            line.contains("handshake", true) && line.contains("fail", true) -> "快充握手失败"
            line.contains("cp offline", true) -> "电荷泵离线"
            "exit ufcs" in line -> "UFCS 退出"
            "exit pps" in line -> "PPS 退出"
            else -> return null
        }
        return LinkEvent(ms, cause + (errorCode.find(line)?.let { " · ${it.value}" } ?: ""), true)
    }
}

// .705 plc_enable_status_text, including the separate WAIT and TIMEOUT states.
val TelemetrySnapshot.plcStatus: Int?
    get() = plcRaw?.trim()?.removePrefix("status=")?.toIntOrNull()

fun plcDescription(code: Int?) = when (code) {
    0 -> "不支持"
    1 -> "当前条件不允许"
    2 -> "关闭"
    3 -> "驱动已启用"
    4 -> "等待中"
    5 -> "超时"
    null -> "未上报"
    else -> "未知 ($code)"
}

val TelemetrySnapshot.bypassRequest: Boolean?
    get() = when (settings["bypass_charge_state"]) { "1" -> true; "0" -> false; else -> null }

data class LinkState(val events: List<LinkEvent> = emptyList(), val error: String? = null)

// One cursor per reader. The very first poll in a pre-existing connection cannot date its plug-in.
class LinkMonitor {
    private var lastOnline: Boolean? = null
    private var nextPoll = 0L
    private var lastOffline: Long? = null
    fun connectedAt(uptime: Long) { lastOffline = uptime }
    private var startUptime = 0L
    private var lastLogMs = -1L
    private var lastProtocol: String? = null
    private var state = LinkState()

    fun poll(client: GatewayClient, snap: TelemetrySnapshot): LinkState = observe(snap, SystemClock.uptimeMillis()) {
        client.call("log", jsonObj("source" to "dmesg", "filter" to DriverMessages.FILTER,
            "lines" to 300, "maxBytes" to 65536)) as String
    }

    @Synchronized
    internal fun observe(snap: TelemetrySnapshot, uptime: Long, read: () -> String): LinkState {
        val now = snap.timestampMs
        if (!snap.usbOnline) lastOffline = uptime
        if (lastOnline != snap.usbOnline) {
            if (!snap.usbOnline) {
                lastOnline = false
                lastProtocol = null
                state = LinkState()
                return state
            }
            startUptime = lastOffline?.coerceIn((uptime - 5000L).coerceAtLeast(0L), uptime) ?: uptime
            state = LinkState(listOf(LinkEvent(now - (uptime - startUptime),
                if (lastOffline != null) "检测到插线" else "开始观察 · 已在线")))
            lastOnline = true
            nextPoll = 0
            lastLogMs = -1
        }
        if (!snap.usbOnline) return state
        val changes = mutableListOf<LinkEvent>()
        val current = snap.activeProtocolLabel
        val prev = lastProtocol
        if (prev != current) {
            changes += LinkEvent(now, if (prev == null) "首个采样协议 · $current" else "$prev → $current",
                prev in listOf("UFCS", "PPS", "SUPERVOOC") && current !in listOf("UFCS", "PPS", "SUPERVOOC"))
            lastProtocol = current
            nextPoll = 0
        }
        var error = state.error
        if (uptime >= nextPoll) {
            nextPoll = uptime + if (uptime - startUptime < 30_000) 3000 else 15_000
            val raw = runCatching(read).onFailure { error = "驱动日志不可读 · ${it.message?.take(100)}" }.getOrNull()
            if (raw != null) {
                error = null
                val entries = raw.lineSequence().mapNotNull { DriverMessages.parse(it, 0L) }
                    .filter { it.timeMs in startUptime..uptime && it.timeMs > lastLogMs }.toList()
                entries.maxOfOrNull { it.timeMs }?.let { lastLogMs = it }
                changes += entries.map { it.copy(timeMs = now - (uptime - it.timeMs)) }
            }
        }
        state = LinkState((state.events + changes).distinct().sortedBy { it.timeMs }.takeLast(160), error)
        return state
    }
}
