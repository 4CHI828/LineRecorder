package com.chi828.callrec

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 桌面小工具：錄音狀態、今天幾通、最近一通（點一下播放） */
class WidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        refresh(context)
    }

    override fun onEnabled(context: Context) {
        RecLog.i(context, "已加入桌面小工具")
        refresh(context)
    }

    companion object {
        private val timeFmt = SimpleDateFormat("M/d HH:mm", Locale.TAIWAN)

        /** 在背景重新計算並更新所有小工具；沒加小工具時什麼都不做 */
        fun refresh(c: Context) {
            val ctx = c.applicationContext
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = try {
                mgr.getAppWidgetIds(ComponentName(ctx, WidgetProvider::class.java))
            } catch (_: Exception) {
                return
            }
            if (ids.isEmpty()) return
            Thread {
                try {
                    val views = build(ctx)
                    mgr.updateAppWidget(ids, views)
                } catch (e: Exception) {
                    RecLog.d(ctx, "小工具更新失敗：${e.message}")
                }
            }.start()
        }

        private fun build(c: Context): RemoteViews {
            val v = RemoteViews(c.packageName, R.layout.widget)

            // 狀態
            val recording = RecorderAccessibilityService.isRecording
            val ready = RecorderAccessibilityService.instance != null && Prefs.enabled(c)
            val (status, dot) = when {
                recording -> "● 錄音中 · ${RecorderAccessibilityService.currentWho ?: ""}" to Color.parseColor("#FF5252")
                ready -> "待命中 · 通話會自動錄" to Color.WHITE
                !Prefs.enabled(c) -> "自動錄音已關閉" to Color.parseColor("#FFD54F")
                else -> "沒有在待命，點一下檢查" to Color.parseColor("#FFD54F")
            }
            v.setTextViewText(R.id.w_status, status)
            v.setInt(R.id.w_dot, "setColorFilter", dot)

            // 今天
            val all = Storage.withDurations(c, Storage.list(c)).filter { !RecInfo.isClip(it.name) }
            val start = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis / 1000
            val today = all.filter { it.dateSec >= start }
            v.setTextViewText(R.id.w_today,
                if (today.isEmpty()) "今天還沒有錄音" else "今天 ${today.size} 通 · ${fmtDur(today.sumOf { it.durationMs })}")

            // 點空白處：開 App
            val open = PendingIntent.getActivity(c, 0,
                Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.w_root, open)

            // 最近一通
            val last = all.maxByOrNull { it.dateSec }
            if (last != null) {
                v.setTextViewText(R.id.w_last_name, RecInfo.callerOf(last.name))
                v.setTextViewText(R.id.w_last_info,
                    "${RecInfo.appOf(last.name)} · ${timeFmt.format(Date(last.dateSec * 1000))}" +
                        (if (last.durationMs > 0) " · ${fmtDur(last.durationMs)}" else ""))
                val play = PendingIntent.getActivity(c, 1,
                    Intent(c, RecordingsActivity::class.java)
                        .putExtra(RecordingsActivity.EXTRA_PLAY, last.uri.toString())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                v.setOnClickPendingIntent(R.id.w_last, play)
            } else {
                v.setTextViewText(R.id.w_last_name, "還沒有錄音")
                v.setTextViewText(R.id.w_last_info, "")
                v.setOnClickPendingIntent(R.id.w_last, open)
            }
            return v
        }
    }
}
