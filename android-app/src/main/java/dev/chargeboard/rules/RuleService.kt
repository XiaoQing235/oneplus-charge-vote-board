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
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import dev.chargeboard.BoardActivity
import dev.chargeboard.R
import dev.chargeboard.gateway.GatewayClient
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.gateway.jsonObj
import dev.chargeboard.gateway.objects
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

class RuleService : Service() {

    private val prefs by lazy { getSharedPreferences("board", MODE_PRIVATE) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val gateway by lazy { GatewayClient(this) }

    private var busy = false
    private var previousPlug: Boolean? = null
    private var lastSnapshot = TelemetrySnapshot()

    // Draggable floating power pill
    private var bubble: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    // Screen-on / screen-off comparison state
    private var compareStarted = 0L
    private var comparePhase = 0
    private var comparePhaseStart = 0L
    private val compareFrames = JSONArray()
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var stopping = false

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!busy && !stopping) {
                mainHandler.removeCallbacks(stepRunnable)
                mainHandler.post(stepRunnable)
            }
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
            ACTION_COMPARE -> startComparison()
            ACTION_CANCEL_COMPARE -> finishComparison("已手动停止")
            ACTION_QUIT -> {
                prefs.edit().putBoolean("automation", false).apply()
                finishComparison("已停止")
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
        mainHandler.removeCallbacks(stepRunnable)
        mainHandler.post(stepRunnable)
        return if (prefs.getBoolean("automation", false)) START_STICKY else START_NOT_STICKY
    }

    private fun shouldRun(): Boolean =
        compareStarted > 0L || prefs.getBoolean("automation", false)

    private fun startComparison() {
        compareStarted = SystemClock.elapsedRealtime()
        comparePhase = 0
        comparePhaseStart = 0L
        while (compareFrames.length() > 0) compareFrames.remove(0)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ChargeBoard:comparison")
            .apply { acquire(180_000L) }
        prefs.edit()
            .putBoolean("comparing", true)
            .putString("compare_status", "阶段 1/2 · 请保持亮屏充电 20 秒")
            .apply()
    }

    private fun finishComparison(label: String) {
        if (compareStarted > 0L) {
            val litRows = compareFrames.objects().filter { it.optBoolean("lit") }
            val darkRows = compareFrames.objects().filter { !it.optBoolean("lit") }
            fun avg(list: List<JSONObject>): String {
                val nums = list.map { it.optDouble("net") }.filter { it.isFinite() }
                return if (nums.isEmpty()) "—" else "%.2f W".format(nums.average())
            }
            val summary = "$label · 亮屏 ${avg(litRows)}（${litRows.size} 帧） / 息屏 ${avg(darkRows)}（${darkRows.size} 帧）"
            prefs.edit()
                .putString("comparison", jsonObj("summary" to summary, "frames" to compareFrames).toString())
                .putString("compare_status", summary)
                .apply()
        }
        compareStarted = 0L
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        prefs.edit().putBoolean("comparing", false).apply()
    }

