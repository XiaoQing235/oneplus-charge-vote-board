package dev.chargeboard.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.text.format.DateFormat
import android.widget.RemoteViews
import dev.chargeboard.BoardActivity
import dev.chargeboard.R
import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.rules.RuleService
import java.util.Date

const val WIDGET_LIVE = "widget_live"

internal data class BatteryReading(
    val plugged: Boolean,
    val charging: Boolean,
    val full: Boolean,
    val level: Int?,
    val temperature: Int?,
    val chargeUah: Int?,
    val watts: Double?,
    val remainingMs: Long?,
    val millivolts: Int? = null,
    val microamps: Int? = null,
) {
    companion object {
        fun read(context: Context, intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))): BatteryReading? {
            if (intent == null) return null
            val manager = context.getSystemService(BatteryManager::class.java)
            fun property(id: Int) = manager.getIntProperty(id).takeUnless { it == Int.MIN_VALUE }
            fun extra(id: String) = intent.getIntExtra(id, Int.MIN_VALUE).takeUnless { it == Int.MIN_VALUE }
            val status = extra(BatteryManager.EXTRA_STATUS)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING
            val scale = extra(BatteryManager.EXTRA_SCALE)?.takeIf { it > 0 } ?: 100
            val level = extra(BatteryManager.EXTRA_LEVEL)?.takeIf { it in 0..scale }?.let { it * 100 / scale }
            val voltage = extra(BatteryManager.EXTRA_VOLTAGE)?.takeIf { it > 0 }
            val current = property(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            return BatteryReading(
                plugged = (extra(BatteryManager.EXTRA_PLUGGED) ?: 0) != 0,
                charging = charging, full = status == BatteryManager.BATTERY_STATUS_FULL,
                millivolts = voltage, microamps = current,
                level = level, temperature = extra(BatteryManager.EXTRA_TEMPERATURE),
                chargeUah = property(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0 },
                watts = if (voltage != null && current != null) voltage.toDouble() * current / 1e9 else null,
                remainingMs = if (charging) manager.computeChargeTimeRemaining().takeIf { it > 0 } else null,
            )
        }
    }
}

internal fun timeToFull(battery: BatteryReading?, estimateMs: Long? = null): String {
    if (battery == null) return "等待读数"
    if (!battery.plugged) return "未连接电源"
    if (battery.full) return "已充满"
    if (!battery.charging) return "暂未充电"
    val ms = battery.remainingMs ?: estimateMs?.takeIf { it > 0 } ?: return "剩余时间待估算"
    val minutes = (ms + 59_999) / 60_000
    val label = if (minutes < 60) "$minutes 分钟" else "${minutes / 60} 小时" +
        if (minutes % 60 > 0) " ${minutes % 60} 分" else ""
    return "约 ${label}充满"
}

internal class RateEstimate {
    private var startLevel = -1
    private var start = 0L
    private var previous = 0L

    fun sample(battery: BatteryReading?, now: Long): Long? {
        val level = battery?.level
        if (level == null || !battery.plugged || !battery.charging || level >= 100) {
            startLevel = -1
            return null
        }
        if (startLevel == -1 || now - previous !in 0..90_000 || level < startLevel) {
            startLevel = level
            start = now
        }
        previous = now
        val gained = level - startLevel
        if (gained < 2 || now - start < 60_000) return null
        return (now - start) * (100 - level) / gained
    }
}

class ChargeWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        update(context, force = true)
    }

    override fun onDisabled(context: Context) {
        val prefs = context.getSharedPreferences("board", Context.MODE_PRIVATE)
        if (!prefs.getBoolean(WIDGET_LIVE, false)) return
        prefs.edit().putBoolean(WIDGET_LIVE, false).apply()
        if (!RuleService.monitoringEnabled(prefs)) context.stopService(Intent(context, RuleService::class.java))
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == REFRESH) update(context, force = true)
        else super.onReceive(context, intent)
    }

    companion object {
        fun installed(context: Context) = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, ChargeWidget::class.java)).isNotEmpty()

        private const val REFRESH = "dev.chargeboard.REFRESH_WIDGET"
        private var previous = -20_000L
        private var last: TelemetrySnapshot? = null
        private val rate = RateEstimate()

        @Synchronized
        fun update(context: Context, sample: TelemetrySnapshot? = null, force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            val edge = sample != null && (sample.usbOnline != last?.usbOnline || sample.batteryStatus != last?.batteryStatus)
            if (sample != null) last = sample
            if (!force && !edge && now - previous < 15_000) return
            previous = now
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, ChargeWidget::class.java))
            if (ids.isEmpty()) return
            val battery = BatteryReading.read(context)
            val snap = last?.takeIf {
                System.currentTimeMillis() - it.timestampMs in 0..30_000 &&
                    it.usbOnline == battery?.plugged && it.timestampMs > 0
            }
            val watts = snap?.netWatts?.takeIf { it.isFinite() } ?: battery?.watts
            val temp = snap?.batteryTempC ?: battery?.temperature?.div(10.0)
            val protocol = when {
                battery?.plugged != true -> "电池净功率"
                snap != null -> snap.activeProtocolLabel
                else -> "协议待读取"
            }
            val views = RemoteViews(context.packageName, R.layout.charge_widget).apply {
                setTextViewText(R.id.widget_protocol, protocol)
                setTextViewText(R.id.widget_time, DateFormat.getTimeFormat(context).format(Date()))
                setTextViewText(R.id.widget_level, (battery?.level ?: snap?.capacity)?.let { "$it%" } ?: "—%")
                setTextViewText(R.id.widget_power, watts?.let { "%.1f W".format(it) } ?: "— W")
                val detail = temp?.let { "%.1f℃".format(it) } ?: "—℃"
                setTextViewText(R.id.widget_detail, "$detail  ·  " + timeToFull(battery, rate.sample(battery, now)))
                setOnClickPendingIntent(R.id.widget_panel, PendingIntent.getActivity(context, 20,
                    Intent(context, BoardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
                setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(context, 21,
                    Intent(context, ChargeWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_IMMUTABLE))
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
