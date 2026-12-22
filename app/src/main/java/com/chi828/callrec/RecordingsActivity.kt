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
        private const val STARRED = "★"
    }

    override val tab = TAB_RECORDINGS

    private lateinit var header: TextView
    private lateinit var listView: ListView
    private lateinit var search: EditText
    private lateinit var chips: LinearLayout
    private var selectedApp: String? = null      // null = 全部

    private var all: List<Storage.Rec> = emptyList()
    private var rows: List<Any> = emptyList()   // String = 日期標題，Storage.Rec = 錄音
    private var pendingPlay: String? = null
    private var pendingRename: Pair<Uri, String>? = null
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.TAIWAN)
    private val dayFmt = SimpleDateFormat("M月d日（E）", Locale.TAIWAN)
    private var lastPlayKey = ""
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
            hint = "搜尋名字或備註"
            isSingleLine = true
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = rebuildRows()
            })
        }
        top.addView(search)
        top.addView(ImageView(this).apply {
            setImageDrawable(Ui.drawable(this@RecordingsActivity, R.drawable.ic_folder, Ui.muted(this@RecordingsActivity), 22))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "開啟檔案位置"
            setOnClickListener { openFolder() }
        })
        root.addView(top)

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
        pendingPlay = intent?.getStringExtra(EXTRA_PLAY)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        pendingPlay = intent?.getStringExtra(EXTRA_PLAY)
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
        sub.text = "${RecInfo.appOf(rec.name)} · ${timeFmt.format(Date(rec.dateSec * 1000))} · ${Formatter.formatShortFileSize(this, rec.size)}" +
            (if (note != null) "\n$note" else "")
        dur.text = if (rec.durationMs > 0) fmtDur(rec.durationMs) else ""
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
                (fg.tag as? Storage.Rec)?.let { PlayerHub.play(this@RecordingsActivity, it, titleOf(it)) }
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (!swiping) (fg.tag as? Storage.Rec)?.let { menu(it) }
            }
        })
        fg.setOnTouchListener { v, ev ->
            gd.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; swiping = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!swiping && abs(dx) > slop * 2 && abs(dx) > abs(dy) * 1.5f) {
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
        if (selectedApp != null && selectedApp != STARRED && !counts.containsKey(selectedApp)) selectedApp = null
        fun chip(label: String, app: String?, n: Int, iconRes: Int = 0) {
            val on = selectedApp == app
            val tv = TextView(this).apply {
                text = "$label $n"
                textSize = 13.5f
                setTextColor(if (on) android.graphics.Color.WHITE else Ui.text(this@RecordingsActivity))
                background = Ui.rounded(this@RecordingsActivity, if (on) Ui.GREEN else Ui.border(this@RecordingsActivity), 16)
                setPadding(dp(14), dp(7), dp(14), dp(7))
                if (iconRes != 0) {
                    setCompoundDrawablesRelative(Ui.drawable(this@RecordingsActivity, iconRes, if (on) android.graphics.Color.WHITE else Ui.STAR, 15), null, null, null)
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
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                all = list
                rebuildRows()
                val pp = pendingPlay
                if (pp != null) {
                    pendingPlay = null
                    list.firstOrNull { it.uri.toString() == pp }?.let { if (!PlayerHub.isCurrent(it.uri)) PlayerHub.play(this, it, titleOf(it)) }
                }
            }
        }.start()
    }

    private fun rebuildRows() {
        if (!::chips.isInitialized) return
        rebuildChips()
        val q = search.text?.toString()?.trim().orEmpty()
        val filtered = all.filter {
            val appOk = when (selectedApp) {
                null -> true
                STARRED -> Meta.starred(this, it.id)
                else -> RecInfo.appOf(it.name) == selectedApp
            }
            appOk && (q.isEmpty() || RecInfo.callerOf(it.name).contains(q, ignoreCase = true) ||
                (Meta.note(this, it.id)?.contains(q, ignoreCase = true) == true))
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
            "共 ${filtered.size} 筆 · 總長 ${fmtDur(totalMs)}　點一下播放，往右滑加星號、往左滑刪除，長按看更多"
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
        val stamp = if (base.length >= 19) base.takeLast(19)
        else SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.TAIWAN).format(Date(rec.dateSec * 1000))
        val caller = RecInfo.callerOf(rec.name)
        val label = "片段 ${Media.clipLabel(startMs)}-${Media.clipLabel(endMs)}"
        val who = if (caller.endsWith(" 通話") || caller == RecorderAccessibilityService.MANUAL_LABEL) label else "$caller（$label）"
        val name = Storage.safe("${prefix}_${who.replace('_', ' ')}_$stamp") + ".m4a"
        val ctx = applicationContext
        Toast.makeText(this, "截取中…", Toast.LENGTH_SHORT).show()
        Thread {
            val out = Media.clip(ctx, rec.uri, startMs, endMs, name)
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
        val known = !caller.endsWith(" 通話") && caller != RecorderAccessibilityService.MANUAL_LABEL
        val items = mutableListOf(
            (if (starred) "取消星號" else "加星號") to { Meta.setStar(this, rec.id, !starred); rebuildRows() },
            "備註" to { noteDialog(rec) },
            "重新命名" to { renameDialog(rec) },
            "截取片段" to { clipDialog(rec) },
            "分享" to { share(rec) },
            "開啟檔案位置" to { openFolder() },
        )
        if (known) items += "以後不錄「$caller」" to { excludeContact(caller) }
        items += "刪除" to { confirmDelete(rec) }
        AlertDialog.Builder(this)
            .setTitle(caller)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    private fun textDialog(title: String, init: String, hint: String, multi: Boolean, onOk: (String) -> Unit) {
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
            .setNegativeButton("取消", null)
            .show()
    }

    private fun noteDialog(rec: Storage.Rec) {
        textDialog("備註", Meta.note(this, rec.id) ?: "", "例如：討論報價、約時間", true) {
            Meta.setNote(this, rec.id, it)
            rebuildRows()
        }
    }

    private fun renameDialog(rec: Storage.Rec) {
        val caller = RecInfo.callerOf(rec.name)
        val init = if (caller.endsWith(" 通話") || caller == RecorderAccessibilityService.MANUAL_LABEL) "" else caller
        textDialog("對方名字", init, "輸入名字", false) { newCaller ->
            if (newCaller.isEmpty()) return@textDialog
            val base = rec.name.removeSuffix(".m4a")
            val prefix = base.substringBefore('_')
            val stamp = if (base.length >= 19) base.takeLast(19) else SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.TAIWAN).format(Date(rec.dateSec * 1000))
            val newName = Storage.safe(listOf(prefix, newCaller.replace('_', ' '), stamp).joinToString("_")) + ".m4a"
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
    }

    private fun excludeContact(name: String) {
        val list = Prefs.contactList(this).toMutableList()
        if (Prefs.contactMode(this) == 1) {
            list.removeAll { it.equals(name, ignoreCase = true) }
            Prefs.setContactList(this, list)
            Toast.makeText(this, "已從「只錄名單」移除「$name」", Toast.LENGTH_LONG).show()
        } else {
            if (list.none { it.equals(name, ignoreCase = true) }) list += name
            Prefs.setContactList(this, list)
            Prefs.setContactMode(this, 2)
            Toast.makeText(this, "以後不會錄「$name」（可在主畫面的名單設定修改）", Toast.LENGTH_LONG).show()
        }
    }

    /** 用檔案管理員打開 Recordings/LINE錄音 資料夾 */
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
            .setMessage("確定刪除「${RecInfo.callerOf(rec.name)}」這通錄音？刪除後無法復原。")
            .setPositiveButton("刪除") { _, _ -> delete(rec) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun delete(rec: Storage.Rec) {
        if (PlayerHub.isCurrent(rec.uri)) PlayerHub.stop()
        try {
            contentResolver.delete(rec.uri, null, null)
            reload()
        } catch (_: SecurityException) {
            // 重新安裝前錄的檔案不屬於這個 App，要請系統確認
            try {
                val pi = MediaStore.createDeleteRequest(contentResolver, listOf(rec.uri))
                startIntentSenderForResult(pi.intentSender, 7, null, 0, 0, 0)
            } catch (e2: Exception) {
                Toast.makeText(this, "無法刪除：${e2.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
