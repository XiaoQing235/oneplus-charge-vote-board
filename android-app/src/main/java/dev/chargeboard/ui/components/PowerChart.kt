package dev.chargeboard.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import dev.chargeboard.gateway.PowerSample
import dev.chargeboard.ui.theme.LocalSemanticColors
import io.github.suqi8.coui.kmp.basic.Chip
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PowerTrendChart(
    samples: List<PowerSample>,
    modifier: Modifier = Modifier,
) {
    val semantic = LocalSemanticColors.current
    val primary = MaterialTheme.colorScheme.primary
    val usbColor = semantic.usb
    val tempColor = semantic.temp
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val cursorColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)

    var showTemp by rememberSaveable { mutableStateOf(true) }
    var selectedTime by rememberSaveable { mutableStateOf<Long?>(null) }
    val latest by rememberUpdatedState(samples)
    val selectedIdx = selectedTime?.let { time -> samples.indexOfFirst { it.timeMs == time }.takeIf { it >= 0 } }

    val finiteNet = remember(samples) { samples.map { it.netW }.filter { it.isFinite() } }
    val peakW = finiteNet.maxOrNull()
    val avgW = if (finiteNet.isNotEmpty()) finiteNet.average() else null
    val activeSample = selectedIdx?.let { samples.getOrNull(it) }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LegendDot("净功率", primary, Modifier.align(Alignment.CenterVertically))
            if (samples.any { it.usbW.isFinite() }) LegendDot("USB", usbColor, Modifier.align(Alignment.CenterVertically))
            Chip(
                selected = showTemp,
                onClick = { showTemp = !showTemp },
                label = "壳温", icon = { Box(Modifier.size(8.dp).background(tempColor, CircleShape)) },
            )
        }

        if (activeSample != null) {
            val timeStr = remember(activeSample.timeMs) {
                SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(activeSample.timeMs))
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = "$timeStr  ·  净 ${fmtW(activeSample.netW)}" +
                        (activeSample.protocol?.let { "  ·  $it" } ?: "  ·  USB ${fmtW(activeSample.usbW)}") +
                        (activeSample.batteryTempC?.let { "  ·  电池 %.1f℃".format(it) }.orEmpty()) +
                        (activeSample.coolDown?.let { "  ·  CoolDown $it" }.orEmpty()) +
                        (activeSample.shellTempC?.let { "  ·  壳温 %.1f℃".format(it) }.orEmpty()) +
                        (activeSample.soc?.let { "  ·  $it%" }.orEmpty()),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        } else if (peakW != null && avgW != null) {
            Text(
                text = "峰值 ${fmtW(peakW)}   ·   均值 ${fmtW(avgW)}   ·   ${samples.size} 次采样",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (samples.size < 2) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(155.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (samples.firstOrNull()?.protocol != null) "此段仅一条采样" else "正在累积实时功率曲线…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            val allPower = samples.flatMap { listOf(it.netW, it.usbW) }.filter { it.isFinite() }
            val hiW = max(5.0, ceil((allPower.maxOrNull() ?: 10.0) / 10.0) * 10.0)
            val loW = min(0.0, floor((allPower.minOrNull() ?: 0.0) / 5.0) * 5.0)
            val temps = samples.mapNotNull { it.shellTempC }
            val hiT = max(45.0, ceil((temps.maxOrNull() ?: 40.0) / 5.0) * 5.0)
            val loT = min(20.0, floor((temps.minOrNull() ?: 25.0) / 5.0) * 5.0)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                ChartScale(hiW, hiT.takeIf { showTemp && temps.isNotEmpty() })
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(145.dp)
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val time = sampleTime(latest, offset.x, size.width)
                                selectedTime = if (selectedTime == time) null else time
                            }
                        }
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures { change, _ ->
                                selectedTime = sampleTime(latest, change.position.x, size.width)
                            }
                        },
                ) {
                    val w = size.width
                    val h = size.height
                    val left = 0f
                    val right = w
                    val top = 8.dp.toPx()
                    val bottom = h - 8.dp.toPx()
                    val plotW = (right - left).coerceAtLeast(1f)
                    val plotH = (bottom - top).coerceAtLeast(1f)

                    fun xFor(i: Int): Float = left + plotW * i / (samples.size - 1).coerceAtLeast(1)
                    fun yPower(v: Double): Float = (bottom - plotH * ((v - loW) / (hiW - loW))).toFloat()
                    fun yTemp(v: Double): Float = (bottom - plotH * ((v - loT) / (hiT - loT))).toFloat()

                    // Subtle dashed horizontal grid lines
                    val dashGrid = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                    for (stepIdx in 0..3) {
                        val y = top + plotH * stepIdx / 3f
                        drawLine(gridColor, Offset(left, y), Offset(right, y), strokeWidth = 1.dp.toPx(), pathEffect = dashGrid)
                    }

                    // Net power area gradient fill
                    val areaPath = Path()
                    val netPath = Path()
                    var started = false
                    var lastX = left
                    samples.forEachIndexed { idx, s ->
                        if (s.netW.isFinite()) {
                            val px = xFor(idx)
                            val py = yPower(s.netW)
                            if (!started) {
                                netPath.moveTo(px, py)
                                areaPath.moveTo(px, bottom)
                                areaPath.lineTo(px, py)
                                started = true
                            } else {
                                netPath.lineTo(px, py)
                                areaPath.lineTo(px, py)
                            }
                            lastX = px
                        }
                    }
                    if (started) {
                        areaPath.lineTo(lastX, bottom)
                        areaPath.close()
                        drawPath(
                            path = areaPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(primary.copy(alpha = 0.28f), primary.copy(alpha = 0.02f)),
                                startY = top,
                                endY = bottom,
                            ),
                        )
                        drawPath(
                            path = netPath,
                            color = primary,
                            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }

                    // USB bus dashed curve
                    val usbPath = Path()
                    var usbStarted = false
                    samples.forEachIndexed { idx, s ->
                        if (s.usbW.isFinite()) {
                            val px = xFor(idx)
                            val py = yPower(s.usbW)
                            if (!usbStarted) {
                                usbPath.moveTo(px, py)
                                usbStarted = true
                            } else usbPath.lineTo(px, py)
                        } else usbStarted = false
                    }
                    if (!usbPath.isEmpty) {
                        drawPath(
                            path = usbPath,
                            color = usbColor,
                            style = Stroke(
                                width = 1.7.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)),
                                cap = StrokeCap.Round,
                            ),
                        )
                    }

                    // Optional shell temperature overlay
                    if (showTemp && temps.size >= 2) {
                        val tempPath = Path()
                        var tStarted = false
                        samples.forEachIndexed { idx, s ->
                            val tc = s.shellTempC ?: return@forEachIndexed
                            val px = xFor(idx)
                            val py = yTemp(tc)
                            if (!tStarted) {
                                tempPath.moveTo(px, py)
                                tStarted = true
                            } else tempPath.lineTo(px, py)
                        }
                        if (tStarted) {
                            drawPath(
                                path = tempPath,
                                color = tempColor.copy(alpha = 0.85f),
                                style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                    }

                    // Selected vertical cursor & dot
                    selectedIdx?.takeIf { it in samples.indices }?.let { idx ->
                        val px = xFor(idx)
                        drawLine(cursorColor, Offset(px, top), Offset(px, bottom), strokeWidth = 1.2.dp.toPx())
                        val s = samples[idx]
                        if (s.netW.isFinite()) {
                            drawCircle(primary, radius = 4.5.dp.toPx(), center = Offset(px, yPower(s.netW)))
                        }
                    }
                }
                ChartScale(loW, loT.takeIf { showTemp && temps.isNotEmpty() })
            }
        }
    }
}

private fun sampleTime(samples: List<PowerSample>, x: Float, width: Int): Long? {
    if (samples.isEmpty()) return null
    val index = (x / width.coerceAtLeast(1) * samples.lastIndex).roundToInt().coerceIn(samples.indices)
    return samples[index].timeMs
}

@Composable
private fun ChartScale(watts: Double, temp: Double?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("${watts.toInt()} W", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (temp != null) Text("${temp.toInt()}℃", style = MaterialTheme.typography.labelSmall, color = LocalSemanticColors.current.temp)
    }
}

@Composable
private fun LegendDot(label: String, color: Color, modifier: Modifier = Modifier) {
    Row(modifier = modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun fmtW(v: Double): String = if (v.isFinite()) "%.2f W".format(v) else "—"
