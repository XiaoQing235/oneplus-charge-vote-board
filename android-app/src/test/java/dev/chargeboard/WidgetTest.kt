package dev.chargeboard

import dev.chargeboard.system.BatteryReading
import dev.chargeboard.system.RateEstimate
import dev.chargeboard.system.timeToFull
import org.junit.Assert.*
import org.junit.Test

class WidgetTest {
    private val sample = BatteryReading(true, true, false, 50, 305, null, 45.0, null)

    @Test fun systemEstimateWinsAndStopsOnDisconnectOrPause() {
        assertEquals("约 1 小时 1 分充满", timeToFull(sample.copy(remainingMs = 3_600_001), 500))
        assertEquals("已充满", timeToFull(sample.copy(full = true)))
        assertEquals("暂未充电", timeToFull(sample.copy(charging = false), 60000))
        assertEquals("未连接电源", timeToFull(sample.copy(plugged = false), 60000))
        assertEquals("剩余时间待估算", timeToFull(sample))
    }

    @Test fun requireContinuousProgressBeforeExtrapolating() {
        val estimate = RateEstimate()
        assertNull(estimate.sample(sample, 0))
        assertNull(estimate.sample(sample.copy(level = 51), 30_000))
        assertEquals(1_440_000L, estimate.sample(sample.copy(level = 52), 60_000))
        assertNull(estimate.sample(sample.copy(level = 54), 210_000))
        assertNull(estimate.sample(sample.copy(plugged = false), 211_000))
        assertNull(estimate.sample(sample.copy(level = 60), 280_000))
    }
}
