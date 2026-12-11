package dev.chargeboard

import android.app.*
import android.content.Intent
import android.graphics.*
import android.os.*
import android.util.TypedValue
import android.view.*
import android.widget.*
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import org.json.*

class BoardActivity : androidx.appcompat.app.AppCompatActivity() {
    lateinit var body: LinearLayout
    lateinit var status: TextView
    val prefs by lazy { getSharedPreferences("board", MODE_PRIVATE) }
    val io = Executors.newSingleThreadExecutor()
    val timer = Handler(Looper.getMainLooper())
    var page = 0
    var foreground = false
    var reading = false
    var snap = JSONObject()
    var cap = JSONObject()
    val points = mutableListOf<Float>()
    val records = JSONArray()
    var refreshCurve: (() -> Unit)? = null
    var end = 0L
    var report = ""
    val tabs = listOf("诊断", "控制", "热控", "工坊", "档案")
    val tick =
        object : Runnable {
            override fun run() {
                if (foreground && (page == 0 || page == 4) && !reading) sample()
                if (foreground) timer.postDelayed(this, 3000)
            }
        }

    fun dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()

    fun color(attr: Int): Int {
        val v = TypedValue()
        theme.resolveAttribute(attr, v, true)
        return v.data
    }

    fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    fun label(s: String, size: Int = 16) =
        TextView(this).apply {
            text = s
            textSize = size.toFloat()
            setPadding(0, dp(5), 0, dp(5))
            setTextIsSelectable(true)
        }

    fun heading(s: String) {
        body.addView(label(s, 23))
    }

    fun line(s: String) {
        body.addView(label(s))
    }

    fun btn(s: String, f: () -> Unit) {
        body.addView(
            MaterialButton(this).apply {
                text = s
                isAllCaps = false
                setOnClickListener { guard(f) }
            }
        )
    }

    fun guard(f: () -> Unit) {
        try {
            f()
        } catch (e: Exception) {
            msg(e.message ?: "操作失败")
        }
    }

    fun msg(s: String) {
        status.text = s
    }

    fun detail(s: String, title: String = "读数") {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(s)
            .setPositiveButton("关闭", null)
            .show()
    }

    fun confirm(title: String, s: String, f: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(s)
            .setNegativeButton("取消", null)
            .setPositiveButton("确认") { _, _ -> guard(f) }
            .show()
    }

