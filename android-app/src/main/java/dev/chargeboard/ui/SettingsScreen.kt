package dev.chargeboard.ui

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.R
import dev.chargeboard.system.ChargeTile
import dev.chargeboard.system.ChargeWidget
import dev.chargeboard.ui.screens.CompletionSwitch
import dev.chargeboard.ui.theme.ThemeMode
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun SettingsScreen(vm: BoardViewModel, onRequestNotif: () -> Unit, compatibility: () -> Unit) {
    val cap by vm.capabilities.collectAsState()
    val mode by vm.themeMode.collectAsState()
    val dynamic by vm.dynamicColor.collectAsState()
    val interval by vm.refreshSec.collectAsState()
    val direct by vm.directMode.collectAsState()
    val status by vm.statusLine.collectAsState()
    val widgetLive by vm.widgetLive.collectAsState()
    val context = LocalContext.current
    val tileLabel = stringResource(R.string.tile_name)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 6.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                ArrowPreference("设备兼容性", summary = when {
                    cap.gatewayVersion.isBlank() -> "网关未连接 · 检查授权"
                    cap.matched -> "已匹配固件 · 查看接口与导出报告"
                    else -> "只读观察 · 查看接口与导出报告"
                }, onClick = compatibility)
            }
        }
        item {
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                Text("外观", style = MaterialTheme.typography.titleMedium)
                SegmentButton(listOf("跟随系统", "浅色", "深色"), mode.ordinal,
                    { vm.setThemeMode(ThemeMode.entries[it]) }, Modifier.fillMaxWidth().padding(top = 12.dp))
                if (Build.VERSION.SDK_INT >= 31) SwitchPreference(dynamic, vm::setDynamicColor, "壁纸取色",
                    summary = "关闭后使用内置绿色主题", insideMargin = PaddingValues(top = 14.dp))
            }
        }
        item {
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                val intervals = listOf(1, 2, 3, 5, 0)
                Text("前台采样间隔", style = MaterialTheme.typography.titleMedium)
                Text(status, style = MaterialTheme.typography.bodySmall, color = COUITheme.colorScheme.labelSecondary)
                SegmentButton(listOf("1 秒", "2 秒", "3 秒", "5 秒", "暂停"),
                    intervals.indexOf(interval).coerceAtLeast(0), { vm.setRefreshSec(intervals[it]) },
                    Modifier.fillMaxWidth().padding(top = 12.dp))
                SwitchPreference(direct, vm::setDirectMode, "直控", enabled = cap.matched,
                    summary = "普通写入立即执行。强控及高风险操作仍需确认。", insideMargin = PaddingValues(top = 16.dp))
            }
        }
        item {
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                ArrowPreference("添加桌面小组件", summary = "查看电池功率、协议和预计充满时间", onClick = {
                    val manager = AppWidgetManager.getInstance(context)
                    if (!manager.isRequestPinAppWidgetSupported ||
                        !manager.requestPinAppWidget(ComponentName(context, ChargeWidget::class.java), null, null))
                        vm.emitMessage("请在桌面长按空白处，从小组件列表添加「充电速览」")
                })
                SwitchPreference(widgetLive, { enabled ->
                    if (enabled && ChargeWidget.installed(context)) onRequestNotif()
                    vm.setWidgetLive(enabled)
                }, "小组件实时更新", summary = "插线时通过前台服务约每 15 秒更新，需 Root 授权。移除最后一个组件后自动关闭。")
                ArrowPreference("添加充电模式磁贴", summary = "从快捷设置切换上限、慢充或旁路", onClick = {
                    if (Build.VERSION.SDK_INT >= 33) {
                        context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                            ComponentName(context, ChargeTile::class.java), tileLabel,
                            Icon.createWithResource(context, R.drawable.ic_stat_charge), context.mainExecutor,
                        ) { result ->
                            vm.emitMessage(when (result) {
                                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "磁贴已添加"
                                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "磁贴已在快捷设置中"
                                else -> "可编辑快捷设置，手动添加「充电模式」"
                            })
                        }
                    } else vm.emitMessage("请编辑快捷设置，添加「充电模式」")
                })
                Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { CompletionSwitch(vm) }
            }
        }
    }
}
