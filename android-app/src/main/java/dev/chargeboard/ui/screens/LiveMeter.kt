package dev.chargeboard.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.system.BatteryReading
import dev.chargeboard.system.timeToFull
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
private fun systemBattery(): BatteryReading? {
    val context = LocalContext.current
    var reading by remember { mutableStateOf<BatteryReading?>(null) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                reading = BatteryReading.read(context, intent)
            }
        }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        onDispose { context.unregisterReceiver(receiver) }
    }
    return reading
}

@Composable
internal fun LiveMeter(snap: TelemetrySnapshot, connected: Boolean, paused: Boolean) {
    val battery = systemBattery()
    val sample = snap.takeIf { connected && it.timestampMs > 0 }
    val level = (sample?.capacity ?: battery?.level)?.coerceIn(0, 100)
    val power = sample?.netWatts?.takeIf { it.isFinite() } ?: battery?.watts
    val temperature = sample?.batteryTempC ?: battery?.temperature?.div(10.0)
    val palette = COUITheme.colorScheme
    val ink = palette.labelPrimary
    val subtle = palette.labelPrimaryVariant
    val accent = palette.primary
    val status = when {
        paused && sample != null -> "暂停于 " + wallTime(sample.timestampMs)
        sample == null -> "系统电池读数"
        sample.batteryStatus.equals("full", true) -> "已充满"
        sample.usbOnline -> sample.activeProtocolLabel
        sample.batteryStatus.equals("discharging", true) -> "放电中"
        else -> "未连接电源"
    }
    Card(Modifier.fillMaxWidth(), cornerRadius = 28.dp, insideMargin = PaddingValues(0.dp)) {
        Column(
            Modifier.background(Brush.linearGradient(listOf(accent.copy(alpha = .13f), Color.Transparent)))
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compact = maxWidth < 292.dp * LocalDensity.current.fontScale
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("电池净功率", color = subtle, style = MaterialTheme.typography.bodyMedium)
                        Text(power?.let { "%.2f W".format(it) } ?: "— W",
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = if (compact) 25.sp else 34.sp, lineHeight = if (compact) 32.sp else 40.sp,
                                fontWeight = FontWeight.SemiBold), color = ink)
                        Text(status, style = MaterialTheme.typography.labelLarge, color = subtle)
                        if (!paused && battery?.plugged == true && !battery.full) {
                            Text(timeToFull(battery), style = MaterialTheme.typography.bodySmall, color = subtle)
                        }
                    }
                    val progress by animateFloatAsState((level ?: 0) / 100f, tween(450), label = "battery-level")
                    Box(Modifier.size(if (compact) 85.dp else 106.dp), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.fillMaxSize().padding(5.dp).semantics {
                            if (level != null) progressBarRangeInfo = ProgressBarRangeInfo(level / 100f, 0f..1f)
                        }) {
                            val stroke = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round)
                            drawCircle(accent.copy(alpha = .14f), style = stroke)
                            if (progress > 0f) drawArc(
                                Brush.linearGradient(listOf(accent, accent.copy(alpha = .68f)), Offset.Zero,
                                    Offset(size.width, size.height)),
                                -90f, 360f * progress, useCenter = false, style = stroke)
                        }
                        Text(level?.let { "$it%" } ?: "—", color = ink, fontWeight = FontWeight.SemiBold,
                            fontSize = if (compact) 18.sp else 23.sp)
                    }
                }
            }
            val values = listOf(
                "电池温度" to temperature?.let { "%.1f℃".format(it) },
                "机身温度" to sample?.shellTempC?.let { "%.1f℃".format(it) },
                "USB 输入" to sample?.usbWatts?.takeIf { it.isFinite() }?.let { "%.1f W".format(it) },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                values.forEach { (label, value) ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(label, color = subtle, style = MaterialTheme.typography.bodySmall)
                        Text(value ?: "—", color = ink, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}
