package dev.chargeboard.curves

import dev.chargeboard.gateway.*
import org.json.JSONObject
import java.security.MessageDigest

private val ranges = listOf("min", "low", "mid_low", "mid", "mid_high", "high").map { "range_$it" }
private val phyRanges = listOf("0_to_50", "0_to_50_mid", "0_to_50_high", "50_to_75", "75_to_85", "85_to_90")
private val tempNames = listOf("little_cold", "cool", "little_cool", "little_cool_high", "normal_low_pre",
    "normal_low", "normal_high", "warm")

val CurveBranch.phy get() = protocol == "VOOC" || protocol == "SUPERVOOC"
val CurveBranch.indexed get() = socBounds.size == grid.size + 1 &&
    tempBoundsDeciC.size == grid.first().size + 1 && tempType in 0..1
val CurveBranch.cells get() = grid.indices.flatMap { i -> grid[i].indices.map { j -> i to j } }
fun CurveBranch.steps(cell: Pair<Int,Int>) = grid[cell.first][cell.second]
fun CurveBranch.peak(cell: Pair<Int,Int>) = steps(cell).maxOfOrNull { it.currentMa }?.toInt()
fun CurveBranch.rowLabel(i: Int) =
    if (socBounds.size == grid.size + 1) "${socBounds[i] + if (i > 0) 1 else 0}–${socBounds[i+1]}%"
    else rowNames[i].replace("_to_", "–").replace("range_", "")
fun CurveBranch.tempLabel(j: Int) =
    if (tempBoundsDeciC.size == grid.first().size + 1) "${tempBoundsDeciC[j] / 10.0}–${tempBoundsDeciC[j+1] / 10.0}℃"
    else columnNames[j].removePrefix("strategy_temp_")
fun CurveBranch.locate(soc: Int?, shell: Double?, battery: Double?) =
    if (indexed) HardwareRepo.findActiveCurveCell(this, soc, if (tempType == 0) battery else shell) else null

fun CurveBranch.fingerprint(): String {
    val bytes = "$id|$socBounds|$tempBoundsDeciC|$rowNames|$columnNames|$tempType|$grid".toByteArray()
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

fun CurveBranch.differences(other: CurveBranch): String {
    if (!indexed || !other.indexed || socBounds != other.socBounds ||
        tempBoundsDeciC != other.tempBoundsDeciC || tempType != other.tempType)
        return "分区或温度来源不同，无法直接逐格比较"
    val missing = cells.count { steps(it).isEmpty() || other.steps(it).isEmpty() }
    val same = cells.count { steps(it).isNotEmpty() && steps(it) == other.steps(it) }
    return "${cells.size} 格 · 一致 $same · 差异 ${cells.size - missing - same} · 缺失 $missing"
}

data class DeviceCurves(val branches: List<CurveBranch>, val skipped: Int, val warnings: List<String>)

object CurveLibrary {
    private fun integers(obj: JSONObject, key: String): List<Int> {
        val a = obj.optJSONArray(key) ?: return emptyList()
        return List(a.length()) { a.getInt(it) }
    }

    fun parse(data: JSONObject): DeviceCurves {
        val warnings = mutableListOf<String>()
        val tables = data.getJSONArray("tables").objects().mapNotNull { o ->
            runCatching { parseTable(o.getString("path"), o.getJSONObject("fields")) }.getOrElse {
                warnings += "${o.optString("path").substringAfterLast('/')} · ${it.message}"
                null
            }
        }
        return DeviceCurves(tables, data.optInt("skipped"), warnings)
    }

    private fun parseTable(path: String, fields: JSONObject): CurveBranch {
        val name = path.substringAfterLast('/')
        val protocol = when (name.substringBefore('_')) {
            "ufcs" -> "UFCS"; "pps" -> "PPS"; "vooc" -> "VOOC"; "svooc" -> "SUPERVOOC"
            else -> error("未知协议")
        }
        val phy = protocol.endsWith("VOOC")
        val adapter = when {
            phy -> null
            "_oplus_" in name -> "原厂"
            "_third_" in name -> "第三方"
            else -> error("未知分支")
        }
        val paths = fields.keys().asSequence().filter { it.startsWith("strategy_soc_") && "/strategy_temp_" in it }.toList()
        val rowKeys = paths.map { it.substringBefore('/').removePrefix("strategy_soc_") }.distinct()
        val colKeys = paths.map { it.substringAfter("/strategy_temp_") }.distinct()
        require(rowKeys.isNotEmpty() && colKeys.isNotEmpty()) { "没有可读台阶" }
        val knownRows = if (phy) phyRanges else ranges
        val rows = if (!phy && ranges.containsAll(rowKeys)) ranges
            else knownRows.filter { it in rowKeys } + (rowKeys - knownRows.toSet()).sorted()
        val cols = tempNames.filter { it in colKeys } + (colKeys - tempNames.toSet()).sorted()
        fun bounds(key: String, size: Int): List<Int> =
            integers(fields, key).takeIf { a -> a.size == size + 1 && a.zipWithNext().all { it.first < it.second } }.orEmpty()
        val knownGrid = knownRows.containsAll(rows) && tempNames.containsAll(cols)
        val soc = if (knownGrid) bounds(if (phy) "oplus_spec,soc_range" else "oplus,soc_range", rows.size) else emptyList()
        val temp = if (knownGrid) bounds("oplus,temp_range", cols.size) else emptyList()
        val tempType = integers(fields, "oplus,temp_type").singleOrNull() ?: if (phy) 0 else 1
        val grid = rows.map { r ->
            cols.map { c ->
                val values = integers(fields, "strategy_soc_$r/strategy_temp_$c")
                require(values.size % 5 == 0) { "$r/$c 长度不是五元组" }
                values.chunked(5).map { raw ->
                    val a = raw.map(Int::toLong)
                    // AP VOOC PHY uses 100 mA steps, exit, target time and a separate counter.
                    val step = if (phy) CurveTuple(0, a[0], a[1] * 100, a[2], a[3], a[4])
                        else CurveTuple(a[0], a[1], a[2], a[3], a[4])
                    require(step.cutoffMv > 0 && step.currentMa in 1..Int.MAX_VALUE.toLong() &&
                        step.holdSec >= 0 && (phy || step.targetMv > 0)) { "$r/$c 台阶数据无效" }
                    step
                }
            }
        }
        return CurveBranch(path, listOfNotNull(protocol, adapter).joinToString(" "), soc, temp, grid, protocol,
            adapter, path, rows, cols, tempType)
    }

    fun choose(branches: Collection<CurveBranch>, snap: TelemetrySnapshot): CurveBranch? {
        if (!snap.usbOnline) return null
        val matches = branches.filter { it.protocol == snap.activeProtocolLabel && (it.phy || it.adapter == snap.adapterKind) }
        val live = matches.filter { it.path != null }
        return if (live.isEmpty()) matches.singleOrNull() else live.singleOrNull()
    }
}
