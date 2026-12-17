package dev.chargeboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.ui.BoardPage.*
import dev.chargeboard.ui.theme.LocalSemanticColors
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.InputField
import io.github.suqi8.coui.kmp.basic.cardListPositionOf
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme

private fun BoardPage.glyph() = when (this) {
    Path, Supply -> COUIIcons.Link
    Votes, Groups -> COUIIcons.ListView
    Limit -> COUIIcons.Lock
    Slow -> COUIIcons.Timer
    Protocol -> COUIIcons.Scan
    Force -> COUIIcons.Tune
    Restore -> COUIIcons.Reset
    Rules -> COUIIcons.Tasks
    Pins -> COUIIcons.Pin
    Thermal -> COUIIcons.Layers
    Boot -> COUIIcons.Update
    Resources -> COUIIcons.Folder
    Nodes -> COUIIcons.MindMap
    Logs -> COUIIcons.Notes
    Replay -> COUIIcons.Play
    Vendor -> COUIIcons.Recent
    Trends -> COUIIcons.Months
    Battery -> COUIIcons.Phone
    Curves -> COUIIcons.Edit
    Capture -> COUIIcons.Recording
    else -> COUIIcons.Settings
}

@Composable
private fun Entry(page: BoardPage, open: (BoardPage) -> Unit, index: Int, count: Int) {
    val tint = when (page) {
        Restore, Force, Boot -> LocalSemanticColors.current.warn
        Logs, Pins, Vendor, Thermal, Votes -> LocalSemanticColors.current.accentViolet
        Slow, Curves, Rules, Path, Resources, Battery, Nodes -> LocalSemanticColors.current.usb
        else -> LocalSemanticColors.current.ok
    }
    ArrowPreference(
        title = page.title, summary = page.description, onClick = { open(page) },
        cardListPosition = cardListPositionOf(index, count),
        startAction = {
            Box(Modifier.size(38.dp).background(tint.copy(alpha = .12f), RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center) {
                Icon(page.glyph(), null, tint = tint, modifier = Modifier.size(22.dp))
            }
        },
    )
}

@Composable
internal fun PageGroup(title: String, pages: List<BoardPage>, open: (BoardPage) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, modifier = Modifier.padding(start = 14.dp, top = 4.dp, bottom = 8.dp),
            style = MaterialTheme.typography.titleSmall, color = COUITheme.colorScheme.labelSecondary)
        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            pages.forEachIndexed { index, page -> Entry(page, open, index, pages.size) }
        }
    }
}

@Composable
internal fun SectionScreen(vm: BoardViewModel, page: BoardPage, open: (BoardPage) -> Unit) {
    val bottom = LocalPageBottom.current
    val snap by vm.snapshot.collectAsState()
    val rules by vm.rules.collectAsState()
    val auto by vm.automationEnabled.collectAsState()
    val recording by vm.tracing.collectAsState()
    val sessions by vm.sessions.collectAsState()
    val direct by vm.directMode.collectAsState()
    val cap by vm.capabilities.collectAsState()
    val observing = cap.gatewayVersion.isNotBlank() && !cap.matched
    LazyColumn(Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, bottom),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (page) {
            Controls -> {
                if (observing) item { PageGroup("未验证固件 · 只读观察", listOf(Compatibility), open) }
                else item {
                    val limit = HardwareRepo.parseChgUpLimit(snap.chgUpLimit)
                    val slow = HardwareRepo.parseSlowChg(snap.slowChgEn)
                    SectionSummary(if (direct) "直控已开启" else "写入前确认",
                        listOf(
                            "充电上限" to when (limit?.enabled) { true -> "${limit.limitPct}%"; false -> "关闭"; null -> "—" },
                            "慢充" to when (slow?.enabled) { true -> "${slow.watts} W"; false -> "关闭"; null -> "—" },
                            "强控组" to if (snap.timestampMs == 0L) "—" else snap.forced.size.toString(),
                        ), if (direct) LocalSemanticColors.current.warn else LocalSemanticColors.current.ok)
                }
                item { PageGroup("日常充电", listOf(Limit, Slow, Supply), open) }
                item { PageGroup("高级控制", listOf(Protocol, Force, Restore), open) }
            }
            Tools -> {
                item { PageGroup(if (auto) "自动化已运行 · ${rules.count { it.enabled }} 条规则启用" else "自动化",
                    listOf(Rules, Pins, Capture), open) }
                item { PageGroup("诊断", listOf(Nodes, Groups, Logs), open) }
                item { PageGroup("策略与启动", listOf(Thermal, Boot, Resources), open) }
            }
            Archive -> {
                item {
                    LaunchedEffect(vm) { vm.refreshSessions() }
                    SectionSummary(if (recording) "会话记录已开启" else "本机记录",
                        listOf("会话" to "${sessions.size} 段", "当前电量" to (snap.capacity?.let { "$it%" } ?: "—"),
                            "电池温度" to (snap.batteryTempC?.let { "%.1f℃".format(it) } ?: "—")),
                        LocalSemanticColors.current.usb)
                }
                item { PageGroup("充电记录", listOf(Replay, Vendor, Curves), open) }
                item { PageGroup("电池档案", listOf(Trends, Battery), open) }
            }
            else -> Unit
        }
    }
}

@Composable
private fun SectionSummary(title: String, readings: List<Pair<String, String>>, tint: Color) {
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(18.dp)) {
        Text(title, color = tint, style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            readings.forEach { (label, value) ->
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.bodySmall, color = COUITheme.colorScheme.labelSecondary)
                    Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
internal fun SearchScreen(query: String, change: (String) -> Unit, open: (BoardPage) -> Unit) {
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val matches = remember(query) { BoardPage.destinations.filter { it.matches(query) } }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        InputField(query = query, onQueryChange = change, expanded = true, onExpandedChange = {},
            label = "搜索功能、协议或节点", onSearch = { focus.clearFocus() },
            modifier = Modifier.fillMaxWidth().focusRequester(requester))
        LaunchedEffect(Unit) { if (query.isBlank()) requester.requestFocus() }
        Text(when {
            matches.isEmpty() -> "没有匹配的功能，试试「慢充」或「投票」"
            query.isBlank() -> "全部功能"
            else -> "找到 ${matches.size} 个功能"
        }, Modifier.padding(horizontal = 12.dp, vertical = 14.dp), style = MaterialTheme.typography.bodyMedium,
            color = COUITheme.colorScheme.labelSecondary)
        key(query) {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                itemsIndexed(matches, key = { _, page -> page.name }) { i, page ->
                    Entry(page, { focus.clearFocus(); open(it) }, i, matches.size)
                }
            }
        }
    }
}
