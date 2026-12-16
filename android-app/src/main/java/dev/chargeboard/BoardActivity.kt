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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.chargeboard.system.ChargeTile
import dev.chargeboard.ui.screens.QuickModesSheet
import dev.chargeboard.ui.BoardShell
import dev.chargeboard.ui.theme.ChargeBoardTheme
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
                BoardShell(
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
