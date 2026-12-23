package com.chi828.callrec

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/** 通知上的按鈕：這通不要錄、標記重點、加星號、刪除 */
class ActionReceiver : BroadcastReceiver() {

    companion object {
        const val CANCEL = "com.chi828.callrec.CANCEL"
        const val MARK = "com.chi828.callrec.MARK"
        const val STAR = "com.chi828.callrec.STAR"
        const val DELETE = "com.chi828.callrec.DELETE"
        private const val EXTRA_URI = "uri"
        private const val EXTRA_NID = "nid"

        fun pi(c: Context, action: String, uri: Uri? = null, nid: Int = 0): PendingIntent {
            val i = Intent(c, ActionReceiver::class.java).setAction(action)
            if (uri != null) i.putExtra(EXTRA_URI, uri.toString())
            i.putExtra(EXTRA_NID, nid)
            return PendingIntent.getBroadcast(
                c, (action + uri + nid).hashCode(), i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }
    }

    override fun onReceive(c: Context, intent: Intent) {
        val uri = intent.getStringExtra(EXTRA_URI)?.let { Uri.parse(it) }
        val nid = intent.getIntExtra(EXTRA_NID, 0)
        when (intent.action) {
            CANCEL -> {
                if (!RecorderAccessibilityService.cancelCurrent()) toast(c, "目前沒有在錄音")
            }
            MARK -> {
                val at = RecorderAccessibilityService.addMark()
                toast(c, if (at >= 0) "已標記重點 ${fmtDur(at)}" else "目前沒有在錄音")
            }
            STAR -> {
                if (uri != null) {
                    Meta.setStar(c, ContentUris.parseId(uri), true)
                    cancel(c, nid)
                    toast(c, "已加星號")
                }
            }
            DELETE -> {
                if (uri != null) {
                    val id = ContentUris.parseId(uri)
                    if (PlayerHub.isCurrent(uri)) PlayerHub.stop()
                    Storage.delete(c, uri)
                    Meta.clear(c, id)
                    Transcriber.delete(c, id)
                    cancel(c, nid)
                    RecLog.i(c, "從通知刪除了一通錄音")
                    WidgetProvider.refresh(c)
                    toast(c, "已刪除")
                }
            }
        }
    }

    private fun cancel(c: Context, nid: Int) {
        if (nid != 0) try { c.getSystemService(NotificationManager::class.java).cancel(nid) } catch (_: Exception) {}
    }

    private fun toast(c: Context, msg: String) = Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()
}
