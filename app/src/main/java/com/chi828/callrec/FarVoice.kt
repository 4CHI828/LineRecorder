package com.chi828.callrec

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * 用耳機通話時錄對方聲音（實驗）：透過 Shizuku 取得對方的聲音，錄完再跟麥克風的聲音合在一起。
 * 沒裝 Shizuku、沒開、沒授權、手機不支援時都不影響原本的錄音。
 */
object FarVoice {
    const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    const val FILE = "far.pcm"
    /** 什麼時候在用耳機：每行「第幾格（10 毫秒） 1或0」 */
    const val ZONE = "far.zone"

    enum class State { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, OFF, CONNECTING, FAILED, READY }

    @Volatile private var binder: IBinder? = null
    @Volatile private var armed = false
    @Volatile private var error: String? = null
    @Volatile private var capture: Capture? = null
    private var app: Context? = null
    private var startError = ""
    /** 正在播測試音 */
    @Volatile var testing = false
        private set
    private var binding = false
    var onChange: (() -> Unit)? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private fun changed() { main.post { onChange?.invoke() } }

    /** 已經連上（普通電話只需要連上，不用事先註冊） */
    val connected: Boolean get() = binder?.isBinderAlive == true
    /** 正在抓、而且已經有聲音 */
    val hasSound: Boolean get() = (capture?.peak ?: 0) >= 150
    /** 目前錄的是哪一種線路 */
    fun source(): String = call(FarService.INFO)
    val ready: Boolean get() = armed && binder?.isBinderAlive == true
    val lastError: String? get() = error

    /** App 啟動時呼叫；Shizuku 有在執行就會自動連上並準備好 */
    fun init(c: Context) {
        app = c.applicationContext
        try {
            Shizuku.addBinderReceivedListenerSticky { Notifier.hideShizuku(c); connect(); changed() }
            Shizuku.addBinderDeadListener {
                if (Prefs.farVoice(c)) RecLog.i(c, "⚠ Shizuku 停止了，用耳機時只會錄到自己")
                binder = null; armed = false; binding = false
                changed()
            }
            Shizuku.addRequestPermissionResultListener { _, r -> if (r == PackageManager.PERMISSION_GRANTED) connect(); changed() }
        } catch (e: Throwable) {
            RecLog.d(c, "Shizuku 無法使用：${e.message}")
        }
    }

    private fun running() = try { Shizuku.pingBinder() } catch (_: Throwable) { false }
    private fun granted() = try {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) { false }

    fun state(c: Context): State = when {
        !running() -> if (installed(c)) State.NOT_RUNNING else State.NOT_INSTALLED
        !granted() -> State.NO_PERMISSION
        !Prefs.farVoice(c) -> State.OFF
        ready -> State.READY
        error != null -> State.FAILED
        else -> State.CONNECTING
    }

    /** 每次開機最多提醒一次：開了耳機錄音功能，但 Shizuku 還沒啟動 */
    fun remindAfterBoot(c: Context) {
        if (!Prefs.farVoice(c)) return
        if (state(c) != State.NOT_RUNNING) return
        val boot = try { android.provider.Settings.Global.getInt(c.contentResolver, android.provider.Settings.Global.BOOT_COUNT) } catch (_: Exception) { return }
        if (boot == Prefs.remindedBoot(c)) return
        Prefs.setRemindedBoot(c, boot)
        RecLog.i(c, "⚠ Shizuku 還沒啟動，已跳通知提醒")
        Notifier.showShizuku(c)
    }

    private fun installed(c: Context) = try { c.packageManager.getPackageInfo(SHIZUKU_PKG, 0); true } catch (_: Exception) { false }

    fun requestPermission() { try { Shizuku.requestPermission(828) } catch (_: Throwable) {} }

    fun setEnabled(c: Context, on: Boolean) {
        Prefs.setFarVoice(c, on)
        error = null
        if (on) connect() else {
            stop()
            try { Shizuku.unbindUserService(args(c), conn, true) } catch (_: Throwable) {}
            binder = null; armed = false; binding = false
        }
        changed()
    }

