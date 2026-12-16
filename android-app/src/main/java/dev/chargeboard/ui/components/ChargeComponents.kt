package dev.chargeboard.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chargeboard.PendingWriteConfirmation
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.gateway.VotableInfo
import dev.chargeboard.ui.theme.LocalSemanticColors
import dev.chargeboard.ui.theme.MonoStyle
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Slider
import kotlin.math.roundToInt

@Composable
fun TonalCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    trailing: @Composable (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 24.dp,
        colors = CardDefaults.defaultColors(color = containerColor),
        insideMargin = PaddingValues(16.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (icon != null) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    trailing?.invoke()
                }
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            content()
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (dotColor != null) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
fun MetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    subvalue: String? = null,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = valueColor,
            )
            if (!subvalue.isNullOrBlank()) {
                Text(
                    text = subvalue,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun CompactSliderControl(
    label: String,
    value: Int,
    range: IntRange,
    modifier: Modifier = Modifier,
    step: Int = 1,
    unit: String = "",
    onValueChange: (Int) -> Unit,
) {
    val safeVal = value.coerceIn(range.first, range.last)
    Column(modifier = modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(
                    onClick = { onValueChange((safeVal - step).coerceIn(range.first, range.last)) },
                    modifier = Modifier.size(36.dp),
                    enabled = safeVal > range.first,
                ) {
                    Icon(Icons.Rounded.Remove, contentDescription = "减小", modifier = Modifier.size(16.dp))
                }
                Text(
                    text = if (unit.isBlank()) "$safeVal" else "$safeVal $unit",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                IconButton(
                    onClick = { onValueChange((safeVal + step).coerceIn(range.first, range.last)) },
                    modifier = Modifier.size(36.dp),
                    enabled = safeVal < range.last,
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "增大", modifier = Modifier.size(16.dp))
                }
            }
        }
        Slider(
            value = safeVal.toFloat(),
            onValueChange = { raw ->
                val snapped = if (step > 1) {
                    ((raw - range.first) / step).roundToInt() * step + range.first
                } else raw.roundToInt()
                onValueChange(snapped.coerceIn(range.first, range.last))
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            modifier = Modifier.fillMaxWidth().height(34.dp),
        )
    }
}

@Composable
fun ConfirmWriteDialog(
    pending: PendingWriteConfirmation?,
    onDismiss: () -> Unit,
) {
    if (pending == null) return
    val semantic = LocalSemanticColors.current
    BoardDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = if (pending.warning != null) semantic.danger else MaterialTheme.colorScheme.primary,
            )
        },
        title = pending.title,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!pending.warning.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = semantic.dangerContainer,
                        contentColor = semantic.onDangerContainer,
                    ) {
                        Text(
                            text = pending.warning,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = pending.detail,
                        style = MonoStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        },
        confirmButton = {
            BoardButton(
                tone = ActionTone.Primary,
                onClick = {
                    val fn = pending.onConfirm
                    onDismiss()
                    fn()
                },
            ) { Text("确认下发") }
        },
        dismissButton = {
            BoardButton(tone = ActionTone.Quiet, onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
fun VotableDetailSheet(
    info: VotableInfo,
    onDismiss: () -> Unit,
    onForce: (String) -> Unit,
    onRelease: () -> Unit,
    onVote: ((String) -> Unit)? = null,
    onPin: () -> Unit,
) {
    val meta = HardwareRepo.votableMetas[info.name]
    val minVal = meta?.min ?: 0
    val maxVal = meta?.max ?: 10000
    val step = meta?.step ?: 50
    val startVal = info.forceVal?.takeIf { info.forceActive } ?: info.effectiveValue ?: minVal
    var textValue by remember(info.name) { mutableStateOf(startVal.toString()) }
    var sliderVal by remember(info.name) { mutableStateOf(startVal.coerceIn(minVal, maxVal)) }
    val semantic = LocalSemanticColors.current

    BoardSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(info.name, style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = meta?.let { "${it.label} · ${it.note}" } ?: "内核充电投票组",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (info.forceActive) {
                    StatusPill("外部强制 ${info.forceVal ?: ""}", semantic.dangerContainer, semantic.onDangerContainer)
                } else {
                    StatusPill("原厂仲裁", semantic.okContainer, semantic.onOkContainer)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                MetricTile(
                    label = "当前生效客户端",
                    value = info.effectiveClient ?: "—",
                    subvalue = info.effectiveType,
                    modifier = Modifier.weight(1.3f),
                )
                MetricTile(
                    label = "生效值",
                    value = "${info.effectiveValue ?: "—"} ${meta?.unit.orEmpty()}".trim(),
                    subvalue = if (info.forceActive) "强制中" else "动态仲裁",
                    modifier = Modifier.weight(1f),
                )
            }

            CompactSliderControl(
                label = "目标强制值 (${minVal}..${maxVal})",
                value = sliderVal,
                range = minVal..maxVal,
                step = step,
                unit = meta?.unit.orEmpty(),
                onValueChange = {
                    sliderVal = it
                    textValue = it.toString()
                },
            )

            BoardField(
                value = textValue,
                onValueChange = { input ->
                    textValue = input
                    input.toIntOrNull()?.let { sliderVal = it.coerceIn(minVal, maxVal) }
                },
                label = "精确数值（可超越参考区间）",
                suffix = meta?.unit?.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                BoardButton(
                    tone = ActionTone.Primary,
                    onClick = {
                        onForce(textValue.trim().ifBlank { sliderVal.toString() })
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("下发强制") }
                BoardButton(
                    onClick = {
                        onRelease()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("交还原厂") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                BoardButton(
                    onClick = {
                        onPin()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.PushPin, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("固定到概览")
                }
                if (info.canVote && onVote != null) {
                    BoardButton(
                        onClick = {
                            onVote(textValue.trim().ifBlank { "1" })
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("提交普通票") }
                }
            }

            if (!info.status.isNullOrBlank()) {
                HorizontalDivider()
                Text("全部投票来源 (status)", style = MaterialTheme.typography.titleSmall)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = info.status,
                        style = MonoStyle,
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun TextViewerSheet(
    title: String,
    content: String,
    onDismiss: () -> Unit,
    onExport: ((String) -> Unit)? = null,
    extraActionLabel: String? = null,
    onExtraAction: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(content, query) {
        if (query.isBlank()) content
        else content.lines().filter { it.contains(query, ignoreCase = true) }.joinToString("\n")
            .ifBlank { "(没有匹配 \"$query\" 的行)" }
    }

    BoardSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = { clipboard.setText(AnnotatedString(filtered)) }) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "复制")
                }
                if (onExport != null) {
                    BoardButton(tone = ActionTone.Quiet, onClick = { onExport(filtered) }) { Text("导出") }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }
            BoardField(
                value = query,
                onValueChange = { query = it },
                placeholder = "按关键词筛选内容…",
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (extraActionLabel != null && onExtraAction != null) {
                BoardButton(onClick = onExtraAction, modifier = Modifier.fillMaxWidth()) {
                    Text(extraActionLabel)
                }
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 460.dp),
            ) {
                Box(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    Text(text = filtered, style = MonoStyle)
                }
            }
        }
    }
}
