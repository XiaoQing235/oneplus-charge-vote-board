package dev.chargeboard.system

import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import dev.chargeboard.BoardActivity
import dev.chargeboard.gateway.CHG_BASE
import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.gateway.TelemetrySnapshot
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal data class QuickMode(
    val title: String,
    val active: Boolean,
    val operations: List<JSONObject>,
)

internal fun quickModes(snap: TelemetrySnapshot): List<QuickMode> = buildList {
    val rawLimit = snap.chgUpLimit?.split(',')?.map(String::trim)
    HardwareRepo.parseChgUpLimit(snap.chgUpLimit)?.takeIf {
        it.limitPct in 50..100 && rawLimit?.first() in listOf("0", "1") &&
            rawLimit?.get(3)?.toIntOrNull() in 0..100
    }?.let { limit ->
        add(QuickMode("上限 ${limit.limitPct}%", limit.enabled,
            HardwareRepo.buildChgUpLimitOps(snap.chgUpLimit, if (limit.enabled) 0 else limit.limitPct)))
    }
    // Only reuse explicit values from the device. Never toggle with the editor's fallback values.
    val slow = snap.slowChgEn?.split(',')?.map(String::trim)
    if (slow != null && slow.size >= 3 && slow[0].toIntOrNull() in 1..100 &&
        slow[1].toIntOrNull() in 1..100 && slow[2] in listOf("0", "1")) {
        val enabled = slow[2] == "1"
        add(QuickMode("慢充 ${slow[1]} W · ${slow[0]}%", enabled, listOf(
            HardwareRepo.writeOp(CHG_BASE + "battery/slow_chg_en", "${slow[0]},${slow[1]},${if (enabled) 0 else 1}"))))
    }
    val bypass = snap.settings["bypass_charge_state"]
    if (bypass == "0" || bypass == "1") {
        val next = if (bypass == "1") 0 else 1
        add(QuickMode("旁路供电", bypass == "1", listOf(
            HardwareRepo.writeOp("setting:bypass_charge_state", next),
            HardwareRepo.groupOp("vote", "PLC_FORCE_BUCK", next),
        )))
    }
}

class ChargeTile : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            samples.collect { snap ->
                val tile = qsTile ?: return@collect
                val fresh = snap?.takeIf { System.currentTimeMillis() - it.timestampMs in 0..30_000 }
                val modes = fresh?.let(::quickModes).orEmpty()
                val active = modes.filter { it.active }
                val detail = when {
                    modes.isEmpty() -> "点按读取模式"
                    active.isEmpty() -> "常规充电"
                    else -> active.joinToString(" · ") { it.title }
                }
                tile.state = if (active.isEmpty()) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= 29) tile.subtitle = detail
                tile.contentDescription = "充电模式 · $detail"
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val open = Runnable {
            val intent = Intent(this, BoardActivity::class.java).setAction(OPEN_MODES)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            TileServiceCompat.startActivityAndCollapse(
                this, PendingIntentActivityWrapper(this, 22, intent, 0, false),
            )
        }
        if (isLocked) unlockAndRun(open) else open.run()
    }

    override fun onDestroy() {
        listening?.cancel()
        super.onDestroy()
    }

    companion object {
        const val OPEN_MODES = "dev.chargeboard.OPEN_MODES"
        internal val samples = MutableStateFlow<TelemetrySnapshot?>(null)
    }
}
