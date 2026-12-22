package com.chi828.callrec

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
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

class RecordingsActivity : BaseActivity() {

    companion object {
        const val EXTRA_PLAY = "play"
        private const val STARRED = "★"
    }

    private lateinit var header: TextView
    private lateinit var listView: ListView
    private lateinit var search: EditText
    private lateinit var chips: LinearLayout
    private var selectedApp: String? = null      // null = 全部
    private val iconCache = HashMap<String, Drawable?>()
    private lateinit var playerBar: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var playBtn: Button
    private lateinit var seek: SeekBar
    private lateinit var timeText: TextView

    private var all: List<Storage.Rec> = emptyList()
    private var rows: List<Any> = emptyList()   // String = 日期標題，Storage.Rec = 錄音
    private var player: MediaPlayer? = null
    private var playingUri: Uri? = null
    private var pendingPlay: String? = null
    private var playingRec: Storage.Rec? = null
    private var silent: List<Pair<Long, Long>> = emptyList()
    private var skippedMs = 0L
    private var speedIdx = 0
    private val speeds = listOf(1.0f, 1.25f, 1.5f, 2.0f)
    private lateinit var speedBtn: Button
    private lateinit var skipBtn: Button
    private var pendingRename: Pair<Uri, String>? = null
    private val h = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.TAIWAN)
    private val dayFmt = SimpleDateFormat("M月d日（E）", Locale.TAIWAN)

    private val progressTick = object : Runnable {
        override fun run() {
            val p = player ?: return
            try {
                // 跳過靜音：播到長靜音段落時直接跳到段落結尾
                if (skipSilenceOn() && p.isPlaying) {
                    val pos = p.currentPosition.toLong()
                    val r = silent.firstOrNull { pos >= it.first && pos < it.second - 400 }
                    if (r != null) {
                        p.seekTo((r.second - 200).toInt())
                        skippedMs += r.second - 200 - pos
                    }
                }
                seek.max = p.duration
                seek.progress = p.currentPosition
                val skipped = if (skippedMs >= 1000) "（已跳過 ${skippedMs / 1000} 秒）" else ""
                timeText.text = "${fmtDur(p.currentPosition.toLong())} / ${fmtDur(p.duration.toLong())}$skipped"
                playBtn.text = if (p.isPlaying) "⏸" else "▶"
            } catch (_: Exception) {
            }
            h.postDelayed(this, 250)
        }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is String) 0 else 1
        override fun isEnabled(position: Int) = rows[position] !is String

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val ctx = this@RecordingsActivity
            val item = rows[position]
            if (item is String) {
                val tv = (convertView as? TextView) ?: TextView(ctx).apply {
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Ui.GREEN)
                    setPadding(dp(16), dp(14), dp(16), dp(4))
                }
                tv.text = item
                return tv
            }
            val rec = item as Storage.Rec
            val ll = (convertView as? LinearLayout) ?: LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                addView(ImageView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(12) }
                })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    addView(TextView(ctx).apply { textSize = 16f; maxLines = 1 })
                    addView(TextView(ctx).apply { textSize = 12.5f; alpha = 0.65f })
                })
                addView(TextView(ctx).apply { textSize = 14f; alpha = 0.8f })
            }
            val playing = rec.uri == playingUri
            val icon = ll.getChildAt(0) as ImageView
            val mid = ll.getChildAt(1) as LinearLayout
            val title = mid.getChildAt(0) as TextView
            val sub = mid.getChildAt(1) as TextView
            val dur = ll.getChildAt(2) as TextView
            val app = appOf(rec.name)
            val d = appIcon(app)
            if (d != null) icon.setImageDrawable(d) else icon.setImageResource(android.R.drawable.ic_btn_speak_now)
            val star = Meta.starred(ctx, rec.id)
            title.text = (if (playing) "🔊 " else "") + (if (star) "⭐ " else "") + callerOf(rec.name)
            title.setTextColor(if (playing) Ui.GREEN else sub.currentTextColor)
            title.setTypeface(null, if (playing) Typeface.BOLD else Typeface.NORMAL)
            val note = Meta.note(ctx, rec.id)
            sub.text = "$app  ·  ${timeFmt.format(Date(rec.dateSec * 1000))}  ·  ${Formatter.formatShortFileSize(ctx, rec.size)}" +
                (if (note != null) "\n📝 $note" else "")
            dur.text = if (rec.durationMs > 0) fmtDur(rec.durationMs) else ""
            return ll
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // 上方：搜尋 + 開啟資料夾
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), 0)
        }
        search = EditText(this).apply {
            hint = "🔍 搜尋名字或備註"
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = rebuildRows()
            })
        }
        top.addView(search)
        top.addView(Ui.button(this, "📂 資料夾", Ui.GRAY) { openFolder() })
        root.addView(top)

        chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(4), dp(8), 0)
        }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        })

        header = TextView(this).apply {
            setPadding(dp(16), dp(4), dp(16), 0)
            textSize = 12.5f
            alpha = 0.7f
        }
        root.addView(header)

        listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            adapter = this@RecordingsActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> (rows[pos] as? Storage.Rec)?.let { togglePlay(it) } }
            setOnItemLongClickListener { _, _, pos, _ ->
                (rows[pos] as? Storage.Rec)?.let { menu(it) }
                true
            }
        }
        root.addView(listView)

        // 下方播放列
        playerBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = Ui.rounded(this@RecordingsActivity, Ui.CARD, 0)
            setPadding(dp(14), dp(8), dp(14), dp(10))
        }
        playerTitle = TextView(this).apply { textSize = 14f; maxLines = 1; setTypeface(typeface, Typeface.BOLD) }
        val seekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        seek = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) try { player?.seekTo(progress) } catch (_: Exception) {}
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        timeText = TextView(this).apply { textSize = 12f; setPadding(dp(4), 0, 0, 0) }
        seekRow.addView(seek)
        seekRow.addView(timeText)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun small(text: String, color: Int, action: () -> Unit) = Ui.button(this, text, color) { action() }.apply {
            textSize = 13f
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(2), 0, dp(2), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(3) }
        }
        playBtn = small("⏸", Ui.GREEN) { pauseResume() }
        speedBtn = small("1×", Ui.GRAY) { cycleSpeed() }
        skipBtn = small("跳靜音", Ui.GRAY) { toggleSkipSilence() }
        controls.addView(small("⏪10", Ui.GRAY) { jump(-10_000) })
        controls.addView(playBtn)
        controls.addView(small("10⏩", Ui.GRAY) { jump(10_000) })
        controls.addView(speedBtn)
        controls.addView(skipBtn)
        controls.addView(small("✂️", Ui.BLUE) { playingRec?.let { clipDialog(it) } })
        controls.addView(small("⏹", Ui.GRAY) { stopPlay() })
        playerBar.addView(playerTitle)
        playerBar.addView(seekRow)
        playerBar.addView(controls)
        updateSkipBtn()
        root.addView(playerBar)

        setContentView(root)
        pendingPlay = intent?.getStringExtra(EXTRA_PLAY)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        pendingPlay = intent?.getStringExtra(EXTRA_PLAY)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onPause() {
        super.onPause()
        stopPlay()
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

    private fun dp(v: Int) = Ui.dp(this, v)

    /** 從檔名取出通話軟體：App_名字_yyyy-MM-dd_HH-mm-ss.m4a */
    private fun appOf(fileName: String): String {
        val prefix = fileName.substringBefore('_', "")
        return when {
            prefix.isEmpty() -> "其他"
            prefix == "VoIP" -> "網路通話"
            else -> prefix
        }
    }

    /** 從檔名取出對方名字 */
    private fun callerOf(fileName: String): String {
        var n = fileName.removeSuffix(".m4a").substringAfter('_', "")
        n = if (n.length >= 19) n.dropLast(19).trimEnd('_') else ""
        return n.ifBlank { "${appOf(fileName)} 通話" }
    }

    private fun appIcon(label: String): Drawable? = iconCache.getOrPut(label) {
        val pkgs = CallState.pkgsOfLabel(label)
        if (pkgs.isEmpty()) return@getOrPut null
        // 普通電話用手機的電話 App 圖示；其他用該通話軟體的圖示（同名的都試）
        val candidates = if (CallState.PHONE in pkgs)
            listOf("com.android.contacts", "com.google.android.dialer", "com.android.dialer") else pkgs
        for (p in candidates) {
            try { return@getOrPut packageManager.getApplicationIcon(p) } catch (_: Exception) {}
        }
        null
    }

    /** 依通話軟體分類的按鈕列 */
    private fun rebuildChips() {
        chips.removeAllViews()
        val counts = all.groupingBy { appOf(it.name) }.eachCount()
        if (selectedApp != null && selectedApp != STARRED && !counts.containsKey(selectedApp)) selectedApp = null
        fun chip(label: String, app: String?, n: Int) {
            val b = Ui.button(this, "$label $n", if (selectedApp == app) Ui.GREEN else Ui.GRAY) {
                selectedApp = app
                rebuildRows()
            }
            b.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) }
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(dp(12), 0, dp(12), 0)
            chips.addView(b)
        }
        chip("全部", null, all.size)
        val starCount = all.count { Meta.starred(this, it.id) }
        if (starCount > 0) chip("⭐", STARRED, starCount)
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
                    list.firstOrNull { it.uri.toString() == pp }?.let { if (it.uri != playingUri) togglePlay(it) }
                }
            }
        }.start()
    }

    private fun rebuildRows() {
        rebuildChips()
        val q = search.text?.toString()?.trim().orEmpty()
        val filtered = all.filter {
            val appOk = when (selectedApp) {
                null -> true
                STARRED -> Meta.starred(this, it.id)
                else -> appOf(it.name) == selectedApp
            }
            appOk && (q.isEmpty() || callerOf(it.name).contains(q, ignoreCase = true) ||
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
            "共 ${filtered.size} 筆 · 總長 ${fmtDur(totalMs)}　點一下播放，長按分享／刪除"
        adapter.notifyDataSetChanged()
    }

    // ───────────── 播放 ─────────────

    private fun togglePlay(rec: Storage.Rec) {
        if (rec.uri == playingUri) { pauseResume(); return }
        stopPlay()
        try {
            val mp = MediaPlayer()
            mp.setDataSource(this, rec.uri)
            mp.setOnCompletionListener {
                playBtn.text = "▶"
                try { it.seekTo(0) } catch (_: Exception) {}
            }
            mp.prepare()
            mp.start()
            player = mp
            playingUri = rec.uri
            playingRec = rec
            silent = emptyList()
            skippedMs = 0L
            applySpeed()
            if (skipSilenceOn()) analyzeSilence(rec)
            playerTitle.text = "🔊 ${callerOf(rec.name)} · ${dayLabel(rec.dateSec)} ${timeFmt.format(Date(rec.dateSec * 1000))}"
            playerBar.visibility = View.VISIBLE
            h.removeCallbacks(progressTick)
            h.post(progressTick)
        } catch (e: Exception) {
            Toast.makeText(this, "無法播放：${e.message}", Toast.LENGTH_SHORT).show()
        }
        adapter.notifyDataSetChanged()
    }

    private fun pauseResume() {
        val p = player ?: return
        try { if (p.isPlaying) p.pause() else p.start() } catch (_: Exception) {}
        playBtn.text = if (p.isPlaying) "⏸" else "▶"
    }

    private fun stopPlay() {
        h.removeCallbacks(progressTick)
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
        playingUri = null
        playingRec = null
        silent = emptyList()
        if (::playerBar.isInitialized) playerBar.visibility = View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun jump(deltaMs: Int) {
        val p = player ?: return
        try {
            p.seekTo((p.currentPosition + deltaMs).coerceIn(0, p.duration))
        } catch (_: Exception) {
        }
    }

    private fun applySpeed() {
        val p = player ?: return
        speedBtn.text = "${speeds[speedIdx].toString().removeSuffix(".0")}×"
        try {
            val wasPlaying = p.isPlaying
            p.playbackParams = p.playbackParams.setSpeed(speeds[speedIdx])
            if (!wasPlaying) p.pause()      // 暫停中改速度不要自己開始播
        } catch (_: Exception) {
        }
    }

    private fun cycleSpeed() {
        speedIdx = (speedIdx + 1) % speeds.size
        applySpeed()
        if (player == null) speedBtn.text = "${speeds[speedIdx].toString().removeSuffix(".0")}×"
    }

    private fun skipSilenceOn() = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("skipSilence", false)

    private fun updateSkipBtn() {
        val on = skipSilenceOn()
        skipBtn.text = if (on) "跳靜音✓" else "跳靜音"
        Ui.tint(skipBtn, if (on) Ui.GREEN else Ui.GRAY)
    }

    private fun toggleSkipSilence() {
        val on = !skipSilenceOn()
        getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("skipSilence", on).apply()
        updateSkipBtn()
        val rec = playingRec
        if (on && rec != null && silent.isEmpty()) analyzeSilence(rec)
        Toast.makeText(this, if (on) "播放時會自動跳過超過 1.5 秒的靜音" else "不跳過靜音", Toast.LENGTH_SHORT).show()
    }

    private fun analyzeSilence(rec: Storage.Rec) {
        val ctx = applicationContext
        Thread {
            val ranges = Media.silentRanges(ctx, rec.uri)
            runOnUiThread {
                if (playingUri == rec.uri) {
                    silent = ranges
                    if (ranges.isNotEmpty()) {
                        val total = ranges.sumOf { it.second - it.first } / 1000
                        Toast.makeText(this, "找到 ${ranges.size} 段靜音，共 $total 秒", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    // ───────────── 截取片段 ─────────────

    private fun clipDialog(rec: Storage.Rec) {
        val total = (player?.takeIf { rec.uri == playingUri }?.duration?.toLong() ?: rec.durationMs).coerceAtLeast(0)
        if (total < 2000) {
            Toast.makeText(this, "錄音太短，無法截取", Toast.LENGTH_SHORT).show()
            return
        }
        val pos = player?.takeIf { rec.uri == playingUri }?.currentPosition?.toLong() ?: 0L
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
        box.addView(Ui.note(this, "拖動調整範圍。播放中按 ✂️ 會從目前播放的位置開始。"))
        refresh()

        AlertDialog.Builder(this)
            .setTitle("✂️ 截取片段")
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
        val caller = callerOf(rec.name)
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
        val caller = callerOf(rec.name)
        val known = !caller.endsWith(" 通話") && caller != RecorderAccessibilityService.MANUAL_LABEL
        val items = mutableListOf(
            (if (starred) "☆ 取消星號" else "⭐ 加星號") to { Meta.setStar(this, rec.id, !starred); rebuildRows() },
            "📝 備註" to { noteDialog(rec) },
            "✏️ 重新命名" to { renameDialog(rec) },
            "✂️ 截取片段" to { clipDialog(rec) },
            "📤 分享" to { share(rec) },
            "📂 開啟檔案位置" to { openFolder() },
        )
        if (known) items += "🚫 以後不錄「$caller」" to { excludeContact(caller) }
        items += "🗑 刪除" to { confirmDelete(rec) }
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
        val caller = callerOf(rec.name)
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
            .setMessage("確定刪除「${callerOf(rec.name)}」這通錄音？刪除後無法復原。")
            .setPositiveButton("刪除") { _, _ -> delete(rec) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun delete(rec: Storage.Rec) {
        if (rec.uri == playingUri) stopPlay()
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
