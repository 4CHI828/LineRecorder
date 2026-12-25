package com.chi828.callrec

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast

/** 常錯字：一行一組「錯的字=對的字」，轉成文字後自動更正 */
object FixWords {
    fun list(c: Context) = TranscriptText.parseFixes(Prefs.fixWords(c)).first

    fun apply(c: Context, text: String) = TranscriptText.fix(text, list(c))

    fun edit(a: Activity, message: String, onSaved: () -> Unit) {
        val et = EditText(a).apply {
            setText(Prefs.fixWords(a))
            setSelection(text.length)
            hint = "一行一組，例如：\n欣太=欣泰\n有要要=有有有"
            minLines = 4
            maxLines = 10
        }
        val box = LinearLayout(a).apply {
            setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0)
            addView(et, LinearLayout.LayoutParams(-1, -2))
        }
        val dlg = AlertDialog.Builder(a).setTitle("常錯字更正")
            .setMessage("一行一組：錯的字=對的字。錯的字至少 2 個字。\n$message")
            .setView(box).setPositiveButton("儲存", null).setNegativeButton("取消", null).show()
        // 有看不懂的行就不關視窗，免得打好的字不見
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val (ok, bad) = TranscriptText.parseFixes(et.text.toString())
            if (bad.isNotEmpty()) { et.error = "這行看不懂：${bad[0]}"; et.requestFocus(); return@setOnClickListener }
            Prefs.setFixWords(a, ok.joinToString("\n") { "${it.first}=${it.second}" })
            dlg.dismiss()
            onSaved()
        }
    }

    /** 問要不要連以前的逐字稿一起更正 */
    fun offerOld(a: Activity) {
        val c = a.applicationContext
        Thread {
            val changed = Transcriber.all(c).mapNotNull { (id, t) -> apply(c, t).takeIf { it != t }?.let { id to it } }
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                if (changed.isEmpty()) { Toast.makeText(a, "已儲存", Toast.LENGTH_SHORT).show(); return@runOnUiThread }
                AlertDialog.Builder(a).setTitle("已儲存").setMessage("以前的逐字稿有 ${changed.size} 份也有這些錯字，要一起更正嗎？")
                    .setPositiveButton("一起更正") { _, _ ->
                        val n = changed.count { (id, t) -> Transcriber.save(c, id, t) }
                        Toast.makeText(a, "已更正 $n 份", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("不用", null).show()
            }
        }.start()
    }
}
