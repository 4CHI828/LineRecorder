package com.chi828.callrec

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 回收桶：用 Android 內建的垃圾桶（檔案留在原處、其他 App 看不到），30 天後系統會自動刪除。
 * 錄音的 id 不變，所以星號、備註、逐字稿還原後都還在。
 */
object Trash {
    private fun sp(c: Context) = c.getSharedPreferences("trash", Context.MODE_PRIVATE)

    /** 移到回收桶。不是這個 App 錄的檔案會丟 SecurityException，要改用系統確認視窗 */
    fun put(c: Context, uri: Uri): Boolean {
        val v = android.content.ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }
        if (c.contentResolver.update(uri, v, null, null) <= 0) return false
        remember(c, uri)
        return true
    }

    /** 記下哪些進過回收桶；系統到期刪掉檔案後，才能清掉它的備註和逐字稿 */
    fun remember(c: Context, uri: Uri) =
        sp(c).edit().putLong(android.content.ContentUris.parseId(uri).toString(), System.currentTimeMillis()).apply()

    fun restore(c: Context, uri: Uri): Boolean {
        val v = android.content.ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 0) }
        return c.contentResolver.update(uri, v, null, null) > 0
    }

    fun forget(c: Context, id: Long) {
        sp(c).edit().remove(id.toString()).apply()
        Meta.clear(c, id)
        Transcriber.clear(c, id)
    }

    /** 系統已經刪掉的（超過 30 天），把留下的備註、逐字稿也清掉。要在背景執行緒呼叫 */
    fun prune(c: Context) {
        val old = System.currentTimeMillis() - 31L * 86_400_000
        for ((k, at) in sp(c).all) {
            val id = k.toLongOrNull() ?: continue
            if ((at as? Long ?: continue) > old) continue
            // 查不出結果（null）就先不動，免得誤刪
            when (Storage.placeOf(c, id)) {
                Storage.Place.GONE -> forget(c, id)
                Storage.Place.LIVE -> sp(c).edit().remove(k).apply()      // 還原過了
                Storage.Place.TRASHED, null -> {}                         // 系統還沒刪，下次再看
            }
        }
    }
}

class TrashActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    private var items: List<Storage.Rec> = emptyList()
    private val fmt = SimpleDateFormat("M月d日 HH:mm", Locale.TAIWAN)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "回收桶"
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(20))
        }
        setPage(ScrollView(this).apply { addView(body) })
    }

    override fun onResume() { super.onResume(); load() }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        load()
    }

    private fun load() {
        val ctx = applicationContext
        Thread {
            Trash.prune(ctx)
            val list = Storage.list(ctx, trashed = true)
            runOnUiThread { if (!isFinishing && !isDestroyed) { items = list; render() } }
        }.start()
    }

    private fun render() {
        body.removeAllViews()
        body.addView(Ui.note(this, if (items.isEmpty()) "回收桶是空的。刪除的錄音會先放在這裡，30 天後自動刪除。"
            else "共 ${items.size} 筆，點一筆可以還原。放 30 天後自動刪除。"))
        if (items.isEmpty()) return
        for (r in items) body.addView(row(r))
        body.addView(Ui.button(this, "清空回收桶", Ui.RED, R.drawable.ic_delete) {
            AlertDialog.Builder(this).setMessage("永久刪除回收桶裡的 ${items.size} 筆錄音？這次就真的救不回來了。")
                .setPositiveButton("永久刪除") { _, _ -> erase(items) }.setNegativeButton("取消", null).show()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
    }

    private fun row(r: Storage.Rec): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.cardBg(this@TrashActivity)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            setOnClickListener { ask(r) }
        }
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mid.addView(TextView(this).apply { text = RecInfo.callerOf(r.name); textSize = 16f; maxLines = 1; setTextColor(Ui.text(this@TrashActivity)) })
        val left = if (r.expiresSec > 0) " · 剩 ${((r.expiresSec - System.currentTimeMillis() / 1000) / 86400).coerceAtLeast(0)} 天" else ""
        mid.addView(TextView(this).apply {
            text = "${RecInfo.appOf(r.name)} · ${fmt.format(Date(r.dateSec * 1000))}$left"
            textSize = 12.5f; setTextColor(Ui.muted(this@TrashActivity))
        })
        row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
        if (r.durationMs > 0) row.addView(TextView(this).apply { text = fmtDur(r.durationMs); textSize = 14f; setTextColor(Ui.muted(this@TrashActivity)) })
        return row
    }

    private fun ask(r: Storage.Rec) {
        AlertDialog.Builder(this).setTitle(RecInfo.callerOf(r.name)).setMessage("要還原這通錄音嗎？")
            .setPositiveButton("還原") { _, _ -> restore(r) }
            .setNeutralButton("永久刪除") { _, _ ->
                AlertDialog.Builder(this).setMessage("永久刪除這通錄音？這次就真的救不回來了。")
                    .setPositiveButton("永久刪除") { _, _ -> erase(listOf(r)) }.setNegativeButton("取消", null).show()
            }
            .setNegativeButton("取消", null).show()
    }

    private fun restore(r: Storage.Rec) {
        try {
            // 比自動清理的期限還舊：加星號，不然還原後馬上又會被清掉
            val days = Prefs.keepDays(this)
            val star = days > 0 && r.dateSec < System.currentTimeMillis() / 1000 - days * 86400L
            if (star) Meta.setStar(this, r.id, true)
            val ok = Trash.restore(this, r.uri)
            Toast.makeText(this, if (!ok) "還原失敗" else if (star) "已還原，並加上星號，避免被自動清理" else "已還原", Toast.LENGTH_SHORT).show()
            if (ok) RecLog.i(this, "從回收桶還原：${RecInfo.callerOf(r.name)}")
            WidgetProvider.refresh(this)
            load()
        } catch (_: SecurityException) {
            system(MediaStore.createTrashRequest(contentResolver, listOf(r.uri), false))
        } catch (e: Exception) {
            Toast.makeText(this, "還原失敗：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun erase(list: List<Storage.Rec>) {
        val notMine = ArrayList<Uri>()
        for (r in list) try {
            if (contentResolver.delete(r.uri, null, null) > 0) Trash.forget(this, r.id)
        } catch (_: SecurityException) {
            notMine += r.uri
        } catch (_: Exception) {
        }
        RecLog.i(this, "從回收桶永久刪除 ${list.size - notMine.size} 筆錄音")
        if (notMine.isNotEmpty()) system(MediaStore.createDeleteRequest(contentResolver, notMine))
        load()
    }

    /** 重新安裝前錄的檔案不屬於這個 App，要請系統確認 */
    private fun system(pi: android.app.PendingIntent) {
        try { startIntentSenderForResult(pi.intentSender, 7, null, 0, 0, 0) } catch (e: Exception) {
            Toast.makeText(this, "無法處理：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