    private val stepRunnable = object : Runnable {
        override fun run() {
            if (stopping || busy || !shouldRun()) return
            val screenOn = getSystemService(PowerManager::class.java).isInteractive
            val battIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val plugged = (battIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            val plugEdge = previousPlug == false && plugged
            previousPlug = plugged

            if (!plugged && compareStarted > 0L) finishComparison("已断开供电")
            if (!shouldRun()) {
                stopSelf()
                return
            }

            busy = true
            worker.execute {
                val res = runCatching {
                    val leases = loadLeases()
                    val autoEnabled = prefs.getBoolean("automation", false)
                    val needSample = plugged || leases.isNotEmpty() || compareStarted > 0L
                    val snap = if (needSample) {
                        HardwareRepo.readFastTelemetry(gateway, lastSnapshot)
                    } else TelemetrySnapshot()
                    lastSnapshot = snap

                    var activeCount = 0
                    if (autoEnabled || leases.isNotEmpty()) {
                        val rules = RuleItem.decodeList(prefs.getString("rules_v2", null))
                        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                        val eval = RuleEngine.evaluate(
                            rules = rules,
                            snapshot = snap,
                            existingLeases = leases,
                            automationEnabled = autoEnabled,
                            plugged = plugged,
                            plugEdge = plugEdge,
                            screenOn = screenOn,
                            hourOfDay = hour,
                        )
                        for (cmd in eval.commands) {
                            gateway.call(cmd.op, cmd.payload, writeChannelHint = true)
                        }
                        saveLeases(eval.nextLeases)
                        activeCount = eval.activeRuleIds.size
                        prefs.edit()
                            .putString("active_rule_ids", eval.activeRuleIds.joinToString(","))
                            .apply()
                    }
                    snap to activeCount
                }

                mainHandler.post {
                    busy = false
                    if (stopping) return@post
                    val now = SystemClock.elapsedRealtime()
                    val pair = res.getOrNull()
                    val snap = pair?.first
                    val activeCount = pair?.second ?: 0

                    val powerText = if (plugged && snap != null && snap.netWatts.isFinite()) {
                        "%.1f W".format(snap.netWatts)
                    } else if (plugged) "充电中" else "未插线"

                    val tempPart = snap?.shellTempC?.let { " · %.1f℃".format(it) }.orEmpty()
                    val protoPart = snap?.activeProtocolLabel?.takeIf { plugged && it != "未充电" }?.let { " · $it" }.orEmpty()
                    val ruleTag = if (activeCount > 0) " · 命中 $activeCount 条规则" else ""

                    val statusLine = res.exceptionOrNull()?.message
                        ?: "$powerText$tempPart$protoPart$ruleTag"

                    if (compareStarted > 0L && snap != null) {
                        advanceComparison(snap, screenOn, now)
                    }
                    if (compareStarted > 0L && now - compareStarted >= 165_000L) {
                        finishComparison("对照超时")
                    }

                    prefs.edit().putString("rule_status", statusLine).apply()
                    val notifText = if (compareStarted > 0L) {
                        prefs.getString("compare_status", "采样中") ?: statusLine
                    } else statusLine
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIF_ID, buildNotification(notifText))

                    val showOverlay = plugged &&
                        prefs.getBoolean("overlay", false) &&
                        prefs.getBoolean("automation", false)
                    updateOverlay(if (showOverlay) "⚡ $powerText$tempPart$protoPart" else null)

                    if (shouldRun()) {
                        if (plugged || compareStarted > 0L) {
                            val delay = if (compareStarted > 0L) 2000L else 10_000L
                            mainHandler.postDelayed(this, delay)
                        }
                    } else {
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun advanceComparison(s: TelemetrySnapshot, litAtStart: Boolean, now: Long) {
        val stillSame = getSystemService(PowerManager::class.java).isInteractive == litAtStart
        val rightPhase = (comparePhase == 0 && litAtStart) || (comparePhase == 1 && !litAtStart)
        if (stillSame && rightPhase) {
            if (comparePhaseStart == 0L) comparePhaseStart = now
            if (s.netWatts.isFinite()) {
                compareFrames.put(
                    jsonObj(
                        "lit" to litAtStart,
                        "time" to System.currentTimeMillis(),
                        "net" to s.netWatts,
                        "usb" to s.usbWatts.takeIf { it.isFinite() },
                        "soc" to s.capacity,
                        "shell_mC" to s.shellTempMilliC,
                        "protocol" to s.activeProtocolLabel,
                    ),
                )
            }
            val phaseFrames = compareFrames.objects().count { it.optBoolean("lit") == litAtStart }
            if (now - comparePhaseStart >= 20_000L && phaseFrames >= 2) {
                comparePhase++
                comparePhaseStart = 0L
                if (comparePhase >= 2) {
                    finishComparison("对照完成")
                } else {
                    prefs.edit()
                        .putString("compare_status", "阶段 2/2 · 亮屏段完成，请立即息屏至少 20 秒")
                        .apply()
                }
            }
        } else {
            comparePhaseStart = 0L
        }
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
        prefs.edit().putString("leases_v2", obj.toString()).commit()
    }

    private fun releaseAllLeasesSync() {
        val leases = loadLeases()
        if (leases.isEmpty()) return
        val future = worker.submit {
            runCatching {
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
                for (cmd in eval.commands) {
                    gateway.call(cmd.op, cmd.payload, writeChannelHint = true)
                }
                saveLeases(emptyMap())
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
        finishComparison("采样结束")
        updateOverlay(null)
        // Only release leases if user explicitly disabled automation; if OS killed service under
        // START_STICKY, keep `automation=true` so Android cleanly restarts and resumes rules.
        if (!prefs.getBoolean("automation", false)) {
            releaseAllLeasesSync()
        }
        worker.shutdown()
        gateway.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        const val CHANNEL_ID = "charge-status"
        const val NOTIF_ID = 9
        const val ACTION_RULES = "rules"
        const val ACTION_COMPARE = "compare"
        const val ACTION_CANCEL_COMPARE = "cancel"
        const val ACTION_QUIT = "quit"

        fun sendAction(context: Context, action: String) {
            context.startForegroundService(Intent(context, RuleService::class.java).setAction(action))
        }
    }
}
