package dev.chargeboard

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.chargeboard.system.ChargeTile
import dev.chargeboard.ui.screens.QuickModesSheet
import dev.chargeboard.ui.components.ConfirmWriteDialog
import dev.chargeboard.ui.screens.ControlScreen
import dev.chargeboard.ui.screens.DashboardScreen
import dev.chargeboard.ui.screens.HealthScreen
import dev.chargeboard.ui.screens.ThermalScreen
import dev.chargeboard.ui.screens.WorkshopScreen
import dev.chargeboard.ui.theme.ChargeBoardTheme
import dev.chargeboard.ui.theme.LocalSemanticColors
import dev.chargeboard.ui.theme.ThemeMode
import java.io.ByteArrayOutputStream

class BoardActivity : ComponentActivity() {

    private val vm: BoardViewModel by viewModels()

    private var quickOpenedAt by mutableStateOf<Long?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ChargeTile.OPEN_MODES) {
            quickOpenedAt = System.currentTimeMillis()
            vm.sampleNow(forceFull = true)
        }
    }

    private var pendingExportPayload: String = ""
    private var pendingResourceKey: String? = null

    private val exportDocLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.openOutputStream(uri)!!.use { it.write(pendingExportPayload.toByteArray(Charsets.UTF_8)) }
            }.onSuccess { vm.emitMessage("文件已导出") }
                .onFailure { vm.emitMessage("导出失败: ${it.message}") }
        }
    }

    private val importXmlLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                val xml = readLimited(uri, 524_288).toString(Charsets.UTF_8)
                vm.saveThermalPreset("导入预设 ${(System.currentTimeMillis() / 1000) % 1000}", xml)
            }.onFailure { vm.emitMessage("XML 导入失败: ${it.message}") }
        }
    }

    private val importDriverLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                val bytes = readLimited(uri, 32 * 1024 * 1024)
                vm.importCustomDriver(bytes, activate = true)
            }.onFailure { vm.emitMessage("读取镜像失败: ${it.message}") }
        }
    }

    private val importResourceLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val key = pendingResourceKey ?: return@registerForActivityResult
        if (uri != null) {
            runCatching {
                val limit = if (key == "/odm/etc/charge.cfg") 262_144 else 524_288
                val bytes = readLimited(uri, limit)
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                vm.stageResourceBase64(key, b64)
            }.onFailure { vm.emitMessage("读取配置文件失败: ${it.message}") }
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* optional notification permission handled gracefully */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.action == ChargeTile.OPEN_MODES) quickOpenedAt = System.currentTimeMillis()
        enableEdgeToEdge()
        setContent {
            val themeMode by vm.themeMode.collectAsState()
            val dynamicColor by vm.dynamicColor.collectAsState()
            ChargeBoardTheme(mode = themeMode, dynamicColor = dynamicColor) {
                quickOpenedAt?.let { opened -> QuickModesSheet(vm, opened) { quickOpenedAt = null } }
                ChargeBoardApp(
                    vm = vm,
                    onExport = { content, filename ->
                        pendingExportPayload = content
                        exportDocLauncher.launch(filename)
                    },
                    onImportXml = { importXmlLauncher.launch(arrayOf("*/*")) },
                    onPickDriver = { importDriverLauncher.launch(arrayOf("*/*")) },
                    onPickResource = { key ->
                        pendingResourceKey = key
                        importResourceLauncher.launch(arrayOf("*/*"))
                    },
                    onRequestNotif = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onRequestOverlay = {
                        if (Settings.canDrawOverlays(this)) {
                            true
                        } else {
                            startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:$packageName"),
                                ),
                            )
                            false
                        }
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.onForegroundChanged(true)
    }

    override fun onStop() {
        vm.onForegroundChanged(false)
        super.onStop()
    }

    private fun readLimited(uri: Uri, limit: Int): ByteArray =
        contentResolver.openInputStream(uri)!!.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(out.size() + n <= limit) { "文件超出容量限制 (${limit / 1024} KiB)" }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
}

