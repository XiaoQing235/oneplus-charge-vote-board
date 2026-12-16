package dev.chargeboard

import dev.chargeboard.gateway.*
import dev.chargeboard.history.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TraceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val frame = TraceFrame(1000, "UFCS", "UFCS_CURR",
        mapOf(NET to 40.0, USB to 55.0, SOC to 40.0),
        mapOf("UFCS_CURR" to RecordedVote("STEP_VOTER", 4100, mapOf("COOL_DOWN_VOTER" to 4100))),
        "原厂", true, 3, true)

    @Test fun integrateTimeNotSamplesAndSkipGaps() {
        val f2 = frame.copy(time = 11000, values = mapOf(NET to 20.0, USB to 35.0, SOC to 41.0))
        val f3 = frame.copy(time = 51000, values = emptyMap(), events = listOf(LinkEvent(49000,"复位",true)))
        val r = analyzeTrace(listOf(frame, f2, f3))
        assertEquals(300.0 / 3600, r.netWh!!, 1e-8)
        assertEquals(450.0 / 3600, r.inputWh!!, 1e-8)
        assertEquals(10000L, r.durations.values.sum())
        assertTrue(r.durations.keys.single().contains("同值"))
        assertEquals(40000L, r.gapsMs)
        assertEquals(10000L, r.bypassMs)
        assertEquals(1.0, r.socDrift!!, 0.01)
        assertEquals(3, r.markers.count { it.event.abnormal })
        assertTrue(r.markers.any { it.index == 1 && "突降" in it.event.label })
        assertNull(analyzeTrace(listOf(frame)).netWh)
    }

    @Test fun cableReportSeparatesInputResistanceFromPumpAndMissingPlug() {
        val offer = frame.copy(events = listOf(LinkEvent(500,"检测到插线"), LinkEvent(600,"标记",cable="V6")),
            votes = mapOf(frame.group to RecordedVote("CABLE_MAX_VOTER",4000)))
        val changed = frame.copy(time = 3000, protocol = "PPS", events = listOf(
            LinkEvent(2000, "UFCS 输入路径 13 mΩ",impedance=13),
            LinkEvent(2300, "路径 84 mΩ",impedance=84,pumpMv=9000),
            LinkEvent(2400,"电源硬复位",true)))
        val report = linkReport(listOf(offer,changed))
        assertEquals(500L,report.toFastMs)
        assertEquals(2000L,report.cableLimitMs)
        assertEquals(1,report.resets)
        assertEquals(1,report.fallbackCount)
        assertEquals(13..13,report.pathOhms["UFCS"])
        assertEquals(84..84,report.pathOhms["VAC 路径"])
        assertNull(linkReport(listOf(frame)).toFastMs)
    }

    @Test fun recordCustomChannelsWithoutInventingMissingData() {
        val sample = TelemetrySnapshot(timestampMs = 1234, usbOnline = true, protocolType = "6", fastChargeClass = 3,
            plcRaw = "status=3", groups = mapOf("UFCS_CURR" to VotableInfo("UFCS_CURR","STEP_VOTER","Min",1500)))
        val recorded = TraceFrame.capture(sample, false, listOf(LinkEvent(1200,"阻抗",impedance=105)),
            mapOf("/sys/test" to 45.5, "/sys/none" to Double.NaN))
        assertEquals(recorded, TraceFrame.parse(recorded.json()))
        assertEquals(105.0, recorded.values[IMP])
        assertEquals("第三方", recorded.adapter)
        assertTrue(isTraceNode("/sys/test"))
        assertFalse(isTraceNode("/proc/../data"))
        assertFalse(isTraceNode("setting:test"))
        assertNull(recorded.values["/sys/none"])
        assertNull(recorded.values[USB])
    }

    @Test fun unplugRotatesSessionAndTornLastFrameDoesNotLoseHistory() {
        val db = TraceFiles(tmp.root)
        val id = db.append(frame)
        db.finish(2500, true)
        val second = db.append(frame.copy(time = 5200))
        assertEquals(listOf(second,id), db.sessions())
        File(tmp.root, "$id.jsonl").appendText("{")
        val replay = db.read(id)
        assertEquals(1, replay.unreadable)
        assertEquals(frame, replay.frames.first())
        assertEquals("供电断开", replay.frames.last().events.single().label)
    }
}
