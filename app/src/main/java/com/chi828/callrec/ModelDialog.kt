package com.chi828.callrec

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 離線語音模型清單：每個都可以自己決定要不要下載、用哪一個、刪掉 */
object ModelDialog {

    /** other = 「先用手機內建的」按鈕要做的事；null 就不顯示 */
    fun show(a: Activity, other: (() -> Unit)? = null) {
        Asr.refresh(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), Ui.dp(a, 8))
        }
        val render = { fill(a, box) }
        render()
        val b = AlertDialog.Builder(a).setTitle("離線語音模型")
            .setView(ScrollView(a).apply { addView(box) })
            .setPositiveButton("關閉", null)
            .setOnDismissListener { Asr.removeListener(render) }
        if (other != null) b.setNeutralButton("先用手機內建的") { _, _ -> other() }
        Asr.addListener(render)
        b.show()
    }

    private fun fill(a: Activity, box: LinearLayout) {
        if (a.isDestroyed) return
        box.removeAllViews()
        box.addView(Ui.note(a, "都在手機上辨識，聲音不會傳出去。可以下載好幾個，再選要用哪一個。都不支援台語。"))
        val cur = Asr.current(a)
        for (m in Asr.MODELS) box.addView(card(a, m, cur))
    }

    private fun card(a: Activity, m: Asr.Model, cur: Asr.Model?): LinearLayout {
        val card = Ui.card(a)
        val has = Asr.installed(a, m)
        val busy = Asr.active === m
        val state = when {
            busy -> Asr.progressText()
            m === cur -> "使用中"
            has -> "已下載"
            else -> "未下載"
        }
        val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(a).apply {
            text = m.name
            textSize = 15.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.text(a))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(a).apply {
            text = state
            textSize = 13f
            setTextColor(if (busy || m === cur) Ui.GREEN else Ui.muted(a))
        })
        card.addView(head)
        card.addView(Ui.note(a, m.about))
        card.addView(Ui.note(a, if (has) "佔 ${Asr.mb(m.size)}" else "下載 ${Asr.mb(m.packSize)}，安裝後佔 ${Asr.mb(m.size)}"))
        Asr.failed?.takeIf { it.first === m }?.let { f -> card.addView(Ui.note(a, "⚠ ${f.second}").apply { setTextColor(Ui.ORANGE) }) }

        val row = LinearLayout(a)
        fun btn(t: String, color: Int, f: () -> Unit) = row.addView(Ui.button(a, t, color, onClick = f), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = Ui.dp(a, 8) })
        when {
            busy -> if (Asr.phase == Asr.Phase.DOWNLOADING) btn("取消下載", Ui.GRAY) { Asr.cancel(a) }
            has -> {
                if (m !== cur) btn("改用這個", Ui.FILL) { Prefs.setAsrModel(a, m.id); Asr.notifyChanged() }
                btn("刪除", Ui.GRAY) { confirmDelete(a, m) }
            }
            Asr.active != null -> card.addView(Ui.note(a, "等上一個裝好才能下載"))
            else -> btn("下載", Ui.FILL) { confirmDownload(a, m) }
        }
        card.addView(row)
        return card
    }

    private fun confirmDelete(a: Activity, m: Asr.Model) {
        AlertDialog.Builder(a).setMessage("刪除 ${m.name}？之後要用得重新下載 ${Asr.mb(m.packSize)}。")
            .setPositiveButton("刪除") { _, _ -> Asr.delete(a, m) }.setNegativeButton("取消", null).show()
    }

    /** 用行動網路，或手機記憶體偏小時先提醒 */
    private fun confirmDownload(a: Activity, m: Asr.Model) {
        val warn = ArrayList<String>()
        try {
            if (a.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered)
                warn += "現在可能是用行動網路，會用掉 ${Asr.mb(m.packSize)} 流量，建議連上 Wi-Fi 再下載。"
        } catch (_: Exception) {}
        val mem = ActivityManager.MemoryInfo().also { a.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        // 系統回報的會比標示的少一些
        if (mem.totalMem < m.ramGb * 900_000_000L) warn += "這支手機的記憶體比較小，轉文字時可能會中斷。建議 ${m.ramGb} GB 以上。"
        if (warn.isEmpty()) { Asr.download(a, m); return }
        AlertDialog.Builder(a).setTitle("下載 ${m.name}？").setMessage(warn.joinToString("\n\n"))
            .setPositiveButton("還是要下載") { _, _ -> Asr.download(a, m) }.setNegativeButton("取消", null).show()
    }

    /** 選一個來重新轉換；只有一個就直接用 */
    fun pick(a: Activity, title: String, onPick: (Asr.Model?) -> Unit) {
        val ready = if (BuildConfig.OFFLINE_ASR) Asr.ready(a) else emptyList()
        if (ready.size < 2) { onPick(ready.firstOrNull()); return }
        val cur = Asr.current(a)
        AlertDialog.Builder(a).setTitle(title)
            .setItems(ready.map { it.name + if (it === cur) " · 平常用的" else "" }.toTypedArray()) { _, i -> onPick(ready[i]) }
            .setNegativeButton("取消", null).show()
    }
}
