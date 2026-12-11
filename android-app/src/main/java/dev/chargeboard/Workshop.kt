package dev.chargeboard

import org.json.*

fun BoardActivity.cards() = JSONArray(prefs.getString("cards", "[]"))

private fun BoardActivity.saveCards(a: List<JSONObject>) {
    val json = JSONArray(a).toString()
    prefs.edit().putString("cards", json).putBoolean("cardsDirty", true).apply()
    syncPins(json)
    if (pages.isNotEmpty()) pages[0].removeAllViews()
    render()
}

fun BoardActivity.pinEditor(action: JSONObject, idx: Int = -1) {
    val all = cards().objects().toMutableList()
    val old = all.getOrNull(idx) ?: JSONObject()
    choose("控件类型", listOf("开关", "滑块", "一键动作")) { kind ->
        fields(
            "面板控件",
            listOf(
                "显示名称" to
                    old.optString(
                        "name",
                        action.optString("group", action.optString("key").substringAfterLast('/')),
                    ),
                "开启值 / 最大值 / 动作值" to old.optString("high", "1"),
                "关闭值 / 最小值" to old.optString("low", "0"),
            ),
        ) { v ->
            require(v[0].isNotBlank())
            if (kind == 1) {
                require(v[1].toInt() > v[2].toInt())
            }
            val card =
                obj(
                    "name" to v[0],
                    "kind" to kind,
                    "high" to v[1],
                    "low" to v[2],
                    "action" to action,
                )
            if (idx < 0) all.add(card) else all[idx] = card
            saveCards(all)
        }
    }
}

private fun BoardActivity.runCard(c: JSONObject) {
    if (c.has("macro")) {
        send(c.getString("name"), c.getJSONArray("macro").objects())
        return
    }
    val a = c.getJSONObject("action")
    val hi = c.getString("high")
    val lo = c.getString("low")
    val n = c.getString("name")
    fun run(v: String, off: Boolean = false) {
        val op = JSONObject(a.toString()).put("value", v)
        if (off && op.optString("op") == "force") op.put("op", "release")
        if (op.optBoolean("opaque")) askOp(op.getString("op"), op) else send(n, listOf(op))
    }
    when (c.getInt("kind")) {
        0 -> choose(n, listOf("开启", "关闭")) { run(if (it == 0) hi else lo, off = it == 1) }
        1 -> adjust(n, lo.toInt(), lo.toInt(), hi.toInt(), "") { run(it.toString()) }
        else -> run(hi)
    }
}

fun BoardActivity.pins() {
    val a = cards().objects()
    if (a.isNotEmpty()) heading("我的面板")
    a.forEach { c -> btn(c.getString("name")) { runCard(c) } }
}

fun BoardActivity.browse(k: String) {
    job({ Gateway.call("list_dir", obj("key" to k)) as JSONArray }) { arr ->
        val items = arr.objects()
        choose(
            k.substringAfterLast('/'),
            items.map {
                (if (it.optBoolean("directory")) "▸ " else "") +
                    it.optString("key").substringAfterLast('/').removePrefix("setting:")
            },
        ) { i ->
            val r = items[i]
            val key = r.getString("key")
            if (r.optBoolean("directory")) browse(key)
            else if (key.startsWith("/sys/firmware/devicetree/"))
                job({ Gateway.call("read_dt", obj("key" to key)) }) {
                    detail(it.toString(), key.substringAfterLast("/"))
                }
            else inspectNode(key, r.optBoolean("write"))
        }
    }
}