private data class NavTab(val label: String, val icon: ImageVector)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChargeBoardApp(
    vm: BoardViewModel,
    onExport: (String, String) -> Unit,
    onImportXml: () -> Unit,
    onPickDriver: () -> Unit,
    onPickResource: (String) -> Unit,
    onRequestNotif: () -> Unit,
    onRequestOverlay: () -> Boolean,
) {
    val tabs = remember {
        listOf(
            NavTab("仪表盘", Icons.Rounded.Speed),
            NavTab("控制", Icons.Rounded.Tune),
            NavTab("策略", Icons.Rounded.Thermostat),
            NavTab("工坊", Icons.Rounded.AutoAwesome),
            NavTab("档案", Icons.Rounded.MonitorHeart),
        )
    }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val statusLine by vm.statusLine.collectAsState()
    val connected by vm.connected.collectAsState()
    val refreshSec by vm.refreshSec.collectAsState()
    val directMode by vm.directMode.collectAsState()
    val themeMode by vm.themeMode.collectAsState()
    val dynamicColor by vm.dynamicColor.collectAsState()
    val pendingConfirm by vm.pendingConfirm.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        vm.snackbar.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    var showRefreshMenu by remember { mutableStateOf(false) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    val semantic = LocalSemanticColors.current

    Scaffold(
        topBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                BoxWithConstraints(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
                    val compact = maxWidth < 320.dp * LocalDensity.current.fontScale
                    val title: @Composable (Modifier) -> Unit = { modifier ->
                        Column(modifier) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(
                                    Icons.Rounded.Bolt,
                                    contentDescription = null,
                                    tint = if (connected) semantic.ok else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text("充电投票板", style = MaterialTheme.typography.titleMedium)
                            }
                            Text(
                                text = statusLine,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    val controls: @Composable () -> Unit = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                FilterChip(
                                    selected = refreshSec > 0,
                                    onClick = { showRefreshMenu = true },
                                    label = {
                                        Text(
                                            if (refreshSec > 0) "${refreshSec}s" else "暂停",
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    },
                                )
                                DropdownMenu(expanded = showRefreshMenu, onDismissRequest = { showRefreshMenu = false }) {
                                    listOf(1 to "1 秒刷新", 2 to "2 秒刷新", 3 to "3 秒刷新", 5 to "5 秒刷新", 0 to "暂停轮询").forEach { (sec, label) ->
                                        DropdownMenuItem(
                                            text = { Text(label) },
                                            onClick = {
                                                vm.setRefreshSec(sec)
                                                showRefreshMenu = false
                                            },
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            FilterChip(
                                selected = directMode,
                                onClick = { vm.setDirectMode(!directMode) },
                                leadingIcon = if (directMode) {
                                    { Icon(Icons.Rounded.FlashOn, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                } else null,
                                label = { Text("直控", style = MaterialTheme.typography.labelSmall) },
                            )
                            IconButton(onClick = { showAppearanceSheet = true }) {
                                Icon(Icons.Rounded.Palette, contentDescription = "外观设置")
                            }
                        }
                    }
                    if (compact) {
                        Column {
                            title(Modifier.fillMaxWidth())
                            controls()
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            title(Modifier.weight(1f))
                            controls()
                        }
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                tabs.forEachIndexed { idx, tab ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            Crossfade(targetState = selectedTab, label = "tab-switch") { tab ->
                when (tab) {
                    0 -> DashboardScreen(vm = vm, onExportJson = onExport, onRequestNotificationPerm = onRequestNotif)
                    1 -> ControlScreen(vm = vm)
                    2 -> ThermalScreen(
                        vm = vm,
                        onImportXml = onImportXml,
                        onExportXml = onExport,
                        onPickCustomDriver = onPickDriver,
                        onPickResourceFile = onPickResource,
                    )
                    3 -> WorkshopScreen(
                        vm = vm,
                        onRequestNotificationPerm = onRequestNotif,
                        onRequestOverlayPerm = onRequestOverlay,
                        onExportText = onExport,
                    )
                    4 -> HealthScreen(vm = vm)
                }
            }
        }
    }

    ConfirmWriteDialog(pending = pendingConfirm, onDismiss = { vm.dismissConfirm() })

    if (showAppearanceSheet) {
        ModalBottomSheet(onDismissRequest = { showAppearanceSheet = false }) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("外观与主题", style = MaterialTheme.typography.titleLarge)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    listOf(ThemeMode.SYSTEM to "跟随系统", ThemeMode.LIGHT to "明快浅色", ThemeMode.DARK to "深邃暗色").forEachIndexed { i, (m, label) ->
                        SegmentedButton(
                            selected = themeMode == m,
                            onClick = { vm.setThemeMode(m) },
                            shape = SegmentedButtonDefaults.itemShape(i, 3),
                            label = { Text(label) },
                        )
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("莫奈动态取色 (Dynamic Color)", style = MaterialTheme.typography.titleSmall)
                            Text("关闭后使用内置明快青绿配色", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = dynamicColor, onCheckedChange = { vm.setDynamicColor(it) })
                    }
                }
            }
        }
    }
}