    fun choose(title: String, items: List<String>, f: (Int) -> Unit) {
        if (items.isEmpty()) {
            msg("没有可选项")
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setItems(items.toTypedArray()) { _, i -> guard { f(i) } }
            .show()
    }

    fun fields(title: String, values: List<Pair<String, String>>, done: (List<String>) -> Unit) {
        val box = column().apply { setPadding(dp(20), 0, dp(20), 0) }
        val input =
            values.map { (n, v) ->
                box.addView(label(n, 14))
                EditText(this).apply {
                    setSingleLine()
                    setText(v)
                    box.addView(this)
                }
            }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("取消", null)
            .setPositiveButton("继续") { _, _ -> guard { done(input.map { it.text.toString() }) } }
            .show()
    }

    fun adjust(title: String, start: Int, min: Int, max: Int, unit: String, done: (Int) -> Unit) {
        val box = column().apply { setPadding(dp(20), 0, dp(20), 0) }
        val number =
            EditText(this).apply {
                inputType =
                    android.text.InputType.TYPE_CLASS_NUMBER or
                        android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                setText(start.toString())
            }
        box.addView(label("数值 " + unit))
        box.addView(number)
        val bar =
            SeekBar(this).apply {
                this.max = (max - min).coerceAtLeast(1)
                progress = (start - min).coerceIn(0, this.max)
            }
        bar.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(v: SeekBar, p: Int, user: Boolean) {
                    if (user) number.setText((min + p).toString())
                }

                override fun onStartTrackingTouch(v: SeekBar) {}

                override fun onStopTrackingTouch(v: SeekBar) {}
            }
        )
        box.addView(bar)
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("继续") { _, _ -> guard { done(number.text.toString().toInt()) } }
            .show()
    }

    fun <T> job(task: () -> T, done: (T) -> Unit) {
        val from = page
        io.execute {
            val result = runCatching(task)
            runOnUiThread {
                if (!isDestroyed && foreground && page == from)
                    result.fold({ guard { done(it) } }, { msg(it.message ?: "读取失败") })
            }
        }
    }

    fun send(title: String, ops: List<JSONObject>) {
        val exceeded =
            ops.filter { a ->
                val hint =
                    cap.child("groups").child(a.optString("group")).optJSONObject("suggested")
                val v = a.optString("value").toLongOrNull()
                a.optString("op") == "force" &&
                    hint != null &&
                    v != null &&
                    (v < hint.optLong("min") || v > hint.optLong("max"))
            }
        val warning =
            if (exceeded.isEmpty()) ""
            else "超出该固件历史参考范围：" + exceeded.joinToString { it.optString("group") } + "。\n"
        confirm(
            title,
            warning +
                "请求将立即作用于充电硬件。调高电流或电压会影响温升。\n" +
                ops.joinToString("\n") {
                    it.optString("group", it.optString("key")).substringAfterLast('/') +
                        "  " +
                        it.optString("value")
                },
        ) {
            job({ Gateway.batch(ops) }) {
                msg("已回读 · " + title)
                sample()
            }
        }
    }

    fun askOp(op: String, q: JSONObject = JSONObject()) {
        confirm("执行操作", op + "\n" + q.toString().take(180)) {
            job({ Gateway.call(op, q) }) {
                detail(it.toString(), "操作结果")
                sample()
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = state?.getInt("page", 0) ?: 0
        resourceTarget = state?.getString("resourceTarget")
        val root = column()
        status = label("正在连接充电网关", 14).apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
        root.addView(status)
        val scroll = ScrollView(this)
        body = column().apply { setPadding(dp(18), dp(3), dp(18), dp(20)) }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this)
        tabs.forEachIndexed { i, n ->
            nav.addView(
                MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle)
                    .apply {
                        text = n
                        minWidth = 0
                        minimumWidth = 0
                        setPadding(0, 0, 0, 0)
                        setOnClickListener {
                            page = i
                            scroll.scrollTo(0, 0)
                            render()
                            if (i == 0 || i == 4) sample()
                        }
                    },
                LinearLayout.LayoutParams(0, -2, 1f),
            )
        }
        root.addView(nav)
        setContentView(root)
        render()
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        job({ Gateway.call("capabilities") as JSONObject }) {
            cap = it
            check(it.optInt("protocolVersion") == 2) { "需要协议 v2 底座" }
            msg(it.optString("firmware") + " · v" + it.optString("gatewayVersion"))
            render()
        }
        timer.post(tick)
    }

    override fun onStop() {
        foreground = false
        end = 0
        timer.removeCallbacks(tick)
        super.onStop()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    fun sample() {
        if (reading || !foreground) return
        reading = true
        io.execute {
            val r = runCatching { Gateway.call("snapshot") as JSONObject }
            runOnUiThread {
                reading = false
                if (foreground && !isDestroyed)
                    r.fold(
                        {
                            snap = it
                            val w = net(it)
                            if (w.isFinite()) {
                                points.add(w.toFloat())
                                if (points.size > 80) points.removeAt(0)
                            }
                            if (end > SystemClock.elapsedRealtime()) records.put(it) else end = 0
                            if (page == 0 || page == 1) render()
                            else if (page == 4) refreshCurve?.invoke()
                        },
                        { msg(it.message ?: "采样失败") },
                    )
            }
        }
    }

    fun render() {
        refreshCurve = null
        body.removeAllViews()
        heading(tabs[page])
        when (page) {
            0 -> dashboard()
            1 -> controls()
            2 -> thermal()
            3 -> workshop()
            4 -> health()
        }
    }

    fun export(text: String) {
        report = text
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "charge-board.json"),
            30,
        )
    }

    var resourceTarget: String? = null

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("page", page)
        out.putString("resourceTarget", resourceTarget)
    }

    fun pickConfig(target: String? = null) {
        resourceTarget = target
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"),
            31,
        )
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && requestCode == 31)
            data?.data?.let { uri ->
                job({
                    contentResolver.openInputStream(uri)!!.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val block = ByteArray(8192)
                        while (true) {
                            val n = input.read(block)
                            if (n < 0) break
                            require(
                                out.size() + n <= (if (resourceTarget == null) 262144 else 524288)
                            ) {
                                "文件超出槽位容量"
                            }
                            out.write(block, 0, n)
                        }
                        android.util.Base64.encodeToString(
                            out.toByteArray(),
                            android.util.Base64.NO_WRAP,
                        )
                    }
                }) { value ->
                    val key = resourceTarget
                    confirm(
                        "启用开机配置 " + (key?.substringAfterLast('/') ?: "charge.cfg"),
                        "下次开机以只读方式覆盖。驱动是否采用此文件中的协议参数尚未证实。",
                    ) {
                        job({
                            Gateway.call(
                                if (key == null) "stage_cfg" else "stage_resource",
                                obj("value" to value, "key" to key),
                            )
                        }) {
                            msg("已暂存配置")
                        }
                    }
                }
            }
        if (resultCode == RESULT_OK && requestCode == 30)
            data?.data?.let { uri ->
                guard {
                    contentResolver.openOutputStream(uri)!!.use { it.write(report.toByteArray()) }
                    msg("已导出采样")
                }
            }
    }
}