private fun BoardActivity.inspectNode(k: String, writable: Boolean) {
    val actions = mutableListOf("读取")
    if (writable) actions.addAll(listOf("写入并核对", "发送命令型写入", "固定到面板"))
    choose(k.substringAfterLast('/'), actions) {
        when (it) {
            0 ->
                job({
                    Gateway.call("read_batch", obj("keys" to JSONArray(listOf(k)))) as JSONObject
                }) {
                    detail(it.child(k).toString(2), k)
                }
            1,
            2 -> {
                val opaque = it == 2
                fields("写入 " + k.substringAfterLast('/'), listOf("值" to "")) { v ->
                    val q = obj("key" to k, "value" to v.first(), "opaque" to opaque)
                    confirm(
                        "确认写入",
                        if (opaque) "此接口可能只接收命令。网关记录原始读数，无法自动还原副作用。" else k + " ← " + v.first(),
                    ) {
                        job({ Gateway.call("write_raw", q) }) { detail(it.toString(), "回执") }
                    }
                }
            }
            3 ->
                choose("固定写入方式", listOf("可回读写入", "命令型写入")) { i ->
                    pinEditor(node(k, 1).put("opaque", i == 1))
                }
        }
    }
}

private fun BoardActivity.macro(existing: Int = -1) {
    val all = cards().objects().toMutableList()
    val buttons = all.filter { it.has("action") && !it.child("action").optBoolean("opaque") }
    if (buttons.isEmpty()) {
        msg("先从节点或投票器固定一个控件")
        return
    }
    val actions =
        if (existing >= 0) all[existing].getJSONArray("macro").objects().toMutableList()
        else mutableListOf()
    fun edit() {
        choose(
            "宏 · " + actions.size + " 步",
            listOf("完成并保存", "移除末步") + buttons.map { it.getString("name") },
        ) { i ->
            when (i) {
                0 -> {
                    require(actions.isNotEmpty())
                    fields(
                        "保存宏",
                        listOf("名称" to if (existing >= 0) all[existing].getString("name") else ""),
                    ) { v ->
                        require(v[0].isNotBlank())
                        val c = obj("name" to v[0], "macro" to JSONArray(actions))
                        if (existing < 0) all.add(c) else all[existing] = c
                        saveCards(all)
                    }
                }
                1 -> {
                    if (actions.isNotEmpty()) actions.removeAt(actions.lastIndex)
                    edit()
                }
                else -> {
                    val c = buttons[i - 2]
                    fields(c.getString("name"), listOf("本步数值" to c.getString("high"))) { v ->
                        actions.add(
                            JSONObject(c.getJSONObject("action").toString()).put("value", v[0])
                        )
                        edit()
                    }
                }
            }
        }
    }
    edit()
}

fun BoardActivity.workshop() {
    automationPanel()
    diagnosticTools()
    btn("浏览投票器 · " + cap.child("groups").length() + " 组") {
        val g = cap.child("groups").keys().asSequence().sorted().toList()
        choose("投票器", g) { forcePanel(g[it]) }
    }
    btn("浏览硬件与 Settings") {
        val a = cap.optJSONArray("domains") ?: JSONArray()
        val dirs = (0 until a.length()).map { a.getString(it) } + "settings"
        choose("设备域", dirs) {
            val k = dirs[it]
            if (k == "/proc/shell-temp") inspectNode(k, false) else browse(k)
        }
    }
    btn("添加充电 Settings 键") {
        fields("Settings.System", listOf("配置键名称" to "")) { v ->
            val k = "setting:" + v[0]
            job({ Gateway.call("inspect", obj("key" to k)) }) { inspectNode(k, true) }
        }
    }
    btn("新建组合宏") { macro() }
    val all = cards().objects().toMutableList()
    all.forEachIndexed { i, c ->
        btn(c.getString("name")) {
            choose("管理控件", listOf("执行", "编辑", "上移", "下移", "删除")) {
                when (it) {
                    0 -> runCard(c)
                    1 -> if (c.has("macro")) macro(i) else pinEditor(c.getJSONObject("action"), i)
                    2 ->
                        if (i > 0) {
                            java.util.Collections.swap(all, i, i - 1)
                            saveCards(all)
                        }
                    3 ->
                        if (i < all.lastIndex) {
                            java.util.Collections.swap(all, i, i + 1)
                            saveCards(all)
                        }
                    4 ->
                        confirm("删除控件", c.getString("name")) {
                            all.removeAt(i)
                            saveCards(all)
                        }
                }
            }
        }
    }
    btn("查看事务记录") { job({ Gateway.call("journal") }) { detail(it.toString(), "事务记录") } }
}
