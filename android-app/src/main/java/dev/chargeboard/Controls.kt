package dev.chargeboard

import com.google.android.material.materialswitch.MaterialSwitch
import org.json.*

private fun BoardActivity.toggle(title: String, enabled: Boolean?, apply: (Boolean) -> Unit) {
    val sw = MaterialSwitch(this)
    sw.text = if (enabled == null) "$title · 未读取" else title
    sw.isChecked = enabled == true
    sw.setPadding(0, dp(8), 0, dp(8))
    // The thumb represents readback. Opening a confirmation must not change it.
    sw.setOnClickListener {
        sw.isChecked = enabled == true
        apply(enabled != true)
    }
    body.addView(sw)
}

fun BoardActivity.controls() {
    val c = snap.child("control")
    val settings = snap.child("settings")
    val on = "regular_charge_protection_switch_state"
    val limit = "regular_charge_protection_open_power_level"
    heading("充电保护")
    fun chargeLimit(enable: Boolean, percent: Int) {
        val parts = c.optString("chg_up_limit").split(",").toMutableList()
        require(parts.size == 5) { "尚未读到驱动上限五字段" }
        parts[0] = if (enable) "1" else "0"
        parts[1] = percent.toString()
        parts[3] = minOf(parts[3].toInt(), percent).toString()
        send(
            "同步充电上限",
            listOf(
                node("setting:$limit", percent),
                node("setting:$on", parts[0]),
                node(BASE + "common/chg_up_limit", parts.joinToString(",")),
            ),
        )
    }
    val pct = settings.optInt(limit, 90)
    toggle(
        "充电上限 · " + settings.display(limit) + "%",
        settings.optString(on).toIntOrNull()?.let { it != 0 },
    ) {
        chargeLimit(it, pct)
    }
    btn("调整上限") {
        adjust("充电上限", pct, 1, 100, "%") {
            require(it in 1..100)
            chargeLimit(true, it)
        }
    }
    btn("回充门限") {
        choose("回充控制", listOf("设置门限", "关闭回充控制")) { mode ->
            adjust("回充电量", 80, 0, 100, "%") {
                send("回充门限", listOf(node(BASE + "battery/rechg_soc", "${1-mode},$it")))
            }
        }
    }
    btn("慢充功率与比例") {
        val a = c.optString("slow_chg_en").split(",")
        choose("慢充限流", listOf("启用", "关闭")) { mode ->
            fields(
                "慢充限流",
                listOf("功率 W" to (a.getOrNull(1) ?: "25"), "电流比例 %" to (a.getOrNull(0) ?: "100")),
            ) { v ->
                send(
                    "慢充限流",
                    listOf(
                        node(
                            BASE + "battery/slow_chg_en",
                            "${v[1].toInt()},${v[0].toInt()},${1-mode}",
                        )
                    ),
                )
            }
        }
    }
    toggle("旁路供电", settings.optString("bypass_charge_state").toIntOrNull()?.let { it != 0 }) { yes
        ->
        val v = if (yes) "1" else "0"
        send(
            "旁路与 PLC 用户请求",
            listOf(node("setting:bypass_charge_state", v), group("vote", "PLC_FORCE_BUCK", v)),
        )
    }
    toggle("许可充电（MMI）", c.optString("mmi_charging_enable").toIntOrNull()?.let { it != 0 }) {
        send("充电许可", listOf(node(BASE + "battery/mmi_charging_enable", if (it) 1 else 0)))
    }
    btn("OTG 供电") {
        choose("OTG", listOf("关闭", "开启")) {
            send("OTG 供电", listOf(node(BASE + "usb/otg_switch", it)))
        }
    }
    btn("CoolDown · " + c.display("cool_down")) {
        adjust("CoolDown", c.optInt("cool_down", 0), 0, 27, "档") {
            send("CoolDown", listOf(node(BASE + "battery/cool_down", it)))
        }
    }
    heading("协议与充电泵")
    val groups = cap.child("groups")
    listOf(
            "UFCS_DISABLE",
            "PPS_DISABLE",
            "VOOC_DISABLE",
            "PD_BOOST_DISABLE",
            "SC8547D_DISABLE:0",
            "SC8547D_DISABLE:1",
        )
        .filter { groups.has(it) }
        .forEach { g ->
            toggle(
                "屏蔽 " + g.substringBefore("_DISABLE") + g.substringAfter("_DISABLE"),
                snap.child("forced").optInt(g, 0) == 1,
            ) { yes ->
                send(g, listOf(group(if (yes) "force" else "release", g, 1)))
            }
        }
    heading("电流与浮充电压")
    listOf("UFCS_CURR", "VOOC_CURR", "PPS_CURR", "WIRED_FCC", "WIRED_ICL", "FV_MAX", "FV_MIN")
        .filter { groups.has(it) }
        .forEach { g -> btn(g) { forcePanel(g) } }
    btn("恢复本工具修改") { askOp("restore_all") }
}

fun BoardActivity.forcePanel(g: String) {
    val hint = cap.child("groups").child(g).child("suggested")
    val min = hint.optInt("min", 0)
    val max = hint.optInt("max", 10000)
    val vote = cap.child("groups").child(g).optBoolean("vote")
    val choices =
        listOf("调整强制值", "交还原厂仲裁", "查看所有来源", "固定到面板") + (if (vote) listOf("提交普通票") else emptyList())
    choose(g, choices) {
        when (it) {
            0 ->
                adjust(
                    g,
                    snap
                        .child("forced")
                        .optInt(
                            g,
                            snap.child("groups").child(g).child("effective").optInt("value", min),
                        ),
                    min,
                    max,
                    if (g.startsWith("FV_")) "mV" else hint.optString("note"),
                ) { v ->
                    send(g, listOf(group("force", g, v)))
                }
            1 -> send("释放 " + g, listOf(group("release", g)))
            2 ->
                job({ Gateway.call("votable_detail", obj("group" to g)) as JSONObject }) {
                    detail(it.optString("status"), g)
                }
            3 -> {
                val types = listOf("force", "release") + (if (vote) listOf("vote") else emptyList())
                choose("固定的投票操作", types) { i ->
                    pinEditor(
                        group(types[i], g, 1).apply {
                            if (types[i] == "vote" && g != "PLC_FORCE_BUCK") put("opaque", true)
                        }
                    )
                }
            }
            4 ->
                if (g == "PLC_FORCE_BUCK") {
                    choose("USER_VOTER", listOf("撤销", "提交")) {
                        send(g, listOf(group("vote", g, it)))
                    }
                } else {
                    fields("驱动投票入口", listOf("请求载荷" to "")) { v ->
                        askOp("vote", group("vote", g, v[0]).put("opaque", true))
                    }
                }
        }
    }
}
