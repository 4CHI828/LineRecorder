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
import android.os.PowerManager
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import java.io.File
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
        val isRecording: Boolean get() = instance?.session != null
        /** 最近的音量（0～32767），首頁即時音量條用 */
        val level: Int get() = instance?.let { if (it.session != null) it.lastAmp else 0 } ?: 0
        val route: String get() = instance?.currentRoute ?: ""
        val elapsedMs: Long get() = instance?.let { if (it.session != null) it.position() else 0L } ?: 0L
        val currentWho: String? get() = instance?.let {
            if (it.session == null) null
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
            val ses = s.session ?: return -1
            val at = s.position()
            ses.marks += at
            ses.save()
            RecLog.i(s, "標記重點：${fmtDur(at)}")
            if (Prefs.notify(s)) Notifier.show(s, currentWho ?: "", s.recStart, ses.marks.size)
            return at
        }

        /** 通知「這通不要錄」：停止並刪掉，這通電話結束前不會再自動錄 */
        fun cancelCurrent(): Boolean {
            val s = instance ?: return false
            if (s.session == null) return false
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

    internal var session: RecSession? = null      // 正在錄的這一通（可能分成好幾段）
    private var recorder: MediaRecorder? = null   // 目前這一段的錄音器
    private var segFile: File? = null
    private var segStart = 0L
    private var segBase = 0L                      // 前面幾段加起來多長
    internal var currentCaller: String? = null
    private var currentSource = MediaRecorder.AudioSource.MIC
    internal var currentApp: String? = null
    internal var isManual = false
    private var currentBt = false
    internal var recStart = 0L
    private var maxAmp = 0
    @Volatile internal var lastAmp = 0
    @Volatile internal var currentRoute = ""
    private var heardSound = false
    private var openingFallback = false           // 開頭換過音源，有聲音就記住
    private var lastSoundAt = 0L
    private var silentTries = 0
    private var lastRestartAt = 0L
    private var errorCount = 0
    private var routeCandidate = ""
    private var routeSince = 0L
    private var nextStartAt = 0L                  // 開始失敗後，過一下再試
    private var wakeLock: PowerManager.WakeLock? = null
    private var startPending = false
    private var notCommSince = 0L
    private var lastSkipLog = 0L
    private var contactSkipLogged = false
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
            // 沒有通話時，開始通話會由系統通知（下面的 playbackCallback、上面的 modeListener），輪詢只是備用，可以慢一點省電
            h.postDelayed(this, if (idle && playbackWatch) 3000 else 1500)
        }
    }

    private var idle = false                      // 上次檢查時沒有任何通話
    private var playbackWatch = false             // 系統會主動通知播放狀態
    private var lastCommCheck = 0L

    /** 有 App 開始播放通話聲音時，系統馬上通知；其他聲音（音樂、遊戲）不理會 */
    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>?) {
            val voice = configs?.any { it.audioAttributes.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION } == true
            // 只管開始。結束照舊由輪詢判斷：聲音中途斷一下不能當成掛斷
            if (voice && !wasComm) evaluate("通話聲音開始")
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
        if (!playbackWatch) try {
            am.registerAudioPlaybackCallback(playbackCallback, h)
            playbackWatch = true
        } catch (e: Exception) {
            RecLog.d(this, "無法註冊播放監聽，改用輪詢：${e.message}")
        }
        CallState.listener = { h.post { evaluate("通話通知") } }
        h.removeCallbacks(watchdog)
        h.post(watchdog)
        Notifier.hideAlert(this)
        WatchdogJob.schedule(this)
        // 剛開機：等 Shizuku 有時間自己啟動，還是沒有就提醒
        h.postDelayed({ if (Prefs.enabled(this)) FarVoice.remindAfterBoot(this) }, 90_000)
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
                if (n != null && CallState.isCallNotification(n)) CallState.titleOf(n)?.takeIf { CallState.isPhoneName(it) }?.let { CallState.phoneCaller = it }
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
        if (session != null) stopRecording(reason)
        h.removeCallbacksAndMessages(null)
        if (::am.isInitialized) {
            try { am.removeOnModeChangedListener(modeListener) } catch (_: Exception) {}
            try { am.unregisterAudioPlaybackCallback(playbackCallback) } catch (_: Exception) {}
            playbackWatch = false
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
        // 平常用 LINE 時畫面一直在變，沒有通話就最多每秒問系統一次
        if (!wasComm && now - lastCommCheck < 1000) return
        lastCommCheck = now
        if (!isComm()) return
        lastScreenScan = now
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return
        if (root.packageName?.toString() != pkg) return
        val seen = ArrayList<CallNames.Seen>()
        val descs = ArrayList<String>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Boolean>>()
        queue.add(root to false)
        val screen = android.graphics.Rect().also { root.getBoundsInScreen(it) }
        val sw = screen.width().coerceAtLeast(1)
        val sh = screen.height().coerceAtLeast(1)
        val box = android.graphics.Rect()
        var visited = 0
        while (queue.isNotEmpty() && visited < 400 && seen.size < 40) {
            val (node, parentButton) = queue.removeFirst()
            visited++
            node.getBoundsInScreen(box)
            // 按鈕的字常常包在可以點的小區塊裡；整個畫面都能點的不算按鈕
            val small = box.width().toLong() * box.height() < sw.toLong() * sh * 12 / 100
            val button = parentButton || node.className?.contains("Button") == true || (node.isClickable && small)
            node.contentDescription?.toString()?.let { if (it.length <= 20) descs += it }
            val t = node.text?.toString()?.let { CallNames.clean(it) }
            if (!t.isNullOrEmpty() && node.isVisibleToUser && seen.none { it.text == t && it.inButton == button })
                seen += CallNames.Seen(t, box.height().toFloat() / sh, (box.top - screen.top).toFloat() / sh, button)
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it to button) }
        }
        if (!CallNames.isCallScreen(seen.map { it.text }, descs)) return      // 不是通話畫面（例如還在聊天室）
        lastScreenDebug = seen.take(12).joinToString("／") { it.text.take(20) + if (it.inButton) "[鈕]" else "" }
        val name = CallNames.pick(seen, CallState.APPS.values) ?: return
        CallState.screenCaller = name
        CallState.screenCallerPkg = pkg
        RecLog.d(this, "從 ${CallState.labelOf(pkg)} 通話畫面讀到對方名字：$name（畫面：$lastScreenDebug；通知：${CallState.lastNotifDebug ?: "沒有"}）")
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
        if (!::am.isInitialized || FarVoice.testing) return      // 測試音不是通話
        idle = !Prefs.enabled(this)
        if (idle) {
            if (session != null && !isManual) stopRecording("已關閉自動錄音")
            return
        }
        val now = System.currentTimeMillis()

        // 偵測失效提醒：網路通話結束時，看這通有沒有認出是哪個 App
        val commNow = isComm()
        if (commNow) {
            if (!wasComm) {
                commStartAt = now
                callAppSeen = false
                if (session == null) CallState.newCall()
            }
            if (CallState.detectApp() != null) callAppSeen = true
        } else if (wasComm) {
            onVoipCallEnded(now - commStartAt)
        }
        wasComm = commNow

        // 正在錄：看通話結束了沒（手動錄音不會自動停）
        if (session != null) {
            if (isManual) return
            if (if (currentApp == CallState.PHONE) isCell() else commNow) {
                notCommSince = 0L
            } else if (notCommSince == 0L) {
                notCommSince = now
            } else if (now - notCommSince >= 2500) {
                stopRecording("通話結束")
            }
            return
        }
        if (startPending) return

        val cellNow = isCell()
        val cell = Prefs.recordPhone(this) && cellNow
        val voip = !cell && commNow
        if (!cell && !voip) {
            idle = !cellNow
            if (!cellNow) CallState.dropOldPhone()
            contactSkipLogged = false
            cancelledThisCall = false
            return
        }
        if (cancelledThisCall || now < nextStartAt) return
        notCommSince = 0L
        val app: String? = if (cell) CallState.PHONE else CallState.detectApp()
        // 認不出是哪個 App：等 6 秒還是認不出來就先錄，錄的時候再繼續認
        val unknownOk = !cell && app == null && Prefs.recordUnknown(this) && now - commStartAt >= 6000
        if (!cell && app != CallState.LINE_PKG && !Prefs.allVoip(this) && !unknownOk) {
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
        val d = Prefs.startDelayMs(this).toLong()
        RecLog.d(this, "偵測到 ${CallState.labelOf(app)} 通話（$why），${d} 毫秒後開始錄音")
        h.postDelayed({
            startPending = false
            if (session == null && stillInCall(app)) startRecording(app ?: CallState.detectApp()?.takeIf { it == CallState.LINE_PKG }, initialSource(), false)
            else if (session == null) RecLog.i(this, "通話在開始錄音前就結束了")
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
        if (session == null) return
        cancelledThisCall = isComm() || isCell()
        RecLog.i(this, "這通不要錄：已停止並刪除（${currentWho ?: ""}）")
        stopRecording("這通不要錄", discard = true)
    }

    private fun toggleManualInternal() {
        if (session != null) {
            // 通話還沒掛斷：這通不要再自動開始，不然停了 1.5 秒後又會錄
            cancelledThisCall = isComm() || isCell()
            stopRecording(if (isManual) "手動停止" else "從快速設定停止")
        } else {
            triedSources.clear()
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

    /** 照清單順序的下一個音源（錄到一半沒聲音時輪流試） */
    private fun rotateSource(): Int {
        val list = Prefs.SOURCES.map { it.first }
        return list[(list.indexOf(currentSource) + 1) % list.size]
    }

    private fun prefixOf(app: String?, manual: Boolean): String =
        CallState.APPS[app] ?: if (manual) MANUAL_LABEL else "VoIP"

    /** 目前錄到第幾毫秒（跟最後檔案的時間一致） */
    internal fun position(): Long = segBase + if (recorder != null) System.currentTimeMillis() - segStart else 0L

    private fun startRecording(app: String?, src: Int, manual: Boolean) {
        if (session != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            nextStartAt = System.currentTimeMillis() + 10_000
            RecLog.i(this, "❌ 沒有麥克風權限，請打開 App 授權")
            return
        }
        val free = Vault.freeMb(this)
        if (free < 300) {
            RecLog.i(this, "⚠ 手機空間只剩 $free MB，錄音可能存不下")
            Notifier.showAlert(this, "只剩 $free MB，請清出空間，不然錄音可能存不下", "⚠️ 手機空間不足")
        }
        val dir = Vault.newDir(this)
        if (dir == null) {
            nextStartAt = System.currentTimeMillis() + 5000
            RecLog.i(this, "❌ 無法建立暫存資料夾")
            return
        }
        currentApp = app
        isManual = manual
        currentBt = ::am.isInitialized && btActive()
        currentCaller = CallState.callerFor(app)
        val now = System.currentTimeMillis()
        val ses = RecSession(
            dir, null, app, prefixOf(app, manual),
            SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.TAIWAN).format(Date(now)), now, manual, currentCaller
        )
        segBase = 0L
        openingFallback = false

        // 音源打不開就換下一個
        var s: Int? = src
        while (s != null && !openSegment(ses, s)) {
            triedSources.add(s)
            s = if (Prefs.autoFallback(this)) nextSource() else null
            if (s != null) {
                openingFallback = true
                RecLog.i(this, "⚠ 改用 ${Prefs.sourceName(s)} 再試一次")
            }
        }
        if (s == null) {
            Vault.discard(this, ses)
            isManual = false
            triedSources.clear()
            nextStartAt = System.currentTimeMillis() + 5000
            RecLog.i(this, "❌ 所有音源都打不開，5 秒後再試")
            return
        }

        session = ses
        if (PlayerHub.isPlaying) PlayerHub.toggle()     // 正在播錄音時來電：暫停，免得錄進去
        ses.uri = Storage.create(this, ses.fileName)    // 先佔好位置；失敗的話錄完再建立
        ses.save()
        recStart = now
        heardSound = false
        maxAmp = 0
        lastAmp = 0
        silentTries = 0
        lastRestartAt = 0L
        errorCount = 0
        lastSoundAt = now
        holdCpu()
        val whoText = if (manual && app == null) MANUAL_LABEL else appWho(app, currentCaller)
        currentRoute = if (::am.isInitialized) routeName() else "未知"
        routeCandidate = currentRoute
        WidgetProvider.refresh(this)
        RecLog.i(this, "🔴 開始錄音：$whoText · ${Prefs.sourceName(currentSource)} · $currentRoute")
        startFar(ses, app)
        showOverlay()
        if (Prefs.notify(this)) Notifier.show(this, whoText, recStart)
        RecTileService.refresh(this)
        h.removeCallbacks(levelCheck)
        h.postDelayed(levelCheck, 500)
    }

    private fun onHeadset() = currentRoute == "藍芽耳機" || currentRoute == "有線耳機"

    /** 開著 Shizuku 功能時，另外抓對方的聲音（中途才接耳機也會用到，所以每通都抓） */
    private fun startFar(ses: RecSession, app: String?) {
        if (!Prefs.farVoice(this) || (isManual && app == null)) return
        val cell = app == CallState.PHONE
        if (if (cell) !FarVoice.connected else !FarVoice.ready) {
            FarVoice.connect()
            if (onHeadset()) {
                RecLog.i(this, "⚠ Shizuku 沒有準備好，這通用耳機可能只錄得到自己")
                Notifier.showAlert(this, "這通用耳機可能只錄得到自己。請打開 Shizuku 按啟動，或把聲音切回手機", "⚠️ Shizuku 沒有在執行")
            }
            return
        }
        FarVoice.start(ses.dir, cell, { position() }, { onHeadset() })
    }

    /** 開始錄新的一段。用 ADTS 格式：邊錄邊寫，中途斷掉前面的也還在 */
    private fun openSegment(ses: RecSession, src: Int): Boolean {
        val f = ses.newSegment()
        val q = Prefs.quality(this)
        val r = MediaRecorder(this)
        try {
            r.setAudioSource(src)
            r.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(q.sampleRate)
            r.setAudioEncodingBitRate(q.bitRate)
            r.setOutputFile(f)
            r.setOnErrorListener { mr, what, extra ->
                h.post {
                    if (recorder === mr) {
                        errorCount++
                        RecLog.i(this, "⚠ 錄音器錯誤 $what/$extra，接著錄下一段")
                        if (errorCount > 5) stopRecording("錄音器一直出錯") else switchSegment(currentSource)
                    }
                }
            }
            r.prepare()
            r.start()
        } catch (e: Exception) {
            RecLog.i(this, "⚠ ${Prefs.sourceName(src)} 無法開始：${e.javaClass.simpleName} ${e.message ?: ""}")
            try { r.release() } catch (_: Exception) {}
            f.delete()
            return false
        }
        recorder = r
        segFile = f
        currentSource = src
        segStart = System.currentTimeMillis()
        return true
    }

    /** 結束目前這一段；drop = 這段沒有用，丟掉 */
    private fun closeSegment(drop: Boolean) {
        val r = recorder ?: return
        val len = System.currentTimeMillis() - segStart
        recorder = null
        try { r.stop() } catch (_: Exception) {}          // 出錯也沒關係，已經寫進檔案的都還能用
        try { r.release() } catch (_: Exception) {}
        val f = segFile
        segFile = null
        if (drop || f == null || f.length() == 0L) f?.delete() else segBase += len
    }

    /** 同一通接著錄：關掉目前這段，用指定的音源開新的一段。全部打不開時先把錄到的存起來 */
    private fun switchSegment(src: Int, drop: Boolean = false): Boolean {
        val ses = session ?: return false
        closeSegment(drop)
        if (drop) FarVoice.restart()
        val order = if (Prefs.autoFallback(this)) listOf(src) + Prefs.SOURCES.map { it.first }.filter { it != src } else listOf(src)
        for (s in order) if (openSegment(ses, s)) {
            lastRestartAt = System.currentTimeMillis()
            lastSoundAt = lastRestartAt
            return true
        }
        nextStartAt = System.currentTimeMillis() + 5000
        stopRecording("錄音中斷，5 秒後重新開始")
        return false
    }

    /** 每 0.25 秒檢查：音量、沒聲音時補救、換藍芽／擴音、補上對方名字 */
    private val levelCheck = object : Runnable {
        override fun run() {
            if (session == null) return
            try {
                checkLevel()
                if (session != null) checkRoute()
                if (session != null) identify()
            } catch (e: Exception) {
                RecLog.i(this@RecorderAccessibilityService, "⚠ 錄音檢查出錯：${e.javaClass.simpleName} ${e.message ?: ""}")
            }
            if (session == null) return
            overlay?.put("● 錄音中 ${fmtDur(position())}")
            h.postDelayed(this, 250)
        }
    }

    private fun checkLevel() {
        val r = recorder ?: return
        val now = System.currentTimeMillis()
        val amp = try { r.maxAmplitude } catch (_: Exception) { 0 }
        lastAmp = amp
        if (amp > maxAmp) maxAmp = amp
        if (amp > 0) {
            lastSoundAt = now
            if (!heardSound) {
                heardSound = true
                if (openingFallback) rememberSource()
            }
            if (silentTries > 0 && now - lastRestartAt > 120_000) silentTries = 0
            return
        }
        // 自己把麥克風關掉（系統靜音）時本來就沒聲音，不用補救
        if (am.isMicrophoneMute) { lastSoundAt = now; return }

        val silent = now - lastSoundAt
        val next = nextSourceAfter(currentSource)
        if (!heardSound && silentTries == 0 && Prefs.autoFallback(this) && next != null) {
            // 開頭 5 秒完全沒聲音：換音源，前面那段沒聲音的丟掉
            if (silent < 5000) return
            RecLog.i(this, "⚠ ${Prefs.sourceName(currentSource)} 錄 5 秒都沒聲音${silencedText(r)}，改用 ${Prefs.sourceName(next)}")
            openingFallback = true
            // Shizuku 那邊已經錄到聲音時不能丟，不然時間會對不上
            switchSegment(next, drop = !FarVoice.hasSound)
            return
        }
        // 錄到一半變沒聲音：先重開同一個音源，再輪流換；間隔越來越長（10、20、40…最多 160 秒）
        if (silent < 10_000L shl silentTries.coerceAtMost(4)) return
        val to = if (silentTries == 0 || !Prefs.autoFallback(this)) currentSource else rotateSource()
        silentTries++
        RecLog.i(this, "⚠ 已經 ${silent / 1000} 秒沒有聲音${silencedText(r)}，重新接上 ${Prefs.sourceName(to)}")
        switchSegment(to)
    }

    private fun nextSourceAfter(src: Int): Int? { triedSources.add(src); return nextSource() }

    private fun silencedText(r: MediaRecorder): String =
        if (try { r.activeRecordingConfiguration?.isClientSilenced == true } catch (_: Exception) { false }) "（被系統靜音）" else ""

    /** 開頭換過音源而且錄得到聲音：記住，下次直接用 */
    private fun rememberSource() {
        openingFallback = false
        if (currentSource == initialSourceFor(currentBt)) return
        if (currentBt) Prefs.setBtSource(this, currentSource) else Prefs.setSource(this, currentSource)
        RecLog.i(this, "已把${if (currentBt) "藍芽耳機時的" else "預設"}音源改成 ${Prefs.sourceName(currentSource)}")
    }

    /** 通話中接上或拿掉藍芽耳機、切擴音：穩定 1.5 秒後記錄，需要的話換成對應的音源 */
    private fun checkRoute() {
        val now = System.currentTimeMillis()
        if (now - routeSince < 750 && routeCandidate == currentRoute) return
        val route = routeName()
        if (route == currentRoute) { routeCandidate = route; routeSince = now; return }
        if (route != routeCandidate) { routeCandidate = route; routeSince = now; return }
        if (now - routeSince < 1500) return
        RecLog.i(this, "通話聲音改走：$currentRoute → $route")
        currentRoute = route
        val bt = route == "藍芽耳機"
        if (bt == currentBt) return
        currentBt = bt
        val want = initialSourceFor(bt)
        if (Prefs.btSource(this) >= 0 && want != currentSource) {
            RecLog.i(this, "換成${if (bt) "藍芽耳機" else "一般"}的音源：${Prefs.sourceName(want)}")
            switchSegment(want)
        }
    }

    /** 錄音中繼續認 App 和對方名字，認到就存起來 */
    private fun identify() {
        val ses = session ?: return
        if (currentApp == null && !isManual) {
            // 只相信「通話通知」；光是打開別的通話軟體不算，免得誤刪
            val app = CallState.callNotifPkg ?: CallState.detectApp()?.takeIf { it == CallState.LINE_PKG }
            if (app != null) {
                if (app != CallState.LINE_PKG && !Prefs.allVoip(this)) {
                    RecLog.i(this, "認出是 ${CallState.labelOf(app)} 通話，設定只錄 LINE，不保留")
                    stopRecording("不是 LINE", discard = true)
                    return
                }
                currentApp = app
                ses.app = app
                ses.prefix = prefixOf(app, false)
                ses.save()
                RecLog.i(this, "認出是 ${CallState.labelOf(app)} 通話")
                if (Prefs.notify(this)) Notifier.show(this, currentWho ?: "", recStart, ses.marks.size)
            }
        }
        // 通知裡的名字比畫面讀到的可靠：後來才出現通知名字時換掉
        val better = CallState.callerName?.takeIf {
            !isManual && currentApp != null && currentApp != CallState.PHONE && it != currentCaller && currentCaller != null && currentCaller == CallState.screenCaller
        }
        if (better != null) RecLog.d(this, "改用通知裡的名字：$better（原本 $currentCaller）")
        (better ?: if (currentApp != null && currentCaller == null) CallState.callerFor(currentApp) else null)?.let {
            currentCaller = it
            ses.caller = it
            ses.save()
            if (Prefs.notify(this)) Notifier.show(this, currentWho ?: "", recStart, ses.marks.size)
        }
    }

    /** 錄音中不讓 CPU 睡著（貼耳朵時螢幕是關的） */
    private fun holdCpu() {
        try {
            val w = wakeLock ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "callrec:recording")
                .apply { setReferenceCounted(false) }.also { wakeLock = it }
            w.acquire(12 * 60 * 60 * 1000L)
        } catch (e: Exception) {
            RecLog.d(this, "無法保持喚醒：${e.message}")
        }
    }

    private fun stopRecording(reason: String, discard: Boolean = false) {
        h.removeCallbacks(levelCheck)
        val ses = session ?: return
        closeSegment(drop = false)
        session = null
        val farSource = if (currentApp == CallState.PHONE && FarVoice.hasSound) "電話線路：${FarVoice.source()}，" else ""
        val farPeak = FarVoice.stop()
        if (farPeak >= 0 && onHeadset()) RecLog.i(this,
            if (farPeak >= 150) "Shizuku 錄到對方的聲音（${farSource}最大音量 $farPeak）" else "⚠ Shizuku 沒有錄到對方的聲音（最大音量 $farPeak）")
        try { wakeLock?.release() } catch (_: Exception) {}

        val ctx = applicationContext
        val app = currentApp
        val manual = isManual
        val caller = currentCaller
        val dur = segBase
        val whoText = if (manual && app == null) MANUAL_LABEL else appWho(app, caller)
        val excluded = !manual && app != null && Prefs.shouldRecord(this, caller) == false
        if (discard || dur < 2000 || excluded) {
            Vault.discard(this, ses)
            if (excluded) RecLog.i(this, "依名單設定刪除：$whoText")
            else if (!discard) RecLog.i(this, "錄音太短，已刪除（$reason）")
        } else {
            if (app != null && app != CallState.PHONE && caller == null && !manual) {
                RecLog.i(this, "⚠ 沒抓到對方名字（${CallState.labelOf(app)}）— 通知：${CallState.lastNotifDebug ?: "沒有通話通知"}；畫面：${lastScreenDebug.ifEmpty { "沒讀到" }}")
            }
            ses.save()
            val heard = heardSound || farPeak >= 150
            val detail = "${Prefs.sourceName(currentSource)}" + if (heard) " · 最大音量 $maxAmp" else ""
            val reasonText = if (reason == "通話結束") "" else "（$reason）"
            Thread {
                val ms = Vault.finish(ctx, ses)
                val uri = ses.uri
                if (ms <= 0 || uri == null) {
                    if (ms == 0L) { Vault.discard(ctx, ses); RecLog.i(ctx, "❌ 沒有錄到聲音資料$reasonText：$whoText") }
                    else Notifier.showAlert(ctx, "$whoText · 聲音還保留在 App 裡，重新打開 App 會再存一次", "⚠️ 錄音存檔失敗")
                    return@Thread
                }
                if (heard) RecLog.i(ctx, "✅ 錄音完成$reasonText：$whoText · ${fmtDur(ms)} · $detail")
                else RecLog.i(ctx, "⚠ 錄音完成但全程沒有聲音$reasonText：$whoText · ${fmtDur(ms)} · $detail")
                if (app == CallState.PHONE && !manual) {
                    // 普通電話一律以通話紀錄為準：等紀錄寫好後，用聯絡人名稱或號碼改檔名
                    fixPhoneName(ctx, uri, ses.stamp, ses.startMs, ms, caller)
                } else if (Prefs.doneNotify(ctx)) {
                    Notifier.showDone(ctx, "$whoText · ${fmtDur(ms)}", uri, unnamed = caller == null && !manual)
                }
                Storage.cleanup(ctx)
                Vault.saved++
                WidgetProvider.refresh(ctx)
            }.start()
        }
        notCommSince = 0L
        if (app == CallState.PHONE) CallState.phoneCaller = null else CallState.clearCaller()
        lastScreenDebug = ""
        isManual = false
        lastAmp = 0
        hideOverlay()
        Notifier.hide(this)
        RecTileService.refresh(this)
        WidgetProvider.refresh(this)
    }

    private fun fixPhoneName(ctx: android.content.Context, uri: Uri, stamp: String, start: Long, dur: Long, known: String?) {
        Thread {
            var who: String? = null
            for (i in 0 until 5) {               // 通話紀錄有時會晚幾秒才寫入
                Thread.sleep(2000)
                who = PhoneInfo.lookup(ctx, start, dur)
                if (who != null) break
            }
            h.post {
                if (who == null && known != null) {
                    RecLog.d(ctx, "通話紀錄沒有對得上的，沿用通知裡的名字")
                } else if (who == null) {
                    RecLog.i(ctx, if (PhoneInfo.canRead(ctx)) "⚠ 通話紀錄裡找不到這通電話，檔名沒有對方名字"
                    else "⚠ 沒有「通話紀錄」權限，電話錄音的檔名不會有對方名字或號碼")
                } else if (Prefs.shouldRecord(ctx, who) == false) {
                    Storage.delete(ctx, uri)
                    RecLog.i(ctx, "依名單設定刪除：電話 · $who")
                    return@post
                } else if (who != known) {
                    try {
                        Storage.rename(ctx, uri, Storage.safe("${CallState.labelOf(CallState.PHONE)}_${who}_$stamp") + ".m4a")
                        RecLog.i(ctx, "電話錄音已改名：電話 · $who")
                    } catch (e: Exception) {
                        RecLog.i(ctx, "⚠ 電話錄音改名失敗：${e.message}")
                    }
                }
                if (Prefs.doneNotify(ctx)) Notifier.showDone(ctx, "${appWho(CallState.PHONE, who ?: known)} · ${fmtDur(dur)}", uri, unnamed = who == null && known == null)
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
