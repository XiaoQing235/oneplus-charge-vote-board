package dev.chargeboard

import android.widget.*
import org.json.*

fun BoardActivity.controlPanel() {
    val base = BASE + "battery/"
    fun c() = snap.child("control")
    card("充电上限") {
        fun limit(v: Int) {
            val f = c().optString("chg_up_limit").split(",").toMutableList()
            require(f.size == 5) { "尚未读取五字段上限" }
            val en = if (v > 0) "1" else "0"
            val pct = if (v == 0) f[1].toInt() else v
            f[0] = en
            f[1] = pct.toString()
            f[3] = minOf(f[3].toInt(), pct).toString()
            send(
                "充电上限",
                listOf(
                    node("setting:regular_charge_protection_open_power_level", pct),
                    node("setting:regular_charge_protection_switch_state", en),
                    node(BASE + "common/chg_up_limit", f.joinToString(",")),
                ),
            )
        }
        live {
            c().display("chg_up_limit") +
                " · Settings " +
                snap.child("settings").display("regular_charge_protection_open_power_level") +
                "%"
        }
        chips(listOf("80%", "85%", "90%", "95%", "关闭")) { limit(listOf(80, 85, 90, 95, 0)[it]) }
        val pct = range("自定义上限", 90, 1, 100, "%")
        btn("应用上限") { limit(pct()) }
        val recharge = range("回充门限", 80, 0, 99, "%")
        chips(listOf("启用回充", "关闭回充")) {
            send("回充门限", listOf(node(base + "rechg_soc", "${1-it},${recharge()}")))
        }
    }
    card("慢充") {
        val old = c().optString("slow_chg_en").split(",")
        fun old(i: Int, default: Int) =
            old.getOrNull(i)?.toIntOrNull()?.takeIf { it > 0 } ?: default
        val w = range("功率", old(1, 25), 1, 100, "W")
        val pc = range("比例", old(0, 100), 1, 100, "%")
        live { c().display("slow_chg_en") }
        chips(listOf("启用慢充", "一键关闭")) {
            send("慢充设置", listOf(node(base + "slow_chg_en", "${pc()},${w()},${1-it}")))
        }
    }
    card("供电路径") {
        live {
            "Settings " +
                snap.child("settings").display("bypass_charge_state") +
                " · " +
                c().display("plc") +
                "\nPLC_FORCE_BUCK " +
                snap.child("groups").child("PLC_FORCE_BUCK").child("effective").display("value")
        }
        flag("旁路供电", { snap.child("settings").optInt("bypass_charge_state") == 1 }) {
            val v = if (it) 1 else 0
            send(
                "旁路",
                listOf(node("setting:bypass_charge_state", v), group("vote", "PLC_FORCE_BUCK", v)),
            )
        }
        flag("允许充电（MMI）", { c().optInt("mmi_charging_enable") == 1 }) {
            send("充电许可", listOf(node(base + "mmi_charging_enable", if (it) 1 else 0)))
        }
        flag("OTG", { c().optInt("otg_switch") == 1 }) {
            send("OTG", listOf(node(BASE + "usb/otg_switch", if (it) 1 else 0)))
        }
        val level = range("CoolDown", c().optInt("cool_down"), 0, 27, "档")
        btn("请求当前档") { send("CoolDown", listOf(node(base + "cool_down", level()))) }
    }
    card("协议与充电泵") {
        for (g in
            listOf(
                "UFCS_DISABLE",
                "PPS_DISABLE",
                "VOOC_DISABLE",
                "PD_BOOST_DISABLE",
                "SC8547D_DISABLE:0",
                "SC8547D_DISABLE:1",
            )) {
            flag("屏蔽 " + g, { snap.child("forced").optInt(g) == 1 }) {
                send(g, listOf(group(if (it) "force" else "release", g, 1)))
            }
        }
    }
    card("整组电流与浮充电压") {
        val names =
            listOf(
                "UFCS_CURR",
                "PPS_CURR",
                "VOOC_CURR",
                "WIRED_FCC",
                "WIRED_ICL",
                "FV_MAX",
                "FV_MIN",
            )
        val pick = Spinner(this)
        pick.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        body.addView(pick)
        val value =
            EditText(this).apply {
                hint = "请求值（mA / mV）"
                inputType = 2
            }
        body.addView(value)
        val slider = range("滑动选值", 3000, 1, 10000, "mA / mV")
        chips(listOf("提交强制", "释放")) {
            val g = pick.selectedItem.toString()
            send(
                g,
                listOf(
                    group(
                        if (it == 0) "force" else "release",
                        g,
                        value.text.toString().ifBlank { slider().toString() },
                    )
                ),
            )
        }
    }
    btn("释放强制并恢复全部") {
        confirm("恢复充电状态", "先释放当前全部强制，然后恢复网关记录的初始值。") {
            job({
                val a = runCatching { Gateway.call("release_all") }
                val b = Gateway.call("restore_all")
                "释放：" + (a.exceptionOrNull()?.message ?: "完成") + "\n恢复：" + b
            }) {
                detail(it)
                sample()
            }
        }
    }
}

