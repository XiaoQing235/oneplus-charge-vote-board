package dev.chargeboard.thermal

import java.io.StringReader
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource

data class ThermalGearRow(
    val gear: Int,
    val charge: Int?,
    val speedChargeAdd: Int?,
    val existsInXml: Boolean,
)

data class ThermalSceneSummary(
    val familyName: String,
    val tagName: String,
    val displayName: String,
    val isKnownGameOrSystem: Boolean,
    val explicitGearCount: Int,
)

object ThermalParser {

    private val knownScenes = linkedMapOf(
        "tencent.tmgp.sgame" to "王者荣耀",
        "mihoyo.yuanshen" to "原神",
        "genshinimpact" to "原神",
        "mihoyo.hkrpg" to "崩坏：星穹铁道",
        "starrail" to "崩坏：星穹铁道",
        "mihoyo.nap" to "绝区零",
        "kurogame" to "鸣潮",
        "tencent.tmgp.pubgmhd" to "和平精英",
        "tencent.lolm" to "英雄联盟手游",
        "launcher" to "系统桌面",
        "common_config" to "通用应用基线",
    )

    private val gameLabels = setOf("王者荣耀", "原神", "崩坏：星穹铁道", "绝区零", "鸣潮", "和平精英", "英雄联盟手游")

    fun friendlyName(tag: String): String? =
        knownScenes.entries.firstOrNull { tag.contains(it.key, ignoreCase = true) }?.value

    fun parse(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isExpandEntityReferences = false
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        return builder.parse(InputSource(StringReader(xml)))
    }

    fun serialize(doc: Document): String =
        StringWriter().also {
            TransformerFactory.newInstance()
                .newTransformer()
                .transform(DOMSource(doc), StreamResult(it))
        }.toString()