    private fun args(c: Context) = Shizuku.UserServiceArgs(ComponentName(c.packageName, FarService::class.java.name))
        .daemon(true).processNameSuffix("far").tag("far").version(BuildConfig.VERSION_CODE)

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binding = false
            binder = service ?: return
            Thread { arm() }.start()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null; armed = false; binding = false
            changed()
        }
    }

    fun connect() {
        val c = app ?: return
        if (!Prefs.farVoice(c) || ready || binding || !running() || !granted()) return
        if (error != null && binder?.isBinderAlive == true) return     // 已經知道不支援，等使用者按「再試一次」
        try {
            binding = true
            Shizuku.bindUserService(args(c), conn)
        } catch (e: Throwable) {
            binding = false
            error = e.message ?: e.javaClass.simpleName
            RecLog.i(c, "⚠ 連不上 Shizuku：$error")
            changed()
        }
    }

    private fun arm() {
        val c = app ?: return
        val r = call(FarService.ARM)
        armed = r.isEmpty()
        error = r.ifEmpty { null }
        RecLog.i(c, if (armed) "Shizuku 已準備好，用耳機時會錄對方的聲音" else "⚠ Shizuku 沒辦法錄對方的聲音：$r")
        changed()
    }

    /** 成功回傳空字串 */
    private fun call(code: Int, fd: ParcelFileDescriptor? = null): String {
        val b = binder ?: return "沒有連線"
        val d = Parcel.obtain()
        val r = Parcel.obtain()
        return try {
            fd?.writeToParcel(d, 0)
            if (!b.transact(code, d, r, 0)) "沒有回應" else r.readString() ?: ""
        } catch (e: Exception) {
            "${e.javaClass.simpleName} ${e.message ?: ""}".trim()
        } finally {
            d.recycle()
            r.recycle()
        }
    }

    // ───────────── 錄音 ─────────────

    /**
     * 開始抓對方的聲音，寫進 dir/far.pcm。position 是目前錄到第幾毫秒，用來對齊時間；
     * headset 是目前是不是用耳機：用聽筒或擴音時麥克風本來就錄得到，填靜音，免得重複。
     */
    fun start(dir: File, cell: Boolean, position: () -> Long, headset: () -> Boolean): Boolean {
        val c = app ?: return false
        stop()
        val cap = open(c, if (cell) FarService.START_CELL else FarService.START) { ins -> Capture(ins, File(dir, FILE), position, headset) } ?: return false
        capture = cap
        cap.start()
        return true
    }

    private fun <T> open(c: Context, code: Int = FarService.START, make: (ParcelFileDescriptor.AutoCloseInputStream) -> T): T? {
        val pipe = try { ParcelFileDescriptor.createPipe() } catch (_: Exception) { return null }
        val r = call(code, pipe[1])
        try { pipe[1].close() } catch (_: Exception) {}
        if (r.isNotEmpty()) {
            try { pipe[0].close() } catch (_: Exception) {}
            startError = r
            RecLog.i(c, "⚠ Shizuku 沒辦法開始錄對方：$r")
            return null
        }
        return make(ParcelFileDescriptor.AutoCloseInputStream(pipe[0]))
    }

    /** 開頭那一段被丟掉重錄時，對方的聲音也重新開始 */
    fun restart() { capture?.reset = true }

    /** 停止，等檔案寫完；回傳用耳機時抓到的最大音量，沒在抓回傳 -1 */
    fun stop(): Int {
        val cap = capture ?: return -1
        capture = null
        cap.on = false
        call(FarService.STOP)
        try { cap.join(1000) } catch (_: InterruptedException) {}
        return cap.peak
    }

    private class Capture(
        private val ins: ParcelFileDescriptor.AutoCloseInputStream, private val file: File,
        private val position: () -> Long, private val headset: () -> Boolean,
    ) : Thread("far-in") {
        @Volatile var on = true
        @Volatile var reset = false
        @Volatile var peak = 0

        override fun run() {
            val perMs = FarDsp.RATE / 1000
            val s = ShortArray(FarDsp.RATE / 50)
            val b = ByteArray(s.size * 2)
            val zero = ByteArray(8192)
            var written = 0L
            var zone: Boolean? = null
            val zoneFile = File(file.parentFile, ZONE)
            try {
                FileOutputStream(file).use { out ->
                    while (on) {
                        val n = FarDsp.readShorts(ins, s)
                        if (n == 0) break
                        if (reset) { reset = false; out.channel.truncate(0); out.channel.position(0); written = 0; peak = 0; zone = null; zoneFile.delete() }
                        val ahead = written - position() * perMs
                        if (ahead > 300 * perMs) continue              // 太快：略過
                        if (ahead < -300 * perMs) {                    // 落後：補靜音對齊
                            var pad = (-ahead - 40 * perMs) * 2
                            while (pad > 0) { val k = minOf(pad, zero.size.toLong()).toInt(); out.write(zero, 0, k); pad -= k; written += k / 2 }
                        }
                        val hs = headset()
                        if (hs != zone) { zone = hs; zoneFile.appendText("${written / (perMs * 10)} ${if (hs) 1 else 0}\n") }
                        if (hs) {
                            for (i in 0 until n) {
                                val v = s[i].toInt()
                                if (abs(v) > peak) peak = abs(v)
                                b[i * 2] = v.toByte()
                                b[i * 2 + 1] = (v shr 8).toByte()
                            }
                            out.write(b, 0, n * 2)
                        } else out.write(zero, 0, n * 2)
                        written += n
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { ins.close() } catch (_: Exception) {}
            }
        }
    }

    // ───────────── 測試 ─────────────

    /** 播一段很短的測試音（跟通話對方同一種聲音），看 Shizuku 抓不抓得到。要在背景執行緒呼叫 */
    fun selfTest(c: Context): Pair<Boolean, String> {
        if (!ready) return false to "Shizuku 還沒準備好：${error ?: "未連線"}"
        if (capture != null) return false to "正在錄音，掛斷後再測"
        val rate = 48000
        val tone = ShortArray(rate * 2) { (sin(2 * PI * 440 * it / rate) * 6000).toInt().toShort() }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(tone.size * 2).build()
        var peak = 0
        testing = true
        try {
            track.write(tone, 0, tone.size)
            val ins = open(c) { it } ?: return false to "Shizuku 沒辦法開始擷取：$startError"
            val t = Thread {
                val s = ShortArray(FarDsp.RATE / 50)
                try {
                    while (true) {
                        val n = FarDsp.readShorts(ins, s)
                        if (n == 0) break
                        for (i in 0 until n) if (abs(s[i].toInt()) > peak) peak = abs(s[i].toInt())
                    }
                } catch (_: Exception) {
                }
            }
            t.start()
            track.play()
            Thread.sleep(2300)
            call(FarService.STOP)
            t.join(1000)
            try { ins.close() } catch (_: Exception) {}
        } catch (e: Exception) {
            return false to "測試出錯：${e.message}"
        } finally {
            try { track.release() } catch (_: Exception) {}
            Thread.sleep(300)
            testing = false
        }
        RecLog.i(c, "Shizuku 測試：抓到的最大音量 $peak")
        return if (peak > 300) true to "成功，抓得到通話類的聲音（音量 $peak）。\n\n接著戴藍芽耳機打一通 LINE，才能確認 LINE 也可以。"
        else false to "沒有抓到聲音（音量 $peak）。這支手機可能不支援，或系統擋住了。"
    }
}
