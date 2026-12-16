package dev.chargeboard

import dev.chargeboard.system.BatteryReading
import dev.chargeboard.system.CompletionTracker
import org.junit.Assert.*
import org.junit.Test

class CompletionTest {
    private val plug = BatteryReading(true, true, false, 50, 301, 3_500_000, 36.0, null)
    private val full = plug.copy(charging = false, full = true, level = 100, temperature = 340, chargeUah = 7_990_000)

    @Test fun noticesOnceWithNetCounterDeltaAndPeak() {
        val tracker = CompletionTracker()
        tracker.unplug()
        assertNull(tracker.record(plug, 100))
        assertNull(tracker.record(plug.copy(temperature = 400), 1000))
        val summary = tracker.record(full, 3_600_100)!!
        assertEquals(4490, summary.gainedMah)
        assertEquals(400, summary.maxTemperature)
        assertEquals(3600000L, summary.durationMs)
        assertTrue(summary.description().contains("4490 mAh"))
        assertFalse(summary.partial)
        assertNull(tracker.record(plug, 4_000_000))
        assertNull(tracker.record(full, 4_100_000))
        tracker.unplug()
        assertNull(tracker.record(plug, 5_000_000))
        assertNotNull(tracker.record(full, 6_000_000))
    }

    @Test fun noSpuriousNotificationWhenAlreadyFullOrPaused() {
        val tracker = CompletionTracker()
        assertNull(tracker.record(full, 0))
        assertNull(tracker.record(full, 100_000))
        tracker.unplug()
        assertNull(tracker.record(plug, 110_000))
        assertNull(tracker.record(plug.copy(charging = false, level = 80), 200_000))
        assertNull(tracker.record(full.copy(plugged = false), 300_000))
    }

    @Test fun requireStableHundredWhenFullFlagMissing() {
        val tracker = CompletionTracker()
        val hundred = plug.copy(level = 100, chargeUah = 0)
        tracker.record(plug, 0)
        assertNull(tracker.record(hundred, 80_000))
        assertNull(tracker.record(plug.copy(level = 99), 100_000))
        assertNull(tracker.record(hundred, 140_000))
        val summary = tracker.record(hundred, 200_001)!!
        assertTrue(summary.partial)
        assertNull(summary.gainedMah)
        assertTrue(summary.description().contains("增加 50 个百分点"))
    }
}
