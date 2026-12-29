package com.chi828.callrec

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** 錄音分頁：分類、搜尋、日期分組；左右滑動加星號／刪除；底部共用播放器 */
class RecordingsActivity : BaseActivity() {

    companion object {
        const val EXTRA_PLAY = "play"
        const val EXTRA_NAME = "name"          // 要補名字的錄音
        const val EXTRA_NID = "nid"            // 按完要收掉的通知
        private const val STARRED = "★"
    }

    override val tab = TAB_RECORDINGS

    private lateinit var header: TextView
    private lateinit var listView: ListView
    private lateinit var search: EditText
    private lateinit var chips: LinearLayout
    private var selectedApp: String? = null      // null = 全部、★ = 星號、#xx = 標籤、其他 = 通話軟體
    private val selected = LinkedHashSet<Long>()   // 多選中的錄音 id
    private val selecting get() = selected.isNotEmpty()
    private lateinit var searchRow: LinearLayout
    private lateinit var selectBar: LinearLayout
    private lateinit var selectCount: TextView
    private var transcripts: Map<Long, String> = emptyMap()

    private var all: List<Storage.Rec> = emptyList()
    private var rows: List<Any> = emptyList()   // String = 日期標題，Storage.Rec = 錄音
    private var pendingPlay: String? = null
    private var pendingRename: Pair<Uri, String>? = null
    private var pendingName: String? = null
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.TAIWAN)
    private val dayFmt = SimpleDateFormat("M月d日（E）", Locale.TAIWAN)
    private var lastPlayKey = ""
    private val searchNow = Runnable { rebuildRows(chipsToo = false) }
    private val playerListener: () -> Unit = {
        val key = "${PlayerHub.rec?.uri}|${PlayerHub.isPlaying}"
        if (key != lastPlayKey && ::listView.isInitialized) {
            lastPlayKey = key
            adapter.notifyDataSetChanged()
        }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is String) 0 else 1
        override fun isEnabled(position: Int) = false

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val item = rows[position]
            if (item is String) {
                val tv = (convertView as? TextView) ?: Ui.section(this@RecordingsActivity, "")
                tv.text = item
                return tv
            }
            val rec = item as Storage.Rec
            val row = (convertView as? FrameLayout) ?: makeRow()
            bindRow(row, rec)
            return row
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "錄音"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // 搜尋 + 資料夾
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(8), 0)
        }
        top.addView(Ui.icon(this, R.drawable.ic_search, Ui.muted(this), 20).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(6) }
        })
        search = EditText(this).apply {
            hint = "搜尋名字、備註、標籤、逐字稿"
            isSingleLine = true
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    // 停下來才搜尋，連續打字時不會卡
                    removeCallbacks(searchNow)
                    postDelayed(searchNow, 200)
                }
            })
        }
        top.addView(search)
        top.addView(ImageView(this).apply {
            setImageDrawable(Ui.drawable(this@RecordingsActivity, R.drawable.ic_folder, Ui.muted(this@RecordingsActivity), 22))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "開啟檔案位置"
            setOnClickListener { openFolder() }
        })
        searchRow = top
        root.addView(top)
        selectBar = buildSelectBar()
        root.addView(selectBar)

        // 分類
        chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), 0)
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        })

        header = Ui.note(this, "").apply { setPadding(dp(16), dp(6), dp(16), 0) }
        root.addView(header)

        listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            adapter = this@RecordingsActivity.adapter
            divider = null
            setPadding(dp(10), 0, dp(10), dp(8))
            clipToPadding = false
        }
        root.addView(listView)
        setPage(root, fullPlayer = true) { rec -> clipDialog(rec) }
        // 轉螢幕或改字體大小會重建畫面，已經處理過的不要再跳出來
        if (savedInstanceState == null) takeIntent(intent)
    }

    private fun takeIntent(i: Intent?) {
        pendingPlay = i?.getStringExtra(EXTRA_PLAY)
        pendingName = i?.getStringExtra(EXTRA_NAME)
        val nid = i?.getIntExtra(EXTRA_NID, 0) ?: 0
        if (nid != 0) getSystemService(android.app.NotificationManager::class.java).cancel(nid)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        takeIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        PlayerHub.addListener(playerListener)
        reload()
    }

    override fun onPause() {
        super.onPause()
        PlayerHub.removeListener(playerListener)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val pr = pendingRename
        pendingRename = null
        if (requestCode == 8 && resultCode == RESULT_OK && pr != null) {
            try { Storage.rename(this, pr.first, pr.second) } catch (e: Exception) {
                Toast.makeText(this, "改名失敗：${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
        reload()
    }

    // ───────────── 一筆錄音（可左右滑） ─────────────

    private fun makeRow(): FrameLayout {
        val frame = FrameLayout(this).apply { setPadding(0, dp(3), 0, dp(3)) }
        // 底下：滑動時露出的動作
        val actionBg = TextView(this).apply {
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(android.graphics.Color.WHITE)
            setPadding(dp(22), 0, dp(22), 0)
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = dp(6)
            visibility = View.INVISIBLE
        }
        frame.addView(actionBg, FrameLayout.LayoutParams(-1, -1))
        // 上面：錄音內容
        val fg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.cardBg(this@RecordingsActivity)
            setPadding(dp(12), dp(10), dp(14), dp(10))
        }
        val icon = RecInfo.iconView(this, 40)
        fg.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mid.addView(TextView(this).apply { textSize = 16f; maxLines = 1; setTextColor(Ui.text(this@RecordingsActivity)) })
        mid.addView(TextView(this).apply { textSize = 12.5f; setTextColor(Ui.muted(this@RecordingsActivity)) })
        fg.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        fg.addView(TextView(this).apply { textSize = 14f; setTextColor(Ui.muted(this@RecordingsActivity)) })
        fg.addView(ImageView(this).apply { visibility = View.GONE }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(10) })
        frame.addView(fg, FrameLayout.LayoutParams(-1, -2))
        attachSwipe(fg, actionBg)
        return frame
    }

    private fun bindRow(frame: FrameLayout, rec: Storage.Rec) {
        val fg = frame.getChildAt(1) as LinearLayout
        fg.tag = rec
        fg.translationX = 0f
        frame.getChildAt(0).visibility = View.INVISIBLE
        val icon = fg.getChildAt(0) as FrameLayout
        val mid = fg.getChildAt(1) as LinearLayout
        val title = mid.getChildAt(0) as TextView
        val sub = mid.getChildAt(1) as TextView
        val dur = fg.getChildAt(2) as TextView
        RecInfo.bind(this, icon, rec.name)
        val playing = PlayerHub.isCurrent(rec.uri)
        val star = Meta.starred(this, rec.id)
        title.text = RecInfo.callerOf(rec.name)
        title.setTextColor(if (playing) Ui.GREEN else Ui.text(this))
        title.setTypeface(null, if (playing) Typeface.BOLD else Typeface.NORMAL)
        title.setCompoundDrawablesRelative(
            if (playing) Ui.drawable(this, if (PlayerHub.isPlaying) R.drawable.ic_pause else R.drawable.ic_play, Ui.GREEN, 16) else null,
            null,
            if (star) Ui.drawable(this, R.drawable.ic_star, Ui.STAR, 16) else null,
            null
        )
        title.compoundDrawablePadding = dp(4)
        val note = Meta.note(this, rec.id)
        val tags = Meta.tags(this, rec.id)
        val nMarks = Meta.marks(this, rec.id).size
        val extra = buildList {
            if (tags.isNotEmpty()) add(tags.joinToString(" ") { "#$it" })
            if (nMarks > 0) add("$nMarks 個書籤")
            if (transcripts.containsKey(rec.id)) add("有逐字稿")
        }.joinToString(" · ")
        sub.text = "${RecInfo.appOf(rec.name)} · ${timeFmt.format(Date(rec.dateSec * 1000))} · ${Formatter.formatShortFileSize(this, rec.size)}" +
            (if (extra.isNotEmpty()) "\n$extra" else "") +
            (if (note != null) "\n$note" else "")
        dur.text = if (rec.durationMs > 0) fmtDur(rec.durationMs) else ""
        val check = fg.getChildAt(3) as ImageView
        if (selecting) {
            val on = rec.id in selected
            check.visibility = View.VISIBLE
            check.setImageDrawable(Ui.drawable(this, if (on) R.drawable.ic_checked else R.drawable.ic_unchecked, if (on) Ui.GREEN else Ui.muted(this), 26))
            fg.background = if (on) android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Ui.tint(this@RecordingsActivity, Ui.GREEN, 30))
                setStroke(dp(1).coerceAtLeast(1), Ui.GREEN)
            } else Ui.cardBg(this)
        } else {
            check.visibility = View.GONE
            fg.background = Ui.cardBg(this)
        }
    }

    /** 往右滑加星號、往左滑刪除；點一下播放、長按出選單 */
    private fun attachSwipe(fg: View, actionBg: TextView) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val threshold = dp(90).toFloat()
        var downX = 0f
        var downY = 0f
        var swiping = false
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val rec = fg.tag as? Storage.Rec ?: return true
                when {
                    selecting -> toggleSelect(rec)
                    // 點頭像：看跟這個人的所有通話
                    e.x < dp(64) && RecInfo.hasCaller(rec.name) -> openContact(RecName.person(rec.name)!!)
                    else -> PlayerHub.play(this@RecordingsActivity, rec, titleOf(rec))
                }
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (!swiping) (fg.tag as? Storage.Rec)?.let { toggleSelect(it) }
            }
        })
        fg.setOnTouchListener { v, ev ->
            gd.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; swiping = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!swiping && !selecting && abs(dx) > slop * 2 && abs(dx) > abs(dy) * 1.5f) {
                        swiping = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (swiping) {
                        v.translationX = dx
                        showAction(actionBg, dx, abs(dx) >= threshold)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (swiping) {
                        val dx = v.translationX
                        v.animate().translationX(0f).setDuration(160).withEndAction { actionBg.visibility = View.INVISIBLE }.start()
                        val rec = v.tag as? Storage.Rec
                        if (rec != null && ev.actionMasked == MotionEvent.ACTION_UP) {
                            if (dx <= -threshold) confirmDelete(rec)
                            else if (dx >= threshold) toggleStar(rec)
                        }
                    }
                    swiping = false
                }
            }
            true
        }
    }

    private fun showAction(bg: TextView, dx: Float, armed: Boolean) {
        bg.visibility = View.VISIBLE
        val right = dx > 0
        val color = if (right) Ui.STAR else Ui.RED
        bg.background = Ui.rounded(this, if (armed) color else android.graphics.Color.argb(150, android.graphics.Color.red(color), android.graphics.Color.green(color), android.graphics.Color.blue(color)), 16)
        bg.gravity = (if (right) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
        bg.text = if (right) "加星號／取消" else "刪除"
        val ic = Ui.drawable(this, if (right) R.drawable.ic_star else R.drawable.ic_delete, android.graphics.Color.WHITE, 20)
        if (right) bg.setCompoundDrawablesRelative(ic, null, null, null) else bg.setCompoundDrawablesRelative(null, null, ic, null)
    }

    private fun toggleStar(rec: Storage.Rec) {
        val on = !Meta.starred(this, rec.id)
        Meta.setStar(this, rec.id, on)
        Toast.makeText(this, if (on) "已加星號" else "已取消星號", Toast.LENGTH_SHORT).show()
        rebuildRows()
    }

    private fun titleOf(r: Storage.Rec) = "${RecInfo.callerOf(r.name)} · ${RecInfo.appOf(r.name)}"

    // ───────────── 清單 ─────────────

    private fun rebuildChips() {
        chips.removeAllViews()
        val counts = all.groupingBy { RecInfo.appOf(it.name) }.eachCount()
        val tagCounts = HashMap<String, Int>()
        for (r in all) for (t in Meta.tags(this, r.id)) tagCounts[t] = (tagCounts[t] ?: 0) + 1
        val sel = selectedApp
        if (sel != null && sel != STARRED && !counts.containsKey(sel) &&
            !(sel.startsWith("#") && tagCounts.containsKey(sel.removePrefix("#")))) selectedApp = null
        fun chip(label: String, app: String?, n: Int, iconRes: Int = 0) {
            val on = selectedApp == app
            val tv = TextView(this).apply {
                text = "$label $n"
                textSize = 13.5f
                setTextColor(if (on) Ui.on(Ui.FILL) else Ui.text(this@RecordingsActivity))
                background = Ui.rounded(this@RecordingsActivity, if (on) Ui.FILL else Ui.border(this@RecordingsActivity), 16)
                setPadding(dp(14), dp(7), dp(14), dp(7))
                if (iconRes != 0) {
                    setCompoundDrawablesRelative(Ui.drawable(this@RecordingsActivity, iconRes, if (on) Ui.on(Ui.FILL) else Ui.STAR, 15), null, null, null)
                    compoundDrawablePadding = dp(4)
                }
                setOnClickListener { selectedApp = app; rebuildRows() }
            }
            chips.addView(tv, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        chip("全部", null, all.size)
        val starCount = all.count { Meta.starred(this, it.id) }
        if (starCount > 0) chip("", STARRED, starCount, R.drawable.ic_star)
        counts.entries.sortedByDescending { it.value }.forEach { chip(it.key, it.key, it.value) }
        tagCounts.entries.sortedByDescending { it.value }.forEach { chip("#${it.key}", "#${it.key}", it.value) }
    }

    private fun dayLabel(sec: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = sec * 1000 }
        val today = Calendar.getInstance()
        val yest = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        fun same(a: Calendar, b: Calendar) =
            a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
        return when {
            same(c, today) -> "今天"
            same(c, yest) -> "昨天"
            else -> dayFmt.format(Date(sec * 1000))
        }
    }

    private fun reload() {
        val ctx = applicationContext
        Thread {
            val list = Storage.withDurations(ctx, Storage.list(ctx))
            val tx = Transcriber.all(ctx)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                all = list
                transcripts = tx
                selected.retainAll(list.map { it.id }.toSet())
                updateSelectBar()
                rebuildRows()
                val pp = pendingPlay
                if (pp != null) {
                    pendingPlay = null
                    list.firstOrNull { it.uri.toString() == pp }?.let { if (!PlayerHub.isCurrent(it.uri)) PlayerHub.play(this, it, titleOf(it)) }
                }
                val pn = pendingName
                if (pn != null) {
                    pendingName = null
                    list.firstOrNull { it.uri.toString() == pn }?.let { pickName(it) }
                }
            }
        }.start()
    }

    private fun rebuildRows(chipsToo: Boolean = true) {
        if (!::chips.isInitialized || !::header.isInitialized) return
        if (chipsToo) rebuildChips()
        val q = search.text?.toString()?.trim().orEmpty()
        val filtered = all.filter {
            val sel = selectedApp
            val appOk = when {
                sel == null -> true
                sel == STARRED -> Meta.starred(this, it.id)
                sel.startsWith("#") -> sel.removePrefix("#") in Meta.tags(this, it.id)
                else -> RecInfo.appOf(it.name) == sel
            }
            appOk && (q.isEmpty() || RecInfo.callerOf(it.name).contains(q, ignoreCase = true) ||
                (Meta.note(this, it.id)?.contains(q, ignoreCase = true) == true) ||
                Meta.tags(this, it.id).any { t -> t.contains(q, ignoreCase = true) } ||
                (transcripts[it.id]?.contains(q, ignoreCase = true) == true))
        }
        val out = mutableListOf<Any>()
        var lastDay = ""
        for (r in filtered) {
            val d = dayLabel(r.dateSec)
            if (d != lastDay) { out += d; lastDay = d }
            out += r
        }
        rows = out
        val totalMs = filtered.sumOf { it.durationMs }
        header.text = if (all.isEmpty()) "還沒有錄音" else
            "共 ${filtered.size} 筆 · 總長 ${fmtDur(totalMs)}　點一下播放・點頭像看這個人的通話・長按多選・左右滑星號／刪除"
        adapter.notifyDataSetChanged()
    }

    // ───────────── 截取片段 ─────────────

    private fun clipDialog(rec: Storage.Rec) {
        val total = (if (PlayerHub.isCurrent(rec.uri)) PlayerHub.duration.toLong() else rec.durationMs).coerceAtLeast(0)
        if (total < 2000) {
            Toast.makeText(this, "錄音太短，無法截取", Toast.LENGTH_SHORT).show()
            return
        }
        val pos = if (PlayerHub.isCurrent(rec.uri)) PlayerHub.position.toLong() else 0L
        var startMs = pos.coerceIn(0, total - 1000)
        var endMs = (startMs + 30_000).coerceAtMost(total)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val startLabel = TextView(this)
        val endLabel = TextView(this)
        val startBar = SeekBar(this).apply { max = total.toInt(); progress = startMs.toInt() }
        val endBar = SeekBar(this).apply { max = total.toInt(); progress = endMs.toInt() }
        fun refresh() {
            startLabel.text = "起點 ${fmtDur(startMs)}"
            endLabel.text = "終點 ${fmtDur(endMs)}（長度 ${fmtDur(endMs - startMs)}）"
        }
        startBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                startMs = p.toLong()
                if (endMs <= startMs + 1000) { endMs = (startMs + 1000).coerceAtMost(total); endBar.progress = endMs.toInt() }
                refresh()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        endBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                endMs = p.toLong()
                if (endMs <= startMs + 1000) { startMs = (endMs - 1000).coerceAtLeast(0); startBar.progress = startMs.toInt() }
                refresh()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        box.addView(startLabel); box.addView(startBar)
        box.addView(endLabel); box.addView(endBar)
        box.addView(Ui.note(this, "拖動調整範圍。播放中按剪刀圖示，會從目前播放的位置開始。"))
        refresh()

        AlertDialog.Builder(this)
            .setTitle("截取片段")
            .setView(box)
            .setPositiveButton("儲存") { _, _ -> doClip(rec, startMs, endMs, false) }
            .setNeutralButton("儲存並分享") { _, _ -> doClip(rec, startMs, endMs, true) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doClip(rec: Storage.Rec, startMs: Long, endMs: Long, shareAfter: Boolean) {
        val base = rec.name.removeSuffix(".m4a")
        val prefix = base.substringBefore('_')
        val stamp = stampOf(rec)
        val caller = RecInfo.callerOf(rec.name)
        val label = "片段 ${Media.clipLabel(startMs)}-${Media.clipLabel(endMs)}"
        val who = if (caller.endsWith(" 通話") || caller == RecorderAccessibilityService.MANUAL_LABEL) label else "${caller.take(30)}（$label）"
        val name = Storage.safe("${prefix}_${who}_$stamp") + ".m4a"
        val ctx = applicationContext
        Toast.makeText(this, "截取中…", Toast.LENGTH_SHORT).show()
        Thread {
            val out = Media.clip(ctx, rec.uri, startMs, endMs, name)
            if (out != null) Transcriber.speakers(ctx, rec.id)?.let { t ->
                val a = (startMs / 100).toInt().coerceIn(0, t.length)
                Transcriber.setSpeakers(ctx, android.content.ContentUris.parseId(out), t.substring(a, (endMs / 100).toInt().coerceIn(a, t.length)))
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (out == null) {
                    Toast.makeText(this, "截取失敗，請看運作紀錄", Toast.LENGTH_LONG).show()
                } else {
                    RecLog.i(this, "截取片段：$caller ${Media.clipLabel(startMs)}～${Media.clipLabel(endMs)}")
                    Toast.makeText(this, "已存成新錄音", Toast.LENGTH_SHORT).show()
                    reload()
                    if (shareAfter) {
                        val i = Intent(Intent.ACTION_SEND).setType("audio/mp4")
                            .putExtra(Intent.EXTRA_STREAM, out)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        startActivity(Intent.createChooser(i, "分享片段"))
                    }
                }
            }
        }.start()
    }

    // ───────────── 長按選單 ─────────────

    private fun menu(rec: Storage.Rec) {
        val starred = Meta.starred(this, rec.id)
        val caller = RecInfo.callerOf(rec.name)
        val person = RecName.person(rec.name)
        val items = mutableListOf(
            (if (starred) "取消星號" else "加星號") to { Meta.setStar(this, rec.id, !starred); rebuildRows() },
            "備註" to { noteDialog(rec) },
            "重新命名" to { renameDialog(rec) },
            "截取片段" to { clipDialog(rec) },
            "放大小聲的一方（另存一份）" to { makeLouder(rec) },
            "標籤" to { tagDialog(listOf(rec)) },
            (if (transcripts.containsKey(rec.id)) "查看逐字稿" else "轉成文字（實驗）") to { transcribe(rec) },
            "多選" to { toggleSelect(rec) },
            "分享" to { share(rec) },
            "開啟檔案位置" to { openFolder() },
        )
        if (person == null) items.add(0, "補上對方名字" to { pickName(rec) })
        if (person != null) {
            items.add(0, "查看與「$person」的所有通話" to { openContact(person) })
            items += "以後不錄「$person」" to { excludeContact(person) }
        }
        items += "刪除" to { confirmDelete(rec) }
        AlertDialog.Builder(this)
            .setTitle(caller)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    private fun stampOf(rec: Storage.Rec) = RecName.stamp(rec.name) ?: SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.TAIWAN).format(Date(rec.dateSec * 1000))

    /** 把小聲的一方放大另存新檔，原始檔不動 */
    private fun makeLouder(rec: Storage.Rec) {
        if (RecInfo.isLouder(rec.name)) {
            Toast.makeText(this, "這份已經放大過了", Toast.LENGTH_SHORT).show()
            return
        }
        val base = rec.name.removeSuffix(".m4a")
        val stamp = stampOf(rec)
        val who = RecName.person(rec.name)?.let { "${it.take(30)}（放大）" } ?: "放大"
        val name = Storage.safe("${base.substringBefore('_')}_${who}_$stamp") + ".m4a"
        val ctx = applicationContext
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val box = LinearLayout(this).apply {
            setPadding(dp(24), dp(16), dp(24), 0)
            addView(bar, LinearLayout.LayoutParams(-1, -2))
        }
        val dlg = AlertDialog.Builder(this).setTitle("放大小聲的一方…").setView(box).setCancelable(false)
            .setNegativeButton("停止") { _, _ -> stop.set(true) }.show()
        Thread {
            val out = Louder.make(ctx, rec.uri, name, { p -> runOnUiThread { bar.progress = p } }, { stop.get() })
            if (out != null) try {
                val id = android.content.ContentUris.parseId(out)
                Meta.setMarks(ctx, id, Meta.marks(ctx, rec.id))
                Meta.setTags(ctx, id, Meta.tags(ctx, rec.id))
                Transcriber.speakers(ctx, rec.id)?.let { Transcriber.setSpeakers(ctx, id, it) }
            } catch (_: Exception) {
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                try { dlg.dismiss() } catch (_: Exception) {}
                when {
                    out != null -> {
                        RecLog.i(ctx, "已放大另存：${RecInfo.callerOf(rec.name)}")
                        Toast.makeText(this, "已另存一份放大版", Toast.LENGTH_SHORT).show()
                        pendingPlay = out.toString()
                        reload()
                    }
                    !stop.get() -> Toast.makeText(this, "放大失敗，請看運作紀錄", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun textDialog(title: String, init: String, hint: String, multi: Boolean, onCancel: () -> Unit = {}, onOk: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(init)
            this.hint = hint
            isSingleLine = !multi
            if (multi) minLines = 3
            setSelection(text.length)
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(et, LinearLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("儲存") { _, _ -> onOk(et.text.toString().trim()) }
            .setNegativeButton("取消") { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .show()
    }

    private fun noteDialog(rec: Storage.Rec) {
        textDialog("備註", Meta.note(this, rec.id) ?: "", "例如：討論報價、約時間", true) {
            Meta.setNote(this, rec.id, it)
            rebuildRows()
        }
    }

    private fun renameDialog(rec: Storage.Rec) {
        textDialog("對方名字", RecName.person(rec.name) ?: "", "輸入名字", false) { if (it.isNotEmpty()) setName(rec, it) }
    }

    /** 補名字：從以前錄過的人裡面選，常通話的排前面；同一個通話軟體的優先 */
    private fun pickName(rec: Storage.Rec) {
        val app = RecInfo.appOf(rec.name)
        val names = RecName.frequent(all.map { it.name }, RecName.prefix(rec.name)).take(30)
        if (names.isEmpty()) { renameDialog(rec); return }
        val time = SimpleDateFormat("M月d日 HH:mm", Locale.TAIWAN).format(Date(rec.dateSec * 1000))
        AlertDialog.Builder(this).setTitle("$app $time 是跟誰？")
            .setItems((listOf("輸入其他名字…") + names).toTypedArray()) { _, w ->
                if (w == 0) renameDialog(rec) else setName(rec, names[w - 1])
            }
            .setNegativeButton("取消", null).show()
    }

    private fun setName(rec: Storage.Rec, newCaller: String) {
        val base = rec.name.removeSuffix(".m4a")
        val prefix = base.substringBefore('_')
        val stamp = stampOf(rec)
        val newName = Storage.safe(listOf(prefix, RecName.relabel(rec.name, newCaller), stamp).joinToString("_")) + ".m4a"
        try {
            Storage.rename(this, rec.uri, newName)
            reload()
        } catch (_: SecurityException) {
            // 不是這個 App 錄的檔案，要請系統同意修改
            try {
                pendingRename = rec.uri to newName
                val pi = MediaStore.createWriteRequest(contentResolver, listOf(rec.uri))
                startIntentSenderForResult(pi.intentSender, 8, null, 0, 0, 0)
            } catch (e2: Exception) {
                pendingRename = null
                Toast.makeText(this, "無法改名：${e2.message}", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "無法改名：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun excludeContact(name: String) {
        if (Prefs.contactMode(this) == 1) {
            val left = Prefs.contactList(this, 1).filterNot { CallNames.inList(listOf(it), name, false) }
            Prefs.setContactList(this, 1, left)
            val other = left.firstOrNull { CallNames.inList(listOf(it), name, true) }
            Toast.makeText(this, if (other == null) "已從「只錄名單」移除「$name」" else "名單裡的「$other」也包含這個人，還是會錄。請到設定修改名單", Toast.LENGTH_LONG).show()
        } else {
            val list = Prefs.contactList(this, 2)
            if (!CallNames.inList(list, name, false)) Prefs.setContactList(this, 2, list + name)
            Prefs.setContactMode(this, 2)
            Toast.makeText(this, "以後不會錄「$name」（可到設定 → 對象與儲存修改）", Toast.LENGTH_LONG).show()
        }
    }

    /** 用檔案管理員打開 Recordings/通話錄音 資料夾 */
    private fun openFolder() {
        val folder = Storage.REL.trimEnd('/')
        val docUri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$folder")
        val tries = mutableListOf<Intent>(
            Intent(Intent.ACTION_VIEW).setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            Intent(Intent.ACTION_VIEW).setDataAndType(docUri, "vnd.android.document/directory")
                .setPackage("com.google.android.documentsui"),
            Intent(Intent.ACTION_VIEW).setDataAndType(docUri, "vnd.android.document/directory")
                .setPackage("com.android.documentsui"),
        )
        listOf("com.android.fileexplorer", "com.mi.android.globalFileexplorer").forEach { pkg ->
            packageManager.getLaunchIntentForPackage(pkg)?.let { tries += it }
        }
        for ((i, intent) in tries.withIndex()) {
            try {
                startActivity(intent)
                if (i >= 3) Toast.makeText(this, "請到：內部儲存空間 / $folder", Toast.LENGTH_LONG).show()
                return
            } catch (_: Exception) {
            }
        }
        Toast.makeText(this, "找不到檔案管理員，請手動到：內部儲存空間 / $folder", Toast.LENGTH_LONG).show()
    }

    private fun share(rec: Storage.Rec) {
        val i = Intent(Intent.ACTION_SEND)
            .setType("audio/mp4")
            .putExtra(Intent.EXTRA_STREAM, rec.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "分享錄音"))
    }

    private fun confirmDelete(rec: Storage.Rec) {
        AlertDialog.Builder(this)
            .setMessage("確定刪除「${RecInfo.callerOf(rec.name)}」這通錄音？會先放到回收桶，30 天內可以還原。")
            .setPositiveButton("刪除") { _, _ -> delete(rec) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun delete(rec: Storage.Rec) {
        if (PlayerHub.isCurrent(rec.uri)) PlayerHub.stop()
        try {
            if (!Trash.put(this, rec.uri)) { Toast.makeText(this, "刪除失敗", Toast.LENGTH_SHORT).show(); return }
            Toast.makeText(this, "已移到回收桶（設定 → 工具 → 回收桶）", Toast.LENGTH_SHORT).show()
            WidgetProvider.refresh(this)
            reload()
        } catch (_: SecurityException) {
            // 重新安裝前錄的檔案不屬於這個 App，要請系統確認
            try {
                Trash.remember(this, rec.uri)
                val pi = MediaStore.createTrashRequest(contentResolver, listOf(rec.uri), true)
                startIntentSenderForResult(pi.intentSender, 7, null, 0, 0, 0)
            } catch (e2: Exception) {
                Toast.makeText(this, "無法刪除：${e2.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ───────────── 多選 ─────────────

    private fun buildSelectBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), 0)
            visibility = View.GONE
        }
        fun ib(res: Int, desc: String, onClick: () -> Unit) = ImageView(this).apply {
            setImageDrawable(Ui.drawable(this@RecordingsActivity, res, Ui.text(this@RecordingsActivity), 22))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = desc
            val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
            background = ta.getDrawable(0)
            ta.recycle()
            setOnClickListener { onClick() }
            setOnLongClickListener { Toast.makeText(this@RecordingsActivity, desc, Toast.LENGTH_SHORT).show(); true }
        }
        bar.addView(ib(R.drawable.ic_close, "取消多選") { exitSelect() })
        selectCount = TextView(this).apply {
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.text(this@RecordingsActivity))
        }
        bar.addView(selectCount, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(ib(R.drawable.ic_select_all, "全選") { selectAllShown() })
        bar.addView(ib(R.drawable.ic_star_outline, "加星號／取消") { starSelected() })
        bar.addView(ib(R.drawable.ic_tag, "標籤") { tagDialog(selectedRecs()) })
        bar.addView(ib(R.drawable.ic_share, "分享") { shareMany(selectedRecs()) })
        bar.addView(ib(R.drawable.ic_delete, "刪除") { deleteMany(selectedRecs()) })
        bar.addView(ib(R.drawable.ic_more, "更多") {
            val list = selectedRecs()
            if (list.size == 1) menu(list[0]) else Toast.makeText(this, "選一通才能看更多選項", Toast.LENGTH_SHORT).show()
        })
        return bar
    }

    private fun selectedRecs() = all.filter { it.id in selected }

    private fun toggleSelect(rec: Storage.Rec) {
        if (!selected.remove(rec.id)) selected += rec.id
        updateSelectBar()
        adapter.notifyDataSetChanged()
    }

    private fun exitSelect() {
        selected.clear()
        updateSelectBar()
        adapter.notifyDataSetChanged()
    }

    private fun selectAllShown() {
        val shown = rows.filterIsInstance<Storage.Rec>().map { it.id }
        if (selected.containsAll(shown)) selected.removeAll(shown.toSet()) else selected.addAll(shown)
        updateSelectBar()
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectBar() {
        if (!::selectBar.isInitialized) return
        selectBar.visibility = if (selecting) View.VISIBLE else View.GONE
        searchRow.visibility = if (selecting) View.GONE else View.VISIBLE
        selectCount.text = "已選 ${selected.size} 通"
    }

    private fun starSelected() {
        val list = selectedRecs()
        val allStarred = list.all { Meta.starred(this, it.id) }
        list.forEach { Meta.setStar(this, it.id, !allStarred) }
        Toast.makeText(this, if (allStarred) "已取消 ${list.size} 通的星號" else "已幫 ${list.size} 通加星號", Toast.LENGTH_SHORT).show()
        rebuildRows()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (selecting) exitSelect() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ───────────── 標籤 ─────────────

    /** pending：剛才勾選、還沒按確定的（去新增標籤再回來時用） */
    private fun tagDialog(recs: List<Storage.Rec>, pending: Map<String, Boolean> = emptyMap()) {
        if (recs.isEmpty()) return
        // 已經從「管理標籤」刪掉、但錄音上還有的也要列出來，才拿得掉
        val tags = (Prefs.tagList(this) + recs.flatMap { Meta.tags(this, it.id) }).distinct()
        val initial = BooleanArray(tags.size) { i -> recs.all { tags[i] in Meta.tags(this, it.id) } }
        val now = BooleanArray(tags.size) { i -> pending[tags[i]] ?: initial[i] }
        val touched = BooleanArray(tags.size) { i -> tags[i] in pending }
        AlertDialog.Builder(this)
            .setTitle(if (recs.size == 1) "標籤" else "幫 ${recs.size} 通加標籤")
            .setMultiChoiceItems(tags.toTypedArray(), now) { _, which, checked -> now[which] = checked; touched[which] = true }
            .setPositiveButton("確定") { _, _ ->
                for (r in recs) {
                    val cur = Meta.tags(this, r.id).toMutableList()
                    tags.forEachIndexed { i, t ->
                        if (!touched[i]) return@forEachIndexed
                        if (now[i] && t !in cur) cur += t
                        if (!now[i]) cur.remove(t)
                    }
                    Meta.setTags(this, r.id, cur)
                }
                rebuildRows()
            }
            .setNeutralButton("新增標籤") { _, _ ->
                val kept = tags.indices.filter { touched[it] }.associate { tags[it] to now[it] }
                textDialog("新增標籤", "", "例如：客戶、家人", false, onCancel = { tagDialog(recs, kept) }) { name ->
                    if (name.isNotBlank()) Prefs.setTagList(this, Prefs.tagList(this) + name.replace("\n", " ").trim())
                    tagDialog(recs, kept)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ───────────── 分享、刪除多通 ─────────────

    private fun shareMany(recs: List<Storage.Rec>) {
        if (recs.isEmpty()) return
        if (recs.size == 1) { share(recs[0]); return }
        val uris = ArrayList(recs.map { it.uri })
        val i = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setType("audio/mp4")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val clip = android.content.ClipData.newRawUri("", uris[0])
        for (k in 1 until uris.size) clip.addItem(android.content.ClipData.Item(uris[k]))
        i.clipData = clip
        startActivity(Intent.createChooser(i, "分享 ${recs.size} 通錄音"))
    }

    private fun deleteMany(recs: List<Storage.Rec>) {
        if (recs.isEmpty()) return
        AlertDialog.Builder(this)
            .setMessage("確定刪除這 ${recs.size} 通錄音？會先放到回收桶，30 天內可以還原。")
            .setPositiveButton("刪除") { _, _ ->
                val notMine = ArrayList<Uri>()
                var done = 0
                for (r in recs) {
                    if (PlayerHub.isCurrent(r.uri)) PlayerHub.stop()
                    try {
                        if (Trash.put(this, r.uri)) done++
                    } catch (_: SecurityException) {
                        notMine += r.uri
                    }
                }
                if (notMine.isNotEmpty()) {
                    try {
                        notMine.forEach { Trash.remember(this, it) }
                        val pi = MediaStore.createTrashRequest(contentResolver, notMine, true)
                        startIntentSenderForResult(pi.intentSender, 7, null, 0, 0, 0)
                    } catch (_: Exception) {
                    }
                }
                RecLog.i(this, "把 $done 通錄音移到回收桶")
                if (done > 0) Toast.makeText(this, "已把 $done 通移到回收桶（設定 → 工具 → 回收桶）", Toast.LENGTH_SHORT).show()
                selected.clear()
                updateSelectBar()
                WidgetProvider.refresh(this)
                reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ───────────── 聯絡人、逐字稿 ─────────────

    private fun openContact(name: String) {
        startActivity(Intent(this, ContactActivity::class.java).putExtra(ContactActivity.EXTRA_NAME, name))
    }

    override fun onTranscriptChanged() = reload()

    private fun transcribe(rec: Storage.Rec) {
        val text = transcripts[rec.id]
        if (text != null) {
            // 正在搜尋的字，打開後直接跳到那一句
            val q = search.text?.toString()?.trim().orEmpty()
            Transcriber.open(this, rec, if (q.isNotEmpty() && text.contains(q, ignoreCase = true)) q else "")
            return
        }
        Transcriber.start(this, rec) { reload() }
    }
}
