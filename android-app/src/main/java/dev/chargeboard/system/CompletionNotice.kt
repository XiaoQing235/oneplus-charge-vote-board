package dev.chargeboard.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.chargeboard.BoardActivity
import dev.chargeboard.R

const val COMPLETION_ENABLED = "charge_completion"
const val COMPLETION_CHANNEL = "charge-completion"

internal data class ChargeSummary(
    val from: Int?,
    val to: Int?,
    val gainedMah: Int?,
    val maxTemperature: Int?,
    val durationMs: Long,
    val partial: Boolean,
) {
    fun description(): String {
        val minutes = durationMs / 60_000
        val time = when {
            minutes >= 60 -> "${minutes / 60} 小时 ${minutes % 60} 分"
            minutes > 0 -> "$minutes 分钟"
            else -> "${durationMs / 1000} 秒"
        }
        val range = if (from != null && to != null) "$from% → $to%" else null
        val amount = gainedMah?.let { "净充入 $it mAh" }
            ?: if (from != null && to != null && to > from) "增加 ${to - from} 个百分点" else null
        val temp = maxTemperature?.let { "最高 %.1f℃".format(it / 10.0) } ?: "温度未提供"
        return listOfNotNull(range, amount, temp, if (partial) "本段已监测 $time" else "耗时 $time").joinToString(" · ")
    }
}

internal class CompletionTracker {
    private var start: BatteryReading? = null
    private var startMs = 0L
    private var peak: Int? = null
    private var sent = false
    private var atHundred: Long? = null
    private var partial = true

    fun unplug() {
        start = null
        partial = false
    }

    fun record(reading: BatteryReading, now: Long): ChargeSummary? {
        if (!reading.plugged) {
            unplug()
            return null
        }
        if (start == null) {
            start = reading
            startMs = now
            peak = reading.temperature
            sent = reading.full || reading.level == 100
        }
        if (sent) return null
        val first = start ?: return null
        reading.temperature?.let { peak = maxOf(peak ?: it, it) }
        if (reading.level != 100) atHundred = null
        else if (atHundred == null) atHundred = now
        if (!reading.full && (atHundred == null || now - checkNotNull(atHundred) < 60_000L)) return null
        sent = true
        val gain = if (reading.chargeUah != null && first.chargeUah != null) {
            ((reading.chargeUah.toLong() - first.chargeUah) / 1000).takeIf { it > 0 }?.toInt()
        } else null
        return ChargeSummary(first.level, reading.level, gain, peak, now - startMs, partial)
    }
}

internal class CompletionNotice(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val tracker = CompletionTracker()

    fun disconnect() = tracker.unplug()

    fun observe(battery: Intent?) {
        val reading = BatteryReading.read(context, battery) ?: return
        val summary = tracker.record(reading, SystemClock.elapsedRealtime()) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel(COMPLETION_CHANNEL, "充电完成", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 23, Intent(context, BoardActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val text = summary.description()
        val notification = Notification.Builder(context, COMPLETION_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_charge)
            .setContentTitle("充电完成")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(28, notification)
    }
}
