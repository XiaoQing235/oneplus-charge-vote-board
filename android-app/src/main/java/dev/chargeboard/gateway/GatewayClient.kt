package dev.chargeboard.gateway

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dual-channel root gateway client:
 * - Maintains persistent NDJSON `gateway.sh serve` pipes (separate read/write channels so slow
 *   diagnostics or periodic polling never block interactive user writes).
 * - Automatically falls back to one-shot `gateway.sh CMD` if an older v2/v3 gateway is installed.
 */
class GatewayClient(
    private val gatewayScript: String = "/data/adb/modules/plr_screen_charge/bin/gateway.sh",
) {
    private val readChannel = PersistentChannel(gatewayScript)
    private val writeChannel = PersistentChannel(gatewayScript)
    @Volatile
    private var serveSupported: Boolean = true

    fun call(op: String, q: JSONObject = JSONObject(), writeChannelHint: Boolean = op in WRITE_COMMANDS): Any {
        require(op in ALLOWED_COMMANDS) { "不支持的网关命令: $op" }
        if (serveSupported) {
            val ch = if (writeChannelHint) writeChannel else readChannel
            val attempt = runCatching { ch.request(op, q) }
            if (attempt.isSuccess) return attempt.getOrThrow()
            val msg = attempt.exceptionOrNull()?.message.orEmpty()
            // Protocol errors from the gateway itself should surface directly instead of falling back.
            if (msg.startsWith(GATEWAY_ERROR_PREFIX)) {
                throw IllegalStateException(msg.removePrefix(GATEWAY_ERROR_PREFIX))
            }
            // If gateway binary does not support `serve` (v2/v3 fallback), mark disabled and retry one-shot.
            if (msg.contains("未知命令") || msg.contains("invalid")) {
                serveSupported = false
            }
        }
        return callOneShot(op, q)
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

    private fun callOneShot(op: String, q: JSONObject): Any {
        val process = ProcessBuilder(
            "su",
            "-c",
            "exec /system/bin/sh $gatewayScript $op",
        ).redirectErrorStream(true).start()

        val reader = java.util.concurrent.FutureTask {
            process.inputStream.bufferedReader().use { it.readText() }
        }
        Thread(reader, "gw-oneshot-read").apply { isDaemon = true; start() }
        val writer = java.util.concurrent.FutureTask {
            process.outputStream.use { it.write(q.toString().toByteArray(Charsets.UTF_8)) }
        }
        Thread(writer, "gw-oneshot-write").apply { isDaemon = true; start() }
        try {
            check(process.waitFor(30, TimeUnit.SECONDS)) { "Root 请求超时，请检查 KernelSU 授权" }
            val text = reader.get(3, TimeUnit.SECONDS).trim()
            return parseEnvelope(text)
        } finally {
            process.destroyForcibly()
        }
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
                    if (e.message?.startsWith(GATEWAY_ERROR_PREFIX) == true) throw e
                    closeLocked()
                    if (attempt == 1) throw e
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
                "exec /system/bin/sh $script serve",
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
            "journal", "profiles", "get_profile",
        )

        private fun parseEnvelope(text: String, wrapGatewayError: Boolean = false): Any {
            val response = runCatching { JSONObject(text) }.getOrNull()
                ?: throw IllegalStateException("网关未连接，请检查模块安装与 Root 授权。${text.take(160)}")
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
