package com.chi828.callrec

import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** 監聽 LINE 等通話軟體的通話通知：輔助判斷通話開始、是哪個軟體、對方名稱 */
class LineNotificationListener : NotificationListenerService() {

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

    override fun onListenerConnected() {
        RecLog.d(this, "通知監聽已連線")
        scan()
    }

    override fun onListenerDisconnected() {
        h.removeCallbacks(goneCheck)
        RecLog.i(this, "⚠ 通知監聽中斷，要求系統重新連線")
        try {
            requestRebind(ComponentName(this, LineNotificationListener::class.java))
        } catch (_: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (CallState.APPS.containsKey(pkg)) scan()
        else if (pkg in CallState.PHONE_PKGS) phoneNote(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (CallState.APPS.containsKey(pkg)) scan()
    }

    /** 普通電話的通話通知：記下對方名字或號碼 */
    private fun phoneNote(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (!CallState.isCallNotification(n)) return
        val title = CallState.titleOf(n) ?: return
        if (title != CallState.phoneCaller) {
            CallState.phoneCaller = title
            RecLog.d(this, "偵測到電話通話通知（$title）")
            CallState.changed()
        }
    }

    private fun findCall(): StatusBarNotification? {
        val all = try { activeNotifications } catch (_: Exception) { null } ?: return null
        return all.firstOrNull {
            CallState.APPS.containsKey(it.packageName) && CallState.isCallNotification(it.notification)
        }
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
