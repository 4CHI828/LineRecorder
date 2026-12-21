package com.chi828.callrec

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 設定值 */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val SOURCES: List<Pair<Int, String>> = listOf(
        MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION（語音辨識）",
        MediaRecorder.AudioSource.MIC to "MIC（麥克風）",
        MediaRecorder.AudioSource.VOICE_COMMUNICATION to "VOICE_COMMUNICATION（通話）",
        MediaRecorder.AudioSource.CAMCORDER to "CAMCORDER（錄影）",
        MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED（原始音訊）",
    )

    val DELAYS: List<Int> = listOf(0, 500, 1000, 2000, 3000)

    fun sourceName(src: Int): String = SOURCES.firstOrNull { it.first == src }?.second ?: "音源 $src"

    fun enabled(c: Context) = sp(c).getBoolean("enabled", true)
    fun setEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("enabled", v).apply()

    fun source(c: Context) = sp(c).getInt("source", MediaRecorder.AudioSource.VOICE_RECOGNITION)
    fun setSource(c: Context, v: Int) = sp(c).edit().putInt("source", v).apply()

    fun startDelayMs(c: Context) = sp(c).getInt("delay", 1000)
    fun setStartDelayMs(c: Context, v: Int) = sp(c).edit().putInt("delay", v).apply()

    fun allVoip(c: Context) = sp(c).getBoolean("allVoip", false)
    fun setAllVoip(c: Context, v: Boolean) = sp(c).edit().putBoolean("allVoip", v).apply()

    fun overlay(c: Context) = sp(c).getBoolean("overlay", true)
    fun setOverlay(c: Context, v: Boolean) = sp(c).edit().putBoolean("overlay", v).apply()

    fun notify(c: Context) = sp(c).getBoolean("notify", true)
    fun setNotify(c: Context, v: Boolean) = sp(c).edit().putBoolean("notify", v).apply()

    fun autoFallback(c: Context) = sp(c).getBoolean("autoFallback", true)
    fun setAutoFallback(c: Context, v: Boolean) = sp(c).edit().putBoolean("autoFallback", v).apply()
}

/**
 * 運作紀錄（存在 App 內部，用來查「為什麼這通沒錄到」）
 * 每行格式：MM-dd HH:mm:ss 等級 訊息
 * 等級：D 細節、I 一般、S 成功、R 開始錄音、W 警告、E 錯誤
 */
