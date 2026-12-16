package dev.chargeboard.gateway

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject

// Use the immutable PackageManager-extracted ARM64 binary for both channels.
class GatewayClient(context: android.content.Context) {
    private val executable = java.io.File(context.applicationInfo.nativeLibraryDir, "libchargeboard.so").absolutePath
    private val readChannel = PersistentChannel(executable)
    private val writeChannel = PersistentChannel(executable)

    fun call(op: String, q: JSONObject = JSONObject(), writeChannelHint: Boolean = op in WRITE_COMMANDS): Any {
        require(op in ALLOWED_COMMANDS) { "不支持的网关命令: $op" }
        val channel = if (writeChannelHint) writeChannel else readChannel
        return channel.request(op, q)
    }

    fun batch(
        ops: List<JSONObject>,
        forceWrite: Boolean = true,
        track: Boolean? = null,
    ): Any {
        val payload = jsonObj(
            "ops" to JSONArray(ops),
            "forceWrite" to forceWrite,
            "track" to track,
        )
        return call("batch", payload, writeChannelHint = true)
    }

    fun close() {
        readChannel.close()
        writeChannel.close()
    }

    private class PersistentChannel(private val script: String) {
        private val lock = Any()
        private val seq = AtomicInteger(1)
        private var proc: Process? = null
        private var reader: BufferedReader? = null
        private var writer: BufferedWriter? = null

        fun request(op: String, q: JSONObject): Any = synchronized(lock) {
            for (attempt in 0..1) {
                try {
                    ensureConnected()
                    val id = seq.getAndIncrement()
                    val env = JSONObject()
                        .put("id", id)
                        .put("cmd", op)
                        .put("data", q)
                    val w = writer!!
                    w.write(env.toString())
                    w.newLine()
                    w.flush()
                    val line = reader!!.readLine()
                        ?: throw java.io.EOFException("网关管道已断开")
                    return parseEnvelope(line, wrapGatewayError = true)
                } catch (e: Exception) {
                    if (e.message?.startsWith(GATEWAY_ERROR_PREFIX) == true) throw IllegalStateException(e.message?.removePrefix(GATEWAY_ERROR_PREFIX))
                    closeLocked()
                    if (attempt == 1 || op in WRITE_COMMANDS) throw e
                }
            }
            error("网关连接失败")
        }

        private fun ensureConnected() {
            if (proc?.isAlive == true && reader != null && writer != null) return
            closeLocked()
            val p = ProcessBuilder(
                "su",
                "-c",
                "umask 077; exec '$script' serve",
            ).redirectErrorStream(false).start()
            val r = BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))
            val w = BufferedWriter(OutputStreamWriter(p.outputStream, Charsets.UTF_8))
            // Handshake ping to confirm serve mode is alive.
            w.write("""{"id":0,"cmd":"ping"}""")
            w.newLine()
            w.flush()
            val pong = r.readLine()
            if (pong == null || !pong.contains(""""ok":true""")) {
                val errOut = runCatching {
                    p.errorStream.bufferedReader().readText().take(160)
                }.getOrDefault("")
                p.destroyForcibly()
                throw IllegalStateException("serve 握手失败: ${pong ?: errOut}")
            }
            proc = p
            reader = r
            writer = w
        }

        fun close() = synchronized(lock) { closeLocked() }

        private fun closeLocked() {
            runCatching { writer?.close() }
            runCatching { reader?.close() }
            runCatching { proc?.destroyForcibly() }
            writer = null
            reader = null
            proc = null
        }
    }

    companion object {
        private const val GATEWAY_ERROR_PREFIX = "__GW_ERR__:"

        private val WRITE_COMMANDS = setOf(
            "setprop", "stage_resource", "clear_resource", "stage_cfg", "clear_cfg",
            "write_raw", "batch", "write", "vote", "force", "release", "release_all",
            "restore_all", "clear_journal", "clear_quarantine", "save_profile",
            "delete_profile", "stage_thermal", "clear_thermal", "stage_driver",
            "stage_driver_file",
        )

        private val ALLOWED_COMMANDS = WRITE_COMMANDS + setOf(
            "capabilities", "snapshot", "votables", "votable_detail", "list_dir",
            "inspect", "read_batch", "read_dt", "read_thermal", "resources",
            "read_resource", "getprop", "dumpsys", "log", "dmesg_charge",
            "journal", "profiles", "get_profile", "battery_history", "charge_curves",
        )

        private fun parseEnvelope(text: String, wrapGatewayError: Boolean = false): Any {
            val response = runCatching { JSONObject(text) }.getOrNull()
                ?: throw IllegalStateException("网关未连接，请检查 Root 授权。${text.take(160)}")
            if (!response.optBoolean("ok")) {
                val errText = response.optString("code") + " · " + response.optString("error")
                val prefix = if (wrapGatewayError) GATEWAY_ERROR_PREFIX else ""
                throw IllegalStateException(prefix + errText)
            }
            val data = response.opt("data") ?: JSONObject()
            if (data is JSONObject && data.has("complete") && !data.optBoolean("complete")) {
                val msg = "部分操作未完成\n" + data.child("results").toString(2)
                val prefix = if (wrapGatewayError) GATEWAY_ERROR_PREFIX else ""
                throw IllegalStateException(prefix + msg)
            }
            return data
        }
    }
}
