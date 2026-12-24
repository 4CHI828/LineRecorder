package com.chi828.callrec

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 逐字稿：點句子就從那裡播放，長按修改；可以存成文字檔 */
class TranscriptActivity : BaseActivity() {

    companion object {
        fun open(a: Activity, r: Storage.Rec) = a.startActivity(
            Intent(a, TranscriptActivity::class.java)
                .putExtra("id", r.id).putExtra("uri", r.uri.toString()).putExtra("name", r.name)
                .putExtra("date", r.dateSec).putExtra("dur", r.durationMs).putExtra("size", r.size)
        )
    }

    override val showPlayer = true

    lateinit var rec: Storage.Rec
        private set
    private var lines: List<TranscriptText.Line> = emptyList()
    private var current = -1
    private lateinit var listView: ListView
    private val who get() = RecInfo.callerOf(rec.name)
    private val playerListener: () -> Unit = { highlight() }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = lines.size
        override fun getItem(position: Int): Any = lines[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val ctx = this@TranscriptActivity
            val row = convertView as? LinearLayout ?: LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(10), dp(9), dp(10), dp(9))
                addView(TextView(ctx).apply { textSize = 12.5f; setPadding(0, dp(3), dp(10), 0) })
                addView(TextView(ctx).apply { textSize = 16f; setLineSpacing(0f, 1.15f) }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            val l = lines[position]
            val on = position == current
            (row.getChildAt(0) as TextView).apply {
                text = l.stamp ?: ""
                visibility = if (l.stamp == null) View.GONE else View.VISIBLE
                setTextColor(if (on) Ui.GREEN else Ui.muted(ctx))
            }
            (row.getChildAt(1) as TextView).apply {
                text = l.text
                setTextColor(if (l.stamp == null) Ui.muted(ctx) else Ui.text(ctx))
            }
            row.background = if (on) Ui.rounded(ctx, Ui.tint(ctx), 12) else null
            return row
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.getStringExtra("uri")
        if (uri == null) { finish(); return }
        rec = Storage.Rec(
            intent.getLongExtra("id", -1), Uri.parse(uri), intent.getStringExtra("name").orEmpty(),
            intent.getLongExtra("date", 0), intent.getLongExtra("dur", 0), intent.getLongExtra("size", 0)
        )
        title = "逐字稿 · $who"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(8), dp(12), 0)
        }
        fun add(b: View) = bar.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        add(Ui.button(this, "存文字檔") { saveText() })
        add(Ui.button(this, "複製") { copy() })
        add(Ui.button(this, "更多") { more() })
        root.addView(bar)
        root.addView(Ui.note(this, "點句子從那裡播放・長按修改").apply { setPadding(dp(16), dp(8), dp(16), dp(2)) })
        listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            divider = null
            setPadding(dp(8), 0, dp(8), dp(8))
            clipToPadding = false
            adapter = this@TranscriptActivity.adapter
            setOnItemClickListener { _, _, i, _ -> playFrom(i) }
            setOnItemLongClickListener { _, _, i, _ -> edit(i); true }
        }
        root.addView(listView)
        setPage(root)
        load()
    }

    override fun onResume() {
        super.onResume()
        if (!::rec.isInitialized) return
        PlayerHub.addListener(playerListener)
        highlight()
    }

    override fun onPause() {
        super.onPause()
        PlayerHub.removeListener(playerListener)
    }

    override fun onTranscriptChanged() { if (::rec.isInitialized) load() }

    private fun load() {
        lines = Transcriber.get(this, rec.id)?.let { TranscriptText.parse(it) } ?: emptyList()
        current = -1
        adapter.notifyDataSetChanged()
        highlight()
    }

    private fun highlight() {
        val i = if (PlayerHub.isCurrent(rec.uri)) TranscriptText.at(lines, PlayerHub.position + 150L) else -1
        if (i == current) return
        current = i
        adapter.notifyDataSetChanged()
    }

    private fun playFrom(i: Int) {
        val l = lines.getOrNull(i) ?: return
        if (l.stamp == null) return
        if (!PlayerHub.isCurrent(rec.uri)) PlayerHub.play(this, rec, who) else if (!PlayerHub.isPlaying) PlayerHub.toggle()
        PlayerHub.seekTo(l.ms.toInt())
    }

    private fun edit(i: Int) {
        val l = lines.getOrNull(i) ?: return
        if (l.stamp == null) return
        val et = EditText(this).apply { setText(l.text); setSelection(text.length); minLines = 2 }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(et, LinearLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(this).setTitle("修改 ${l.stamp}").setView(box)
            .setPositiveButton("儲存") { _, _ ->
                if (et.text.isBlank()) toast("沒有內容，沒有修改。要刪掉請按「刪除這句」")
                else update(TranscriptText.edit(lines, i, et.text.toString()))
            }
            .setNegativeButton("取消", null)
            .setNeutralButton("刪除這句") { _, _ -> update(lines.filterIndexed { k, _ -> k != i }) }
            .show()
    }

    private fun update(new: List<TranscriptText.Line>) {
        if (!Transcriber.save(this, rec.id, TranscriptText.format(new))) { toast("儲存失敗，手機空間可能不足"); return }
        lines = new
        current = -1
        adapter.notifyDataSetChanged()
        highlight()
    }

    private fun copy() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("逐字稿", TranscriptText.format(lines)))
        toast("已複製")
    }

    private fun more() {
        val items = arrayOf("分享文字", "重新轉換", "刪除逐字稿")
        AlertDialog.Builder(this).setItems(items) { _, w ->
            when (w) {
                0 -> startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "逐字稿 · $who")
                        .putExtra(Intent.EXTRA_TEXT, TranscriptText.format(lines)), "分享逐字稿"))
                1 -> AlertDialog.Builder(this).setMessage("重新轉換會蓋掉現在的逐字稿，包括你改過的字。")
                    .setPositiveButton("重新轉換") { _, _ ->
                        if (PlayerHub.isPlaying) PlayerHub.toggle()
                        Transcriber.start(this, rec) { load() }
                    }
                    .setNegativeButton("取消", null).show()
                2 -> AlertDialog.Builder(this).setMessage("確定刪除這份逐字稿？錄音會留著。")
                    .setPositiveButton("刪除") { _, _ -> Transcriber.delete(this, rec.id); finish() }
                    .setNegativeButton("取消", null).show()
            }
        }.show()
    }

    /** 另存成 .txt，檔名跟錄音一樣 */
    private fun saveText() {
        val head = "$who\n" + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.TAIWAN).format(Date(rec.dateSec * 1000)) +
            (if (rec.durationMs > 0) "，長度 ${fmtDur(rec.durationMs)}" else "") + "\n\n"
        val uri = Storage.saveText(this, rec.name.removeSuffix(".m4a") + ".txt", head + TranscriptText.format(lines) + "\n")
        if (uri == null) {
            AlertDialog.Builder(this).setMessage("存檔失敗，原因寫在運作紀錄裡。可以先用「更多 → 分享文字」。").setPositiveButton("知道了", null).show()
            return
        }
        AlertDialog.Builder(this).setTitle("已存成文字檔")
            .setMessage("位置：內部儲存空間 / Documents / 通話錄音\n\n${Storage.nameOf(this, uri) ?: ""}")
            .setPositiveButton("好", null)
            .setNeutralButton("分享檔案") { _, _ ->
                startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "分享文字檔"))
            }.show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
