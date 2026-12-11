package dev.chargeboard

import android.content.*
import android.graphics.*
import android.os.*
import android.view.*
import android.widget.*
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.*
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import kotlin.math.*
import org.json.*

fun BoardActivity.card(title: String, build: () -> Unit) {
    val parent = body
    val card = MaterialCardView(this)
    val box = column().apply { setPadding(dp(16), dp(10), dp(16), dp(14)) }
    card.radius = dp(16).toFloat()
    card.cardElevation = dp(1).toFloat()
    parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    card.addView(box)
    body = box
    try {
        if (title.isNotEmpty()) heading(title)
        build()
    } finally {
        body = parent
    }
}

fun BoardActivity.watch(f: () -> Unit) {
    updates[page].add(f)
    f()
}

fun BoardActivity.live(size: Int = 16, f: () -> String): TextView {
    val v = label("", size)
    body.addView(v)
    watch {
        val s = f()
        if (v.text.toString() != s) v.text = s
    }
    return v
}

fun BoardActivity.chips(names: List<String>, fn: (Int) -> Unit) {
    val row = ChipGroup(this)
    body.addView(row)
    names.forEachIndexed { i, n ->
        row.addView(
            Chip(this).apply {
                text = n
                setOnClickListener { guard { fn(i) } }
            }
        )
    }
}

fun BoardActivity.flag(name: String, now: () -> Boolean?, apply: (Boolean) -> Unit) {
    val sw = MaterialSwitch(this)
    sw.text = name
    body.addView(sw)
    watch {
        val n = now()
        sw.isChecked = n == true
        sw.contentDescription = name + " " + (n?.toString() ?: "未读取")
    }
    sw.setOnClickListener {
        val next = sw.isChecked
        sw.isChecked = now() == true
        guard { apply(next) }
    }
}

fun BoardActivity.range(name: String, start: Int, min: Int, max: Int, unit: String): () -> Int {
    val caption = label("")
    body.addView(caption)
    val slider = Slider(this)
    slider.valueFrom = min.toFloat()
    slider.valueTo = max.toFloat()
    slider.stepSize = 1f
    slider.value = start.coerceIn(min, max).toFloat()
    fun show() {
        caption.text = name + "    " + slider.value.roundToInt() + " " + unit
    }
    show()
    slider.addOnChangeListener { _, _, _ -> show() }
    slider.contentDescription = name
    body.addView(slider)
    return { slider.value.roundToInt() }
}

fun BoardActivity.shellLayout() {
    val root = column()
    status = label("正在连接网关", 13).apply { setPadding(dp(16), dp(6), dp(16), 0) }
    root.addView(status)
    val tools = LinearLayout(this)
    root.addView(tools)
    val freq = Spinner(this)
    val intervals = listOf(1, 2, 3, 5, 0)
    freq.adapter =
        ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf("刷新 1 s", "刷新 2 s", "刷新 3 s", "刷新 5 s", "暂停刷新"),
        )
    freq.setSelection(intervals.indexOf(prefs.getInt("interval", 3)).coerceAtLeast(0))
    tools.addView(freq, LinearLayout.LayoutParams(0, -2, 1f))
    freq.onItemSelectedListener =
        object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(p: AdapterView<*>?) {}

            override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) {
                prefs.edit().putInt("interval", intervals[i]).apply()
                timer.removeCallbacks(tick)
                if (foreground && intervals[i] > 0) timer.post(tick)
            }
        }
    tools.addView(
        MaterialSwitch(this).apply {
            text = "直控"
            isChecked = prefs.getBoolean("direct", false)
            setOnCheckedChangeListener { _, b -> prefs.edit().putBoolean("direct", b).apply() }
        }
    )
    val stack = FrameLayout(this)
    root.addView(stack, LinearLayout.LayoutParams(-1, 0, 1f))
    repeat(5) {
        val col = column().apply { setPadding(dp(16), dp(6), dp(16), dp(24)) }
        val sc = ScrollView(this)
        sc.addView(col)
        stack.addView(sc)
        pages.add(col)
        scrolls.add(sc)
    }
    val nav = BottomNavigationView(this)
    val icons =
        listOf(
            android.R.drawable.ic_menu_recent_history,
            android.R.drawable.ic_menu_manage,
            android.R.drawable.ic_menu_edit,
            android.R.drawable.ic_menu_preferences,
            android.R.drawable.ic_menu_agenda,
        )
    tabs.forEachIndexed { i, n -> nav.menu.add(0, 100 + i, i, n).setIcon(icons[i]) }
    nav.labelVisibilityMode = 1
    nav.setOnItemSelectedListener {
        switchPage(it.itemId - 100)
        true
    }
    root.addView(nav)
    setContentView(root)
    nav.selectedItemId = 100 + page
    if (pages[page].childCount == 0) switchPage(page)
}

