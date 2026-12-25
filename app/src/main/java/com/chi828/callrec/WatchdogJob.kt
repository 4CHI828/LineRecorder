package com.chi828.callrec

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * 每 15 分鐘檢查一次錄音服務有沒有在執行；被小米關掉時跳通知提醒。
 * 同一個問題最多每 2 小時提醒一次。
 */
class WatchdogJob : JobService() {

    companion object {
        private const val JOB_ID = 828
        private const val REMIND_EVERY_MS = 2 * 60 * 60 * 1000L

        fun schedule(c: Context) {
            try {
                val js = c.getSystemService(JobScheduler::class.java)
                if (js.getPendingJob(JOB_ID) != null) return
                val job = JobInfo.Builder(JOB_ID, ComponentName(c, WatchdogJob::class.java))
                    .setPeriodic(15 * 60 * 1000L)
                    .setPersisted(true)
                    .build()
                js.schedule(job)
            } catch (e: Exception) {
                RecLog.d(c, "無法排程定時檢查：${e.message}")
            }
        }
    }

    private val h = Handler(Looper.getMainLooper())

    override fun onStartJob(params: JobParameters?): Boolean {
        // 程序剛被叫起來時，系統可能還沒重新連上無障礙服務，等幾秒再看
        h.postDelayed({
            check()
            jobFinished(params, false)
        }, 8000)
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    private fun check() {
        if (!Prefs.enabled(this)) return
        LineNotificationListener.ensure(this)
        // 開機 2 分鐘內先不提醒，讓會自動啟動的 Shizuku 有時間
        if (android.os.SystemClock.elapsedRealtime() > 120_000) FarVoice.remindAfterBoot(this)
        if (RecorderAccessibilityService.instance != null) {
            Notifier.hideAlert(this)
            return
        }
        val enabled = Access.enabled(this)
        val msg = if (enabled) "錄音服務被系統停掉了，點這裡打開 App，把無障礙服務關掉再開一次"
        else "無障礙服務被關掉了，點這裡打開 App 重新開啟"
        val now = System.currentTimeMillis()
        if (now - Prefs.lastAlert(this) < REMIND_EVERY_MS) return
        Prefs.setLastAlert(this, now)
        RecLog.i(this, "⚠ 定時檢查：錄音服務沒有在執行（${if (enabled) "無障礙已開但沒執行" else "無障礙已關閉"}）")
        Notifier.showAlert(this, msg)
    }
}
