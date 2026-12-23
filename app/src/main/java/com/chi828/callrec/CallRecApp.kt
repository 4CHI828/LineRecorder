package com.chi828.callrec

import android.app.Application
import java.io.PrintWriter
import java.io.StringWriter

/** App 閃退時把錯誤寫進運作紀錄，分享紀錄就能找到原因 */
class CallRecApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // Shizuku 會把 App 也載入它的 shell 程序；那裡不是我們的 App，什麼都不要做
        if (android.os.Process.myUid() != applicationInfo.uid) return
        // 離線辨識的獨立程序：只做辨識，不能碰錄音暫存（不然會把正在錄的當成中斷的）
        if (getProcessName() != packageName) return
        FarVoice.init(this)
        // 上次錄到一半被關掉的錄音，趁現在救回來
        Thread {
            if (!BuildConfig.OFFLINE_ASR) Asr.cleanForLite(this)
            try { Vault.recover(this) } catch (e: Exception) { RecLog.i(this, "⚠ 救回錄音時出錯：${e.message}") }
        }.start()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val where = sw.toString().lines()
                    .map { it.trim() }
                    .filter { it.startsWith("at ") }
                    .take(8)
                    .joinToString(" ← ")
                RecLog.i(
                    this,
                    "❌ App 當機（v${BuildConfig.VERSION_NAME}，${thread.name}）：${e.javaClass.simpleName}: ${e.message ?: ""} | $where"
                )
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, e)
        }
    }
}
