package com.chi828.callrec

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 聯絡人頁：跟某個人的所有通話、統計 */
class ContactActivity : BaseActivity() {

    companion object {
        const val EXTRA_NAME = "name"
    }

    override val showPlayer = true

    private lateinit var name: String
    private lateinit var body: LinearLayout
    private var recs: List<Storage.Rec> = emptyList()
    private val fmt = SimpleDateFormat("yyyy/MM/dd（E） HH:mm", Locale.TAIWAN)
    private var lastPlayKey = ""
    private val playerListener: () -> Unit = {
        // 播放中每 0.25 秒會通知一次；只有換一通或播放／暫停時才重畫，不然會點不到、捲不動
        val key = "${PlayerHub.rec?.uri}|${PlayerHub.isPlaying}"
        if (key != lastPlayKey && !isFinishing) { lastPlayKey = key; adapter.notifyDataSetChanged() }
    }

    /** 只建立看得到的幾行，通話很多的人也不會卡 */
    private val adapter = object : BaseAdapter() {
        override fun getCount() = recs.size
        override fun getItem(position: Int): Any = recs[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val box = convertView as? FrameLayout ?: FrameLayout(this@ContactActivity).apply { setPadding(0, dp(6), 0, 0) }
            box.removeAllViews()
            box.addView(row(recs[position]), FrameLayout.LayoutParams(-1, -2))
            return box
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        name = intent?.getStringExtra(EXTRA_NAME).orEmpty()
        title = name
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val list = ListView(this).apply {
            divider = null
            selector = android.graphics.drawable.ColorDrawable(0)
            setPadding(dp(14), dp(8), dp(14), dp(20))
            clipToPadding = false
            addHeaderView(body, null, false)
            adapter = this@ContactActivity.adapter
        }
        setPage(list, fullPlayer = true)
    }

    override fun onResume() {
        super.onResume()
        PlayerHub.addListener(playerListener)
        load()
    }

    override fun onPause() {
        super.onPause()
        PlayerHub.removeListener(playerListener)
    }

    private fun matches(fileName: String) = RecName.person(fileName) == name

    private fun load() {
        val ctx = applicationContext
        Thread {
            val list = Storage.withDurations(ctx, Storage.list(ctx).filter { matches(it.name) })
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                recs = list.sortedByDescending { it.dateSec }
                renderList()
            }
        }.start()
    }

    private fun renderList() {
        body.removeAllViews()
        adapter.notifyDataSetChanged()

        // 頭像＋名字
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(6), 0, dp(12))
        }
        head.addView(Ui.avatar(this, name, 72), LinearLayout.LayoutParams(dp(72), dp(72)))
        head.addView(TextView(this).apply {
            text = name
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.text(this@ContactActivity))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        body.addView(head)

        if (recs.isEmpty()) {
            body.addView(Ui.note(this, "沒有跟「$name」的錄音"))
            return
        }

        // 統計
        val main = recs.filter { !RecInfo.isClip(it.name) }
        val total = main.sumOf { it.durationMs }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        grid.addView(metric("通數", "${main.size}"))
        grid.addView(metric("總時長", fmtDur(total)))
        grid.addView(metric("平均", if (main.isEmpty()) "—" else fmtDur(total / main.size)))
        body.addView(grid)

        val byApp = main.groupBy { RecInfo.appOf(it.name) }.mapValues { it.value.size }
            .entries.sortedByDescending { it.value }
        val first = main.minByOrNull { it.dateSec }
        val last = main.maxByOrNull { it.dateSec }
        val info = buildString {
            if (byApp.isNotEmpty()) append("通話軟體：").append(byApp.joinToString("、") { "${it.key} ${it.value} 通" })
            if (first != null && last != null) {
                append("\n第一通：").append(fmt.format(Date(first.dateSec * 1000)))
                append("\n最近一通：").append(fmt.format(Date(last.dateSec * 1000)))
            }
            val starred = recs.count { Meta.starred(this@ContactActivity, it.id) }
            if (starred > 0) append("\n加星號：$starred 通")
        }
        body.addView(Ui.note(this, info).apply { setPadding(dp(4), dp(10), dp(4), dp(6)) })

        body.addView(Ui.section(this, "所有通話"))
    }

    private fun row(r: Storage.Rec): View {
        val playing = PlayerHub.isCurrent(r.uri)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.cardBg(this@ContactActivity)
            setPadding(dp(12), dp(10), dp(14), dp(10))
            setOnClickListener { PlayerHub.play(this@ContactActivity, r, "${RecInfo.callerOf(r.name)} · ${RecInfo.appOf(r.name)}") }
        }
        val icon = RecInfo.iconView(this, 36)
        RecInfo.bind(this, icon, r.name)
        row.addView(icon, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mid.addView(TextView(this).apply {
            text = fmt.format(Date(r.dateSec * 1000))
            textSize = 15f
            setTextColor(if (playing) Ui.GREEN else Ui.text(this@ContactActivity))
            setTypeface(null, if (playing) Typeface.BOLD else Typeface.NORMAL)
            if (playing) {
                setCompoundDrawablesRelative(Ui.drawable(this@ContactActivity,
                    if (PlayerHub.isPlaying) R.drawable.ic_pause else R.drawable.ic_play, Ui.GREEN, 16), null, null, null)
                compoundDrawablePadding = dp(4)
            }
        })
        val tags = Meta.tags(this, r.id)
        val note = Meta.note(this, r.id)
        val sub = buildList {
            add(RecInfo.appOf(r.name))
            if (Meta.starred(this@ContactActivity, r.id)) add("★")
            if (tags.isNotEmpty()) add(tags.joinToString(" ") { "#$it" })
            if (RecInfo.isLouder(r.name)) add("放大") else if (RecInfo.isClip(r.name)) add("片段")
            if (note != null) add(note)
        }.joinToString(" · ")
        mid.addView(TextView(this).apply { text = sub; textSize = 12.5f; setTextColor(Ui.muted(this@ContactActivity)) })
        row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(TextView(this).apply {
            text = if (r.durationMs > 0) fmtDur(r.durationMs) else ""
            textSize = 14f
            setTextColor(Ui.muted(this@ContactActivity))
        })
        return row
    }

    private fun metric(label: String, value: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.cardBg(this@ContactActivity)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) }
        addView(TextView(this@ContactActivity).apply { text = label; textSize = 12.5f; setTextColor(Ui.muted(this@ContactActivity)) })
        addView(TextView(this@ContactActivity).apply {
            text = value
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.text(this@ContactActivity))
        })
    }
}
