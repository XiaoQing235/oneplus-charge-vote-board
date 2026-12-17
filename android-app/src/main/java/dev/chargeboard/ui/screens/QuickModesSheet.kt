package dev.chargeboard.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.system.quickModes
import dev.chargeboard.ui.components.ActionTone
import dev.chargeboard.ui.components.BoardButton
import dev.chargeboard.ui.components.BoardSheet

@Composable
fun QuickModesSheet(vm: BoardViewModel, openedAt: Long, close: () -> Unit) {
    val cap by vm.capabilities.collectAsState()
    val snap by vm.snapshot.collectAsState()
    val status by vm.statusLine.collectAsState()
    val modes = remember(snap, openedAt) {
        if (snap.timestampMs >= openedAt) quickModes(snap) else emptyList()
    }
    BoardSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("充电模式", style = MaterialTheme.typography.titleLarge)
            if (cap.gatewayVersion.isNotBlank() && !cap.matched) {
                Text("此固件仅支持只读观察，请在设置中查看设备兼容性。")
            } else if (modes.isEmpty()) {
                Text(if (snap.timestampMs < openedAt) "等待读取设备配置 · $status" else "未读到可切换的配置，请先在控制页设置。")
                BoardButton(tone = ActionTone.Quiet, onClick = { vm.sampleNow(forceFull = true) }) { Text("重新读取") }
            } else {
                Text("沿用设备当前参数。切换前会显示具体变更。")
                modes.forEach { mode ->
                    ToggleRow(title = mode.title, subtitle = if (mode.active) "已开启" else "已关闭",
                        checked = mode.active, onCheckedChange = { on ->
                            close()
                            vm.sendBatch((if (on) "开启" else "关闭") + mode.title, mode.operations, dangerous = true)
                        })
                }
            }
        }
    }
}
