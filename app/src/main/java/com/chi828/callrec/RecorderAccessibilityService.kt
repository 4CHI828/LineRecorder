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
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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
 * 再用通話通知／前景 App 判斷是哪個通話軟體。
 */
class RecorderAccessibilityService : AccessibilityService() {

    companion object {
        const val MANUAL_LABEL = "手動錄音"

        @Volatile var instance: RecorderAccessibilityService? = null
        val isRecording: Boolean get() = instance?.recorder != null
        /** 最近的音量（0～32767），首頁即時音量條用 */
        val level: Int get() = instance?.let { if (it.recorder != null) it.lastAmp else 0 } ?: 0
        val route: String get() = instance?.currentRoute ?: ""
        val elapsedMs: Long get() = instance?.let { if (it.recorder != null) System.currentTimeMillis() - it.recStart else 0L } ?: 0L
        val currentWho: String? get() = instance?.let {
            if (it.recorder == null) null
            else if (it.isManual && it.currentApp == null) MANUAL_LABEL
            else appWho(it.currentApp, it.currentCaller)
        }

        /** 「LINE · 王小明」或「WhatsApp 通話」 */
        fun appWho(app: String?, who: String?): String {
            val label = if (app == null) "網路通話" else CallState.labelOf(app)
            return if (who != null) "$label · $who" else if (app == null) label else "$label 通話"
        }

        /** 通知「標記重點」：回傳標在第幾毫秒，沒在錄回傳 -1 */
        fun addMark(): Long {
            val s = instance ?: return -1
            if (s.recorder == null) return -1
            val at = System.currentTimeMillis() - s.recStart
            s.marks += at
            RecLog.i(s, "標記重點：${fmtDur(at)}")
            if (Prefs.notify(s)) Notifier.show(s, currentWho ?: "", s.recStart, s.marks.size)
            return at
        }

        /** 通知「這通不要錄」：停止並刪掉，這通電話結束前不會再自動錄 */
        fun cancelCurrent(): Boolean {
            val s = instance ?: return false
            if (s.recorder == null) return false
            s.h.post { s.cancelInternal() }
            return true
        }

        /** 快速設定磚用：沒在錄就手動開始，正在錄就停止。服務沒執行回傳 false */
        fun toggleManual(): Boolean {
            val s = instance ?: return false
            s.h.post { s.toggleManualInternal() }
            return true
        }
    }

