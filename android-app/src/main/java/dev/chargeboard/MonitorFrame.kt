package dev.chargeboard

import org.json.JSONArray
import org.json.JSONObject

/** One root call and a bounded set of kernel reads; no dumpsys or settings subprocesses. */
fun monitorFrame(): JSONObject {
    val battery = "/sys/class/power_supply/battery/"
    val usb = "/sys/class/power_supply/usb/"
    val paths =
        linkedMapOf(
            "battery" to
                listOf(battery + "capacity", battery + "voltage_now", battery + "current_now"),
            "usb" to listOf(usb + "online", usb + "voltage_now", usb + "current_now"),
            "control" to
                listOf(
                    BASE + "battery/mmi_charging_enable",
                    BASE + "battery/slow_chg_en",
                    BASE + "common/protocol_type",
                ),
            "UFCS_CURR" to
                listOf(
                    "/proc/oplus-votable/UFCS_CURR/force_active",
                    "/proc/oplus-votable/UFCS_CURR/force_val",
                ),
        )
    val result =
        Gateway.call(
            "read_batch",
            obj("keys" to JSONArray(paths.values.flatten() + "/proc/shell-temp")),
        ) as JSONObject
    val s = JSONObject()
    for ((name, list) in paths) {
        val values = JSONObject()
        for (k in list) {
            if (result.child(k).has("value"))
                values.put(k.substringAfterLast('/'), result.child(k).getString("value"))
        }
        if (name == "UFCS_CURR") s.put("groups", obj(name to values)) else s.put(name, values)
    }
    result.child("/proc/shell-temp").optString("value").toLongOrNull()?.let {
        s.put("shell_mC", it)
    }
    return s
}
