package dev.chargeboard

import android.content.Intent
import android.view.View
import android.widget.*
import org.json.*
import org.w3c.dom.Element

private val games =
    linkedMapOf(
        "tencent.tmgp.sgame" to "王者荣耀",
        "mihoyo.yuanshen" to "原神",
        "genshinimpact" to "原神",
        "mihoyo.hkrpg" to "崩坏：星穹铁道",
        "starrail" to "崩坏：星穹铁道",
        "kurogame" to "鸣潮",
        "tencent.tmgp.pubgmhd" to "和平精英",
        "launcher" to "桌面",
        "common_config" to "普通应用",
    )

private fun sceneName(s: String) = games.entries.firstOrNull { s.contains(it.key, true) }?.value

fun BoardActivity.spinner(items: List<String>, update: (Int) -> Unit): Spinner {
    val v = Spinner(this)
    v.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
    v.onItemSelectedListener =
        object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(p: AdapterView<*>?) {}

            override fun onItemSelected(p: AdapterView<*>?, w: View?, i: Int, id: Long) {
                update(i)
            }
        }
    body.addView(v)
    return v
}

fun BoardActivity.importPreset(xml: String) {
    parseXML(xml)
    newPreset(xml, "导入预设")
}

fun BoardActivity.templatePanel() {
    card("快速模板") {
        chips(listOf("原厂", "均衡 12 档", "0.5.0 方案", "游戏全速")) { idx ->
            val d =
                parseXML(assets.open("thermal-stock.xml").bufferedReader().use { it.readText() })
            val rows = d.getElementsByTagName("gear_config")
            for (i in 0 until rows.length) {
                val row = rows.item(i) as Element
                val parent = row.parentNode as? Element ?: continue
                val gear = row.getAttribute("tempGear").toIntOrNull() ?: continue
                val charge =
                    when (idx) {
                        1 -> if (parent.tagName == "common_config" && gear in 2..3) 12 else null
                        2 ->
                            if (parent.tagName == "common_config")
                                mapOf(2 to 0, 3 to 0, 4 to 0, 5 to 7, 6 to 5, 7 to 3)[gear]
                            else null
                        3 -> if (sceneName(parent.tagName) in games.values.take(7)) 0 else null
                        else -> null
                    }
                if (charge != null) {
                    row.setAttribute("charge", charge.toString())
                    row.setAttribute("speedChargeAdd", "0")
                }
            }
            newPreset(d.xml(), listOf("原厂", "均衡", "0.5.0", "游戏全速")[idx])
        }
        btn("导入 XML") {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*"),
                41,
            )
        }
    }
}

