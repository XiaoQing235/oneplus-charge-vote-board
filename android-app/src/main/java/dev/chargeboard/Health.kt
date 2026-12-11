package dev.chargeboard

import android.widget.*
import org.json.*

private val telemetry =
    linkedMapOf(
        "循环次数" to
            listOf("/sys/class/power_supply/battery/cycle_count", BASE + "battery/battery_cc"),
        "电池健康 SOH" to listOf(BASE + "battery/battery_soh", BASE + "battery/battery_ui_soh"),
        "满充容量" to
            listOf(BASE + "battery/battery_fcc", "/sys/class/power_supply/battery/charge_full"),
        "设计容量" to
            listOf(
                BASE + "battery/design_capacity",
                "/sys/class/power_supply/battery/charge_full_design",
            ),
        "双电芯状态" to listOf(BASE + "battery/dual_cells_batt_health"),
        "Type-C 接口温度" to listOf(BASE + "usb/usbtemp_value", "/sys/class/power_supply/usb/temp"),
        "USB 热敏电压 · 左 / 右" to listOf(BASE + "usb/usbtemp_volt_l", BASE + "usb/usbtemp_volt_r"),
        "故障位" to listOf(BASE + "battery/battery_notify_code"),
    )
private val faults =
    listOf(
        "",
        "充电器过压",
        "充电器低压",
        "电池过热",
        "电池低温",
        "电池未连接",
        "电池过压",
        "电池已满",
        "充电电流告警",
        "充电超时",
        "高温区满充",
        "低温区满充",
        "",
        "",
        "第三方电池满充",
        "短路检测 CV 异常",
        "短路检测满充异常 2",
        "短路检测满充异常 3",
        "短路动态异常 4",
        "短路动态异常 5",
        "充电器终止",
        "电量计 I²C 异常",
        "",
        "快充异常结束",
        "MOS 开路",
        "电流不平衡",
        "电量计停滞",
        "SOC 跳变",
        "防膨胀预警",
        "防膨胀异常",
        "快充检测失败",
    )

fun BoardActivity.health() {
    val table = label("正在读取健康档案")
    body.addView(table)
    job({
        Gateway.call("read_batch", obj("keys" to JSONArray(telemetry.values.flatten())))
            as JSONObject
    }) { data ->
        table.text =
            telemetry
                .map { (title, keys) ->
                    val vals =
                        keys.mapNotNull { k ->
                            data
                                .child(k)
                                .optString("value")
                                .takeIf { it.isNotBlank() }
                                ?.let { v ->
                                    when {
                                        title == "故障位" -> {
                                            val n =
                                                runCatching { java.lang.Long.decode(v) }.getOrNull()
                                            if (n == null) v
                                            else if (n == 0L) "无告警"
                                            else
                                                (0..31)
                                                    .filter { n and (1L shl it) != 0L }
                                                    .joinToString("、") {
                                                        faults.getOrNull(it)?.ifBlank { "位 $it" }
                                                            ?: "位 $it"
                                                    }
                                        }
                                        k.endsWith("charge_full") ||
                                            k.endsWith("charge_full_design") -> "$v µAh"
                                        k.endsWith("battery_fcc") ||
                                            k.endsWith("design_capacity") -> "$v mAh"
                                        else -> v
                                    }
                                }
                        }
                    title + "    " + (if (vals.isEmpty()) "未上报" else vals.joinToString(" / "))
                }
                .joinToString("\n")
    }
    heading("UFCS 曲线")
    val curves = JSONObject(assets.open("curves.json").bufferedReader().use { it.readText() })
    val grid = column()
    val select = Spinner(this)
    select.adapter =
        ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("原厂适配器", "第三方适配器"))
    body.addView(select)
    body.addView(grid)
    fun draw(branch: String) {
        grid.removeAllViews()
        val data = curves.getJSONObject(branch)
        val rows = data.getJSONArray("rows")
        val soc = data.getJSONArray("soc")
        val temp = data.getJSONArray("temp")
        val b = snap.child("battery")
        val pct = b.optInt("capacity", -1)
        val t = if (snap.isNull("shell_mC")) Int.MIN_VALUE else snap.getInt("shell_mC") / 100
        val si =
            (0 until soc.length() - 1).firstOrNull {
                pct >= soc.getInt(0) && pct <= soc.getInt(it + 1)
            }
        val ti =
            (0 until temp.length() - 1).firstOrNull {
                t >= temp.getInt(0) && t < temp.getInt(it + 1)
            }
        for (i in 0 until rows.length()) {
            grid.addView(label("SOC " + soc.getInt(i) + "–" + soc.getInt(i + 1) + " %"))
            val row = rows.getJSONArray(i)
            val strip = LinearLayout(this)
            val scroll = HorizontalScrollView(this)
            scroll.addView(strip)
            grid.addView(scroll)
            for (j in 0 until row.length()) {
                val tuples = row.getJSONArray(j)
                val current = i == si && j == ti
                strip.addView(
                    Button(this).apply {
                        text =
                            (if (current) "● " else "") +
                                "${temp.getDouble(j)/10}–${temp.getDouble(j+1)/10}°"
                        isSelected = current
                        setOnClickListener {
                            detail(
                                (0 until tuples.length()).joinToString("\n") {
                                    (it + 1).toString() + "   " + tuples.getJSONArray(it).toString()
                                },
                                "母线 mV / 电池 mV / 母线 mA / 退出标志 / 时间",
                            )
                        }
                    }
                )
            }
        }
    }
    var previous = Pair(snap.child("battery").optInt("capacity"), snap.optInt("shell_mC"))
    refreshCurve = {
        val now = Pair(snap.child("battery").optInt("capacity"), snap.optInt("shell_mC"))
        if (now != previous) {
            previous = now
            draw(if (select.selectedItemPosition == 0) "oplus" else "third")
        }
    }
    select.onItemSelectedListener =
        object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(p: AdapterView<*>?) {}

            override fun onItemSelected(
                p: AdapterView<*>?,
                v: android.view.View?,
                pos: Int,
                id: Long,
            ) {
                draw(if (pos == 0) "oplus" else "third")
            }
        }
}
