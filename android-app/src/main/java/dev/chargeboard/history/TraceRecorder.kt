package dev.chargeboard.history

import android.content.Context
import android.os.SystemClock
import dev.chargeboard.gateway.*
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

const val TRACE_ENABLED = "trace_enabled"
const val TRACE_NODES = "trace_nodes"

fun traceFiles(context: Context) = TraceFiles(File(context.filesDir, "traces"))

class TraceRecorder(context: Context) {
    private val files = traceFiles(context)
    private val health = HealthHistory(context)
    private var monitor = LinkMonitor()
    private var previous = emptySet<LinkEvent>()
    private var active = false
    private var firstTime = 0L
    private var lastLinkError: String? = null
    private val prefs = context.getSharedPreferences("board", Context.MODE_PRIVATE)

    fun connectedAt(uptime: Long) = monitor.connectedAt(uptime)

    fun record(client: GatewayClient, snapshot: TelemetrySnapshot, screen: Boolean, trusted: Boolean) {
        val nodes = prefs.getStringSet(TRACE_NODES, emptySet()).orEmpty().filter(::isTraceNode).sorted().take(8)
        val extra = if (nodes.isEmpty()) emptyMap() else {
            val batch = client.call("read_batch", jsonObj("keys" to JSONArray(nodes))) as JSONObject
            nodes.mapNotNull { k ->
                batch.child(k).optStringOrNull("value")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { k to it }
            }.toMap()
        }
        val observed = if (trusted) monitor.poll(client, snapshot) else LinkState()
        val changes = observed.events.filter { it !in previous }.toMutableList()
        if (observed.error != null && lastLinkError != observed.error)
            changes += LinkEvent(snapshot.timestampMs, "本段驱动日志不可用", true)
        val frame = TraceFrame.capture(snapshot, screen, changes, extra)
        val id = files.append(frame)
        val statsError = runCatching { if (trusted) health.capture(frame, client) }.exceptionOrNull()
        previous = observed.events.toSet()
        lastLinkError = observed.error
        if (!active) firstTime = SystemClock.elapsedRealtime()
        active = true
        val recent = _live.value.takeIf { it?.id == id }?.frames.orEmpty()
        _live.value = TraceSession(id, (recent + frame).takeLast(180))
        _warning.value = when {
            statsError != null -> "健康统计更新失败 · ${statsError.message}"
            extra.size < nodes.size -> "有 ${nodes.size - extra.size} 个自定义节点未返回数值"
            !trusted -> "只读观察 · 采用系统电池数据，跳过固件日志和健康统计"
            observed.error != null -> "驱动日志不可用，仅记录采样事件"
            else -> ""
        }
    }

    fun end(disconnected: Boolean) {
        if (active) {
            files.finish(System.currentTimeMillis(), disconnected)
            health.finish()
        }
        active = false
        previous = emptySet()
        lastLinkError = null
        monitor = LinkMonitor()
        _live.value = null
    }

    fun delayMs() = if (active && SystemClock.elapsedRealtime() - firstTime < 20_000) 1000L else 3000L

    companion object {
        private val _live = MutableStateFlow<TraceSession?>(null)
        val live = _live.asStateFlow()
        private val _warning = MutableStateFlow("")
        val warning = _warning.asStateFlow()
        fun reportError(e: Throwable) { _warning.value = "记录失败 · ${e.message}" }
    }
}
