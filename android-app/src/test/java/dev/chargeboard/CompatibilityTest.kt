package dev.chargeboard

import dev.chargeboard.gateway.*
import dev.chargeboard.system.BatteryReading
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CompatibilityTest {
    @Test fun firmwareNamesAreNotPermission() {
        for (label in listOf("ColorOS", "OxygenOS")) {
            val cap = HardwareRepo.parseCapabilities(jsonObj("firmware" to "$label 16", "model" to "test",
                "kernel" to "private-build-host", "interfaces" to jsonObj("slow" to true, "serial" to true),
                "groups" to jsonObj("UFCS_CURR" to JSONObject(), "private-group" to JSONObject())))
            assertFalse(cap.matched)
            assertTrue(cap.family.startsWith(label))
            val report = cap.report()
            assertFalse(report.contains("private"))
            assertFalse(report.contains("serial"))
            assertTrue(JSONObject(report).getJSONObject("interfaces").getBoolean("slow"))
        }
        assertEquals("系统分支待确认", Capabilities(firmware = "EX01").family)
        assertFalse(HardwareRepo.parseCapabilities(jsonObj("matched" to true, "readOnly" to true)).matched)
    }

    @Test fun systemUnitsAndPolarity() {
        val reading = BatteryReading(true, true, false, 55, 310, null, 20.0, null, 4000, 5000000)
        val snap = reading.observation(1000)
        assertEquals(20.0, snap.netWatts, 0.001)
        assertEquals(-20.0, reading.copy(microamps = -5000000).observation(1000).netWatts, 0.001)
        assertTrue(reading.copy(microamps = null).observation(1000).netWatts.isNaN())
        assertEquals("协议未验证", snap.activeProtocolLabel)
        assertNull(snap.chgUpLimit)
        assertTrue(snap.usbWatts.isNaN())
    }
}
