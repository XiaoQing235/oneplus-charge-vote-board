package dev.chargeboard

import dev.chargeboard.gateway.*
import dev.chargeboard.history.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class HealthTest {
    @Test fun rawAndUiAreIndependentAndSingleCellIsNotDual() {
        val o = jsonObj(CHG_BASE + "battery/battery_soh" to jsonObj("value" to "91"),
            CHG_BASE + "battery/battery_ui_soh" to jsonObj("value" to "96"),
            CHG_BASE + "battery/dual_cells_batt_health" to jsonObj("value" to "0"))
        val values = gaugeReading(o)
        assertEquals("91", values["battery_soh"])
        assertEquals("96", values["battery_ui_soh"])
        val metrics = HardwareRepo.parseHealth(o, "PLR110")
        assertTrue(metrics.any { "单电芯" in it.title })
        assertFalse(metrics.any { "双电芯" in it.title })
    }

    @Test fun trendAvoidsExtrapolatingAcrossGaugeReset() {
        val day = HealthDay(LocalDate.of(2026,1,1),"test",mapOf("battery_cc" to "10","battery_fcc" to "8000"),Exposure())
        val end = day.copy(date = day.date.plusDays(90), values = mapOf("battery_cc" to "160","battery_fcc" to "7850"))
        val trend = HealthTrend(listOf(day, end))
        assertEquals(-100.0, trend.per100!!, 0.01)
        val reset = end.copy(date = end.date.plusDays(1), values = mapOf("battery_cc" to "1", "charge_full" to "8300000"))
        assertEquals(8300, reset.fcc)
        val broken = HealthTrend(listOf(day,end,reset))
        assertNull(broken.per100)
        assertTrue(broken.changes.single().second.contains("回退"))
    }

    @Test fun intervalsRequireCoverage() {
        val a = TraceFrame(1,"USB","WIRED_FCC", mapOf(BATTERY to 40.0, SOC to 80.0, NET to -5.0))
        val b = a.copy(time=3601)
        val good = Exposure.between(a,b)
        assertEquals(3600L, good.hot)
        assertEquals(3600L, good.highSoc)
        assertEquals(0.005, good.dischargeWh, 0.0001)
        assertEquals(good, Exposure.parse(good.json()))
        assertEquals(Exposure(), Exposure.between(a,b.copy(time=100001)))
        assertEquals(0L, Exposure.between(a,b.copy(values=emptyMap())).energyMs)
    }
}