fun net(s: JSONObject): Double {
    val b = s.child("battery")
    return -b.optDouble("voltage_now") * b.optDouble("current_now") / 1e9
}

fun watts(n: Double) = if (n.isFinite()) "%.2f W".format(n) else "—"

fun BoardActivity.dashboard() {
    val forced = snap.child("forced")
    if (forced.length() > 0) {
        heading("强制值生效中")
        line(forced.keys().asSequence().joinToString(" · ") { it + " " + forced.optString(it) })
        btn("释放全部强制") { askOp("release_all") }
    }
    body.addView(label(watts(net(snap)), 48))
    line("电池净充入功率")
    val history = points.toList()
    body.addView(
        object : View(this) {
            val ink =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = color(com.google.android.material.R.attr.colorPrimary)
                    strokeWidth = dp(2).toFloat()
                }

            override fun onDraw(c: Canvas) {
                if (history.size < 2) return
                val lo = history.min()
                val span = (history.max() - lo).coerceAtLeast(1f)
                val xy =
                    history.mapIndexed { i, v ->
                        Pair(
                            i * width.toFloat() / (history.size - 1),
                            height - 4 - (v - lo) / span * (height - 8),
                        )
                    }
                xy.zipWithNext().forEach { (a, b) ->
                    c.drawLine(a.first, a.second, b.first, b.second, ink)
                }
            }
        },
        LinearLayout.LayoutParams(-1, dp(76)),
    )
    val u = snap.child("usb")
    val ctl = snap.child("control")
    val p = snap.child("policy")
    line(
        "USB  " +
            u.display("usb_type") +
            "  ·  " +
            watts(u.optDouble("voltage_now") * u.optDouble("current_now") / 1e12)
    )
    line(
        "协议 " +
            ctl.display("protocol_type") +
            "   场景 " +
            p.display("category") +
            "   热等级 " +
            p.display("gear")
    )
    val reasons = mutableListOf<String>()
    if (forced.length() > 0) reasons.add("调试强制值覆盖了组内投票")
    if (ctl.optString("mmi_charging_enable") == "0") reasons.add("MMI 已请求暂停充电")
    if (ctl.optString("cool_down").toIntOrNull()?.let { it > 0 } == true)
        reasons.add("当前 CoolDown 档 " + ctl.optString("cool_down"))
    val groups = snap.child("groups")
    groups.keys().forEach { g ->
        val e = groups.child(g).child("effective")
        if (e.length() > 0 && e.optString("client") != "none")
            reasons.add(g + "  " + e.display("client") + " → " + e.display("value"))
    }
    line(reasons.joinToString("\n").ifBlank { "等待驱动样本" })
    btn("驱动与挂载详情") {
        detail(
            "build-id  " +
                snap.display("driver_id") +
                "\nXML  " +
                snap.display("xml_hash") +
                "\n只读绑定  " +
                snap.display("readonly_bind") +
                "\n" +
                snap.child("slots").toString(2)
        )
    }
    btn(if (end > 0) "停止记录 · 已采 " + records.length() + " 帧" else "开始限时记录") {
        if (end > 0) {
            end = 0
            render()
        } else
            choose("记录时长", listOf("30 秒", "60 秒", "120 秒")) {
                while (records.length() > 0) records.remove(0)
                end = SystemClock.elapsedRealtime() + listOf(30000, 60000, 120000)[it]
                sample()
            }
    }
    btn("导出 " + records.length() + " 帧") { export(records.toString(2)) }
    pins()
}
