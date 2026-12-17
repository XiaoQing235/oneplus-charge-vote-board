package dev.chargeboard.gateway

import org.json.JSONArray
import org.json.JSONObject

fun jsonObj(vararg pairs: Pair<String, Any?>): JSONObject =
    JSONObject().apply { pairs.forEach { (k, v) -> if (v != null) put(k, v) } }

fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

fun JSONObject.child(key: String): JSONObject = optJSONObject(key) ?: JSONObject()

fun JSONObject.optStringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

fun JSONObject.optIntOrNull(key: String): Int? =
    if (!has(key) || isNull(key)) null else optString(key).toIntOrNull()

fun JSONObject.optLongOrNull(key: String): Long? =
    if (!has(key) || isNull(key)) null else optString(key).toLongOrNull()

data class Capabilities(
    val gatewayVersion: String = "",
    val protocolVersion: Int = 0,
    val matched: Boolean = false,
    val interfaces: Map<String, Boolean> = emptyMap(),
    val model: String = "",
    val firmware: String = "",
    val kernel: String = "",
    val persistentServe: Boolean = false,
    val domains: List<String> = emptyList(),
    val openRoots: List<String> = emptyList(),
    val overlayRoots: List<String> = emptyList(),
    val groups: Map<String, GroupCapability> = emptyMap(),
    val commands: Set<String> = emptySet(),
)

data class GroupCapability(
    val force: Boolean = true,
    val release: Boolean = true,
    val vote: Boolean = false,
)

data class VotableInfo(
    val name: String,
    val effectiveClient: String? = null,
    val effectiveType: String? = null,
    val effectiveValue: Int? = null,
    val forceActive: Boolean = false,
    val forceVal: Int? = null,
    val canVote: Boolean = false,
    val status: String? = null,
)

data class SlotStatus(
    val driverId: String? = null,
    val xmlHash: String? = null,
    val activePreset: String? = null,
    val readonlyBind: Boolean? = null,
    val thermalStaged: Boolean = false,
    val cfgStaged: Boolean = false,
    val cfgMounted: Boolean = false,
    val driverRequested: String? = null,
    val customReady: Boolean = false,
    val customPending: String? = null,
    val customQuarantined: String? = null,
    val thermalPending: String? = null,
    val thermalQuarantined: String? = null,
    val cfgPending: String? = null,
    val cfgQuarantined: String? = null,
) {
    val hasQuarantine: Boolean
        get() = !customQuarantined.isNullOrBlank() ||
            !thermalQuarantined.isNullOrBlank() ||
            !cfgQuarantined.isNullOrBlank()
}

data class TelemetrySnapshot(
    val timestampMs: Long = 0L,
    val durationMs: Long = 0L,
    val batteryVoltageUv: Long? = null,
    val batteryCurrentMa: Long? = null,
    val capacity: Int? = null,
    val batteryTempDeciC: Int? = null,
    val batteryStatus: String? = null,
    val usbOnline: Boolean = false,
    val usbVoltageUv: Long? = null,
    val usbCurrentUa: Long? = null,
    val usbCurrentMaxUa: Long? = null,
    val usbType: String? = null,
    val shellTempMilliC: Long? = null,
    val protocolType: String? = null,
    val adapterPower: String? = null,
    val cpaPower: String? = null,
    val voocIng: Boolean = false,
    val fastChargeClass: Int? = null,
    val coolDown: Int? = null,
    val chgUpLimit: String? = null,
    val slowChgEn: String? = null,
    val mmiEnable: Boolean? = null,
    val otgSwitch: Boolean? = null,
    val plcRaw: String? = null,
    val path: PathReadings = PathReadings(),
    val notifyCode: Long = 0L,
    val policyCategory: String? = null,
    val policyGear: Int? = null,
    val policyCharge: Int? = null,
    val settings: Map<String, String?> = emptyMap(),
    val groups: Map<String, VotableInfo> = emptyMap(),
    val forced: Map<String, Int> = emptyMap(),
    val slots: SlotStatus = SlotStatus(),
) {
    val netWatts: Double
        get() = if (batteryVoltageUv != null && batteryCurrentMa != null) {
            -batteryVoltageUv.toDouble() * batteryCurrentMa.toDouble() / 1e9
        } else Double.NaN

    val usbReadingInconsistent: Boolean
        get() = usbCurrentUa == 0L && netWatts > 0 && (usbOnline || (usbVoltageUv ?: 0L) > 0L)

    val usbWatts: Double
        get() = if (usbVoltageUv != null && usbCurrentUa != null && !usbReadingInconsistent) {
            usbVoltageUv.toDouble() * usbCurrentUa.toDouble() / 1e12
        } else Double.NaN

    val efficiencyPct: Double
        get() = if (netWatts.isFinite() && usbWatts.isFinite() && usbWatts > 1.0 && netWatts > 0.0) {
            netWatts / usbWatts * 100.0
        } else Double.NaN

    val batteryVolts: Double? get() = batteryVoltageUv?.let { it / 1e6 }
    val batteryAmps: Double? get() = batteryCurrentMa?.let { -it / 1e3 }
    val usbVolts: Double? get() = usbVoltageUv?.let { it / 1e6 }
    val usbAmps: Double? get() = usbCurrentUa?.let { it / 1e6 }
    val batteryTempC: Double? get() = batteryTempDeciC?.let { it / 10.0 }
    val shellTempC: Double? get() = shellTempMilliC?.let { it / 1000.0 }

    val hasFault: Boolean get() = (notifyCode and (1L shl 7).inv()) != 0L
    val isThermalThrottled: Boolean get() = (coolDown ?: 0) > 0
    val isStepThrottled: Boolean
        get() = groups["UFCS_CURR"]?.effectiveClient?.contains("STEP", ignoreCase = true) == true ||
            groups["VOOC_CURR"]?.effectiveClient?.contains("STEP", ignoreCase = true) == true ||
            groups["PPS_CURR"]?.effectiveClient?.contains("STEP", ignoreCase = true) == true

    val adapterWattsLabel: String?
        get() = adapterPower?.trim()?.toLongOrNull()?.takeIf { it > 0 }
            ?.let { "${java.math.BigDecimal.valueOf(it, 3).stripTrailingZeros().toPlainString()} W" }

    val selectedUsbType: String?
        get() = usbType?.trim()?.let { types ->
            val start = types.indexOf('[')
            val end = types.indexOf(']', start + 1)
            when {
                start >= 0 && end > start -> types.substring(start + 1, end).trim()
                types.none { it.isWhitespace() || it == '[' || it == ']' } -> types
                else -> null
            }?.takeUnless { it.isEmpty() || it.equals("unknown", true) }
        }

    // common/protocol_type returns OPLUS_CHARGER_SUBTYPE, not fastchg_protocol_type.
    val activeProtocolLabel: String
        get() {
            val raw = protocolType?.trim().orEmpty()
            return when {
                raw == "1" -> "VOOC"
                raw == "2" -> "SUPERVOOC"
                raw == "3" -> "USB PD"
                raw == "4" -> "QC"
                raw == "5" -> "PPS"
                raw == "6" -> "UFCS"
                raw == "7" -> "PE 2.0"
                raw.toIntOrNull() != null && raw != "0" -> "未知协议（$raw）"
                raw.isNotEmpty() && raw != "0" && !raw.equals("none", true) && !raw.equals("unknown", true) -> raw
                voocIng -> "SUPERVOOC"
                !usbOnline -> "未充电"
                fastChargeClass == 1 || fastChargeClass == 2 -> "PPS"
                fastChargeClass == 3 || fastChargeClass == 4 -> "UFCS"
                fastChargeClass == 5 || fastChargeClass == 6 -> "SUPERVOOC"
                else -> selectedUsbType ?: "USB"
            }
        }
}

