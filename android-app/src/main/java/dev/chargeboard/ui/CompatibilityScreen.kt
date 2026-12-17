package dev.chargeboard.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.gateway.family
import dev.chargeboard.gateway.interfaceLabels
import dev.chargeboard.gateway.report
import dev.chargeboard.ui.components.BoardButton
import dev.chargeboard.ui.components.TonalCard
import dev.chargeboard.ui.screens.Reading
import io.github.suqi8.coui.kmp.basic.SegmentButton
import org.json.JSONObject

@Composable
internal fun CompatibilityScreen(vm: BoardViewModel, export: (String, String) -> Unit, blocked: String? = null) {
    val cap by vm.capabilities.collectAsState()
    val ready = cap.gatewayVersion.isNotBlank()
    val branches = listOf("未指定", "ColorOS", "OxygenOS")
    var branch by rememberSaveable(cap.firmware) { mutableIntStateOf(0) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TonalCard(title = when {
                !ready -> "等待读取设备"
                cap.matched -> "固件已匹配"
                else -> "只读观察"
            }) {
                if (blocked != null) Text("「$blocked」依赖已验证的固件，本机暂不可用。")
                if (!ready) Text("请确认充电投票板已获得 Root 授权。")
                else {
                    Reading("机型", cap.model.ifBlank { "未知" })
                    Reading("固件", cap.firmware.ifBlank { "未知" })
                    Reading("系统", cap.family)
                    if (!cap.matched) Text("使用系统电池读数。未验证厂商单位和协议，暂停自动化和控制写入。旧版开机组件请在升级系统前卸载并重启。")
                }
                BoardButton(onClick = vm::connectAndRefresh) { Text("重新检测") }
            }
        }
        if (ready) {
            item {
                TonalCard(title = "适配报告", subtitle = "仅含机型、固件、系统分支、网关版本、接口可读性和已知投票组。文件保存在你选择的位置。") {
                    Text("可补充系统分支，仅用于报告，不能解锁控制。", style = MaterialTheme.typography.bodySmall)
                    SegmentButton(branches, branch, { branch = it }, Modifier.fillMaxWidth())
                    BoardButton(onClick = {
                        val report = JSONObject(cap.report())
                        if (branch != 0) report.put("reportedOS", branches[branch])
                        export(report.toString(2), "charge-compatibility.json")
                    }) { Text("导出兼容性报告") }
                }
            }
            item {
                TonalCard(title = "充电接口", subtitle = "能读取节点不代表数值含义已确认或支持写入。") {
                    Reading("投票组", "${cap.groups.size} 组")
                    interfaceLabels.forEach { (id, label) ->
                        Reading(label, when (cap.interfaces[id]) {
                            true -> "可读取"
                            false -> "未读到"
                            null -> "未检测"
                        })
                    }
                }
            }
        }
    }
}
