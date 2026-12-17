package dev.chargeboard.gateway

import dev.chargeboard.system.BatteryReading
import org.json.JSONObject

internal val interfaceLabels = linkedMapOf(
    "battery_current" to "电池电流", "battery_voltage" to "电池电压",
    "usb_current" to "USB 电流", "usb_voltage" to "USB 电压",
    "shell_temp" to "机身温度", "protocol" to "协议编号", "fast_class" to "快充分类",
    "limit" to "充电上限", "slow" to "慢充", "plc" to "旁路",
    "cool_down" to "温控档", "mmi" to "充电开关", "recharge" to "回充",
    "thermal_xml" to "热控配置",
)

// Firmware labels aid diagnosis only. A model prefix or shared Oplus interface
// cannot establish the OS family or authorize any writes.
internal val Capabilities.family: String
    get() = when {
        matched -> "ColorOS（已知基线）"
        firmware.contains("OxygenOS", true) -> "OxygenOS（版本名）"
        firmware.contains("ColorOS", true) -> "ColorOS（版本名）"
        else -> "系统分支待确认"
    }

internal fun Capabilities.report(): String = jsonObj(
    "schema" to 1, "model" to model.take(80), "firmware" to firmware.take(120),
    "family" to family, "matched" to matched, "gateway" to gatewayVersion,
    "protocol" to protocolVersion, "interfaces" to JSONObject(interfaces.filterKeys { it in interfaceLabels }),
    "groupCount" to groups.size,
    "knownGroups" to HardwareRepo.votableMetas.keys.filter(groups::containsKey).sorted().let { org.json.JSONArray(it) },
).toString(2)

// Android reports current into the battery in µA. Internally a negative mA
// reading denotes charging. Never infer an unfamiliar sysfs scale by magnitude.
internal fun BatteryReading.observation(time: Long) = TelemetrySnapshot(
    timestampMs = time, capacity = level, batteryTempDeciC = temperature,
    batteryVoltageUv = millivolts?.toLong()?.times(1000),
    batteryCurrentMa = microamps?.toLong()?.div(-1000),
    batteryStatus = when {
        full -> "Full"
        charging -> "Charging"
        plugged -> "Not charging"
        else -> "Discharging"
    },
    usbOnline = plugged, protocolType = if (plugged) "协议未验证" else null,
)