data class PowerSample(
    val timeMs: Long,
    val netW: Double,
    val usbW: Double,
    val shellTempC: Double?,
    val soc: Int?,
    val protocol: String? = null,
    val batteryTempC: Double? = null,
    val coolDown: Int? = null,
)

data class ChargeHistory(val sessions: List<List<PowerSample>>, val skipped: Int)

data class DirEntry(
    val key: String,
    val name: String,
    val value: String? = null,
    val directory: Boolean = false,
    val mode: String? = null,
    val read: Boolean = true,
    val write: Boolean = false,
)

data class ResourceItem(
    val key: String,
    val id: String,
    val staged: Boolean,
    val mounted: Boolean,
    val quarantinedDigest: String?,
)

data class ResourceContent(
    val key: String,
    val mode: String,
    val size: Int,
    val sha256: String,
    val mounted: Boolean,
    val staged: Boolean,
    val quarantinedDigest: String?,
    val text: String?,
    val base64: String,
)

data class PinnedControl(
    val id: String,
    val name: String,
    val kind: Int, // 0=switch, 1=slider, 2=action, 3=macro
    val high: String = "1",
    val low: String = "0",
    val unit: String = "",
    val action: JSONObject? = null,
    val macro: List<JSONObject> = emptyList(),
) {
    fun toJson(): JSONObject = jsonObj(
        "id" to id,
        "name" to name,
        "kind" to kind,
        "high" to high,
        "low" to low,
        "unit" to unit,
        "action" to action,
        "macro" to if (macro.isNotEmpty()) JSONArray(macro) else null,
    )

    companion object {
        fun fromJson(o: JSONObject, index: Int = 0): PinnedControl {
            val macroArr = o.optJSONArray("macro")
            val isMacro = macroArr != null
            return PinnedControl(
                id = o.optString("id").ifBlank { "pin_$index" },
                name = o.optString("name", "控件 $index"),
                kind = if (isMacro) 3 else o.optInt("kind", 0),
                high = o.optString("high", "1"),
                low = o.optString("low", "0"),
                unit = o.optString("unit", ""),
                action = o.optJSONObject("action"),
                macro = macroArr?.objects().orEmpty(),
            )
        }
    }
}

data class HealthMetric(
    val title: String,
    val value: String,
    val subtitle: String? = null,
    val progress: Float? = null,
    val isWarning: Boolean = false,
)

data class CurveTuple(
    val targetMv: Long,
    val cutoffMv: Long,
    val currentMa: Long,
    val flag: Long,
    val holdSec: Long,
    val counter: Long? = null,
)

data class CurveBranch(
    val id: String,
    val label: String,
    val socBounds: List<Int>,
    val tempBoundsDeciC: List<Int>,
    val grid: List<List<List<CurveTuple>>>,
    val protocol: String = "UFCS",
    val adapter: String? = if (id == "oplus") "原厂" else "第三方",
    val path: String? = null,
    val rowNames: List<String> = emptyList(),
    val columnNames: List<String> = emptyList(),
    val tempType: Int = 1,
)
