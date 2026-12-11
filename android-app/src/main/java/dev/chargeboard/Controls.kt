package dev.chargeboard

import org.json.*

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