    fun Element.childElements(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    fun policyFamilies(doc: Document): List<Element> =
        (doc.getElementsByTagName("thermalPolicyConfigItem").item(0) as? Element)
            ?.childElements().orEmpty()

    fun listScenes(xml: String): List<ThermalSceneSummary> {
        val doc = parse(xml)
        return policyFamilies(doc)
            .flatMap { family ->
                family.childElements().map { scene ->
                    val label = friendlyName(scene.tagName)
                    val explicit = scene.childElements().count {
                        it.tagName == "gear_config" &&
                            (it.getAttribute("charge").isNotBlank() || it.getAttribute("speedChargeAdd").isNotBlank())
                    }
                    ThermalSceneSummary(
                        familyName = family.tagName,
                        tagName = scene.tagName,
                        displayName = label?.let { "$it · ${scene.tagName}" } ?: scene.tagName,
                        isKnownGameOrSystem = label != null,
                        explicitGearCount = explicit,
                    )
                }
            }
            .sortedWith(compareBy({ !it.isKnownGameOrSystem }, { it.displayName }))
    }

    fun readGears(xml: String, familyName: String, sceneTag: String): List<ThermalGearRow> {
        val doc = parse(xml)
        val scene = findScene(doc, familyName, sceneTag) ?: return emptyList()
        val rows = scene.childElements().filter { it.tagName == "gear_config" }
        val maxGear = maxOf(21, rows.mapNotNull { it.getAttribute("tempGear").toIntOrNull() }.maxOrNull() ?: 21)
        return (1..maxGear).map { level ->
            val r = rows.firstOrNull { it.getAttribute("tempGear") == level.toString() }
            ThermalGearRow(
                gear = level,
                charge = r?.getAttribute("charge")?.toIntOrNull(),
                speedChargeAdd = r?.getAttribute("speedChargeAdd")?.toIntOrNull(),
                existsInXml = r != null,
            )
        }
    }

    fun updateGear(
        xml: String,
        familyName: String,
        sceneTag: String,
        gear: Int,
        charge: Int?,
        speedChargeAdd: Int?,
    ): String = updateGearRange(xml, familyName, sceneTag, gear..gear, charge, speedChargeAdd)

    fun updateGearRange(
        xml: String,
        familyName: String,
        sceneTag: String,
        gears: IntRange,
        charge: Int?,
        speedChargeAdd: Int?,
    ): String {
        val doc = parse(xml)
        val scene = findScene(doc, familyName, sceneTag) ?: error("找不到场景 $sceneTag")
        for (level in gears) {
            val row = scene.childElements().firstOrNull {
                it.tagName == "gear_config" && it.getAttribute("tempGear") == level.toString()
            } ?: doc.createElement("gear_config").also { el ->
                el.setAttribute("tempGear", level.toString())
                val next = scene.childElements().firstOrNull { child ->
                    child.tagName == "gear_config" && (child.getAttribute("tempGear").toIntOrNull() ?: 0) > level
                }
                scene.insertBefore(el, next)
            }
            if (charge == null) row.removeAttribute("charge") else row.setAttribute("charge", charge.toString())
            if (speedChargeAdd == null) row.removeAttribute("speedChargeAdd") else row.setAttribute("speedChargeAdd", speedChargeAdd.toString())
        }
        return serialize(doc)
    }

    fun deleteGearRow(xml: String, familyName: String, sceneTag: String, gear: Int): String {
        val doc = parse(xml)
        val scene = findScene(doc, familyName, sceneTag) ?: return xml
        val row = scene.childElements().firstOrNull {
            it.tagName == "gear_config" && it.getAttribute("tempGear") == gear.toString()
        }
        if (row != null) scene.removeChild(row)
        return serialize(doc)
    }

    fun addScene(xml: String, familyName: String, newTag: String): String {
        require(newTag.matches(Regex("^[A-Za-z_][A-Za-z0-9_.-]*$"))) { "场景标签名不符合 XML 规范" }
        val doc = parse(xml)
        val family = policyFamilies(doc).firstOrNull { it.tagName == familyName }
            ?: policyFamilies(doc).firstOrNull()
            ?: error("XML 中未找到规则分类")
        require(family.childElements().none { it.tagName == newTag }) { "已存在同名场景" }
        family.appendChild(doc.createElement(newTag))
        return serialize(doc)
    }

    fun copyScene(xml: String, familyName: String, sourceTag: String, newTag: String): String {
        require(newTag.matches(Regex("^[A-Za-z_][A-Za-z0-9_.-]*$"))) { "场景标签名不符合 XML 规范" }
        val doc = parse(xml)
        val family = policyFamilies(doc).firstOrNull { it.tagName == familyName } ?: error("找不到分类")
        val src = family.childElements().firstOrNull { it.tagName == sourceTag } ?: error("找不到源场景")
        require(family.childElements().none { it.tagName == newTag }) { "已存在同名场景" }
        val copy = doc.createElement(newTag)
        for (i in 0 until src.attributes.length) {
            val a = src.attributes.item(i)
            copy.setAttribute(a.nodeName, a.nodeValue)
        }
        src.childElements().forEach { copy.appendChild(it.cloneNode(true)) }
        family.appendChild(copy)
        return serialize(doc)
    }

    fun deleteScene(xml: String, familyName: String, sceneTag: String): String {
        val doc = parse(xml)
        val family = policyFamilies(doc).firstOrNull { it.tagName == familyName } ?: return xml
        val src = family.childElements().firstOrNull { it.tagName == sceneTag } ?: return xml
        family.removeChild(src)
        return serialize(doc)
    }

    fun generateFromTemplate(stockXml: String, templateId: Int): String {
        if (templateId == 0) return stockXml
        val doc = parse(stockXml)
        val rows = doc.getElementsByTagName("gear_config")
        for (i in 0 until rows.length) {
            val row = rows.item(i) as Element
            val parent = row.parentNode as? Element ?: continue
            val gear = row.getAttribute("tempGear").toIntOrNull() ?: continue
            val charge = when (templateId) {
                1 -> if (parent.tagName == "common_config" && gear in 2..3) 12 else null
                2 -> if (parent.tagName == "common_config") mapOf(2 to 0, 3 to 0, 4 to 0, 5 to 7, 6 to 5, 7 to 3)[gear] else null
                3 -> if (friendlyName(parent.tagName) in gameLabels) 0 else null
                else -> null
            }
            if (charge != null) {
                row.setAttribute("charge", charge.toString())
                row.setAttribute("speedChargeAdd", "0")
            }
        }
        return serialize(doc)
    }

    fun matchCurrentCharge(xml: String, category: String?, gear: Int?): Int {
        require(!category.isNullOrBlank() && gear != null && gear >= 0) { "尚未获取到当前热控场景与温控等级" }
        val doc = parse(xml)
        val scenes = policyFamilies(doc)
            .flatMap { it.childElements() }
            .filter { it.tagName == category || category in it.tagName.split("-") }
        val charges = scenes
            .flatMap { it.childElements() }
            .filter { it.tagName == "gear_config" && it.getAttribute("tempGear") == gear.toString() }
            .mapNotNull { it.getAttribute("charge").toIntOrNull() }
            .distinct()
        require(charges.size == 1) { "当前 $category / $gear 级没有唯一显式充电档" }
        return charges.single()
    }

    private fun findScene(doc: Document, familyName: String, sceneTag: String): Element? =
        policyFamilies(doc)
            .firstOrNull { it.tagName == familyName }
            ?.childElements()
            ?.firstOrNull { it.tagName == sceneTag }
            ?: policyFamilies(doc).flatMap { it.childElements() }.firstOrNull { it.tagName == sceneTag }
}
