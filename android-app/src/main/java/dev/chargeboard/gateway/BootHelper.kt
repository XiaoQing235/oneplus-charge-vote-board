package dev.chargeboard.gateway

import android.content.Context
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

data class BootStatus(
    val installed: Int = 0,
    val staged: Int = 0,
    val removing: Boolean = false,
    val disabled: Boolean = false,
    val ksu: Boolean = false,
    val preinit: Boolean = false,
    val ledReady: Boolean = false,
) {
    val usable get() = installed > 0 && !disabled && !removing
    val summary get() = when {
        removing -> "等待重启卸载"
        staged > 0 -> "组件 #$staged 已暂存，等待重启"
        disabled -> "组件已停用"
        installed > 0 -> "已安装 #$installed"
        ksu -> "未安装"
        else -> "未发现 KernelSU"
    }
}

val SlotStatus.loadedDriver: String get() = when (driverId) {
    "523cea8b43f39a2f79c4dcab29732ce049062d23" -> ".705 有线与 PPS 亮屏补丁"
    "538fb0eda58d371f55a45b36d9de45d406638040" -> ".705 原厂"
    null -> "未读取到驱动"
    else -> "其他驱动（未核实）"
}

object BootHelper {
    const val VERSION = 11
    private const val ID = "plr_screen_charge"
    private const val KSU = "/data/adb/ksud"
    private const val MODULE = "/data/adb/modules/$ID"

    private fun root(command: String, input: ByteArray? = null): String {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val output = FutureTask { process.inputStream.bufferedReader().use { it.readText() } }
        Thread(output, "helper-output").start()
        val send = FutureTask { process.outputStream.use { if (input != null) it.write(input) } }
        Thread(send, "helper-input").start()
        try {
            check(process.waitFor(120, TimeUnit.SECONDS)) { "组件操作超时，请刷新状态" }
            val text = output.get(5, TimeUnit.SECONDS).trim()
            check(process.exitValue() == 0) { text.takeLast(360).ifBlank { "请检查 Root 授权" } }
            send.get(5, TimeUnit.SECONDS)
            return text
        } finally {
            process.destroyForcibly()
        }
    }

    fun inspect(): BootStatus {
        val lines = root("""
            [ "$(id -u)" = 0 ] || exit 1
            if [ -x $KSU ]; then
                echo ksu
                $KSU module preinit status >/dev/null 2>&1 && echo preinit
            fi
            [ ! -f $MODULE/module.prop ] || sed -n 's/^versionCode=/active=/p' $MODULE/module.prop
            update=/data/adb/modules_update/$ID/module.prop
            [ ! -f "${'$'}update" ] || sed -n 's/^versionCode=/staged=/p' "${'$'}update"
            [ ! -f $MODULE/remove ] || echo remove
            [ ! -f $MODULE/disable ] || echo disabled
            [ ! -f /metadata/plr_charge.led.erofs ] || echo led
            echo done
        """.trimIndent()).lines()
        check("done" in lines) { "组件状态读取失败" }
        fun code(prefix: String) = lines.firstOrNull { it.startsWith(prefix) }?.substringAfter('=')?.trim()?.toIntOrNull() ?: 0
        return BootStatus(code("active="), code("staged="), "remove" in lines, "disabled" in lines,
            "ksu" in lines, "preinit" in lines, "led" in lines)
    }

    fun install(context: Context) {
        val bytes = context.assets.open("boot-helper.zip").use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        root("""
            set -eu
            umask 077
            tmp=$(mktemp -d /data/adb/.charge-install.XXXXXXXX)
            trap 'rm -f "${'$'}tmp/boot.zip"; rmdir "${'$'}tmp"' EXIT
            cat > "${'$'}tmp/boot.zip"
            hash=$(sha256sum "${'$'}tmp/boot.zip")
            [ "${'$'}{hash%% *}" = "$digest" ] || exit 1
            $KSU module install "${'$'}tmp/boot.zip" </dev/null
        """.trimIndent(), bytes)
    }

    fun remove() {
        root("$KSU module uninstall $ID")
    }
}
