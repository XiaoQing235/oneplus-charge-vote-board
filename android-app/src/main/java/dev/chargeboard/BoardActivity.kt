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
    var pinsBusy = false
    var pinValues = JSONObject()
    var xmlExport = ""
    var snap = JSONObject()
    var cap = JSONObject()
    val frames = mutableListOf<PowerFrame>()
    val pages = mutableListOf<LinearLayout>()
    val scrolls = mutableListOf<ScrollView>()
    val updates = Array(5) { mutableListOf<() -> Unit>() }
    val records = JSONArray()
    var refreshCurve: (() -> Unit)? = null
    var end = 0L
    var report = ""
    val tabs = listOf("诊断", "控制", "热控", "工坊", "档案")
    val tick =
        object : Runnable {
            override fun run() {
                val seconds = prefs.getInt("interval", 3)
                if (seconds <= 0) return
                if (foreground && !reading) sample()
                if (foreground) timer.postDelayed(this, seconds * 1000L)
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
        val dangerous =
            ops.any {
                it.optString("op") == "force" ||
                    it.optBoolean("opaque") ||
                    it.optString("key").endsWith("/otg_switch")
            }
        if (prefs.getBoolean("direct", false) && !dangerous && exceeded.isEmpty()) {
            job({ Gateway.batch(ops) }) {
                msg("已回读 · " + title)
                sample()
            }
            return
        }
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
        com.google.android.material.color.DynamicColors.applyToActivityIfAvailable(this)
        shellLayout()
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        io.execute {
            val result = runCatching { Gateway.call("capabilities") as JSONObject }
            runOnUiThread {
                if (!foreground || isDestroyed) return@runOnUiThread
                result
                    .onFailure { msg(it.message ?: "底座不可用") }
                    .onSuccess {
                        cap = it
                        if (it.optInt("protocolVersion") !in 2..3) {
                            msg("需要协议 v2 或 v3 底座")
                            return@onSuccess
                        }
                        msg(it.optString("firmware") + " · v" + it.optString("gatewayVersion"))
                        restorePins()
                        updates[page].toList().forEach { bind -> bind() }
                    }
            }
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
                            frames.add(PowerFrame(System.currentTimeMillis(), w, bus(it)))
                            if (frames.size > 100) frames.removeAt(0)
                            if (end > SystemClock.elapsedRealtime()) records.put(it) else end = 0
                            updates[page].toList().forEach { bind -> bind() }
                            if (page == 0) updatePins()
                            if (page == 4) refreshCurve?.invoke()
                        },
                        { msg(it.message ?: "采样失败") },
                    )
            }
        }
    }

    fun render() {
        refreshCurve = null
        updates[page].clear()
        body.removeAllViews()
        heading(tabs[page])
        when (page) {
            0 -> overview()
            1 -> controlPanel()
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
        if (resultCode == RESULT_OK && requestCode == 41)
            data?.data?.let { uri ->
                guard {
                    contentResolver.openInputStream(uri)!!.use {
                        val b = it.readNBytes(524289)
                        require(b.size <= 524288)
                        importPreset(b.toString(Charsets.UTF_8))
                    }
                }
            }
        if (resultCode == RESULT_OK && requestCode == 42)
            data?.data?.let { uri ->
                guard {
                    contentResolver.openOutputStream(uri)!!.use {
                        it.write(xmlExport.toByteArray())
                    }
                }
            }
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