fun BoardActivity.switchPage(i: Int) {
    page = i
    body = pages[i]
    scrolls.forEachIndexed { j, v -> v.visibility = if (i == j) View.VISIBLE else View.GONE }
    if (body.childCount == 0) render() else updates[i].toList().forEach { it() }
    if (foreground && prefs.getInt("interval", 3) > 0) sample()
}

fun bus(s: JSONObject): Double {
    val u = s.child("usb")
    return u.optDouble("voltage_now") * u.optDouble("current_now") / 1e12
}

data class PowerFrame(val time: Long, val net: Double, val usb: Double)

class PowerTrace(val host: BoardActivity) : View(host) {
    val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    var selected: Long? = null

    override fun onDraw(c: Canvas) {
        val h = host.frames.toList()
        if (h.isEmpty()) return
        val density = resources.displayMetrics.density
        val vals = h.flatMap { listOf(it.net, it.usb) }.filter { it.isFinite() }
        if (vals.isEmpty()) return
        val hi = max(1.0, ceil(vals.max() / 5) * 5)
        val lo = min(0.0, floor(vals.min() / 5) * 5)
        val left = 34 * density
        val top = 20 * density
        val bottom = height - 25 * density
        fun x(i: Int) = left + (width - left - 8) * i / (h.size - 1).coerceAtLeast(1)
        fun y(v: Double) = (bottom - (bottom - top) * (v - lo) / (hi - lo)).toFloat()
        val fg = host.color(com.google.android.material.R.attr.colorOnSurface)
        ink.textSize = 11 * density
        ink.strokeWidth = density
        for (i in 0..2) {
            val v = lo + (hi - lo) * i / 2
            ink.color = fg
            ink.alpha = 140
            c.drawText("%.0f".format(v), 0f, y(v), ink)
            ink.alpha = 45
            c.drawLine(left, y(v), width.toFloat(), y(v), ink)
        }
        fun series(usb: Boolean) {
            ink.color =
                host.color(
                    if (usb) com.google.android.material.R.attr.colorTertiary
                    else com.google.android.material.R.attr.colorPrimary
                )
            ink.strokeWidth = 2 * density
            ink.pathEffect =
                if (usb) DashPathEffect(floatArrayOf(6 * density, 4 * density), 0f) else null
            for (i in 1 until h.size) {
                val a = if (usb) h[i - 1].usb else h[i - 1].net
                val b = if (usb) h[i].usb else h[i].net
                if (a.isFinite() && b.isFinite()) c.drawLine(x(i - 1), y(a), x(i), y(b), ink)
            }
            ink.pathEffect = null
        }
        series(false)
        series(true)
        ink.color = fg
        val net = h.map { it.net }.filter { it.isFinite() }
        if (net.isNotEmpty())
            c.drawText(
                "净功率  峰值 " + watts(net.max()) + "   均值 " + watts(net.average()),
                left,
                14 * density,
                ink,
            )
        val i = h.indexOfFirst { it.time == selected }
        if (i >= 0) {
            c.drawLine(x(i), top, x(i), bottom, ink)
            c.drawText(
                android.text.format.DateFormat.format("HH:mm:ss", h[i].time).toString() +
                    "  " +
                    watts(h[i].net) +
                    " / " +
                    watts(h[i].usb),
                left,
                height - 4 * density,
                ink,
            )
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (host.frames.isEmpty()) return false
        val l = 34 * resources.displayMetrics.density
        val i =
            ((e.x - l) / (width - l) * (host.frames.size - 1))
                .roundToInt()
                .coerceIn(host.frames.indices)
        selected = host.frames[i].time
        invalidate()
        parent.requestDisallowInterceptTouchEvent(e.action != MotionEvent.ACTION_UP)
        return true
    }
}

fun BoardActivity.overview() {
    val warning = Chip(this)
    body.addView(warning)
    watch {
        val forced = snap.child("forced").length() > 0
        val temp = snap.child("control").optInt("cool_down") > 0
        val fault =
            snap.child("control").optLong("battery_notify_code", 0) and (1L shl 7).inv() != 0L
        warning.text =
            when {
                fault -> "驱动故障提示"
                forced -> "外部强制 · 点此释放"
                temp -> "温控限流"
                snap
                    .child("groups")
                    .child("UFCS_CURR")
                    .child("effective")
                    .optString("client")
                    .contains("STEP") -> "曲线限流"
                snap.length() == 0 -> "等待采样"
                else -> "正常仲裁"
            }
        warning.chipBackgroundColor =
            android.content.res.ColorStateList.valueOf(
                if (fault || forced) 0xffa63235.toInt()
                else if (temp || warning.text == "曲线限流") 0xff856000.toInt() else 0xff276449.toInt()
            )
        warning.setTextColor(-1)
    }
    warning.setOnClickListener { if (snap.child("forced").length() > 0) askOp("release_all") }
    card("充电功率") {
        live(40) { watts(net(snap)) }
        live {
            val b = snap.child("battery")
            "USB " +
                watts(bus(snap)) +
                " · " +
                snap.child("usb").display("usb_type") +
                " · 协议 " +
                snap.child("control").display("protocol_type") +
                "\n电池 %.1f ℃   壳温 %.1f ℃"
                    .format(b.optDouble("temp") / 10, snap.optDouble("shell_mC") / 1000) +
                "\n" +
                snap.child("policy").display("category") +
                " · 热等级 " +
                snap.child("policy").display("gear")
        }
        val plot = PowerTrace(this)
        body.addView(plot, LinearLayout.LayoutParams(-1, dp(145)))
        watch { plot.invalidate() }
    }
    card("功率归因") {
        live {
            val g = snap.child("groups")
            g.keys()
                .asSequence()
                .map {
                    it +
                        "   " +
                        g.child(it).child("effective").display("client") +
                        " → " +
                        g.child(it).child("effective").display("value")
                }
                .joinToString("\n")
        }
        live(13) {
            "驱动 " +
                snap.display("driver_id") +
                "\n热控 " +
                snap.display("active_preset") +
                " · 只读绑定 " +
                snap.display("readonly_bind")
        }
    }
    card("亮屏 / 息屏对照") {
        line("开始后亮屏充电 20 秒，随后手动息屏至少 20 秒，再亮屏查看报告。")
        chips(listOf("开始", "停止", "复制文本", "复制 JSON", "导出")) { testAction(it) }
        live(13) { prefs.getString("compare_status", "等待开始") ?: "" }
    }
    card("限时采样") {
        chips(listOf("30 s", "60 s", "120 s", "导出")) {
            if (it == 3) export(records.toString(2))
            else {
                while (records.length() > 0) records.remove(0)
                end = SystemClock.elapsedRealtime() + listOf(30000, 60000, 120000)[it]
                sample()
            }
        }
    }
    pinnedInline()
}