    internal val h = Handler(Looper.getMainLooper())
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
    internal var isManual = false
    private var currentBt = false
    internal var recStart = 0L
    private var maxAmp = 0
    @Volatile internal var lastAmp = 0
    internal var currentRoute = ""
    private var heardSound = false
    private var silentWarned = false
    private var startPending = false
    private var notCommSince = 0L
    private var lastSkipLog = 0L
    private var contactSkipLogged = false
    internal val marks = mutableListOf<Long>()
    private var cancelledThisCall = false
    private var wasComm = false
    private var commStartAt = 0L
    private var callAppSeen = false
    private var lastScreenScan = 0L
    private var lastScreenDebug = ""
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
        CallState.listener = { h.post { evaluate("通話通知") } }
        h.removeCallbacks(watchdog)
        h.post(watchdog)
        Notifier.hideAlert(this)
        WatchdogJob.schedule(this)
        RecTileService.refresh(this)
        WidgetProvider.refresh(this)
        RecLog.i(this, "無障礙服務已啟動（v${BuildConfig.VERSION_NAME}）")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val pkg = e.packageName?.toString() ?: return
        if (pkg in CallState.PHONE_PKGS) {
            if (e.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
                val n = e.parcelableData as? Notification
                if (n != null && CallState.isCallNotification(n)) CallState.titleOf(n)?.let { CallState.phoneCaller = it }
            }
            return
        }
        if (!CallState.APPS.containsKey(pkg)) return
        if (e.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val n = e.parcelableData as? Notification
            if (n != null && CallState.isCallNotification(n)) CallState.noteCallNotif(pkg, n)
        } else {
            CallState.fgApp = pkg
            CallState.fgAppTime = System.currentTimeMillis()
            if (::am.isInitialized) scanCallScreen(pkg)
        }
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && ::am.isInitialized) {
            evaluate("${CallState.labelOf(pkg)} 畫面")
        }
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
        RecTileService.refresh(this)
        RecLog.i(this, "⚠ $reason（之後的通話不會錄，請回 App 檢查）")
    }

    /**
     * 通知裡沒有對方名字時，從通話畫面讀：只在網路通話中、只讀該通話軟體的畫面，
     * 跳過按鈕、計時器、狀態文字，取第一個像人名的文字。
     */
    private fun scanCallScreen(pkg: String) {
        if (CallState.callerName != null) return
        if (CallState.screenCaller != null && CallState.screenCallerPkg == pkg) return
        val now = System.currentTimeMillis()
        if (now - lastScreenScan < 1500) return
        if (!isComm()) return
        lastScreenScan = now
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return
        if (root.packageName?.toString() != pkg) return
        val texts = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 400 && texts.size < 25) {
            val node = queue.removeFirst()
            visited++
            val t = node.text?.toString()?.trim()
            if (!t.isNullOrEmpty() && t !in texts) texts += t
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
        }
        lastScreenDebug = texts.take(8).joinToString("／") { it.take(20) }
        val name = texts.firstOrNull { CallState.isNameLike(it) } ?: return
        CallState.screenCaller = name
        CallState.screenCallerPkg = pkg
        RecLog.d(this, "從 ${CallState.labelOf(pkg)} 通話畫面讀到對方名字：$name")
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

    /** 普通電話通話中 */
    private fun isCell(): Boolean = am.mode == AudioManager.MODE_IN_CALL

    /** 這種通話還在進行嗎 */
    private fun stillInCall(app: String?): Boolean = if (app == CallState.PHONE) isCell() else isComm()

    /** 目前通話聲音走哪裡：藍芽／擴音／聽筒 */
    private fun routeName(): String = try {
        when (am.communicationDevice?.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "藍芽耳機"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "擴音"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "聽筒"
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET -> "有線耳機"
            null -> "未知"
            else -> "其他"
        }
    } catch (_: Exception) {
        "未知"
    }

    private fun btActive() = routeName() == "藍芽耳機"

    /** 開始錄音用的第一個音源：藍芽耳機時用藍芽專用設定 */
    private fun initialSource(): Int {
        val bt = Prefs.btSource(this)
        return if (bt >= 0 && btActive()) bt else Prefs.source(this)
    }

    private fun evaluate(why: String) {
        if (!::am.isInitialized) return
        if (!Prefs.enabled(this)) {
            if (recorder != null && !isManual) stopRecording("已關閉自動錄音")
            return
        }
        val now = System.currentTimeMillis()

        // 偵測失效提醒：網路通話結束時，看這通有沒有認出是哪個 App
        val commNow = isComm()
        if (commNow) {
            if (!wasComm) { commStartAt = now; callAppSeen = false }
            if (CallState.detectApp() != null) callAppSeen = true
        } else if (wasComm) {
            onVoipCallEnded(now - commStartAt)
        }
        wasComm = commNow

        // 正在錄：看通話結束了沒（手動錄音不會自動停）
        if (recorder != null) {
            if (isManual) return
            if (stillInCall(currentApp)) {
                notCommSince = 0L
            } else if (notCommSince == 0L) {
                notCommSince = now
            } else if (now - notCommSince >= 2500) {
                stopRecording("通話結束")
            }
            return
        }
        if (startPending) return

        val cell = Prefs.recordPhone(this) && isCell()
        val voip = !cell && isComm()
        if (!cell && !voip) {
            contactSkipLogged = false
            cancelledThisCall = false
            return
        }
        if (cancelledThisCall) return
        notCommSince = 0L
        val app: String? = if (cell) CallState.PHONE else CallState.detectApp()
        if (!cell && app != CallState.LINE_PKG && !Prefs.allVoip(this)) {
            if (now - lastSkipLog > 30_000) {
                lastSkipLog = now
                RecLog.d(this, "偵測到 ${CallState.labelOf(app)} 通話，不是 LINE，略過（可在設定開「也錄其他通話軟體」）")
            }
            return
        }
        if (app != null && Prefs.shouldRecord(this, CallState.callerFor(app)) == false) {
            if (!contactSkipLogged) {
                contactSkipLogged = true
                RecLog.i(this, "依名單設定不錄：${appWho(app, CallState.callerFor(app))}")
            }
            return
        }
        startPending = true
        triedSources.clear()
        silentWarned = false
        val d = Prefs.startDelayMs(this).toLong()
        RecLog.d(this, "偵測到 ${CallState.labelOf(app)} 通話（$why），${d} 毫秒後開始錄音")
        h.postDelayed({
            startPending = false
            if (recorder == null && stillInCall(app)) startRecording(app, initialSource(), false)
            else if (recorder == null) RecLog.i(this, "通話在開始錄音前就結束了")
        }, d)
    }

    private fun onVoipCallEnded(durMs: Long) {
        if (durMs < 10_000) return            // 太短的不算（可能是語音訊息之類）
        if (callAppSeen) {
            if (Prefs.unknownStreak(this) != 0) Prefs.setUnknownStreak(this, 0)
            return
        }
        val n = Prefs.unknownStreak(this) + 1
        Prefs.setUnknownStreak(this, n)
        RecLog.i(this, "⚠ 這通網路通話認不出是哪個 App（連續第 $n 通）")
        if (n >= 3) {
            Prefs.setUnknownStreak(this, 0)
            Notifier.showAlert(
                this,
                "連續 $n 通網路通話都認不出是哪個 App，LINE 可能改版了。請到「運作紀錄」分享給開發者。",
                "⚠️ 通話錄音可能偵測不到通話"
            )
        }
    }

    private fun cancelInternal() {
        if (recorder == null) return
        cancelledThisCall = !isManual
        RecLog.i(this, "這通不要錄：已停止並刪除（${currentWho ?: ""}）")
        stopRecording("這通不要錄", discard = true)
    }

    private fun toggleManualInternal() {
        if (recorder != null) {
            stopRecording(if (isManual) "手動停止" else "從快速設定停止")
        } else {
            triedSources.clear()
            silentWarned = false
            val app = when {
                !::am.isInitialized -> null
                isCell() -> CallState.PHONE
                isComm() -> CallState.detectApp()
                else -> null
            }
            startRecording(app, if (::am.isInitialized) initialSource() else Prefs.source(this), true)
        }
    }

    // ───────────── 錄音 ─────────────

    private fun nextSource(): Int? = Prefs.SOURCES.map { it.first }.firstOrNull { it !in triedSources }

    private fun prefixOf(app: String?, manual: Boolean): String =
        CallState.APPS[app] ?: if (manual) MANUAL_LABEL else "VoIP"

    private fun startRecording(app: String?, src: Int, manual: Boolean) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            RecLog.i(this, "❌ 沒有麥克風權限，請打開 App 授權")
            return
        }
        currentApp = app
        isManual = manual
        currentBt = ::am.isInitialized && btActive()
        val who = CallState.callerFor(app)
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.TAIWAN).format(Date())
        val name = Storage.safe(listOfNotNull(prefixOf(app, manual), who, stamp).joinToString("_")) + ".m4a"
        val q = Prefs.quality(this)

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
            r.setAudioSamplingRate(q.sampleRate)
            r.setAudioEncodingBitRate(q.bitRate)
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
                startRecording(app, next, manual)
            } else {
                RecLog.i(this, "❌ 這通沒有錄到")
                isManual = false
                hideOverlay(); Notifier.hide(this)
                RecTileService.refresh(this)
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
        marks.clear()
        val whoText = if (manual && app == null) MANUAL_LABEL else appWho(app, who)
        val route = if (::am.isInitialized) routeName() else "未知"
        currentRoute = route
        WidgetProvider.refresh(this)
        RecLog.i(this, "🔴 開始錄音：$whoText · ${Prefs.sourceName(src)} · $route")
        showOverlay()
        if (Prefs.notify(this)) Notifier.show(this, whoText, recStart)
        RecTileService.refresh(this)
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
            lastAmp = amp
            if (currentApp != null && currentCaller == null) CallState.callerFor(currentApp)?.let { currentCaller = it }
            val el = System.currentTimeMillis() - recStart
            if (!heardSound && el >= 5000 && Prefs.autoFallback(svc)) {
                triedSources.add(currentSource)
                val next = nextSource()
                if (next != null) {
                    RecLog.i(svc, "⚠ ${Prefs.sourceName(currentSource)} 錄 5 秒都沒聲音，改用 ${Prefs.sourceName(next)}")
                    val manual = isManual
                    stopRecording("換音源", discard = true, keepUi = true)
                    startRecording(currentApp, next, manual)
                    return
                } else if (!silentWarned) {
                    silentWarned = true
                    RecLog.i(svc, "⚠ 所有音源都錄不到聲音，可能被系統擋住，繼續錄")
                }
            }
            overlay?.text = "● 錄音中 ${fmtDur(el)}"
            h.postDelayed(this, 250)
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
            val caller = currentCaller
            if (drop || dur < 2000) {
                Storage.delete(this, uri)
                if (!discard) RecLog.i(this, "錄音太短或無效，已刪除（$reason）")
            } else if (!isManual && currentApp != null && Prefs.shouldRecord(this, caller) == false) {
                // 開始錄時還不知道是誰，錄完才知道是名單設定不錄的人
                Storage.delete(this, uri)
                RecLog.i(this, "依名單設定刪除：${appWho(currentApp, caller)}")
            } else {
                val newName = if (currentApp != null && !nameHasCaller && caller != null)
                    Storage.safe("${prefixOf(currentApp, isManual)}_${caller}_$currentStamp") + ".m4a" else null
                Storage.finish(this, uri, newName)
                if (newName != null) currentName = newName
                if (marks.isNotEmpty()) {
                    try { Meta.setMarks(this, android.content.ContentUris.parseId(uri), marks.toList()) } catch (_: Exception) {}
                }
                val whoText = if (isManual && currentApp == null) MANUAL_LABEL else appWho(currentApp, caller)
                val reasonText = if (reason == "通話結束") "" else "（$reason）"
                if (heardSound) {
                    RecLog.i(this, "✅ 錄音完成$reasonText：$whoText · ${fmtDur(dur)} · ${Prefs.sourceName(currentSource)} · 最大音量 $maxAmp")
                } else {
                    RecLog.i(this, "⚠ 錄音完成但全程沒有聲音$reasonText：$whoText · ${fmtDur(dur)} · ${Prefs.sourceName(currentSource)}")
                }
                if (heardSound && currentSource != initialSourceFor(currentBt)) {
                    if (currentBt) Prefs.setBtSource(this, currentSource) else Prefs.setSource(this, currentSource)
                    RecLog.i(this, "已把${if (currentBt) "藍芽耳機時的" else "預設"}音源改成 ${Prefs.sourceName(currentSource)}")
                }
                if (currentApp != null && currentApp != CallState.PHONE && caller == null && !isManual) {
                    RecLog.i(this, "⚠ 沒抓到對方名字（${CallState.labelOf(currentApp)}）— 通知：${CallState.lastNotifDebug ?: "沒有通話通知"}；畫面：${lastScreenDebug.ifEmpty { "沒讀到" }}")
                }
                val ctx = applicationContext
                val phoneNoName = currentApp == CallState.PHONE && caller == null && !isManual
                if (phoneNoName) {
                    // 普通電話抓不到名字：等通話紀錄寫好後，用聯絡人名稱或號碼改檔名
                    fixPhoneName(ctx, uri, currentStamp, recStart, dur)
                } else if (Prefs.doneNotify(this) && !discard) {
                    Notifier.showDone(this, "$whoText · ${fmtDur(dur)}", uri)
                }
                Thread { Storage.cleanup(ctx); WidgetProvider.refresh(ctx) }.start()
            }
        }
        notCommSince = 0L
        if (!keepUi) {
            if (currentApp == CallState.PHONE) CallState.phoneCaller = null else CallState.clearCaller()
            lastScreenDebug = ""
            isManual = false
            hideOverlay()
            Notifier.hide(this)
            RecTileService.refresh(this)
            WidgetProvider.refresh(this)
        }
    }

    private fun fixPhoneName(ctx: android.content.Context, uri: Uri, stamp: String, start: Long, dur: Long) {
        Thread {
            var who: String? = null
            for (i in 0 until 5) {               // 通話紀錄有時會晚幾秒才寫入
                Thread.sleep(2000)
                who = PhoneInfo.lookup(ctx, start)
                if (who != null) break
            }
            h.post {
                if (who == null) {
                    RecLog.i(ctx, if (PhoneInfo.canRead(ctx)) "⚠ 通話紀錄裡找不到這通電話，檔名沒有對方名字"
                    else "⚠ 沒有「通話紀錄」權限，電話錄音的檔名不會有對方名字或號碼")
                } else if (Prefs.shouldRecord(ctx, who) == false) {
                    Storage.delete(ctx, uri)
                    RecLog.i(ctx, "依名單設定刪除：電話 · $who")
                    return@post
                } else {
                    try {
                        Storage.rename(ctx, uri, Storage.safe("${CallState.labelOf(CallState.PHONE)}_${who}_$stamp") + ".m4a")
                        RecLog.i(ctx, "電話錄音已改名：電話 · $who")
                    } catch (e: Exception) {
                        RecLog.i(ctx, "⚠ 電話錄音改名失敗：${e.message}")
                    }
                }
                if (Prefs.doneNotify(ctx)) Notifier.showDone(ctx, "${appWho(CallState.PHONE, who)} · ${fmtDur(dur)}", uri)
            }
        }.start()
    }

    /** 藍芽／一般各自目前設定的音源（藍芽沒設定時跟一般相同） */
    private fun initialSourceFor(bt: Boolean): Int {
        val b = Prefs.btSource(this)
        return if (bt && b >= 0) b else Prefs.source(this)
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
