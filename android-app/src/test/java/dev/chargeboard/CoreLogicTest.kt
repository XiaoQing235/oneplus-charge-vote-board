package dev.chargeboard

import dev.chargeboard.gateway.HardwareRepo
import dev.chargeboard.gateway.CHG_BASE
import dev.chargeboard.gateway.USB_BASE
import dev.chargeboard.gateway.jsonObj
import dev.chargeboard.gateway.BootStatus
import dev.chargeboard.gateway.SlotStatus
import dev.chargeboard.gateway.loadedDriver
import dev.chargeboard.gateway.TelemetrySnapshot
import dev.chargeboard.gateway.VotableInfo
import dev.chargeboard.rules.ActionType
import dev.chargeboard.rules.ConditionType
import dev.chargeboard.rules.RuleEngine
import dev.chargeboard.rules.RuleItem
import dev.chargeboard.thermal.ThermalParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {
    @Test
    fun vendorHistoryUsesWiredTypeAndBatteryUnits() {
        val first = jsonObj("Time" to "2026-01-01-07-02-38", "Type" to 15, "Current" to -18093,
            "Voltage" to 4164, "Battery" to 325, "Shell" to 326, "SOC" to 36, "CoolDown" to 9)
        val second = jsonObj("Time" to "2026-01-01-07-12-58", "Type" to 15, "Current" to -12259,
            "Voltage" to 4240, "Battery" to 395, "Shell" to 413, "SOC" to 58, "CoolDown" to 2)
        val rows = HardwareRepo.parseHistory(jsonObj("sessions" to org.json.JSONArray().put(
            org.json.JSONArray().put(first).put(second)), "skipped" to 0)).sessions.single()
        assertEquals(listOf("UFCS", "UFCS"), rows.map { it.protocol })
        assertEquals(75.34, rows.first().netW, 0.01)
        assertEquals(51.98, rows.last().netW, 0.01)
        assertEquals(41.3, rows.last().shellTempC!!, 0.01)
    }

    @Test
    fun bootChoiceDoesNotImplyLoadedDriver() {
        assertFalse(BootStatus(staged = 11).usable)
        assertFalse(BootStatus(installed = 10, removing = true).usable)
        assertTrue(BootStatus(installed = 10).usable)
        val requested = SlotStatus(driverRequested = "led", driverId = "538fb0eda58d371f55a45b36d9de45d406638040")
        assertEquals(".705 原厂", requested.loadedDriver)
        assertTrue(requested.copy(driverId = "523cea8b43f39a2f79c4dcab29732ce049062d23").loadedDriver.contains("PPS"))
    }

    @Test
    fun chargingDashboardDecodesDriverReadings() {
        val ufcs = TelemetrySnapshot(
            protocolType = "6", adapterPower = "100000", usbOnline = true,
            usbType = "Unknown SDP DCP CDP ACA [C] PD PD_PPS", usbCurrentUa = 0,
            usbVoltageUv = 9_190_000, batteryVoltageUv = 4_164_000, batteryCurrentMa = -18_093,
        )
        assertEquals("UFCS", ufcs.activeProtocolLabel)
        assertEquals("C", ufcs.selectedUsbType)
        assertEquals("100 W", ufcs.adapterWattsLabel)
        assertEquals(75.34, ufcs.netWatts, 0.01)
        assertTrue(ufcs.usbWatts.isNaN())
        assertEquals(0.0, ufcs.copy(batteryCurrentMa = 0).usbWatts, 0.0)
        val pps = ufcs.copy(protocolType = "5", fastChargeClass = 2, batteryVoltageUv = 4_241_000, batteryCurrentMa = -12_290)
        assertEquals("PPS", pps.activeProtocolLabel)
        assertEquals(52.12, pps.netWatts, 0.01)
        assertEquals("7.5 W", pps.copy(adapterPower = "7500").adapterWattsLabel)
        assertEquals("未知协议（81）", ufcs.copy(protocolType = "81").activeProtocolLabel)
        val usb = ufcs.copy(protocolType = "0")
        assertEquals("USB", usb.copy(usbType = "[Unknown] SDP DCP").activeProtocolLabel)
        assertEquals("DCP", usb.copy(usbType = "DCP").activeProtocolLabel)
        assertEquals("未充电", usb.copy(usbOnline = false).activeProtocolLabel)
    }

    @Test
    fun protocolClassificationAgreesAcrossRefreshAndRules() {
        val rule = RuleItem(id = "test", name = "protocol", enabled = true,
            conditionType = ConditionType.PROTOCOL_MATCH, actionType = ActionType.MMI_PAUSE)
        for ((type, code, label) in listOf(Triple("6", 3, "UFCS"), Triple("6", 4, "UFCS"),
            Triple("6", 1, "UFCS"), Triple("5", 2, "PPS"), Triple("0", 1, "PPS"),
            Triple("0", 4, "UFCS"))) {
            val full = HardwareRepo.parseSnapshot(jsonObj("control" to jsonObj("protocol_type" to type,
                "ppschg_ing" to code), "usb" to jsonObj("online" to 1)))
            val fast = HardwareRepo.parseFastTelemetry(jsonObj(
                USB_BASE + "online" to jsonObj("value" to "1"),
                CHG_BASE + "common/protocol_type" to jsonObj("value" to type),
                CHG_BASE + "battery/ppschg_ing" to jsonObj("value" to code)), null, TelemetrySnapshot(), 0)
            for (snap in listOf(full, fast)) {
                assertEquals(label, snap.activeProtocolLabel)
                for (query in listOf("PPS", "UFCS", "6")) {
                    val result = RuleEngine.evaluate(listOf(rule.copy(protocolQuery = query)), snap.copy(mmiEnable = true),
                        emptyMap(), true, true, false, true, 12)
                    assertEquals(query == label || query == type, result.commands.isNotEmpty())
                }
            }
        }
    }

    @Test
    fun tempRuleHysteresisPreventsOscillation() {
        val rule = RuleItem(
            id = "r_temp",
            name = "超温限流",
            enabled = true,
            conditionType = ConditionType.TEMP_HYSTERESIS,
            triggerTempC = 40.0,
            releaseTempC = 38.0,
            actionType = ActionType.FORCE_GROUP,
            targetGroup = "UFCS_CURR",
            targetValue = "1500",
        )
        // Below trigger (39.5C): inactive
        val s1 = TelemetrySnapshot(shellTempMilliC = 39_500L, usbOnline = true)
        val e1 = RuleEngine.evaluate(listOf(rule), s1, emptyMap(), true, true, false, true, 14)
        assertTrue(e1.commands.isEmpty())
        assertTrue(e1.nextLeases.isEmpty())

        // Crosses trigger (40.2C): activates force + creates lease
        val s2 = TelemetrySnapshot(shellTempMilliC = 40_200L, usbOnline = true)
        val e2 = RuleEngine.evaluate(listOf(rule), s2, e1.nextLeases, true, true, false, true, 14)
        assertEquals(1, e2.commands.size)
        assertEquals("force", e2.commands[0].op)
        assertEquals("1500", e2.commands[0].payload.getString("value"))
        assertTrue(e2.nextLeases.containsKey("r_temp"))

        // Dips to 39.0C (inside hysteresis deadband 38.0..40.0): stays active, NO chatter!
        val s3 = TelemetrySnapshot(shellTempMilliC = 39_000L, usbOnline = true)
        val e3 = RuleEngine.evaluate(listOf(rule), s3, e2.nextLeases, true, true, false, true, 14)
        assertTrue(e3.commands.isEmpty())
        assertTrue(e3.nextLeases.containsKey("r_temp"))

        // Drops to 37.9C (<= releaseTempC): cleanly releases force and drops lease
        val s4 = TelemetrySnapshot(shellTempMilliC = 37_900L, usbOnline = true)
        val e4 = RuleEngine.evaluate(listOf(rule), s4, e3.nextLeases, true, true, false, true, 14)
        assertEquals(1, e4.commands.size)
        assertEquals("release", e4.commands[0].op)
        assertTrue(e4.nextLeases.isEmpty())
    }

    @Test
    fun socHysteresisAndNightWindow() {
        val socRule = RuleItem(
            id = "r_soc",
            name = "电量保护",
            enabled = true,
            conditionType = ConditionType.SOC_HYSTERESIS,
            upperSoc = 85,
            lowerSoc = 80,
            actionType = ActionType.MMI_PAUSE,
        )
        val s85 = TelemetrySnapshot(capacity = 85, mmiEnable = true, usbOnline = true)
        val e1 = RuleEngine.evaluate(listOf(socRule), s85, emptyMap(), true, true, false, false, 23)
        assertEquals("0", e1.commands.single().payload.getString("value"))
        assertTrue(e1.nextLeases.containsKey("r_soc"))

        // 82% stays paused
        val s82 = TelemetrySnapshot(capacity = 82, mmiEnable = false, usbOnline = true)
        val e2 = RuleEngine.evaluate(listOf(socRule), s82, e1.nextLeases, true, true, false, false, 23)
        assertTrue(e2.commands.isEmpty())

        // 80% resumes charging
        val s80 = TelemetrySnapshot(capacity = 80, mmiEnable = false, usbOnline = true)
        val e3 = RuleEngine.evaluate(listOf(socRule), s80, e2.nextLeases, true, true, false, false, 23)
        assertEquals("1", e3.commands.single().payload.getString("value"))
        assertTrue(e3.nextLeases.isEmpty())

        // Overnight window 22 -> 07
        assertTrue(RuleEngine.isInTimeWindow(23, 22, 7))
        assertTrue(RuleEngine.isInTimeWindow(2, 22, 7))
        assertFalse(RuleEngine.isInTimeWindow(7, 22, 7))
        assertFalse(RuleEngine.isInTimeWindow(15, 22, 7))
    }

    @Test
    fun hardwareParsingAndPowerMath() {
        val limit = HardwareRepo.parseChgUpLimit("1,85,1,80,10")!!
        assertTrue(limit.enabled)
        assertEquals(85, limit.limitPct)
        assertEquals("1,80,1,80,10", limit.withLimit(80).toRaw())
        assertEquals("0,85,1,80,10", limit.withLimit(0).toRaw())

        val snap = TelemetrySnapshot(
            batteryVoltageUv = 4_400_000L,
            batteryCurrentMa = -5_000L,
            usbVoltageUv = 10_000_000L,
            usbCurrentUa = 2_500_000L,
            notifyCode = (1L shl 7) or (1L shl 3), // full + overtemp
            groups = mapOf("UFCS_CURR" to VotableInfo("UFCS_CURR", "STEP_VOTER", "Min", 4500)),
        )
        assertEquals(22.0, snap.netWatts, 0.01)
        assertEquals(25.0, snap.usbWatts, 0.01)
        assertEquals(88.0, snap.efficiencyPct, 0.01)
        assertTrue(snap.hasFault)
        assertTrue(snap.isStepThrottled)
        assertEquals(listOf("电池过热"), HardwareRepo.decodeFaults(snap.notifyCode, includeFullBit = false))
    }

    @Test
    fun thermalParserRangeEditAndMatch() {
        val sampleXml = """
            <sys_thermal_control_list>
              <thermalPolicyConfigItem>
                <common>
                  <common_config>
                    <gear_config tempGear="2" charge="10" speedChargeAdd="2"/>
                  </common_config>
                </common>
              </thermalPolicyConfigItem>
            </sys_thermal_control_list>
        """.trimIndent()
        val updated = ThermalParser.updateGearRange(sampleXml, "common", "common_config", 2..4, 0, 0)
        val rows = ThermalParser.readGears(updated, "common", "common_config")
        assertEquals(0, rows.first { it.gear == 2 }.charge)
        assertEquals(0, rows.first { it.gear == 3 }.charge)
        assertEquals(0, rows.first { it.gear == 4 }.charge)
        assertEquals(0, ThermalParser.matchCurrentCharge(updated, "common_config", 3))
    }
}
