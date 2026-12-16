package dev.chargeboard

import dev.chargeboard.gateway.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiagnosticsTest {
    private val cable = "[  12.375836] OPLUS_CHG[UFCS]([f][1]): emark: cable_type=V6, hw_ver=2, curr_max=6100 mA, vol_max=11000mV, "
    private val snap = TelemetrySnapshot(timestampMs = 100000, usbOnline = true, protocolType = "6", fastChargeClass = 4)

    @Test fun chargingOnlyAndSessionBoundaries() {
        val monitor = LinkMonitor()
        val old = "[  8.2] OPLUS_CHG[PPS] pps_input_node: r_mohm=99"
        monitor.observe(snap.copy(usbOnline = false), 9000) { error("no log read offline") }
        val initial = monitor.observe(snap, 10000) { old }
        assertEquals(2, initial.events.size)
        val edge = LinkMonitor().apply { connectedAt(12100) }
        assertTrue(edge.observe(snap, 13000) { cable }.events.any { it.cable != null })
        val result = monitor.observe(snap.copy(timestampMs = 104000), 14000) {
            "$old\n$cable\n[13.5] OPLUS_CHG[UFCS] ufcs_input_node: r_mohm=21\n[13.6] OPLUS_CHG[UFCS] source hard reset"
        }
        assertEquals(102375L, result.events[2].timeMs)
        assertEquals("V6 · 硬件 2 · 6100 mA / 11000 mV", result.events[2].cable)
        assertEquals(21, result.events[3].impedance)
        assertTrue(result.events.last().abnormal)
        assertEquals(5, monitor.observe(snap, 19000) { cable }.events.size)
        assertTrue(monitor.observe(snap.copy(usbOnline = false), 22000) { "" }.events.isEmpty())
        assertNotNull(monitor.observe(snap, 24000) { error("denied") }.error)
        assertNull(DriverMessages.parse(cable.replace("OPLUS_CHG", "other"), 0L))
        assertNull(DriverMessages.parse("no timestamp", 0L))
    }

    @Test fun reportOnlyKnownUnitsAndSeparateUserRequest() {
        val a = snap.copy(plcRaw = "status=5", settings = mapOf("bypass_charge_state" to "1"),
            usbVoltageUv = 10000000, usbCurrentUa = 4000000, batteryVoltageUv = 4000000, batteryCurrentMa = -8000)
        assertEquals(8.0, a.inputDifferenceW!!, 0.01)
        assertTrue(a.bypassRequest == true)
        assertEquals("超时", plcDescription(a.plcStatus))
        assertEquals("原厂", a.adapterKind)
        assertEquals("第三方", a.copy(fastChargeClass = 3).adapterKind)
        assertNull(a.copy(usbCurrentUa = 0).inputDifferenceW)
        val obj = jsonObj("control" to jsonObj("device_power" to "100000", "usbtemp_volt_l" to 433))
        assertEquals(100000, HardwareRepo.parseSnapshot(obj).path.deviceMw)
        assertEquals(433, HardwareRepo.parseSnapshot(obj).path.leftMv)
        assertNull(HardwareRepo.parseFastTelemetry(JSONObject(), null, a, 0).path.uiMw)
    }

    @Test fun foregroundResumeIsNotAPlugOrPowerEfficiencyClaim() {
        val monitor = LinkMonitor()
        monitor.observe(snap.copy(usbOnline = false), 1000) { "" }
        val state = monitor.observe(snap, 16000) { cable }
        assertTrue(state.events.first().label.contains("已在线"))
        assertFalse(state.events.any { it.cable != null })
        val skewed = snap.copy(usbVoltageUv = 10000000, usbCurrentUa = 1000000,
            batteryVoltageUv = 4000000, batteryCurrentMa = -3000)
        assertEquals(-2.0, skewed.inputDifferenceW!!, 0.001)
        assertEquals(120.0, skewed.efficiencyPct, 0.001)
    }

    @Test fun voterEvidenceAndForceAreDistinct() {
        val v = VotableInfo("UFCS_CURR", "IMP_VOTER", "Min", 3100, true, 2100,
            status = "UFCS_CURR: CABLE_MAX_VOTER: en=1 v=6100\nUFCS_CURR: IMP_VOTER: en=1 v=3100\nUFCS_CURR: TEST: en=0 v=0")
        assertEquals(mapOf("CABLE_MAX_VOTER" to 6100,"IMP_VOTER" to 3100), v.enabledClients())
        assertEquals(2100, v.actualValue)
        assertEquals("外部强制", v.actualSource)
    }
}
