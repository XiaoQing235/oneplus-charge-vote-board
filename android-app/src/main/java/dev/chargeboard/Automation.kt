package dev.chargeboard

import android.app.*
import android.content.*
import android.graphics.PixelFormat
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.TextView
import java.util.Calendar
import java.util.concurrent.Executors
import org.json.*

fun BoardActivity.startEngine(action: String) {
    val intent = Intent(this, RuleService::class.java).setAction(action)
    if (
        action == "quit" &&
            !prefs.getBoolean("automation", false) &&
            !prefs.getBoolean("comparing", false)
    ) {
        stopService(intent)
        return
    }
    startForegroundService(intent)
}

fun BoardActivity.testAction(i: Int) {
    val report = prefs.getString("comparison", "{}")!!
    val json = JSONObject(report)
    val note = json.optString("summary", "还没有完成的对照")
    when (i) {
        0 -> startEngine("compare")
        1 -> if (prefs.getBoolean("comparing", false)) startEngine("cancel")
        2,
        3 -> {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("充电对照", if (i == 2) note else report))
            msg("已复制")
        }
        4 -> export(report)
    }
}

fun BoardActivity.automationPanel() {
    card("自动化与悬浮窗") {
        flag("启用前台规则服务", { prefs.getBoolean("automation", false) }) { enable ->
            fun change() {
                prefs.edit().putBoolean("automation", enable).apply()
                if (enable) {
                    if (Build.VERSION.SDK_INT >= 33)
                        requestPermissions(
                            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                            87,
                        )
                    startEngine("rules")
                } else if (prefs.getBoolean("comparing", false)) startEngine("rules")
                else stopService(Intent(this, RuleService::class.java))
                render()
            }
            if (enable) confirm("开启自动化", "充电时按选定规则控制，通知中可随时停止。") { change() } else change()
        }
        fun toggleRule(k: String, n: String) {
            flag(n, { prefs.getBoolean(k, false) }) {
                prefs.edit().putBoolean(k, it).apply()
                if (prefs.getBoolean("automation", false)) startEngine("rules")
                render()
            }
        }
        toggleRule("plugRelease", "插线时释放整组强制")
        toggleRule("socRule", "电量滞回控制")
        toggleRule("nightRule", "夜间慢充")
        toggleRule("hotRule", "壳温超限降低 UFCS 电流")
        fun pick(n: String, k: String, d: Int, lo: Int, hi: Int, u: String) =
            range(n, prefs.getInt(k, d), lo, hi, u)
        val hi = pick("停充", "upper", 90, 1, 100, "%")
        val lo = pick("回充", "lower", 80, 0, 99, "%")
        val begin = pick("夜间开始", "from", 22, 0, 23, "时")
        val end = pick("夜间结束", "until", 7, 0, 23, "时")
        val watts = pick("夜间限功率", "nightW", 25, 1, 100, "W")
        val t = pick("壳温阈值", "hotT", 40, 20, 60, "℃")
        val ma = pick("温控电流", "hotMA", 1500, 100, 9100, "mA")
        btn("保存规则参数") {
            require(lo() < hi() && begin() != end())
            prefs
                .edit()
                .putInt("upper", hi())
                .putInt("lower", lo())
                .putInt("from", begin())
                .putInt("until", end())
                .putInt("nightW", watts())
                .putInt("hotT", t())
                .putInt("hotMA", ma())
                .apply()
            msg("已保存")
        }
        flag("充电时悬浮显示功率", { prefs.getBoolean("overlay", false) }) { on ->
            if (on && !Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + packageName),
                    )
                )
                msg("授权后再开启悬浮窗")
            } else {
                prefs.edit().putBoolean("overlay", on).apply()
                if (prefs.getBoolean("automation", false)) startEngine("rules")
                render()
            }
        }
        live(13) { prefs.getString("rule_status", "规则服务已关闭") ?: "" }
    }
}

