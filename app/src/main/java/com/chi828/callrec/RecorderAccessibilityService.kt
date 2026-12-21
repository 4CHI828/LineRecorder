package com.chi828.callrec

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 錄音核心。
 * 錄音必須在無障礙服務裡進行：Android 10 以後只有無障礙服務能在別的 App 通話時同時使用麥克風。
 *
 * 判斷通話的方式（任一個觸發都會重新檢查，避免漏錄）：
 *  1. 音訊模式變成 MODE_IN_COMMUNICATION（系統即時通知）
 *  2. 有語音通話用途的音訊在播放
 *  3. 每 1.5 秒輪詢一次（前兩個都漏掉時的保險）
 * 再用 LINE 的畫面／通話通知確認這通是 LINE。
 */
class RecorderAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: RecorderAccessibilityService? = null
        val isRecording: Boolean get() = instance?.recorder != null
        val elapsedMs: Long get() = instance?.let { if (it.recorder != null) System.currentTimeMillis() - it.recStart else 0L } ?: 0L
        val currentWho: String? get() = instance?.let { if (it.recorder != null) appWho(it.currentApp, it.currentCaller) else null }

        /** 「LINE · 王小明」或「WhatsApp 通話」 */
        fun appWho(app: String?, who: String?): String {
            val label = if (app == null) "網路通話" else CallState.labelOf(app)
            return if (who != null) "$label · $who" else if (app == null) label else "$label 通話"
        }
    }

    private val h = Handler(Looper.getMainLooper())
    private lateinit var am: AudioManager

    internal var recorder: MediaRecorder? = null
    private var pfd: ParcelFileDescriptor? = null
    private var currentUri: Uri? = null
    private var currentName = ""
    private var currentStamp = ""
    internal var currentCaller: String? = null
    private var nameHasCaller = false
    private var currentSource = MediaRecorder.AudioSource.MIC
    internal var currentApp: String? = null
    internal var recStart = 0L
    private var maxAmp = 0
    private var heardSound = false
    private var silentWarned = false
    private var startPending = false
    private var notCommSince = 0L
    private var lastSkipLog = 0L
    private val triedSources = mutableSetOf<Int>()
    private var overlay: TextView? = null

    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        h.post { evaluate("音訊模式變更=$mode") }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            evaluate("輪詢")
            h.postDelayed(this, 1500)
        }
    }

    // ───────────── 服務生命週期 ─────────────

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        am = getSystemService(AudioManager::class.java)
        try {
            am.addOnModeChangedListener(mainExecutor, modeListener)
        } catch (e: Exception) {
            RecLog.i(this, "⚠ 無法註冊音訊模式監聽：${e.message}")
        }
        CallState.listener = { h.post { evaluate("LINE 通知") } }
        h.removeCallbacks(watchdog)
        h.post(watchdog)
        RecLog.i(this, "無障礙服務已啟動（v${BuildConfig.VERSION_NAME}）")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val pkg = e.packageName?.toString() ?: return
        if (!CallState.APPS.containsKey(pkg)) return
        if (e.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val n = e.parcelableData as? Notification
            if (n != null && CallState.isCallNotification(n)) CallState.noteCallNotif(pkg, n)
        } else {
            CallState.fgApp = pkg
            CallState.fgAppTime = System.currentTimeMillis()
        }
        if (::am.isInitialized) evaluate("${CallState.labelOf(pkg)} 畫面")
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        shutdown("無障礙服務被關閉")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutdown("無障礙服務結束")
        super.onDestroy()
    }

    private fun shutdown(reason: String) {
        if (instance !== this) return
        if (recorder != null) stopRecording(reason)
        h.removeCallbacksAndMessages(null)
        if (::am.isInitialized) {
            try { am.removeOnModeChangedListener(modeListener) } catch (_: Exception) {}
        }
        CallState.listener = null
        instance = null
        RecLog.i(this, "⚠ $reason（之後的通話不會錄，請回 App 檢查）")
    }

    // ───────────── 通話判斷 ─────────────

    private fun isComm(): Boolean {
        if (am.mode == AudioManager.MODE_IN_COMMUNICATION) return true
        return try {
            am.activePlaybackConfigurations.any {
                it.audioAttributes.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun evaluate(why: String) {
        if (!::am.isInitialized) return
        if (!Prefs.enabled(this)) {
            if (recorder != null) stopRecording("已關閉自動錄音")
            return
        }
        val now = System.currentTimeMillis()
        if (isComm()) {
            notCommSince = 0L
            if (recorder == null && !startPending) {
                val app = CallState.detectApp()
                if (app == CallState.LINE_PKG || Prefs.allVoip(this)) {
                    startPending = true
                    triedSources.clear()
                    silentWarned = false
                    val d = Prefs.startDelayMs(this).toLong()
                    RecLog.d(this, "偵測到 ${CallState.labelOf(app)} 通話（$why），${d} 毫秒後開始錄音")
                    h.postDelayed({
                        startPending = false
                        if (recorder == null && isComm()) startRecording(app, Prefs.source(this))
                        else if (recorder == null) RecLog.i(this, "通話在開始錄音前就結束了")
                    }, d)
                } else if (now - lastSkipLog > 30_000) {
                    lastSkipLog = now
                    RecLog.d(this, "偵測到 ${CallState.labelOf(app)} 通話，不是 LINE，略過（可在設定開「也錄其他通話軟體」）")
                }
            }
        } else if (recorder != null) {
            if (notCommSince == 0L) notCommSince = now
            else if (now - notCommSince >= 2500) stopRecording("通話結束")
        }
    }

    // ───────────── 錄音 ─────────────

    private fun nextSource(): Int? = Prefs.SOURCES.map { it.first }.firstOrNull { it !in triedSources }

    private fun startRecording(app: String?, src: Int) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            RecLog.i(this, "❌ 沒有麥克風權限，請打開 App 授權")
            return
        }
        currentApp = app
        val who = if (app != null) CallState.callerName else null
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.TAIWAN).format(Date())
        val name = Storage.safe(listOfNotNull(CallState.APPS[app] ?: "VoIP", who, stamp).joinToString("_")) + ".m4a"

        val uri = Storage.create(this, name)
        if (uri == null) {
            RecLog.i(this, "❌ 無法建立錄音檔")
            hideOverlay(); Notifier.hide(this)
            return
        }

        var p: ParcelFileDescriptor? = null
        var r: MediaRecorder? = null
        try {
            p = contentResolver.openFileDescriptor(uri, "w") ?: throw IllegalStateException("無法開啟檔案")
            r = MediaRecorder(this)
            r.setAudioSource(src)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(96000)
            r.setOutputFile(p.fileDescriptor)
            r.setOnErrorListener { _, what, extra ->
                h.post {
                    RecLog.i(this, "❌ 錄音器錯誤 $what/$extra")
                    stopRecording("錄音器錯誤")
                }
            }
            r.prepare()
            r.start()
        } catch (e: Exception) {
            RecLog.i(this, "❌ ${Prefs.sourceName(src)} 無法開始：${e.javaClass.simpleName} ${e.message ?: ""}")
            try { r?.release() } catch (_: Exception) {}
            try { p?.close() } catch (_: Exception) {}
            Storage.delete(this, uri)
            triedSources.add(src)
            val next = nextSource()
            if (Prefs.autoFallback(this) && next != null) {
                RecLog.i(this, "⚠ 改用 ${Prefs.sourceName(next)} 再試一次")
                startRecording(app, next)
            } else {
                RecLog.i(this, "❌ 這通沒有錄到")
                hideOverlay(); Notifier.hide(this)
            }
            return
        }

        recorder = r
        pfd = p
        currentUri = uri
        currentName = name
        currentStamp = stamp
        currentCaller = who
        nameHasCaller = who != null
        currentSource = src
        recStart = System.currentTimeMillis()
        heardSound = false
        maxAmp = 0
        RecLog.i(this, "🔴 開始錄音：${appWho(app, who)} · ${Prefs.sourceName(src)}")
        showOverlay()
        if (Prefs.notify(this)) Notifier.show(this, appWho(app, who))
        h.removeCallbacks(levelCheck)
        h.postDelayed(levelCheck, 500)
    }

    /** 每 0.5 秒檢查音量；開頭 5 秒完全沒聲音就自動換音源 */
    private val levelCheck = object : Runnable {
        override fun run() {
            val svc = this@RecorderAccessibilityService
            val r = recorder ?: return
            val amp = try { r.maxAmplitude } catch (_: Exception) { 0 }
            if (amp > 0) heardSound = true
            if (amp > maxAmp) maxAmp = amp
            if (currentApp != null && currentCaller == null) CallState.callerName?.let { currentCaller = it }
            val el = System.currentTimeMillis() - recStart
            if (!heardSound && el >= 5000 && Prefs.autoFallback(svc)) {
                triedSources.add(currentSource)
                val next = nextSource()
                if (next != null) {
                    RecLog.i(svc, "⚠ ${Prefs.sourceName(currentSource)} 錄 5 秒都沒聲音，改用 ${Prefs.sourceName(next)}")
                    stopRecording("換音源", discard = true, keepUi = true)
                    startRecording(currentApp, next)
                    return
                } else if (!silentWarned) {
                    silentWarned = true
                    RecLog.i(svc, "⚠ 所有音源都錄不到聲音，可能被系統擋住，繼續錄")
                }
            }
            overlay?.text = "● 錄音中 ${fmtDur(el)}"
            h.postDelayed(this, 500)
        }
    }

    private fun stopRecording(reason: String, discard: Boolean = false, keepUi: Boolean = false) {
        h.removeCallbacks(levelCheck)
        val r = recorder ?: return
        recorder = null
        val dur = System.currentTimeMillis() - recStart
        var drop = discard
        try {
            r.stop()
        } catch (e: Exception) {
            drop = true
            if (!discard) RecLog.i(this, "⚠ 停止錄音時出錯（${e.javaClass.simpleName}），檔案作廢")
        }
        try { r.release() } catch (_: Exception) {}
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null

        val uri = currentUri
        currentUri = null
        if (uri != null) {
            if (drop || dur < 2000) {
                Storage.delete(this, uri)
                if (!discard) RecLog.i(this, "錄音太短或無效，已刪除（$reason）")
            } else {
                val caller = currentCaller
                val newName = if (currentApp != null && !nameHasCaller && caller != null)
                    Storage.safe("${CallState.APPS[currentApp] ?: "VoIP"}_${caller}_$currentStamp") + ".m4a" else null
                Storage.finish(this, uri, newName)
                if (newName != null) currentName = newName
                val whoText = appWho(currentApp, caller)
                val reasonText = if (reason == "通話結束") "" else "（$reason）"
                if (heardSound) {
                    RecLog.i(this, "✅ 錄音完成$reasonText：$whoText · ${fmtDur(dur)} · ${Prefs.sourceName(currentSource)} · 最大音量 $maxAmp")
                } else {
                    RecLog.i(this, "⚠ 錄音完成但全程沒有聲音$reasonText：$whoText · ${fmtDur(dur)} · ${Prefs.sourceName(currentSource)}")
                }
                if (heardSound && currentSource != Prefs.source(this)) {
                    Prefs.setSource(this, currentSource)
                    RecLog.i(this, "已把預設音源改成 ${Prefs.sourceName(currentSource)}")
                }
            }
        }
        notCommSince = 0L
        if (!keepUi) {
            CallState.callerName = null
            hideOverlay()
            Notifier.hide(this)
        }
    }

    // ───────────── 錄音中紅點 ─────────────

    private fun showOverlay() {
        if (!Prefs.overlay(this) || overlay != null) return
        val tv = TextView(this).apply {
            text = "● 錄音中"
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(24, 8, 24, 8)
            background = GradientDrawable().apply {
                cornerRadius = 40f
                setColor(0xCCD32F2F.toInt())
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 160
        }
        try {
            getSystemService(WindowManager::class.java).addView(tv, lp)
            overlay = tv
        } catch (e: Exception) {
            RecLog.i(this, "⚠ 無法顯示錄音紅點：${e.message}")
        }
    }

    private fun hideOverlay() {
        overlay?.let {
            try { getSystemService(WindowManager::class.java).removeView(it) } catch (_: Exception) {}
        }
        overlay = null
    }
}