fun BoardActivity.xmlEditor() {
    val names = profiles().all.keys.sorted()
    if (names.isEmpty()) return
    val panel = column()
    spinner(names) { i ->
        val name = names[i]
        val xml = profiles().getString(name, "") ?: return@spinner
        val d = parseXML(xml)
        val families =
            (d.getElementsByTagName("thermalPolicyConfigItem").item(0) as? Element)
                ?.children()
                .orEmpty()
        val scenes =
            families
                .flatMap { it.children() }
                .sortedWith(
                    compareBy(
                        { sceneName(it.tagName) == null },
                        { sceneName(it.tagName) },
                        { it.tagName },
                    )
                )
        val original = body
        body = panel
        panel.removeAllViews()
        try {
            chips(listOf("暂存开机", "请求当前档", "导出", "复制", "删除")) {
                when (it) {
                    0 ->
                        confirm("应用开机配置", name) {
                            job({ Gateway.call("stage_thermal", obj("value" to d.xml())) }) {
                                msg("已暂存")
                            }
                        }
                    1 -> applyNow(d.xml())
                    2 -> {
                        xmlExport = d.xml()
                        startActivityForResult(
                            Intent(Intent.ACTION_CREATE_DOCUMENT)
                                .setType("application/xml")
                                .putExtra(Intent.EXTRA_TITLE, name + ".xml"),
                            42,
                        )
                    }
                    3 -> newPreset(d.xml(), name + " 副本")
                    4 ->
                        confirm("删除预设", name) {
                            profiles().edit().remove(name).apply()
                            render()
                        }
                }
            }
            btn("管理场景或添加自定义节点") { editPreset(name, d.xml()) }
            val rows = column()
            spinner(scenes.map { (sceneName(it.tagName)?.plus(" · ") ?: "") + it.tagName }) { j ->
                val scene = scenes[j]
                rows.removeAllViews()
                for (grade in 1..21) {
                    val row =
                        scene.children().firstOrNull {
                            it.tagName == "gear_config" &&
                                it.getAttribute("tempGear") == grade.toString()
                        }
                    val v =
                        label(
                            "$grade 级    charge  " +
                                (row?.getAttribute("charge")?.ifBlank { "继承" } ?: "继承") +
                                "    增量  " +
                                (row?.getAttribute("speedChargeAdd")?.ifBlank { "继承" } ?: "继承")
                        )
                    rows.addView(v)
                    v.setOnClickListener {
                        fields(
                            "$grade 级 · 留空继承",
                            listOf(
                                "charge" to (row?.getAttribute("charge") ?: ""),
                                "speedChargeAdd" to (row?.getAttribute("speedChargeAdd") ?: ""),
                            ),
                        ) { values ->
                            val parsed = values.map { if (it.isBlank()) null else it.toInt() }
                            val el =
                                row
                                    ?: d.createElement("gear_config").also {
                                        it.setAttribute("tempGear", grade.toString())
                                        scene.insertBefore(
                                            it,
                                            scene.children().firstOrNull { x ->
                                                (x.getAttribute("tempGear").toIntOrNull() ?: 0) >
                                                    grade
                                            },
                                        )
                                    }
                            listOf("charge", "speedChargeAdd").forEachIndexed { k, attr ->
                                if (parsed[k] == null) el.removeAttribute(attr)
                                else el.setAttribute(attr, parsed[k].toString())
                            }
                            profiles().edit().putString(name, d.xml()).apply()
                            v.text =
                                "$grade 级    charge  " +
                                    values[0].ifBlank { "继承" } +
                                    "    增量  " +
                                    values[1].ifBlank { "继承" }
                            msg("已保存 " + name)
                        }
                    }
                }
            }
            panel.addView(rows)
        } finally {
            body = original
        }
    }
    body.addView(panel)
}

fun BoardActivity.diagnosticTools() {
    card("设备诊断") {
        chips(listOf("内核充电日志", "属性", "电源服务", "温控服务")) { i ->
            when (i) {
                0 -> job({ Gateway.call("dmesg_charge") }) { detail(it.toString(), "充电日志") }
                1 ->
                    fields("系统属性", listOf("充电 / 热控 / 硬件属性" to "ro.hardware")) { v ->
                        job({ Gateway.call("getprop", obj("key" to v[0])) }) {
                            detail(it.toString())
                        }
                    }
                else ->
                    job({
                        Gateway.call(
                            "read_batch",
                            obj(
                                "keys" to
                                    JSONArray(
                                        listOf(if (i == 2) "dump:power" else "dump:thermalservice")
                                    )
                            ),
                        )
                    }) {
                        detail(it.toString())
                    }
            }
        }
        chips(listOf("System", "Global", "Secure")) {
            browse("settings:" + listOf("system", "global", "secure")[it])
        }
    }
}