class RuleService : Service() {
    private val p by lazy { getSharedPreferences("board", MODE_PRIVATE) }
    private val h = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var busy = false
    private var previousPlug: Boolean? = null
    private var bubble: TextView? = null
    private var started = 0L
    private var phase = 0
    private var phaseStart = 0L
    private val frames = JSONArray()
    private var wake: PowerManager.WakeLock? = null
    private var closed = false
    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (!busy) {
                    h.removeCallbacks(step)
                    h.post(step)
                }
            }
        }

    private fun notification(s: String): Notification {
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, BoardActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val stop =
            PendingIntent.getService(
                this,
                2,
                Intent(this, RuleService::class.java).setAction("quit"),
                PendingIntent.FLAG_IMMUTABLE,
            )
        return Notification.Builder(this, "charge-status")
            .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
            .setContentTitle("充电投票板")
            .setContentText(s)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel("charge-status", "充电与对照采样", NotificationManager.IMPORTANCE_LOW)
            )
        registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            },
        )
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        startForeground(9, notification("等待充电样本"))
        when (i?.action) {
            "compare" -> {
                started = SystemClock.elapsedRealtime()
                phase = 0
                phaseStart = 0
                while (frames.length() > 0) frames.remove(0)
                wake?.let { if (it.isHeld) it.release() }
                wake =
                    getSystemService(PowerManager::class.java)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ChargeBoard:comparison")
                        .apply { acquire(180000) }
                p.edit()
                    .putBoolean("comparing", true)
                    .putString("compare_status", "保持亮屏 20 秒")
                    .apply()
            }
            "cancel" -> endTest("已停止")
            "quit" -> {
                p.edit().putBoolean("automation", false).apply()
                endTest("已停止")
            }
        }
        if (!running()) {
            stopSelf()
            return START_NOT_STICKY
        }
        h.removeCallbacks(step)
        h.post(step)
        return START_NOT_STICKY
    }

    private fun running() = started > 0 || p.getBoolean("automation", false)

    private fun endTest(message: String) {
        if (started > 0) {
            val a = frames.objects().filter { it.getBoolean("lit") }
            val b = frames.objects().filter { !it.getBoolean("lit") }
            fun avg(rows: List<JSONObject>) =
                watts(rows.map { it.optDouble("net") }.filter { it.isFinite() }.average())
            val summary =
                message +
                    " · 亮屏 " +
                    avg(a) +
                    "（" +
                    a.size +
                    " 帧） / 息屏 " +
                    avg(b) +
                    "（" +
                    b.size +
                    " 帧）"
            p.edit()
                .putString("comparison", obj("summary" to summary, "frames" to frames).toString())
                .putString("compare_status", summary)
                .apply()
        }
        started = 0
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        p.edit().putBoolean("comparing", false).apply()
    }

    private val step =
        object : Runnable {
            override fun run() {
                if (closed || busy || !running()) return
                val lit = getSystemService(PowerManager::class.java).isInteractive
                val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
                val edge = previousPlug == false && plugged
                previousPlug = plugged
                if (!plugged && started > 0) endTest("断开供电")
                if (!running()) {
                    stopSelf()
                    return
                }
                busy = true
                worker.execute {
                    val result = runCatching {
                        val s =
                            if (plugged || p.getString("leases", "{}") != "{}") monitorFrame()
                            else JSONObject()
                        if (
                            p.getBoolean("automation", false) || p.getString("leases", "{}") != "{}"
                        )
                            rules(s, plugged, edge)
                        s
                    }
                    h.post {
                        busy = false
                        if (!closed) {
                            val now = SystemClock.elapsedRealtime()
                            val s = result.getOrNull()
                            val power = if (plugged && s != null) watts(net(s)) else "未充电"
                            val status = result.exceptionOrNull()?.message ?: power
                            if (started > 0 && s != null) {
                                if (
                                    getSystemService(PowerManager::class.java).isInteractive ==
                                        lit && ((phase == 0 && lit) || (phase == 1 && !lit))
                                ) {
                                    if (phaseStart == 0L) phaseStart = now
                                    val w = net(s)
                                    val u = bus(s)
                                    if (w.isFinite())
                                        frames.put(
                                            obj(
                                                "lit" to lit,
                                                "time" to System.currentTimeMillis(),
                                                "net" to w,
                                                "usb" to u.takeIf { it.isFinite() },
                                                "soc" to s.child("battery").opt("capacity"),
                                                "shell_mC" to s.opt("shell_mC"),
                                                "protocol" to
                                                    s.child("control").opt("protocol_type"),
                                            )
                                        )
                                    if (
                                        now - phaseStart >= 20000 &&
                                            frames.objects().count {
                                                it.optBoolean("lit") == lit
                                            } >= 2
                                    ) {
                                        phase++
                                        phaseStart = 0
                                        if (phase >= 2) endTest("对照完成")
                                        else
                                            p.edit()
                                                .putString("compare_status", "亮屏段完成，请息屏 20 秒")
                                                .apply()
                                    }
                                } else phaseStart = 0
                            }
                            if (started > 0 && now - started >= 165000) endTest("对照超时")
                            p.edit().putString("rule_status", status).apply()
                            getSystemService(NotificationManager::class.java)
                                .notify(
                                    9,
                                    notification(
                                        if (started > 0) p.getString("compare_status", "采样中")!!
                                        else status
                                    ),
                                )
                            overlay(
                                if (
                                    plugged &&
                                        p.getBoolean("overlay", false) &&
                                        p.getBoolean("automation", false)
                                )
                                    power
                                else null
                            )
                            if (running()) {
                                if (plugged || started > 0)
                                    h.postDelayed(this, if (started > 0) 2000 else 15000)
                            } else stopSelf()
                        }
                    }
                }
            }
        }

    // Each rule owns only its own observed transition. Stop/recovery checks ownership.
    private fun lease(id: String, current: String?, want: String?, apply: (String) -> Unit) {
        if (current == null) return
        val all = JSONObject(p.getString("leases", "{}")!!)
        val old = all.optJSONObject(id)
        if (
            old != null && old.getString("target") != current && current != old.getString("initial")
        )
            return
        if (want == null) {
            if (old != null) {
                if (current == old.getString("target")) apply(old.getString("initial"))
                all.remove(id)
                p.edit().putString("leases", all.toString()).commit()
            }
            return
        }
        if (want == current) return
        all.put(id, obj("initial" to (old?.optString("initial") ?: current), "target" to want))
        p.edit().putString("leases", all.toString()).commit()
        apply(want)
    }

    private fun rules(s: JSONObject, plug: Boolean, edge: Boolean) {
        if (edge && p.getBoolean("plugRelease", false)) Gateway.call("release_all")
        val enabled = p.getBoolean("automation", false) && plug
        val control = s.child("control")
        val pct = s.child("battery").optInt("capacity", -1)
        val saved = JSONObject(p.getString("leases", "{}")!!)
        val stop =
            enabled &&
                p.getBoolean("socRule", false) &&
                pct >= 0 &&
                (pct >= p.getInt("upper", 90) || saved.has("soc") && pct > p.getInt("lower", 80))
        lease(
            "soc",
            control.optString("mmi_charging_enable").takeIf { it == "1" || it == "0" },
            if (stop) "0" else null,
        ) {
            Gateway.call("write_raw", node(BASE + "battery/mmi_charging_enable", it))
        }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val a = p.getInt("from", 22)
        val b = p.getInt("until", 7)
        val night = if (a < b) hour in a until b else hour >= a || hour < b
        lease(
            "night",
            control
                .optString("slow_chg_en")
                .split(",")
                .takeIf { it.size >= 3 }
                ?.take(3)
                ?.joinToString(","),
            if (enabled && night && p.getBoolean("nightRule", false))
                "100,${p.getInt("nightW",25)},1"
            else null,
        ) { v ->
            Gateway.call(
                "write_raw",
                node(BASE + "battery/slow_chg_en", if (v == "0,0,0") "100,25,0" else v),
            )
        }
        val g = s.child("groups").child("UFCS_CURR")
        val active = g.optInt("force_active", -1)
        val current =
            if (active == 1) g.optString("force_val") else if (active == 0) "off" else null
        lease(
            "temp",
            current,
            if (
                enabled &&
                    p.getBoolean("hotRule", false) &&
                    s.optLong("shell_mC", 0) >= 1000 * p.getInt("hotT", 40)
            )
                p.getInt("hotMA", 1500).toString()
            else null,
        ) { v ->
            Gateway.call(if (v == "off") "release" else "force", group("force", "UFCS_CURR", v))
        }
    }

    private fun overlay(value: String?) {
        val wm = getSystemService(WindowManager::class.java)
        if (value == null || !Settings.canDrawOverlays(this)) {
            bubble?.let { runCatching { wm.removeView(it) } }
            bubble = null
            return
        }
        if (bubble == null) {
            val v =
                TextView(this).apply {
                    setPadding(16, 7, 16, 7)
                    setTextColor(-1)
                    background =
                        android.graphics.drawable.GradientDrawable().apply {
                            setColor(0xd9243531.toInt())
                            cornerRadius = 32f
                        }
                }
            val params =
                WindowManager.LayoutParams(
                    -2,
                    -2,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT,
                )
            params.gravity = Gravity.TOP or Gravity.END
            params.y = 72
            runCatching {
                wm.addView(v, params)
                bubble = v
            }
        }
        bubble?.text = value
    }

    override fun onDestroy() {
        closed = true
        h.removeCallbacksAndMessages(null)
        unregisterReceiver(receiver)
        endTest("采样结束")
        overlay(null)
        p.edit().putBoolean("automation", false).apply()
        worker.execute {
            if (p.getString("leases", "{}") != "{}")
                runCatching { rules(monitorFrame(), false, false) }
                    .onFailure { p.edit().putString("rule_status", "恢复失败：" + it.message).apply() }
        }
        worker.shutdown()
        super.onDestroy()
    }

    override fun onBind(i: Intent?) = null
}
