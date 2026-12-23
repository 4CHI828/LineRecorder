package com.chi828.callrec

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 統計：通數、總時長、每天的通話量、各通話軟體、最常通話的人 */
class StatsActivity : BaseActivity() {

    override val tab = TAB_STATS

    private lateinit var body: LinearLayout
    private val rangeBtns = mutableListOf<Button>()
    private var rangeDays = 7                 // 0 = 全部
    private var all: List<Storage.Rec> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "統計"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(24))
        }
        val ranges = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(7 to "最近 7 天", 30 to "最近 30 天", 0 to "全部").forEach { (d, t) ->
            val b = Ui.button(this, t, Ui.GRAY) { rangeDays = d; render() }
            b.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4); marginStart = dp(4) }
            b.tag = d
            rangeBtns += b
            ranges.addView(b)
        }
        root.addView(ranges)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(body)
        setPage(ScrollView(this).apply { addView(root) })
        body.addView(Ui.note(this, "統計中…"))
    }

    override fun onResume() {
        super.onResume()
        val ctx = applicationContext
        Thread {
            val list = Storage.withDurations(ctx, Storage.list(ctx))
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                all = list
                render()
            }
        }.start()
    }


    private fun startOfDay(daysAgo: Int): Long = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, -daysAgo)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis / 1000

    private fun appOf(name: String): String {
        val p = name.substringBefore('_', "")
        return when {
            p.isEmpty() -> "其他"
            p == "VoIP" -> "網路通話"
            else -> p
        }
    }

    private fun callerOf(name: String): String? {
        var n = name.removeSuffix(".m4a").substringAfter('_', "")
        n = if (n.length >= 19) n.dropLast(19).trimEnd('_') else ""
        return n.takeIf { it.isNotBlank() && !it.contains("（片段") && !it.startsWith("片段") }
    }

    private fun render() {
        rangeBtns.forEach { Ui.tint(it, if (it.tag == rangeDays) Ui.GREEN else Ui.GRAY) }
        body.removeAllViews()
        val from = if (rangeDays == 0) 0L else startOfDay(rangeDays - 1)
        val recs = all.filter { it.dateSec >= from && !(it.name.contains("（片段") || it.name.contains("_片段")) }

        if (recs.isEmpty()) {
            body.addView(Ui.note(this, "這段時間沒有錄音"))
            return
        }

        // 總覽
        val totalMs = recs.sumOf { it.durationMs }
        val longest = recs.maxByOrNull { it.durationMs }
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        grid.addView(metric("通數", "${recs.size}"))
        grid.addView(metric("總時長", fmtDur(totalMs)))
        grid.addView(metric("平均", fmtDur(totalMs / recs.size)))
        body.addView(grid)
        if (longest != null && longest.durationMs > 0) {
            body.addView(Ui.note(this, "最長一通：${callerOf(longest.name) ?: appOf(longest.name)} · ${fmtDur(longest.durationMs)}"))
        }

        // 每天
        val dayCount = if (rangeDays == 0) 30 else rangeDays
        val dayCard = Ui.card(this)
        dayCard.addView(Ui.title(this, if (rangeDays == 0) "最近 30 天每天" else "每天"))
        val dayFmt = SimpleDateFormat("M/d（E）", Locale.TAIWAN)
        val days = (dayCount - 1 downTo 0).map { ago ->
            val s = startOfDay(ago)
            val e = s + 86400
            val inDay = all.filter { it.dateSec in s until e }
            Triple(dayFmt.format(Date(s * 1000)), inDay.size, inDay.sumOf { it.durationMs })
        }
        val maxDay = days.maxOf { it.third }.coerceAtLeast(1)
        days.reversed().filter { rangeDays != 0 || it.second > 0 }.forEach { (label, n, ms) ->
            dayCard.addView(bar(label, ms.toFloat() / maxDay, if (n == 0) "—" else "$n 通 · ${fmtDur(ms)}", Ui.GREEN))
        }
        body.addView(dayCard)

        // 各通話軟體
        val appCard = Ui.card(this)
        appCard.addView(Ui.title(this, "通話軟體"))
        val byApp = recs.groupBy { appOf(it.name) }.mapValues { (_, v) -> v.size to v.sumOf { it.durationMs } }
            .entries.sortedByDescending { it.value.second }
        val maxApp = byApp.maxOf { it.value.second }.coerceAtLeast(1)
        byApp.forEach { (app, v) ->
            appCard.addView(bar(app, v.second.toFloat() / maxApp, "${v.first} 通 · ${fmtDur(v.second)}", Ui.BLUE))
        }
        body.addView(appCard)

        // 最常通話的人
        val who = recs.mapNotNull { r -> callerOf(r.name)?.let { it to r } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, v) -> v.size to v.sumOf { it.durationMs } }
            .entries.sortedByDescending { it.value.second }
            .take(10)
        if (who.isNotEmpty()) {
            val whoCard = Ui.card(this)
            whoCard.addView(Ui.title(this, "最常通話（依時長）"))
            whoCard.addView(Ui.note(this, "點名字可以看跟這個人的所有通話"))
            val maxWho = who.maxOf { it.value.second }.coerceAtLeast(1)
            who.forEachIndexed { i, e ->
                whoCard.addView(bar("${i + 1}. ${e.key}", e.value.second.toFloat() / maxWho,
                    "${e.value.first} 通 · ${fmtDur(e.value.second)}", Ui.ORANGE).apply {
                    isClickable = true
                    setOnClickListener {
                        startActivity(android.content.Intent(this@StatsActivity, ContactActivity::class.java)
                            .putExtra(ContactActivity.EXTRA_NAME, e.key))
                    }
                })
            }
            body.addView(whoCard)
        }
    }

    private fun metric(label: String, value: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.cardBg(this@StatsActivity)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) }
        addView(TextView(this@StatsActivity).apply { text = label; textSize = 12.5f; alpha = 0.7f })
        addView(TextView(this@StatsActivity).apply {
            text = value
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        })
    }

    /** 一行：標籤 + 長條 + 數字 */
    private fun bar(label: String, ratio: Float, value: String, color: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(4), 0, dp(4))
        val top = LinearLayout(this@StatsActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(TextView(this@StatsActivity).apply {
                text = label
                textSize = 13.5f
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            addView(TextView(this@StatsActivity).apply {
                text = value
                textSize = 12.5f
                alpha = 0.75f
                gravity = Gravity.END
            })
        }
        addView(top)
        val track = LinearLayout(this@StatsActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Ui.rounded(this@StatsActivity, Color.parseColor("#22808080"), 4)
            layoutParams = LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(3) }
        }
        val r = ratio.coerceIn(0f, 1f)
        if (r > 0f) {
            track.addView(View(this@StatsActivity).apply {
                background = Ui.rounded(this@StatsActivity, color, 4)
                layoutParams = LinearLayout.LayoutParams(0, -1, r)
            })
        }
        if (r < 1f) track.addView(View(this@StatsActivity).apply { layoutParams = LinearLayout.LayoutParams(0, -1, 1f - r) })
        addView(track)
    }
}
