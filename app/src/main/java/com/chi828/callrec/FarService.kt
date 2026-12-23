package com.chi828.callrec

import android.annotation.SuppressLint
import android.app.Application
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Binder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import kotlin.system.exitProcess

/**
 * 在 Shizuku 的 shell 程序裡執行（不是在 App 裡），只做一件事：把「通話對方的聲音」交給 App。
 *
 * LINE 播放對方聲音時用的是 USAGE_VOICE_COMMUNICATION。這裡註冊一個音訊規則，請系統把這種聲音多複製一份過來，
 * 耳機照常聽得到。Android 14 以後 shell 才有這個權限。規則一定要在通話開始前就註冊好，通話中才註冊會沒有聲音。
 *
 * 隱藏功能的呼叫方式參考 scrcpy 的 AudioPlaybackCapture（Apache License 2.0，© Genymobile）。
 */
@SuppressLint("PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi")
class FarService(private val base: Context) : Binder() {

    companion object {
        const val ARM = 1
        const val START = 2
        const val STOP = 3
        private const val DESTROY = 16777115          // Shizuku 規定的結束代碼
        private const val IN_RATE = 48000
    }

    /** 以 shell 的身分使用音訊功能 */
    private val shell = object : ContextWrapper(base) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell")
                .apply { if (android.os.Build.VERSION.SDK_INT >= 34) setPid(Process.myPid()) }.build()
    }

    /** 以 shell 身分出現的 Application（做法參考 scrcpy 的 Workarounds） */
    private class Host : Application() {
        fun attach(c: Context) = attachBaseContext(c)
    }

    /**
     * 錄音時系統會核對「自稱的 App」和「真正的身分」。Shizuku 把我們的 App 設成這個程序的 Application，
     * 就變成自稱是我們的 App、身分卻是 shell，會被拒絕。這裡改掉：null = 不自稱任何 App，由系統用 shell。
     */
    private fun setApplication(app: Application?) {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("currentActivityThread").invoke(null) ?: return
        at.getDeclaredField("mInitialApplication").apply { isAccessible = true }.set(thread, app)
    }

    private var policy: Any? = null
    private var mix: Any? = null
    @Volatile private var run: Capture? = null

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            ARM -> reply?.writeString(attempt { armTested() })
            START -> {
                val pfd = ParcelFileDescriptor.CREATOR.createFromParcel(data)
                reply?.writeString(attempt { start(pfd) }.also { if (it.isNotEmpty()) pfd.close() })
            }
            STOP -> { run?.finish(); run = null; reply?.writeString("") }
            DESTROY -> { run?.finish(); disarm(); exitProcess(0) }
            else -> return super.onTransact(code, data, reply, flags)
        }
        return true
    }

    /** 成功回傳空字串，失敗回傳原因 */
    private fun attempt(f: () -> Unit): String {
        // 系統檢查權限時會看「誰在呼叫」。不清掉的話會查到我們的 App（沒有權限），而不是 shell
        val token = clearCallingIdentity()
        return try {
            f()
            ""
        } catch (e: Throwable) {
            val t = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
            val root = generateSequence(t) { it.cause }.take(8).last()
            "${t.javaClass.simpleName} ${t.message ?: ""}".trim() +
                if (root !== t) "（${root.javaClass.simpleName} ${root.message ?: ""}）" else ""
        } finally {
            restoreCallingIdentity(token)
        }
    }

    /** 失敗時寫進紀錄，看得出缺哪個權限 */
    private fun perms(): String = listOf("MODIFY_AUDIO_ROUTING", "CAPTURE_AUDIO_OUTPUT", "CAPTURE_VOICE_COMMUNICATION_OUTPUT", "RECORD_AUDIO")
        .filter { shell.checkCallingOrSelfPermission("android.permission.$it") != android.content.pm.PackageManager.PERMISSION_GRANTED }
        .joinToString("、").ifEmpty { "權限都有" }.let { if (it == "權限都有") it else "缺少 $it" }

    /**
     * 註冊規則並實際試開一次，成功才算準備好。各家手機、各版 Android 接受的身分寫法不同，輪流試。
     * 一定要現在就試好：通話中才重新註冊的話，那一通會沒有聲音。
     */
    @Synchronized
    private fun armTested() {
        if (policy != null) return
        val why = ArrayList<String>()
        for ((name, ctx, app) in listOf(
            Triple("A", shell, false), Triple("B", shell, true), Triple("C", null, false), Triple("D", null, true),
        )) {
            val e = attempt {
                setApplication(if (app) Host().apply { attach(shell) } else null)
                arm(ctx)
                val r = openSink()
                try { r.stop() } finally { r.release() }
            }
            if (e.isEmpty()) return
            disarm()
            why += "$name:$e"
        }
        throw IllegalStateException("${why.distinct().joinToString("；")}（uid ${Process.myUid()}，${perms()}）系統訊息：${audioLog()}")
    }

    /** 失敗時讀系統的音訊警告，看得出真正的拒絕原因（只讀音訊相關的標籤） */
    private fun audioLog(): String = try {
        val tags = listOf("AudioRecord", "AudioRecord-JNI", "AudioFlinger", "AudioPolicy", "AudioPolicyService", "AudioPolicyIntefaceImpl",
            "AudioPolicyInterfaceImpl", "APM_AudioPolicyManager", "ServiceUtilities", "AppOps", "android.media.AudioRecord")
        val p = ProcessBuilder(listOf("logcat", "-d", "-v", "brief", "-t", "300", "-s") + tags.map { "$it:W" }).redirectErrorStream(true).start()
        val lines = p.inputStream.bufferedReader().readLines().filter { !it.startsWith("-----") && it.isNotBlank() }
        lines.map { it.take(260) }.distinct().takeLast(5).joinToString(" | ").ifEmpty { "沒有" }
    } catch (e: Exception) {
        "讀不到（${e.message}）"
    }

    /** 開始擷取；開不起來會丟例外 */
    private fun openSink(): AudioRecord {
        val p = policy ?: throw IllegalStateException("規則沒有註冊")
        val rec = p.javaClass.getMethod("createAudioRecordSink", Class.forName("android.media.audiopolicy.AudioMix"))
            .invoke(p, mix) as? AudioRecord ?: throw IllegalStateException("無法建立擷取")
        try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("擷取沒有初始化")
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IllegalStateException("擷取被系統擋住")
        } catch (e: Throwable) {
            rec.release()
            throw e
        }
        return rec
    }

    private fun arm(ctx: Context?) {
        val int = Int::class.javaPrimitiveType!!
        val ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val rbCls = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        val rb = rbCls.getConstructor().newInstance()
        rbCls.getMethod("setTargetMixRole", int).invoke(rb, ruleCls.getField("MIX_ROLE_PLAYERS").getInt(null))
        rbCls.getMethod("addMixRule", int, Any::class.java).invoke(
            rb, ruleCls.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()
        )
        rbCls.getMethod("voiceCommunicationCaptureAllowed", Boolean::class.javaPrimitiveType).invoke(rb, true)
        val rule = rbCls.getMethod("build").invoke(rb)

        val mixCls = Class.forName("android.media.audiopolicy.AudioMix")
        val mbCls = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        val mb = mbCls.getConstructor(ruleCls).newInstance(rule)
        mbCls.getMethod("setFormat", AudioFormat::class.java).invoke(
            mb, AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(IN_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        )
        // 複製一份，原本的照常播放
        mbCls.getMethod("setRouteFlags", int).invoke(mb, mixCls.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null))
        val m = mbCls.getMethod("build").invoke(mb)

        val polCls = Class.forName("android.media.audiopolicy.AudioPolicy")
        val pbCls = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
        val pb = pbCls.getConstructor(Context::class.java).newInstance(ctx)
        pbCls.getMethod("addMix", mixCls).invoke(pb, m)
        val p = pbCls.getMethod("build").invoke(pb)
        val reg = AudioManager::class.java.getDeclaredMethod("registerAudioPolicyStatic", polCls)
        reg.isAccessible = true
        val r = reg.invoke(null, p) as Int
        if (r != 0) throw IllegalStateException("系統不允許（$r）")
        policy = p
        mix = m
    }

    @Synchronized
    private fun disarm() {
        val p = policy ?: return
        policy = null
        mix = null
        try {
            val m = AudioManager::class.java.getDeclaredMethod("unregisterAudioPolicyAsyncStatic", Class.forName("android.media.audiopolicy.AudioPolicy"))
            m.isAccessible = true
            m.invoke(null, p)
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    private fun start(pfd: ParcelFileDescriptor) {
        armTested()
        run?.finish()
        run = Capture(openSink(), pfd).also { it.start() }
    }

    private class Capture(private val rec: AudioRecord, pfd: ParcelFileDescriptor) : Thread("far") {
        private val out = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
        @Volatile private var on = true

        override fun run() {
            val s = ShortArray(IN_RATE / 50)
            val b = ByteArray(s.size)
            val down = FarDsp.Down3()
            try {
                while (on) {
                    val n = rec.read(s, 0, s.size)
                    if (n < 0) break
                    if (n == 0) { sleep(5); continue }
                    out.write(b, 0, down.process(s, n, b))
                }
            } catch (_: Exception) {
                // App 那邊關掉了
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                try { rec.release() } catch (_: Exception) {}
                try { out.close() } catch (_: Exception) {}
            }
        }

        fun finish() { on = false; try { rec.stop() } catch (_: Exception) {} }
    }
}
