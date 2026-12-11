package dev.chargeboard

import java.io.StringReader
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.*
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.*
import org.xml.sax.InputSource

private fun parseXML(s: String): Document {
    val factory = DocumentBuilderFactory.newInstance()
    factory.isExpandEntityReferences = false
    val builder = factory.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
    return builder.parse(InputSource(StringReader(s)))
}

private fun Element.children() =
    (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

private fun Document.xml(): String =
    StringWriter()
        .also {
            TransformerFactory.newInstance()
                .newTransformer()
                .transform(DOMSource(this), StreamResult(it))
        }
        .toString()

private fun BoardActivity.profiles() = getSharedPreferences("thermal", 0)

private fun BoardActivity.savePreset(name: String, xml: String) {
    require(name.isNotBlank() && name.length <= 80)
    profiles().edit().putString(name, xml).apply()
    render()
}

private fun BoardActivity.newPreset(xml: String, initial: String) {
    fields("预设名称", listOf("名称" to initial)) {
        val n = it.first()
        require(!profiles().contains(n)) { "已有同名预设" }
        savePreset(n, xml)
    }
}

private fun BoardActivity.editPreset(name: String, xml: String) {
    val doc = parseXML(xml)
    val policies =
        (doc.getElementsByTagName("thermalPolicyConfigItem").item(0) as? Element)
            ?.children()
            .orEmpty()
    choose("规则分类", policies.map { it.tagName }) { idx ->
        val family = policies[idx]
        val scenarios = family.children()
        choose("场景", listOf("新增场景") + scenarios.map { it.tagName }) { si ->
            if (si == 0) {
                fields("新增场景", listOf("包名或分类名" to "")) { v ->
                    require(scenarios.none { it.tagName == v[0] })
                    family.appendChild(doc.createElement(v[0]))
                    savePreset(name, doc.xml())
                }
                return@choose
            }
            val scene = scenarios[si - 1]
            val rows = scene.children().filter { it.tagName == "gear_config" }
            val levels =
                ((1..21).toList() + rows.mapNotNull { it.getAttribute("tempGear").toIntOrNull() })
                    .distinct()
                    .sorted()
            choose(
                scene.tagName,
                listOf("复制场景", "删除场景") +
                    levels.map { n ->
                        val r = rows.firstOrNull { it.getAttribute("tempGear") == n.toString() }
                        "$n 级   " +
                            (r?.getAttribute("charge")?.ifBlank { "继承" } ?: "继承") +
                            " / " +
                            (r?.getAttribute("speedChargeAdd")?.ifBlank { "继承" } ?: "继承")
                    },
            ) { gi ->
                when (gi) {
                    0 ->
                        fields("复制场景", listOf("新包名或分类名" to "")) { v ->
                            require(scenarios.none { it.tagName == v[0] })
                            val copy = doc.createElement(v[0])
                            for (i in 0 until scene.attributes.length) {
                                val a = scene.attributes.item(i)
                                copy.setAttribute(a.nodeName, a.nodeValue)
                            }
                            scene.children().forEach { copy.appendChild(it.cloneNode(true)) }
                            family.appendChild(copy)
                            savePreset(name, doc.xml())
                        }
                    1 ->
                        confirm("删除此预设中的场景", scene.tagName) {
                            family.removeChild(scene)
                            savePreset(name, doc.xml())
                        }
                    else -> {
                        val level = levels[gi - 2].toString()
                        val row = rows.firstOrNull { it.getAttribute("tempGear") == level }
                        choose("第 $level 级", listOf("修改充电字段", "删除整级规则")) { which ->
                            if (which == 1) {
                                if (row != null)
                                    confirm("删除整级规则", "这也会移除该行其他热控字段。") {
                                        scene.removeChild(row)
                                        savePreset(name, doc.xml())
                                    }
                            } else
                                fields(
                                    "第 $level 级 · 留空继承",
                                    listOf(
                                        "充电档 charge" to (row?.getAttribute("charge") ?: ""),
                                        "快充增量 speedChargeAdd" to
                                            (row?.getAttribute("speedChargeAdd") ?: ""),
                                    ),
                                ) { v ->
                                    val r =
                                        row
                                            ?: doc.createElement("gear_config").also {
                                                it.setAttribute("tempGear", level)
                                                val next =
                                                    rows.firstOrNull {
                                                        (it.getAttribute("tempGear").toIntOrNull()
                                                            ?: 0) > level.toInt()
                                                    }
                                                scene.insertBefore(it, next)
                                            }
                                    listOf("charge", "speedChargeAdd").forEachIndexed { i, attr ->
                                        if (v[i].isBlank()) r.removeAttribute(attr)
                                        else r.setAttribute(attr, v[i].toInt().toString())
                                    }
                                    savePreset(name, doc.xml())
                                }
                        }
                    }
                }
            }
        }
    }
}

private fun BoardActivity.applyNow(xml: String) {
    job({ Gateway.call("snapshot") as org.json.JSONObject }) { fresh ->
        val p = fresh.child("policy")
        val cat = p.optString("category")
        val gear = p.optInt("gear", -1)
        val doc = parseXML(xml)
        val parents =
            (doc.getElementsByTagName("thermalPolicyConfigItem").item(0) as? Element)
                ?.children()
                .orEmpty()
        val scenes =
            parents
                .flatMap { it.children() }
                .filter { it.tagName == cat || cat in it.tagName.split("-") }
        val charges =
            scenes
                .flatMap { it.children() }
                .filter { it.getAttribute("tempGear") == gear.toString() }
                .mapNotNull { it.getAttribute("charge").toIntOrNull() }
                .distinct()
        require(charges.size == 1) { "当前 $cat / $gear 级没有唯一显式充电档" }
        send("当前场景 $cat · $gear 级", listOf(node(BASE + "battery/cool_down", charges.single())))
    }
}

fun BoardActivity.thermal() {
    btn("从原厂基线新建") {
        newPreset(assets.open("thermal-stock.xml").bufferedReader().use { it.readText() }, "新预设")
    }
    btn("从设备配置新建") {
        choose("读取来源", listOf("已挂载配置", "下次开机配置")) { i ->
            job({
                Gateway.call("read_thermal", obj("name" to if (i == 0) "active" else "staged"))
                    .toString()
            }) {
                newPreset(it, "设备预设")
            }
        }
    }
    profiles().all.keys.sorted().forEach { name ->
        btn(name) {
            val xml = profiles().getString(name, "")!!
            choose(name, listOf("编辑场景与温区", "复制预设", "应用至开机槽", "请求当前场景档位", "删除预设")) {
                when (it) {
                    0 -> editPreset(name, xml)
                    1 -> newPreset(xml, name + " 副本")
                    2 ->
                        confirm("下次开机使用此预设", name) {
                            job({ Gateway.call("stage_thermal", obj("value" to xml)) }) {
                                msg("预设已暂存")
                            }
                        }
                    3 -> applyNow(xml)
                    4 ->
                        confirm("删除预设", name) {
                            profiles().edit().remove(name).apply()
                            render()
                        }
                }
            }
        }
    }
    btn("下次开机恢复原厂热控") { askOp("clear_thermal") }
    btn("其他热控配置槽位") {
        job({ Gateway.call("resources") as org.json.JSONArray }) { arr ->
            val items = arr.objects()
            choose(
                "原厂配置资源",
                items.map { it.getString("key").substringAfter("/temperature_profile/") },
            ) { i ->
                val k = items[i].getString("key")
                choose(k.substringAfterLast('/'), listOf("选择文件并启用", "关闭覆盖")) {
                    if (it == 0) pickConfig(k) else askOp("clear_resource", obj("key" to k))
                }
            }
        }
    }
    btn("导入实验性 charge.cfg") { pickConfig() }
    btn("关闭 charge.cfg 覆盖") { askOp("clear_cfg") }
    btn("选择开机驱动") {
        choose("下次开机生效", listOf("原厂驱动", "去亮屏票驱动")) {
            askOp("stage_driver", obj("value" to if (it == 0) "stock" else "led"))
        }
    }
}
