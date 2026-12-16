package dev.chargeboard.ui.screens

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.chargeboard.BoardViewModel
import dev.chargeboard.system.COMPLETION_CHANNEL

@Composable
internal fun CompletionSwitch(vm: BoardViewModel) {
    val context = LocalContext.current
    val manager = context.getSystemService(NotificationManager::class.java)
    val enabled by vm.completion.collectAsState()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.setCompletion(true) else vm.emitMessage("未授予通知权限，充电完成提醒未开启")
    }
    ToggleRow("充电完成通知", "充满时报告充入电量、最高电池温度和耗时。可独立运行。", enabled) { on ->
        when {
            !on -> vm.setCompletion(false)
            !manager.areNotificationsEnabled() && Build.VERSION.SDK_INT >= 33 ->
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            !manager.areNotificationsEnabled() || manager.getNotificationChannel(COMPLETION_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE ->
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            else -> vm.setCompletion(true)
        }
    }
}
