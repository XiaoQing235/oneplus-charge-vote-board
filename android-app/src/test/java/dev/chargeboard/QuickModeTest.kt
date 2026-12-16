package dev.chargeboard

import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.system.quickModes
import org.junit.Assert.*
import org.junit.Test

class QuickModeTest {
    @Test fun configuredValuesSurviveToggles() {
        val modes = quickModes(TelemetrySnapshot(chgUpLimit = "1,85,42,78,1", slowChgEn = "65,19,0,4",
            settings = mapOf("bypass_charge_state" to "1")))
        assertEquals(listOf(true, false, true), modes.map { it.active })
        assertEquals("0,85,42,78,1", modes[0].operations.last().getString("value"))
        assertEquals("65,19,1", modes[1].operations.single().getString("value"))
        assertEquals("PLC_FORCE_BUCK", modes[2].operations.last().getString("group"))
        assertEquals("0", modes[2].operations.last().getString("value"))
    }

    @Test fun unavailableOrInvalidReadingsDoNotCreateDefaultWrites() {
        assertTrue(quickModes(TelemetrySnapshot()).isEmpty())
        assertTrue(quickModes(TelemetrySnapshot(chgUpLimit = "1,0,0,0,0", slowChgEn = "0,0,0")).isEmpty())
        assertTrue(quickModes(TelemetrySnapshot(chgUpLimit = "1,83,1,x,2", slowChgEn = "60,29,unknown")).isEmpty())
    }
}
