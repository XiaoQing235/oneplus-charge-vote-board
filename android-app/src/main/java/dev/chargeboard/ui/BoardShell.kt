package dev.chargeboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import dev.chargeboard.BoardViewModel
import dev.chargeboard.ui.BoardPage.*
import dev.chargeboard.ui.components.ConfirmWriteDialog
import dev.chargeboard.ui.screens.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.flow.collectLatest

internal val LocalPageBottom = compositionLocalOf { 16.dp }

@Composable
internal fun BoardShell(
    vm: BoardViewModel,
    onExport: (String, String) -> Unit,
    onImportXml: () -> Unit,
    onPickDriver: () -> Unit,
    onPickResource: (String) -> Unit,
    onRequestNotif: () -> Unit,
    onRequestOverlay: () -> Boolean,
) {
    var tab by rememberSaveable { mutableStateOf(Overview) }
    var page by rememberSaveable { mutableStateOf<BoardPage?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val target = page ?: if (searching) Search else tab
    val root = target in BoardPage.tabs
    val holder = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    val pending by vm.pendingConfirm.collectAsState()
    val direct by vm.directMode.collectAsState()
    val cap by vm.capabilities.collectAsState()
    val observing = cap.gatewayVersion.isNotBlank() && !cap.matched
    val connected by vm.connected.collectAsState()
    val refresh by vm.refreshSec.collectAsState()
    fun open(next: BoardPage) { page = next }
    fun back() {
        when {
            page != null -> page = null
            searching -> { searching = false; query = "" }
            else -> tab = Overview
        }
    }
    BackHandler(!root || tab != Overview) { back() }
    LaunchedEffect(vm) { vm.snackbar.collectLatest { snackbar.showSnackbar(it) } }

    val backdrop = rememberNavigationBackdrop()
    val behavior = key(tab) { COUIScrollBehavior() }
    val background = COUITheme.colorScheme.backgroundWithCard
    Scaffold(
        modifier = Modifier.fillMaxSize().then(if (root) Modifier.nestedScroll(behavior.nestedScrollConnection) else Modifier),
        topBar = {
            if (root) {
                TopAppBar(
                    title = tab.title, largeTitle = tab.title,
                    subtitle = when {
                        observing -> "只读观察 · 设备兼容性见设置"
                        tab == Controls && direct -> "直控已开启"
                        tab != Overview -> ""
                        !connected -> "网关未连接"
                        refresh == 0 -> "已暂停采样"
                        else -> "每 $refresh 秒采样"
                    },
                    actions = {
                        if (tab == Overview) IconButton(onClick = {
                            if (connected) vm.sampleNow(true) else vm.connectAndRefresh()
                        }) { Icon(COUIIcons.Refresh, "立即刷新") }
                        IconButton(onClick = { searching = true }) { Icon(COUIIcons.Search, "搜索功能") }
                        IconButton(onClick = { open(Settings) }) { Icon(COUIIcons.Settings, "打开设置") }
                    },
                    scrollBehavior = behavior, showDivider = false,
                )
            } else {
                SmallTopAppBar(title = target.title, showDivider = false,
                    navigationIcon = { IconButton(onClick = ::back) { Icon(COUIIcons.Back, "返回") } })
            }
        },
        bottomBar = {
            if (root) CompositionLocalProvider(LocalMaterialBackdrop provides backdrop?.provider) {
                FloatingNavigationBar(modifier = Modifier.fillMaxWidth()) {
                    BoardPage.tabs.forEach { entry ->
                        FloatingNavigationBarItem(
                            selected = tab == entry, onClick = { tab = entry },
                            icon = when (entry) {
                                Overview -> COUIIcons.Home
                                Controls -> COUIIcons.Tune
                                Tools -> COUIIcons.GridView
                                else -> COUIIcons.Folder
                            },
                            label = entry.title,
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        val padding = PaddingValues(top = insets.calculateTopPadding(),
            bottom = if (root) 0.dp else insets.calculateBottomPadding())
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .imePadding().then(backdrop?.capture ?: Modifier)
            .background(background), contentAlignment = Alignment.TopCenter) {
            AnimatedContent(
                targetState = target,
                modifier = Modifier.widthIn(max = 780.dp).fillMaxSize(),
                transitionSpec = {
                    val backward = targetState in BoardPage.tabs || targetState == Search && initialState !in BoardPage.tabs
                    val dir = if (backward) -1 else 1
                    if (initialState in BoardPage.tabs && targetState in BoardPage.tabs)
                        fadeIn(tween(170)) togetherWith fadeOut(tween(100))
                    else (slideInHorizontally(tween(240)) { it * dir / 7 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(200)) { -it * dir / 9 } + fadeOut(tween(130)))
                },
                label = "board-page",
            ) { destination ->
                val bottom = if (destination in BoardPage.tabs) insets.calculateBottomPadding() + 16.dp else 20.dp
                CompositionLocalProvider(LocalPageBottom provides bottom) {
                    holder.SaveableStateProvider(destination.name) {
                        if (observing && destination.needsVerifiedFirmware) {
                            CompatibilityScreen(vm, onExport, destination.title)
                        } else when (destination) {
                            Overview, Path, Votes, Capture -> DashboardScreen(vm, onExport, onRequestNotif, destination, ::open)
                            Controls, Tools, Archive -> SectionScreen(vm, destination, ::open)
                            Limit, Slow, Supply, Protocol, Force, Restore -> ControlScreen(vm, destination)
                            Thermal, Boot, Resources -> ThermalScreen(vm, onImportXml, onExport, onPickDriver, onPickResource, destination)
                            Rules -> AutomationSegment(vm, onRequestNotif, onRequestOverlay)
                            Pins -> PinsAndMacrosSegment(vm)
                            Nodes, Logs, Groups -> HardwareBrowserSegment(vm, destination, onExport)
                            Replay, Vendor, Battery, Trends, Curves -> HealthScreen(vm, destination)
                            Settings -> SettingsScreen(vm, onRequestNotif) { open(Compatibility) }
                            Compatibility -> CompatibilityScreen(vm, onExport)
                            Search -> SearchScreen(query, { query = it }, ::open)
                        }
                    }
                }
            }
        }
    }
    ConfirmWriteDialog(pending, vm::dismissConfirm)
}