fun BoardActivity.syncPins(json: String) {
    io.execute {
        val r = runCatching {
            Gateway.call("save_profile", obj("name" to "board-controls", "value" to json))
        }
        if (r.isSuccess && prefs.getString("cards", "") == json)
            prefs.edit().putBoolean("cardsDirty", false).apply()
        if (r.isFailure) runOnUiThread { msg("控件已保存在本机；网关同步待重试") }
    }
}

fun BoardActivity.restorePins() {
    val local = prefs.getString("cards", "[]")!!
    if (prefs.getBoolean("cardsDirty", false)) {
        syncPins(local)
        return
    }
    io.execute {
        runCatching {
            val names = Gateway.call("profiles") as JSONArray
            if ((0 until names.length()).any { names.getString(it) == "board-controls" }) {
                val remote = Gateway.call("get_profile", obj("name" to "board-controls")).toString()
                JSONArray(remote)
                runOnUiThread {
                    if (
                        !prefs.getBoolean("cardsDirty", false) &&
                            remote != prefs.getString("cards", "[]")
                    ) {
                        prefs.edit().putString("cards", remote).apply()
                        for (i in listOf(0, 3)) if (i != page) pages[i].removeAllViews()
                        if (page == 0 || page == 3) render()
                    }
                }
            } else if (local != "[]") syncPins(local)
        }
    }
}

fun BoardActivity.updatePins() {
    val keys =
        cards()
            .objects()
            .mapNotNull { it.optJSONObject("action")?.optString("key")?.takeIf { it.isNotEmpty() } }
            .distinct()
            .take(128)
    if (keys.isEmpty() || pinsBusy) return
    pinsBusy = true
    io.execute {
        val r = runCatching {
            Gateway.call("read_batch", obj("keys" to JSONArray(keys))) as JSONObject
        }
        runOnUiThread {
            pinsBusy = false
            r.getOrNull()?.let { pinValues = it }
            if (foreground && page == 0) updates[0].toList().forEach { it() }
        }
    }
}

fun BoardActivity.pinnedInline() {
    cards().objects().forEach { c ->
        val n = c.getString("name")
        card(n) {
            val steps = c.optJSONArray("macro")
            if (steps != null) {
                btn("执行组合") { send(n, steps.objects()) }
                return@card
            }
            val a = c.getJSONObject("action")
            fun value() =
                if (a.has("key")) pinValues.child(a.getString("key")).display("value")
                else snap.child("forced").display(a.optString("group"))
            live(13) { "当前值  " + value() }
            fun submit(v: String, off: Boolean = false) {
                val request = JSONObject(a.toString()).put("value", v)
                if (off && request.optString("op") == "force") request.put("op", "release")
                if (request.optBoolean("opaque")) askOp(request.getString("op"), request)
                else send(n, listOf(request))
            }
            val hi = c.getString("high")
            val lo = c.getString("low")
            when (c.optInt("kind")) {
                0 -> flag(n, { value() == hi }) { submit(if (it) hi else lo, !it) }
                1 -> {
                    val v =
                        range(n, value().toIntOrNull() ?: lo.toInt(), lo.toInt(), hi.toInt(), "")
                    btn("应用") { submit(v().toString()) }
                }
                else -> btn("执行") { submit(hi) }
            }
        }
    }
}
