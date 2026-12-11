package dev.chargeboard

import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

fun obj(vararg fields: Pair<String, Any?>) =
    JSONObject().apply { fields.forEach { put(it.first, it.second) } }

fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

fun JSONObject.child(k: String) = optJSONObject(k) ?: JSONObject()

fun JSONObject.display(k: String) = if (isNull(k)) "—" else optString(k)

const val BASE = "/sys/class/oplus_chg/"

fun node(path: String, v: Any) = obj("op" to "write_raw", "key" to path, "value" to v.toString())

fun group(op: String, name: String, v: Any = "") =
    obj("op" to op, "group" to name, "value" to v.toString())

object Gateway {
    private val commands =
        "profiles get_profile save_profile delete_profile dmesg_charge read_dt getprop resources stage_resource clear_resource snapshot capabilities list_dir inspect read_batch write_raw batch force release vote release_all journal restore_all read_thermal stage_thermal clear_thermal stage_driver stage_cfg clear_cfg votable_detail"
            .split(" ")
            .toSet()

    fun call(op: String, q: JSONObject = JSONObject()): Any {
        require(op in commands)
        val process =
            ProcessBuilder(
                    "su",
                    "-c",
                    "exec /system/bin/sh /data/adb/modules/plr_screen_charge/bin/gateway.sh " + op,
                )
                .redirectErrorStream(true)
                .start()
        val reader =
            java.util.concurrent.FutureTask {
                process.inputStream.bufferedReader().use { it.readText() }
            }
        Thread(reader, "gateway-response").apply {
            isDaemon = true
            start()
        }
        val writer =
            java.util.concurrent.FutureTask {
                process.outputStream.use { it.write(q.toString().toByteArray(Charsets.UTF_8)) }
            }
        Thread(writer, "gateway-request").apply {
            isDaemon = true
            start()
        }
        try {
            check(process.waitFor(30, TimeUnit.SECONDS)) { "Root 请求超时，请检查 KernelSU 授权" }
            val text = reader.get(2, TimeUnit.SECONDS)
            val response =
                runCatching { JSONObject(text) }.getOrNull()
                    ?: error("网关未连接，请检查底座版本与 root 授权。 " + text.take(160))
            check(response.optBoolean("ok")) {
                response.optString("code") + " · " + response.optString("error")
            }
            val result = response.get("data")
            if (result is JSONObject && result.has("complete") && !result.optBoolean("complete"))
                error("部分操作未完成\n" + result.child("results").toString(2))
            return result
        } finally {
            process.destroyForcibly()
        }
    }

    fun batch(ops: List<JSONObject>) = call("batch", obj("ops" to JSONArray(ops)))
}
