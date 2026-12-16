package dev.chargeboard

import dev.chargeboard.curves.*
import dev.chargeboard.gateway.*
import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class CurvesTest {
    private fun device(name: String, fields: org.json.JSONObject) = CurveLibrary.parse(jsonObj("tables" to
        JSONArray().put(jsonObj("path" to "soc/phy/$name", "fields" to fields))))
    private val stock = HardwareRepo.parseCurves(File("../reference/curves.json").readText())

    @Test fun completeStockMatrixChecksBoundariesAndBranches() {
        val a = stock.getValue("oplus")
        assertEquals(42, a.cells.size)
        assertEquals(411, stock.values.sumOf { it.grid.flatten().sumOf { cell -> cell.size } })
        assertEquals(0 to 4, a.locate(20, 21.0, null))
        assertEquals(1 to 5, a.locate(21, 35.0, null))
        assertNull(a.locate(91, 25.0, null))
        assertNull(a.locate(80, 51.0, null))
        val s = TelemetrySnapshot(usbOnline = true, protocolType = "6", fastChargeClass = 3)
        assertEquals("third", CurveLibrary.choose(stock.values, s)?.id)
        assertNull(CurveLibrary.choose(stock.values, s.copy(fastChargeClass = 0)))
        assertTrue(a.differences(stock.getValue("third")).contains("差异 24"))
    }

    @Test fun deviceTablesHaveProtocolSpecificLayoutsAndTemperatureSources() {
        val fields = jsonObj("oplus,soc_range" to JSONArray(listOf(0,20,35,55,75,85,90)),
            "oplus,temp_range" to JSONArray(listOf(-5,350)), "oplus,temp_type" to JSONArray(listOf(0)),
            "strategy_soc_range_min/strategy_temp_normal_low" to JSONArray(listOf(11000,4200,4500,3,30)))
        val p = device("pps_charge_third_strategy",fields).branches.single()
        assertEquals(4500, p.peak(0 to 0))
        assertNull(p.locate(40, 22.0, 26.0))
        assertEquals(0 to 0, p.locate(10, 48.0, 26.0))
        val key = "strategy_soc_0_to_50/strategy_temp_cool"
        val phy = device("svooc_charge_strategy",jsonObj(key to JSONArray(listOf(4200,65,1,60,0)))).branches.single()
        assertEquals(6500, phy.peak(0 to 0))
        assertEquals(4200L, phy.steps(0 to 0).single().cutoffMv)
        assertFalse(phy.indexed)
        assertNull(phy.locate(30, 5.0, 8.0))
        assertTrue(device("vooc_charge_strategy", jsonObj(key to JSONArray(listOf(1,2)))).warnings.isNotEmpty())
    }
}
