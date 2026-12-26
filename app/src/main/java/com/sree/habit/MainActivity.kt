package com.sree.habit

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val BG = Color.parseColor("#15111B")
private val CARD = Color.parseColor("#1F1A28")
private val TRACK = Color.parseColor("#2C2538")
private val INK = Color.parseColor("#F3EFF7")
private val MUTED = Color.parseColor("#9D94AD")
private val GREEN = Color.parseColor("#7FE3B4")

class Ring(c: Context, private val part: Float, private val big: String, private val small: String) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val w = width / 2f
        val r = minOf(width, height) / 2f * 0.85f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * 0.16f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = TRACK
        canvas.drawCircle(w, height / 2f, r, paint)
        paint.color = INK
        canvas.drawArc(w - r, height / 2f - r, w + r, height / 2f + r, -90f, 360 * part, false, paint)
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = r * 0.6f
        canvas.drawText(big, w, height / 2f + r * 0.1f, paint)
        paint.color = MUTED
        paint.textSize = r * 0.18f
        canvas.drawText(small, w, height / 2f + r * 0.4f, paint)
    }
}

class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var page: LinearLayout
    private var tab = 0

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun round(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(20).toFloat() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        store = Store(this)
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    private fun text(parent: LinearLayout, value: String, size: Float = 15f, color: Int = INK) =
        TextView(this).also {
            it.text = value
            it.textSize = size
            it.setTextColor(color)
            it.setPadding(0, dp(3), 0, dp(3))
            parent.addView(it)
        }

    private fun card() = LinearLayout(this).also {
        it.orientation = LinearLayout.VERTICAL
        it.background = round(CARD)
        it.setPadding(dp(18), dp(14), dp(18), dp(14))
        page.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }

    private fun meter(parent: LinearLayout, name: String, value: Int, max: Int, label: String) {
        text(parent, "$name   ·   $label", 14f, MUTED)
        parent.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).also {
            it.max = maxOf(max, 1)
            it.progress = value
            it.progressTintList = android.content.res.ColorStateList.valueOf(INK)
        }, LinearLayout.LayoutParams(-1, dp(12)))
    }

    private fun button(parent: LinearLayout, label: String, action: () -> Unit) {
        parent.addView(Button(this).also {
            it.text = label
            it.isAllCaps = false
            it.setTextColor(INK)
            it.background = round(TRACK)
            it.setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
    }

    private fun number(parent: LinearLayout, key: String, label: String) {
        text(parent, label, 13f, MUTED)
        parent.addView(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(INK)
            val v = store.p.getInt(key, 0)
            if (v > 0) setText(v.toString())
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    store.p.edit().putInt(key, s.toString().toIntOrNull() ?: 0).apply()
                }
                override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            })
        })
    }

    private fun rule(type: String, title: String) {
        val c = card()
        c.addView(Switch(this).apply {
            text = title
            textSize = 16f
            setTextColor(INK)
            isChecked = store.p.getBoolean("on_$type", false)
            setOnCheckedChangeListener { _, on -> store.p.edit().putBoolean("on_$type", on).apply() }
        })
        number(c, "limit_$type", "Minutes allowed per day (empty = block now)")
    }

    private fun home() {
        val on = Settings.Secure.getString(contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().contains(packageName)
        text(page, LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM")), 13f, MUTED)
        text(page, "Today", 30f)
        text(page, if (on) "● Protected" else "● Tracking is off", 14f, if (on) GREEN else Color.RED)

        val reels = store.today("swipe", "Reels")
        val shorts = store.today("swipe", "Shorts")
        val used = reels + shorts
        val cap = store.p.getInt("cap", 0)
        val c = card()
        c.addView(Ring(this, if (cap > 0) minOf(1f, used.toFloat() / cap) else 0f,
            "${if (cap > 0) maxOf(0, cap - used) else used}",
            if (cap > 0) "videos left" else "videos watched"), LinearLayout.LayoutParams(-1, dp(200)))
        meter(c, "Instagram Reels", reels, maxOf(used, cap), "$reels")
        meter(c, "YouTube Shorts", shorts, maxOf(used, cap), "$shorts")

        val rules = card()
        number(rules, "cap", "Max Shorts + Reels per day (empty = no cap)")
        button(rules, "Accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        rule("short", "Block short videos")
        rule("long", "Block long videos")
        rule("ig", "Block Instagram feed")
    }

    private fun data() {
        text(page, "Your data", 30f)
        val today = LocalDate.now().toString()
        fun rows(type: String) = store.p.all.filterKeys { it.startsWith("$today|$type|") }
            .map { it.key.substringAfterLast('|') to it.value as Int }
            .sortedByDescending { it.second }

        val apps = rows("time").filter { it.first.contains('.') }
        val a = card()
        text(a, "Screen time today: ${apps.sumOf { it.second } / 60} min", 18f)
        apps.take(8).forEach { (pkg, secs) ->
            meter(a, store.label(pkg), secs, apps.first().second, "${secs / 60} min")
        }

        val week = card()
        text(week, "Short videos, last 7 days", 18f)
        val days = (6 downTo 0).map { LocalDate.now().minusDays(it.toLong()) }
        val counts = days.map { d ->
            store.p.getInt("$d|swipe|Reels", 0) + store.p.getInt("$d|swipe|Shorts", 0)
        }
        days.forEachIndexed { i, d ->
            meter(week, d.format(DateTimeFormatter.ofPattern("EEE d")), counts[i], counts.maxOrNull() ?: 0, "${counts[i]}")
        }

        val s = card()
        text(s, "Blocked today: ${rows("block").sumOf { it.second }}", 18f)
        text(s, "Recent sites", 18f)
        val log = File(filesDir, "log.txt")
        val sites = if (log.exists()) log.readLines().filter { " site " in it }.takeLast(10) else emptyList()
        sites.reversed().forEach { text(s, it.substringAfter(" site "), 13f, MUTED) }

        button(s, "Export report (.txt)") {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/plain"
                putExtra(Intent.EXTRA_TITLE, "habit-report.txt")
            }, 1)
        }
        button(s, "Delete all logs") {
            AlertDialog.Builder(this).setMessage("Delete all logs permanently?")
                .setPositiveButton("Delete") { _, _ -> store.clear(); show() }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun show() {
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(8))
        }
        if (tab == 0) home() else data()
        screen.addView(ScrollView(this).apply { addView(page) }, LinearLayout.LayoutParams(-1, 0, 1f))
        text(screen, "Version ${packageManager.getPackageInfo(packageName, 0).versionName}", 12f, MUTED)
            .gravity = Gravity.CENTER
        val nav = LinearLayout(this)
        listOf("◔  Today", "▥  Data").forEachIndexed { i, name ->
            nav.addView(TextView(this).apply {
                text = name
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(if (i == tab) INK else MUTED)
                setPadding(0, dp(16), 0, dp(16))
                setOnClickListener { tab = i; show() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        screen.addView(nav)
        setContentView(screen)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (request != 1 || result != RESULT_OK) return
        contentResolver.openOutputStream(uri)?.use { it.write(store.report().toByteArray()) }
        Toast.makeText(this, "Report saved", Toast.LENGTH_SHORT).show()
    }
}
