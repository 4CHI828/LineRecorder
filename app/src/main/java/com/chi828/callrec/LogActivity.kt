package com.chi828.callrec

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 運作紀錄：最新的在最上面，可切換「重點／全部／問題」 */
class LogActivity : Activity() {

    private lateinit var listView: ListView
    private lateinit var summary: TextView
    private val modeBtns = mutableListOf<Button>()
    private var mode = 0                     // 0 重點、1 全部、2 只看問題
    private var rows: List<Any> = emptyList() // String = 日期標題，RecLog.Entry = 紀錄

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is String) 0 else 1
        override fun isEnabled(position: Int) = false

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val ctx = this@LogActivity
            val item = rows[position]
            if (item is String) {
                val tv = (convertView as? TextView) ?: TextView(ctx).apply {
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Ui.GREEN)
                    setPadding(dp(14), dp(12), dp(14), dp(4))
                }
                tv.text = item
                return tv
            }
            val e = item as RecLog.Entry
            val ll = (convertView as? LinearLayout) ?: LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(14), dp(5), dp(14), dp(5))
                addView(TextView(ctx).apply {
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    alpha = 0.55f
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) }
                })
                addView(TextView(ctx).apply {
                    textSize = 13.5f
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
            }
            val time = ll.getChildAt(0) as TextView
            val msg = ll.getChildAt(1) as TextView
            time.text = if (e.time.length >= 14) e.time.substring(6) else e.time
            msg.text = e.msg
            msg.alpha = if (e.level == 'D') 0.55f else 1f
            when (e.level) {
                'E', 'R' -> msg.setTextColor(Ui.RED)
                'W' -> msg.setTextColor(Ui.ORANGE)
                'S' -> msg.setTextColor(Ui.GREEN)
                else -> msg.setTextColor(time.currentTextColor)
            }
            msg.setTypeface(null, if (e.level == 'S' || e.level == 'E') Typeface.BOLD else Typeface.NORMAL)
            return ll
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val modes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(6), dp(10), 0)
        }
        listOf("重點", "全部", "只看問題").forEachIndexed { i, t ->
            val b = Ui.button(this, t, Ui.GRAY) { mode = i; load() }
            b.layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(4); marginStart = dp(4) }
            modeBtns += b
            modes.addView(b)
        }
        root.addView(modes)

        summary = TextView(this).apply {
            textSize = 12.5f
            alpha = 0.7f
            setPadding(dp(14), dp(4), dp(14), 0)
        }
        root.addView(summary)

        listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            adapter = this@LogActivity.adapter
            divider = null
        }
        root.addView(listView)

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(4), dp(10), dp(8))
        }
        fun btn(t: String, color: Int, action: () -> Unit) = Ui.button(this, t, color) { action() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4); marginStart = dp(4) }
        }
        bottom.addView(btn("🔄 重新整理", Ui.GRAY) { load() })
        bottom.addView(btn("📤 分享", Ui.BLUE) { share() })
        bottom.addView(btn("🗑 清除", Ui.RED) { confirmClear() })
        root.addView(bottom)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun load() {
        modeBtns.forEachIndexed { i, b -> Ui.tint(b, if (i == mode) Ui.GREEN else Ui.GRAY) }
        val ctx = applicationContext
        Thread {
            val all = RecLog.entries(ctx)
            val filtered = all.asReversed().filter {
                when (mode) {
                    0 -> it.level != 'D'
                    2 -> it.level == 'W' || it.level == 'E'
                    else -> true
                }
            }
            val today = SimpleDateFormat("MM-dd", Locale.TAIWAN).format(Date())
            val yest = SimpleDateFormat("MM-dd", Locale.TAIWAN)
                .format(Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }.time)
            val out = mutableListOf<Any>()
            var lastDay = ""
            for (e in filtered) {
                val day = if (e.time.length >= 5) e.time.substring(0, 5) else ""
                if (day != lastDay) {
                    out += when (day) {
                        today -> "今天 $day"
                        yest -> "昨天 $day"
                        else -> day
                    }
                    lastDay = day
                }
                out += e
            }
            val ok = all.count { it.level == 'S' && it.time.startsWith(today) }
            val bad = all.count { (it.level == 'W' || it.level == 'E') && it.time.startsWith(today) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                rows = out
                summary.text = if (all.isEmpty()) "還沒有紀錄" else "今天：錄音完成 $ok 通 · 問題 $bad 個（最新的在最上面）"
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    private fun share() {
        val text = "LINE錄音-奇奇828 v${BuildConfig.VERSION_NAME} 運作紀錄\n\n" + RecLog.read(this).takeLast(60_000)
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(i, "分享運作紀錄"))
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage("確定清除所有運作紀錄？")
            .setPositiveButton("清除") { _, _ -> RecLog.clear(this); load() }
            .setNegativeButton("取消", null)
            .show()
    }
}