fun BoardActivity.matrix() {
    val curves = JSONObject(assets.open("curves.json").bufferedReader().use { it.readText() })
    var branch = "oplus"
    var selected: Pair<Int, Int>? = null
    var pinned = false
    val matrix = column()
    val tuple = label("", 15)
    val buttons = mutableListOf<Button>()
    val rangeText = label("", 14)
    fun active(): Pair<Int, Int>? {
        val d = curves.getJSONObject(branch)
        val s = d.getJSONArray("soc")
        val t = d.getJSONArray("temp")
        val pct = snap.child("battery").optInt("capacity", -1)
        val shell = snap.optDouble("shell_mC") / 100
        val i = (0..5).firstOrNull { pct >= s.getInt(0) && pct <= s.getInt(it + 1) } ?: return null
        val j =
            (0..6).firstOrNull { shell >= t.getDouble(it) && shell < t.getDouble(it + 1) }
                ?: return null
        return i to j
    }
    fun show() {
        val d = curves.getJSONObject(branch)
        val a = active()
        val sel = (if (pinned) selected else a) ?: selected ?: Pair(0, 0)
        selected = sel
        val s = d.getJSONArray("soc")
        val t = d.getJSONArray("temp")
        rangeText.text =
            "所选 SOC " +
                s.getInt(sel.first) +
                "–" +
                s.getInt(sel.first + 1) +
                "%  /  " +
                t.getDouble(sel.second) / 10 +
                "–" +
                t.getDouble(sel.second + 1) / 10 +
                " ℃"
        buttons.forEachIndexed { k, b ->
            val p = k / 7 to k % 7
            b.text = if (p == a) "●" else if (p == sel) "◇" else "·"
            b.isSelected = p == sel
            b.contentDescription = "SOC 区 ${p.first+1} 温区 ${p.second+1}"
        }
        val list = d.getJSONArray("rows").getJSONArray(sel.first).getJSONArray(sel.second)
        tuple.text = (0 until list.length()).joinToString("\n") { list.getJSONArray(it).toString() }
    }
    chips(listOf("原厂", "第三方", "跟随实时")) {
        if (it < 2) branch = if (it == 0) "oplus" else "third"
        pinned = false
        show()
    }
    body.addView(matrix)
    fun axis(row: LinearLayout, text: String) {
        row.addView(
            label(text, 10).apply {
                gravity = android.view.Gravity.CENTER
                isSingleLine = true
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
    }
    val header = LinearLayout(this)
    axis(header, "SOC")
    val dt = curves.getJSONObject("oplus").getJSONArray("temp")
    for (j in 0..6) axis(header, (dt.getDouble(j) / 10).toInt().toString() + "°+")
    matrix.addView(header)
    for (i in 0..5) {
        val r = LinearLayout(this)
        matrix.addView(r)
        axis(r, "≤" + curves.getJSONObject(branch).getJSONArray("soc").getInt(i + 1) + "%")
        for (j in 0..6) {
            val b =
                Button(this).apply {
                    minimumWidth = 0
                    minWidth = 0
                    setPadding(0, 0, 0, 0)
                    setOnClickListener {
                        selected = i to j
                        pinned = true
                        show()
                    }
                }
            buttons.add(b)
            r.addView(b, LinearLayout.LayoutParams(0, dp(38), 1f))
        }
    }
    body.addView(rangeText)
    body.addView(tuple)
    watch { show() }
    val comparison = label("")
    btn("与本机设备树对比") {
        val sel = selected ?: return@btn
        val loc =
            "/sys/firmware/devicetree/base/soc/oplus,ufcs_charge/ufcs_charge_" +
                branch +
                "_strategy/strategy_soc_range_" +
                listOf("min", "low", "mid_low", "mid", "mid_high", "high")[sel.first] +
                "/strategy_temp_" +
                listOf(
                    "little_cold",
                    "cool",
                    "little_cool",
                    "little_cool_high",
                    "normal_low",
                    "normal_high",
                    "warm",
                )[sel.second]
        val rows =
            curves
                .getJSONObject(branch)
                .getJSONArray("rows")
                .getJSONArray(sel.first)
                .getJSONArray(sel.second)
        val expected =
            (0 until rows.length()).flatMap { i ->
                val v = rows.getJSONArray(i)
                (0 until v.length()).map { v.getLong(it) }
            }
        job({ Gateway.call("read_dt", obj("key" to loc)) as JSONObject }) {
            val u = it.getJSONArray("u32")
            comparison.text =
                (if ((0 until u.length()).map { u.getLong(it) } == expected) "一致" else "存在差异") +
                    " · " +
                    loc.substringAfter("soc/") +
                    "\n" +
                    u.toString()
        }
    }
    body.addView(comparison)
}
