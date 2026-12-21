package com.chi828.callrec

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * 快速設定磚「LINE錄音」：顯示目前狀態；點一下手動開始／停止錄音。
 * 長按會打開 App。
 */
class RecTileService : TileService() {

    companion object {
        fun refresh(c: Context) {
            try {
                TileService.requestListeningState(c, ComponentName(c, RecTileService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private val h = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            update()
            if (RecorderAccessibilityService.isRecording) h.postDelayed(this, 1000)
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        h.removeCallbacks(tick)
        h.post(tick)
    }

    override fun onStopListening() {
        super.onStopListening()
        h.removeCallbacks(tick)
    }

    override fun onClick() {
        super.onClick()
        if (!RecorderAccessibilityService.toggleManual()) {
            openApp()
            return
        }
        h.removeCallbacks(tick)
        h.postDelayed(tick, 600)
    }

    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(i)
            }
        } catch (_: Exception) {
        }
    }

    private fun update() {
        val t = qsTile ?: return
        t.label = "LINE錄音"
        when {
            RecorderAccessibilityService.instance == null -> {
                t.state = Tile.STATE_INACTIVE
                t.subtitle = "服務沒執行"
            }
            RecorderAccessibilityService.isRecording -> {
                t.state = Tile.STATE_ACTIVE
                t.subtitle = "錄音中 ${fmtDur(RecorderAccessibilityService.elapsedMs)}"
            }
            !Prefs.enabled(this) -> {
                t.state = Tile.STATE_INACTIVE
                t.subtitle = "已暫停"
            }
            else -> {
                t.state = Tile.STATE_INACTIVE
                t.subtitle = "待命中"
            }
        }
        t.updateTile()
    }
}
