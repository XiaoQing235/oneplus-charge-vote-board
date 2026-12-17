package dev.chargeboard.rules

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import dev.chargeboard.history.TRACE_ENABLED
import dev.chargeboard.history.TraceRecorder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import dev.chargeboard.BoardActivity
import dev.chargeboard.R
import dev.chargeboard.system.ChargeWidget
import dev.chargeboard.system.WIDGET_LIVE
import dev.chargeboard.system.COMPLETION_ENABLED
import dev.chargeboard.system.CompletionNotice
import dev.chargeboard.system.ChargeTile
import dev.chargeboard.gateway.GatewayClient
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.gateway.observation
import dev.chargeboard.system.BatteryReading
import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.gateway.jsonObj
import org.json.JSONArray
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.json.JSONObject

class RuleService : Service() {

    private val prefs by lazy { getSharedPreferences("board", MODE_PRIVATE) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val gateway by lazy { GatewayClient(this) }

    private var completion: CompletionNotice? = null
    private val recorder by lazy { TraceRecorder(this) }
    private var verified: Boolean? = null
    private var nextFull = 0L
    private var pending = false
    private var busy = false
    private var previousPlug: Boolean? = null
    private var lastSnapshot = TelemetrySnapshot()
    private val inputs = RuleInputs()
    private var ruleMemory = emptyMap<String, RuleMemory>()
    private var ruleRecord = false
    private var ruleOverlay = false
    private var lastDecision = ""
    private var lastConfig: String? = null

    // Draggable floating power pill
    private var bubble: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    @Volatile
    private var stopping = false

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (stopping) return
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                completion?.observe(intent)
                return
            }
            if (intent.action == Intent.ACTION_POWER_DISCONNECTED) {
                completion?.disconnect()
                previousPlug = false
                worker.execute { runCatching { recorder.end(true) }.onFailure(TraceRecorder::reportError) }
            } else if (intent.action == Intent.ACTION_POWER_CONNECTED) {
                val connected = SystemClock.uptimeMillis()
                worker.execute { recorder.connectedAt(connected) }
            }
            requestUpdate()
        }
    }

    private fun requestUpdate() {
        if (busy) pending = true else {
            mainHandler.removeCallbacks(stepRunnable)
            mainHandler.post(stepRunnable)
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "充电规则与实时监测", NotificationManager.IMPORTANCE_LOW),
        )
        registerReceiver(
            powerReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification("充电守护运行中"))
        when (intent?.action) {
            ACTION_QUIT -> {
                prefs.edit().putBoolean("automation", false).putBoolean(TRACE_ENABLED, false)
                    .putBoolean(COMPLETION_ENABLED, false).putBoolean(WIDGET_LIVE, false).apply()
                releaseAllLeasesSync()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (!shouldRun()) {
            releaseAllLeasesSync()
            stopSelf()
            return START_NOT_STICKY
        }
        completion = if (prefs.getBoolean(COMPLETION_ENABLED, false)) {
            completion ?: CompletionNotice(this)
        } else null
        requestUpdate()
        return START_STICKY
    }

    private fun shouldRun(): Boolean = monitoringEnabled(prefs)

    private val stepRunnable = object : Runnable {
        override fun run() {
            if (stopping || busy || !shouldRun()) return
            val screenOn = getSystemService(PowerManager::class.java).isInteractive
            val battIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            completion?.observe(battIntent)
            val plugged = (battIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            val widgetLive = prefs.getBoolean(WIDGET_LIVE, false)
            val plugEdge = previousPlug == false && plugged
            previousPlug = plugged

            if (!shouldRun()) {
                stopSelf()
                return
            }

            busy = true
            worker.execute {
                val res = runCatching {
                    val requested = prefs.getBoolean("automation", false)
                    val recording = prefs.getBoolean(TRACE_ENABLED, false)
                    if (verified == null && (requested || recording || widgetLive)) {
                        verified = HardwareRepo.parseCapabilities(gateway.call("capabilities") as JSONObject).matched
                    }
                    val trusted = verified == true
                    if (requested && !trusted) {
                        prefs.edit().putBoolean("automation", false).putString("active_rule_ids", "").apply()
                        logRule("固件未验证，自动化守护已停止")
                    }
                    val leases = if (trusted) loadLeases() else emptyMap()
                    val autoEnabled = requested && trusted
                    if (!plugged) {
                        nextFull = 0
                        inputs.clear()
                        runCatching { recorder.end(true) }.onFailure(TraceRecorder::reportError)
                    }
                    val needsGateway = plugged && (autoEnabled || recording || widgetLive || leases.isNotEmpty())
                    if (trusted && needsGateway && (plugEdge || SystemClock.elapsedRealtime() >= nextFull ||
                            (autoEnabled && lastConfig != prefs.getString("rules_v2", null)))) {
                        lastSnapshot = HardwareRepo.parseSnapshot(gateway.call("snapshot") as JSONObject)
                        nextFull = SystemClock.elapsedRealtime() + 30_000
                    }
                    val snap = when {
                        !needsGateway -> TelemetrySnapshot()
                        trusted -> HardwareRepo.readFastTelemetry(gateway, lastSnapshot)
                        else -> checkNotNull(BatteryReading.read(this@RuleService, battIntent)).observation(System.currentTimeMillis())
                    }
                    lastSnapshot = snap
                    if (needsGateway) ChargeTile.samples.value = snap
                    ChargeWidget.update(this@RuleService, if (needsGateway || !plugged) snap else null)
                    var activeCount = 0
                    val encoded = prefs.getString("rules_v2", null)
                    if (encoded != lastConfig || !plugged) {
                        ruleMemory = emptyMap()
                        lastConfig = encoded
                    }
                    if (autoEnabled || leases.isNotEmpty() || ruleRecord || ruleOverlay) {
                        val rules = RuleItem.decodeList(encoded)
                        val needApp = plugged && autoEnabled && rules.any { it.enabled && ConditionType.FOREGROUND in it.conditions }
                        val foreground = if (needApp) runCatching {
                            resumedPackage(gateway.call("dumpsys", jsonObj("service" to "activity",
                                "args" to JSONArray(listOf("activities")))) as String)
                        }.getOrNull() else null
                        val signals = inputs.sample(SystemClock.elapsedRealtime(), snap, foreground)
                        val eval = RuleEngine.evaluate(rules, snap, leases, autoEnabled, plugged, plugEdge, screenOn,
                            Calendar.getInstance().get(Calendar.HOUR_OF_DAY), signals, ruleMemory)
                        applyDecision(eval, leases)
                        ruleMemory = eval.runtime
                        ruleRecord = eval.recording
                        ruleOverlay = eval.overlay
                        activeCount = eval.activeRuleIds.size
                        val active = rules.filter { it.id in eval.activeRuleIds }
                        val decision = listOfNotNull(
                            if (active.isEmpty()) "无生效规则" else "生效 · " + active.joinToString { it.name },
                            eval.conflicts.joinToString("；").ifEmpty { null },
                            if (needApp && foreground == null) "前台应用未识别" else null,
                            if (ruleOverlay && !Settings.canDrawOverlays(this@RuleService)) "未授权悬浮窗" else null,
                        ).joinToString(" · ")
                        if (decision != lastDecision || eval.commands.isNotEmpty()) {
                            logRule(decision + " · ${eval.commands.size} 个控制操作")
                            lastDecision = decision
                        }
                        prefs.edit().putString("active_rule_ids", eval.activeRuleIds.joinToString(",")).apply()
                    }
                    if (plugged && (recording || ruleRecord))
                        runCatching { recorder.record(gateway, snap, screenOn, trusted) }.onFailure(TraceRecorder::reportError)
                    else if (plugged)
                        runCatching { recorder.end(false) }.onFailure(TraceRecorder::reportError)
                    snap to activeCount
                }

                res.exceptionOrNull()?.let { e ->
                    if (prefs.getBoolean("automation", false)) logRule("执行失败 · ${e.message?.take(150)}")
                }
                mainHandler.post {
                    busy = false
                    if (stopping) return@post
                    val pair = res.getOrNull()
                    val snap = pair?.first
                    val activeCount = pair?.second ?: 0

                    val powerText = if (plugged && snap != null && snap.netWatts.isFinite()) {
                        "%.1f W".format(snap.netWatts)
                    } else if (plugged) "充电中" else "未插线"

                    val tempPart = snap?.shellTempC?.let { " · %.1f℃".format(it) }.orEmpty()
                    val protoPart = snap?.activeProtocolLabel?.takeIf { plugged && it != "未充电" }?.let { " · $it" }.orEmpty()
                    val ruleTag = if (activeCount > 0) " · 命中 $activeCount 条规则" else ""

                    val traceOn = prefs.getBoolean(TRACE_ENABLED, false) || ruleRecord
                    val notifyOnly = completion != null && !widgetLive && !traceOn && !prefs.getBoolean("automation", false)
                    val statusLine = res.exceptionOrNull()?.message ?: when {
                        notifyOnly -> if (plugged) "已连接电源 · 等待充满" else "充电完成提醒已开启"
                        else -> "$powerText$tempPart$protoPart$ruleTag" +
                            (if (traceOn && plugged) " · 记录中" else "") +
                            (if (widgetLive) " · 桌面更新" else "")
                    }

                    prefs.edit().putString("rule_status", statusLine).apply()
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIF_ID, buildNotification(statusLine))

                    val showOverlay = plugged &&
                        (prefs.getBoolean("overlay", false) || ruleOverlay) &&
                        prefs.getBoolean("automation", false)
                    updateOverlay(if (showOverlay) "⚡ $powerText$tempPart$protoPart" else null)

                    if (!shouldRun()) stopSelf()
                    else if (pending) {
                        pending = false
                        mainHandler.post(this)
                    } else if (plugged) mainHandler.postDelayed(this, when {
                        traceOn -> recorder.delayMs()
                        notifyOnly -> 60_000L
                        widgetLive && !prefs.getBoolean("automation", false) -> 15_000L
                        else -> 10_000L
                    })
                }
            }
        }
    }

    private fun logRule(label: String) {
        val previous = JSONArray(prefs.getString("rule_events", "[]") ?: "[]")
        if (previous.optJSONObject(0)?.optString("text") == label) return
        val next = JSONArray().put(jsonObj("time" to System.currentTimeMillis(), "text" to label))
        for (i in 0 until minOf(99, previous.length())) next.put(previous.get(i))
        prefs.edit().putString("rule_events", next.toString()).apply()
    }

    private fun applyDecision(eval: EvalResult, previous: Map<String, RuleLease>) {
        val ops = eval.batchOps()
        var owned = previous
        try {
            require(ops.size <= 64) { "本次变更超过网关单次 64 项，未下发" }
            eval.checkBaselines(previous, lastSnapshot)
            eval.commands.firstOrNull { it.op == "release_all" }?.let {
                gateway.call(it.op, it.payload)
                owned = previous.filterValues { lease -> lease.actionType != ActionType.FORCE_GROUP }
                if (owned != previous) saveLeases(owned)
            }
            if (ops.isNotEmpty()) gateway.batch(ops, track = false)
        } catch (e: Exception) {
            val remaining = eval.recoverExpired(owned) { gateway.batch(it, track = false) }
            if (remaining != owned) saveLeases(remaining)
            throw e
        }
        if (eval.nextLeases != owned) saveLeases(eval.nextLeases)
    }

    private fun loadLeases(): Map<String, RuleLease> {
        val raw = prefs.getString("leases_v2", "{}") ?: "{}"
        val obj = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
        val map = linkedMapOf<String, RuleLease>()
        for (k in obj.keys()) {
            obj.optJSONObject(k)?.let { map[k] = RuleLease.fromJson(it) }
        }
        return map
    }

    private fun saveLeases(leases: Map<String, RuleLease>) {
        val obj = JSONObject()
        for ((k, v) in leases) obj.put(k, v.toJson())
        check(prefs.edit().putString("leases_v2", obj.toString()).commit()) { "保存规则恢复记录失败" }
    }

    private fun releaseAllLeasesSync() {
        val future = worker.submit {
            runCatching {
                if (verified == false) return@runCatching
                val leases = loadLeases()
                val eval = RuleEngine.evaluate(
                    rules = emptyList(),
                    snapshot = lastSnapshot,
                    existingLeases = leases,
                    automationEnabled = false,
                    plugged = false,
                    plugEdge = false,
                    screenOn = true,
                    hourOfDay = 0,
                )
                applyDecision(eval, leases)
                if (leases.isNotEmpty()) logRule("停止守护 · 恢复 ${leases.size} 项")
                prefs.edit().putString("active_rule_ids", "").apply()
            }.onFailure {
                prefs.edit().putString("rule_status", "停止恢复失败: ${it.message}").apply()
            }
        }
        runCatching { future.get(4, TimeUnit.SECONDS) }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, BoardActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RuleService::class.java).setAction(ACTION_QUIT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_charge)
            .setContentTitle("充电投票板")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "停止守护", stopIntent).build())
            .build()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun updateOverlay(text: String?) {
        val wm = getSystemService(WindowManager::class.java)
        if (text == null || !Settings.canDrawOverlays(this)) {
            bubble?.let { runCatching { wm.removeView(it) } }
            bubble = null
            bubbleParams = null
            return
        }
        if (bubble == null) {
            val density = resources.displayMetrics.density
            val view = TextView(this).apply {
                setPadding((12 * density).roundToInt(), (5 * density).roundToInt(), (12 * density).roundToInt(), (5 * density).roundToInt())
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                fontFeatureSettings = "tnum"
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(0xE60B2924.toInt())
                    setStroke((1 * density).roundToInt(), 0x805CD9C3.toInt())
                    cornerRadius = 999f
                }
                elevation = 6 * density
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = prefs.getInt("overlay_x", (16 * density).roundToInt())
                y = prefs.getInt("overlay_y", (96 * density).roundToInt())
            }
            var startX = 0
            var startY = 0
            var touchX = 0f
            var touchY = 0f
            view.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = (startX + (event.rawX - touchX)).roundToInt()
                        params.y = (startY + (event.rawY - touchY)).roundToInt()
                        runCatching { wm.updateViewLayout(view, params) }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        prefs.edit().putInt("overlay_x", params.x).putInt("overlay_y", params.y).apply()
                        true
                    }
                    else -> false
                }
            }
            runCatching {
                wm.addView(view, params)
                bubble = view
                bubbleParams = params
            }
        }
        bubble?.text = text
    }

    override fun onDestroy() {
        stopping = true
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(powerReceiver) }
        updateOverlay(null)
        // Only release leases if user explicitly disabled automation; if OS killed service under
        // START_STICKY, keep `automation=true` so Android cleanly restarts and resumes rules.
        if (!prefs.getBoolean("automation", false)) {
            releaseAllLeasesSync()
        }
        worker.execute {
            runCatching { recorder.end(false) }.onFailure(TraceRecorder::reportError)
            gateway.close()
        }
        worker.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        const val CHANNEL_ID = "charge-status"
        const val NOTIF_ID = 9
        const val ACTION_RULES = "rules"
        const val ACTION_QUIT = "quit"

        fun monitoringEnabled(prefs: SharedPreferences) =
            prefs.getBoolean("automation", false) || prefs.getBoolean(TRACE_ENABLED, false) ||
                prefs.getBoolean(COMPLETION_ENABLED, false) || prefs.getBoolean(WIDGET_LIVE, false)

        fun sendAction(context: Context, action: String) {
            context.startForegroundService(Intent(context, RuleService::class.java).setAction(action))
        }
    }
}