object RecLog {
    data class Entry(val time: String, val level: Char, val msg: String)

    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.TAIWAN)
    private const val LEVELS = "DISRWE"

    private fun file(c: Context) = File(c.filesDir, "log.txt")

    private fun levelOf(m: String): Char = when {
        m.startsWith("❌") -> 'E'
        m.startsWith("⚠") -> 'W'
        m.startsWith("✅") -> 'S'
        m.startsWith("🔴") -> 'R'
        else -> 'I'
    }

    fun i(c: Context, msg: String) = write(c, levelOf(msg), msg)

    /** 細節（預設不顯示） */
    fun d(c: Context, msg: String) = write(c, 'D', msg)

    @Synchronized
    private fun write(c: Context, level: Char, msg: String) {
        Log.i("CallRec", "$level $msg")
        try {
            val f = file(c)
            if (f.length() > 300_000) f.writeText(f.readText().takeLast(150_000).substringAfter('\n'))
            f.appendText("${fmt.format(Date())} $level $msg\n")
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun read(c: Context): String = try {
        val f = file(c); if (f.exists()) f.readText() else ""
    } catch (_: Exception) {
        ""
    }

    fun entries(c: Context): List<Entry> =
        read(c).lineSequence().filter { it.isNotBlank() }.map { parse(it) }.toList()

    private fun parse(line: String): Entry {
        if (line.length > 16 && line[14] == ' ' && line[16] == ' ' && line[15] in LEVELS) {
            return Entry(line.substring(0, 14), line[15], line.substring(17))
        }
        if (line.length >= 14) {
            val m = line.substring(14).trim()
            return Entry(line.substring(0, 14), levelOf(m), m)
        }
        return Entry("", 'I', line)
    }

    /** 今天的警告與錯誤數量 */
    fun todayProblems(c: Context): Int {
        val today = SimpleDateFormat("MM-dd", Locale.TAIWAN).format(Date())
        return entries(c).count { it.time.startsWith(today) && (it.level == 'W' || it.level == 'E') }
    }

    @Synchronized
    fun clear(c: Context) {
        try { file(c).delete() } catch (_: Exception) {}
    }
}

/** 通話狀態（通知監聽和無障礙服務共用） */
object CallState {
    const val LINE_PKG = "jp.naver.line.android"

    /** 支援的通話軟體：套件名稱 → 顯示名稱（顯示名稱也是檔名開頭，不能有底線） */
    val APPS: Map<String, String> = linkedMapOf(
        LINE_PKG to "LINE",
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp",
        "com.facebook.orca" to "Messenger",
        "com.facebook.mlite" to "Messenger",
        "com.instagram.android" to "Instagram",
        "org.telegram.messenger" to "Telegram",
        "org.telegram.messenger.web" to "Telegram",
        "com.tencent.mm" to "WeChat",
        "com.discord" to "Discord",
        "com.skype.raider" to "Skype",
        "com.viber.voip" to "Viber",
        "com.kakao.talk" to "KakaoTalk",
        "org.thoughtcrime.securesms" to "Signal",
        "us.zoom.videomeetings" to "Zoom",
        "com.google.android.apps.tachyon" to "Meet",
        "com.microsoft.teams" to "Teams",
    )

    fun labelOf(pkg: String?): String = pkg?.let { APPS[it] } ?: "通話"

    /** 從顯示名稱找回套件名稱（給錄音清單抓 App 圖示用） */
    fun pkgOfLabel(label: String): String? = APPS.entries.firstOrNull { it.value == label }?.key

    @Volatile var callNotifPkg: String? = null      // 目前有通話通知的 App
    @Volatile var lastCallNotifPkg: String? = null
    @Volatile var callNotifTime = 0L
    @Volatile var fgApp: String? = null              // 最近在前景的通話軟體
    @Volatile var fgAppTime = 0L
    @Volatile var callerName: String? = null
    @Volatile var listener: (() -> Unit)? = null

    fun changed() { listener?.invoke() }

    fun noteCallNotif(pkg: String, n: Notification) {
        lastCallNotifPkg = pkg
        callNotifTime = System.currentTimeMillis()
        titleOf(n)?.let { callerName = it }
    }

    /** 判斷目前這通是哪個軟體打的；看不出來回傳 null */
    fun detectApp(): String? {
        val now = System.currentTimeMillis()
        callNotifPkg?.let { return it }
        if (now - callNotifTime < 15_000) lastCallNotifPkg?.let { return it }
        if (now - fgAppTime < 120_000) fgApp?.let { return it }
        return null
    }

    fun titleOf(n: Notification): String? =
        n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    fun isCallNotification(n: Notification): Boolean {
        if (n.category == Notification.CATEGORY_CALL) return true
        val tpl = n.extras?.getString(Notification.EXTRA_TEMPLATE) ?: ""
        if (tpl.contains("CallStyle")) return true
        val ongoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (ongoing) {
            val text = (titleOf(n) ?: "") + " " +
                (n.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: "")
            val keys = listOf("通話", "通话", "語音", "视讯", "視訊", "call", "Call")
            if (keys.any { text.contains(it) }) return true
        }
        return false
    }
}

/** 錄音檔存放：內部儲存空間/Recordings/LINE錄音/ */
object Storage {
    const val REL = "Recordings/LINE錄音/"

    data class Rec(val uri: Uri, val name: String, val dateSec: Long, val durationMs: Long, val size: Long)

    fun safe(s: String): String = s.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").take(80)

    private fun collection(): Uri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    fun create(c: Context, displayName: String): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, REL)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        return try {
            c.contentResolver.insert(collection(), v)
        } catch (e: Exception) {
            RecLog.i(c, "建立檔案失敗：${e.message}")
            null
        }
    }

    fun finish(c: Context, uri: Uri, newName: String? = null) {
        try {
            val v = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
                if (newName != null) put(MediaStore.Audio.Media.DISPLAY_NAME, newName)
            }
            c.contentResolver.update(uri, v, null, null)
        } catch (e: Exception) {
            RecLog.i(c, "完成檔案失敗：${e.message}")
        }
    }

    fun delete(c: Context, uri: Uri) {
        try { c.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
    }

    fun list(c: Context): List<Rec> {
        val out = mutableListOf<Rec>()
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
        )
        try {
            c.contentResolver.query(
                collection(), proj,
                "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?", arrayOf("Recordings/LINE錄音%"),
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    out += Rec(
                        uri = android.content.ContentUris.withAppendedId(collection(), id),
                        name = cur.getString(1) ?: "",
                        dateSec = cur.getLong(2),
                        durationMs = cur.getLong(3),
                        size = cur.getLong(4),
                    )
                }
            }
        } catch (e: Exception) {
            RecLog.i(c, "讀取錄音清單失敗：${e.message}")
        }
        return out
    }
}

/** 錄音中的通知 */
object Notifier {
    private const val CH = "rec"
    private const val ID = 1

    fun show(c: Context, who: String) {
        if (c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "錄音中提示", NotificationManager.IMPORTANCE_LOW))
            val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("正在錄音")
                .setContentText(who)
                .setOngoing(true)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
                .setUsesChronometer(true)
                .setContentIntent(pi)
                .build()
            nm.notify(ID, n)
        } catch (_: Exception) {
        }
    }

    fun hide(c: Context) {
        try { c.getSystemService(NotificationManager::class.java).cancel(ID) } catch (_: Exception) {}
    }
}

fun fmtDur(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
    else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}
