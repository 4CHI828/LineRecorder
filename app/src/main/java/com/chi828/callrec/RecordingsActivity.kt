package com.chi828.callrec

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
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

class RecordingsActivity : Activity() {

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
    private val h = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.TAIWAN)
    private val dayFmt = SimpleDateFormat("M月d日（E）", Locale.TAIWAN)

    private val progressTick = object : Runnable {
        override fun run() {
            val p = player ?: return
            try {
                seek.max = p.duration
                seek.progress = p.currentPosition
                timeText.text = "${fmtDur(p.currentPosition.toLong())} / ${fmtDur(p.duration.toLong())}"
                playBtn.text = if (p.isPlaying) "⏸" else "▶"
            } catch (_: Exception) {
            }
            h.postDelayed(this, 300)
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
            title.text = (if (playing) "🔊 " else "") + callerOf(rec.name)
            title.setTextColor(if (playing) Ui.GREEN else sub.currentTextColor)
            title.setTypeface(null, if (playing) Typeface.BOLD else Typeface.NORMAL)
            sub.text = "$app  ·  ${timeFmt.format(Date(rec.dateSec * 1000))}  ·  ${Formatter.formatShortFileSize(ctx, rec.size)}"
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
            hint = "🔍 搜尋名字"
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
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        playBtn = Ui.button(this, "⏸", Ui.GREEN) { pauseResume() }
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
        timeText = TextView(this).apply { textSize = 12f; setPadding(dp(4), 0, dp(8), 0) }
        val stopBtn = Ui.button(this, "⏹", Ui.GRAY) { stopPlay() }
        controls.addView(playBtn)
        controls.addView(seek)
        controls.addView(timeText)
        controls.addView(stopBtn)
        playerBar.addView(playerTitle)
        playerBar.addView(controls)
        root.addView(playerBar)

        setContentView(root)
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
        val pkg = CallState.pkgOfLabel(label) ?: return@getOrPut null
        try { packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
    }

    /** 依通話軟體分類的按鈕列 */
    private fun rebuildChips() {
        chips.removeAllViews()
        val counts = all.groupingBy { appOf(it.name) }.eachCount()
        if (selectedApp != null && !counts.containsKey(selectedApp)) selectedApp = null
        fun chip(label: String, app: String?, n: Int) {
            val b = Ui.button(this, "$label $n", if (selectedApp == app) Ui.GREEN else Ui.GRAY) {
                selectedApp = app
                rebuildRows()
            }
            b.layoutParams = LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(6) }
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(dp(12), 0, dp(12), 0)
            chips.addView(b)
        }
        chip("全部", null, all.size)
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
            val list = Storage.list(ctx).map { rec ->
                if (rec.durationMs > 0) rec else {
                    val mmr = MediaMetadataRetriever()
                    val d = try {
                        mmr.setDataSource(ctx, rec.uri)
                        mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    } catch (_: Exception) {
                        0L
                    } finally {
                        try { mmr.release() } catch (_: Exception) {}
                    }
                    rec.copy(durationMs = d)
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                all = list
                rebuildRows()
            }
        }.start()
    }

    private fun rebuildRows() {
        rebuildChips()
        val q = search.text?.toString()?.trim().orEmpty()
        val filtered = all.filter {
            (selectedApp == null || appOf(it.name) == selectedApp) &&
                (q.isEmpty() || callerOf(it.name).contains(q, ignoreCase = true))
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
        if (::playerBar.isInitialized) playerBar.visibility = View.GONE
        adapter.notifyDataSetChanged()
    }

    // ───────────── 長按選單 ─────────────

    private fun menu(rec: Storage.Rec) {
        AlertDialog.Builder(this)
            .setTitle(callerOf(rec.name))
            .setItems(arrayOf("分享", "刪除", "開啟檔案位置")) { _, which ->
                when (which) {
                    0 -> share(rec)
                    1 -> confirmDelete(rec)
                    else -> openFolder()
                }
            }
            .show()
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
