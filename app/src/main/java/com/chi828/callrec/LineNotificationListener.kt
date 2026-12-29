package com.chi828.callrec

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** 監聽 LINE 等通話軟體的通話通知：輔助判斷通話開始、是哪個軟體、對方名稱 */
class LineNotificationListener : NotificationListenerService() {

    /**
     * 系統常常會短暫中斷再連回來，這不算問題，只記在「全部」。
     * 先等系統自己連回來：馬上要求重連可能跟系統撞在一起，又斷一次。
     * 10 秒後還沒連上才要求，1 分鐘後再要求一次，5 分鐘後還是不行才警告。
     */
    companion object {
        @Volatile private var connected = false
        private val main = Handler(Looper.getMainLooper())

        private fun granted(c: Context) = try {
            c.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(ComponentName(c, LineNotificationListener::class.java))
        } catch (_: Exception) { false }

        /** 有權限卻沒連上時，請系統重新連線 */
        fun ensure(c: Context) {
            if (connected || !granted(c)) return
            try { requestRebind(ComponentName(c, LineNotificationListener::class.java)) } catch (_: Exception) {}
        }

        private fun lost(app: Context) {
            connected = false
            main.removeCallbacksAndMessages(null)
            RecLog.d(app, "通知監聽暫時中斷，等系統重新連線")
            main.postDelayed({ ensure(app) }, 10_000)
            main.postDelayed({
                ensure(app)
                // 斷線時不知道通話通知消失了沒：先當作沒有，連回來會重新讀，免得下一通套到舊名字
                if (!connected && !RecorderAccessibilityService.isRecording) CallState.callNotifPkg = null
            }, 60_000)
            main.postDelayed({
                if (!connected) RecLog.i(app, if (granted(app)) "⚠ 通知監聽超過 5 分鐘連不回來，對方名字可能抓不到。可以把「通知存取」關掉再打開"
                else "⚠ 「通知存取」被關掉了，對方名字可能抓不到")
            }, 300_000)
        }
    }

    private val h = Handler(Looper.getMainLooper())

    // 通話軟體會一直更新通話通知（舊的移除、新的貼上），消失超過 3 秒才算真的結束
    private val goneCheck = Runnable {
        val pkg = CallState.callNotifPkg
        if (findCall() == null && pkg != null) {
            CallState.callNotifPkg = null
            // 沒錄的通話（未接、名單不錄）也要清掉名字，不然會被套到下一通
            if (!RecorderAccessibilityService.isRecording) CallState.clearCaller()
            RecLog.d(this, "${CallState.labelOf(pkg)} 通話通知消失")
            CallState.changed()
        }
    }

    // 普通電話的通知消失 3 秒、又沒在錄（未接、拒接）：清掉名字，不然會被套到下一通
    private val phoneGone = Runnable {
        val all = try { activeNotifications } catch (_: Exception) { null } ?: return@Runnable
        val still = all.any { it.packageName in CallState.PHONE_PKGS && it.isOngoing && CallState.isCallNotification(it.notification) }
        if (!still && !RecorderAccessibilityService.isRecording) CallState.phoneCaller = null
    }

    override fun onListenerConnected() {
        connected = true
        main.removeCallbacksAndMessages(null)
        RecLog.d(this, "通知監聽已連線")
        scan()
    }

    override fun onListenerDisconnected() {
        h.removeCallbacks(goneCheck)
        h.removeCallbacks(phoneGone)
        lost(applicationContext)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (CallState.APPS.containsKey(pkg)) {
            // 一般訊息、又沒有通話時不用查：向系統要全部通知很花時間
            if (CallState.callNotifPkg != null || CallState.isCallNotification(sbn.notification)) scan()
        } else if (pkg in CallState.PHONE_PKGS) phoneNote(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (CallState.APPS.containsKey(pkg)) { if (CallState.callNotifPkg != null) scan() }
        else if (pkg in CallState.PHONE_PKGS) {
            h.removeCallbacks(phoneGone)
            h.postDelayed(phoneGone, 3000)
        }
    }

    /** 普通電話的通話通知：記下對方名字或號碼 */
    private fun phoneNote(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (!CallState.isCallNotification(n)) return
        val title = CallState.titleOf(n) ?: return
        if (!CallState.isPhoneName(title)) return          // 「來電」「通話中」不是名字
        val isNew = title != CallState.phoneCaller
        CallState.phoneCaller = title                      // 一樣也要重設，更新時間
        if (isNew) {
            RecLog.d(this, "偵測到電話通話通知（$title）")
            CallState.changed()
        }
    }

    private fun findCall(): StatusBarNotification? {
        val all = try { activeNotifications } catch (_: Exception) { null } ?: return null
        // 同時有好幾個時，選正在進行的、最新的那個
        return all.filter {
            CallState.APPS.containsKey(it.packageName) && CallState.isCallNotification(it.notification)
        }.maxWithOrNull(compareBy<StatusBarNotification> { it.isOngoing }.thenBy { it.postTime })
    }

    private fun scan() {
        val call = findCall()
        if (call != null) {
            h.removeCallbacks(goneCheck)
            CallState.noteCallNotif(call.packageName, call.notification)
            if (CallState.callNotifPkg != call.packageName) {
                CallState.callNotifPkg = call.packageName
                RecLog.d(this, "偵測到 ${CallState.labelOf(call.packageName)} 通話通知（${CallState.callerName ?: "未知"}）")
                CallState.changed()
            }
        } else if (CallState.callNotifPkg != null) {
            h.removeCallbacks(goneCheck)
            h.postDelayed(goneCheck, 3000)
        }
    }
}
