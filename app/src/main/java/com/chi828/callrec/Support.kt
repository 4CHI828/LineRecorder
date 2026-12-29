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

    fun recordPhone(c: Context) = sp(c).getBoolean("recordPhone", false)
    fun setRecordPhone(c: Context, v: Boolean) = sp(c).edit().putBoolean("recordPhone", v).apply()

    fun allVoip(c: Context) = sp(c).getBoolean("allVoip", false)
    fun setAllVoip(c: Context, v: Boolean) = sp(c).edit().putBoolean("allVoip", v).apply()

    fun overlay(c: Context) = sp(c).getBoolean("overlay", true)
    fun setOverlay(c: Context, v: Boolean) = sp(c).edit().putBoolean("overlay", v).apply()

    fun notify(c: Context) = sp(c).getBoolean("notify", true)
    fun setNotify(c: Context, v: Boolean) = sp(c).edit().putBoolean("notify", v).apply()

    /** 認不出是哪個 App 的網路通話也先錄起來（避免 LINE 改版時漏錄） */
    fun recordUnknown(c: Context) = sp(c).getBoolean("recordUnknown", true)
    fun setRecordUnknown(c: Context, v: Boolean) = sp(c).edit().putBoolean("recordUnknown", v).apply()

    /** 正在下載的離線語音模型（DownloadManager 的編號），-1 = 沒有 */
    fun asrDownload(c: Context) = sp(c).getLong("asrDownload", -1L)
    fun asrDownloadModel(c: Context): String = sp(c).getString("asrDownloadModel", null) ?: "sense"
    fun setAsrDownload(c: Context, v: Long, model: String) =
        sp(c).edit().putLong("asrDownload", v).putString("asrDownloadModel", model).apply()

    /** 轉文字平常用哪個離線模型（Asr.Model 的 id） */
    fun asrModel(c: Context): String = sp(c).getString("asrModel", null) ?: "sense"
    fun setAsrModel(c: Context, v: String) = sp(c).edit().putString("asrModel", v).apply()

    /** 設定頁收起來的大項目，一行一個 */
    fun folded(c: Context): Set<String> = (sp(c).getString("folded", "") ?: "").lines().filter { it.isNotEmpty() }.toSet()
    fun setFolded(c: Context, v: Set<String>) = sp(c).edit().putString("folded", v.joinToString("\n")).apply()

    /** 用耳機通話時透過 Shizuku 錄對方聲音（實驗） */
    fun farVoice(c: Context) = sp(c).getBoolean("farVoice", false)
    fun setFarVoice(c: Context, v: Boolean) = sp(c).edit().putBoolean("farVoice", v).apply()

    fun autoFallback(c: Context) = sp(c).getBoolean("autoFallback", true)
    fun setAutoFallback(c: Context, v: Boolean) = sp(c).edit().putBoolean("autoFallback", v).apply()

    /** 藍芽耳機通話時的音源；-1 = 跟一般相同 */
    fun btSource(c: Context) = sp(c).getInt("btSource", -1)
    fun setBtSource(c: Context, v: Int) = sp(c).edit().putInt("btSource", v).apply()

    /** 錄音品質：取樣率、位元率、說明 */
    data class Quality(val sampleRate: Int, val bitRate: Int, val label: String)
    val QUALITIES: List<Quality> = listOf(
        Quality(44100, 96000, "高品質（約 43 MB／小時）"),
        Quality(22050, 48000, "標準（約 22 MB／小時）"),
        Quality(16000, 24000, "省空間（約 11 MB／小時）"),
    )
    fun quality(c: Context): Quality = QUALITIES.getOrElse(sp(c).getInt("quality", 0)) { QUALITIES[0] }
    fun qualityIndex(c: Context) = sp(c).getInt("quality", 0).coerceIn(0, QUALITIES.size - 1)
    fun setQualityIndex(c: Context, v: Int) = sp(c).edit().putInt("quality", v).apply()

    /** 自動清理：保留幾天，0 = 永久保留 */
    val KEEP_DAYS: List<Int> = listOf(0, 7, 30, 90, 180, 365)
    fun keepDays(c: Context) = sp(c).getInt("keepDays", 0)
    fun setKeepDays(c: Context, v: Int) = sp(c).edit().putInt("keepDays", v).apply()

    fun doneNotify(c: Context) = sp(c).getBoolean("doneNotify", true)
    fun setDoneNotify(c: Context, v: Boolean) = sp(c).edit().putBoolean("doneNotify", v).apply()

    /** 錄音對象：0 全部、1 只錄名單內、2 名單內不錄 */
    val CONTACT_MODES: List<String> = listOf("全部都錄", "只錄名單內的人", "名單內的人不錄")
    fun contactMode(c: Context) = sp(c).getInt("contactMode", 0)
    fun setContactMode(c: Context, v: Int) = sp(c).edit().putInt("contactMode", v).apply()

    /** 「只錄」和「不錄」各有一份名單 */
    private fun contactKey(mode: Int) = if (mode == 2) "contactsSkip" else "contactsOnly"

    /** v1.3.22 以前（和舊的備份檔）兩種共用一份，照當時的設定歸到其中一份 */
    @Synchronized
    fun splitContacts(c: Context) {
        val old = sp(c).getString("contacts", null) ?: return
        val e = sp(c).edit().remove("contacts")
        if (old.isNotBlank()) e.putString(contactKey(contactMode(c)), old)
        e.apply()
    }

    fun contactList(c: Context, mode: Int = contactMode(c)): List<String> {
        splitContacts(c)
        return (sp(c).getString(contactKey(mode), "") ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() }
    }
    fun setContactList(c: Context, mode: Int, list: List<String>) =
        sp(c).edit().putString(contactKey(mode), list.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")).apply()

    /** 依名單判斷要不要錄；還不知道名字時回傳 null */
    fun shouldRecord(c: Context, name: String?): Boolean? {
        val mode = contactMode(c)
        if (mode == 0) return true
        if (name.isNullOrBlank()) return null
        // 不錄：名字要一樣才算，免得漏錄名字相近的人。只錄：名字包含名單上的字也錄，寧可多錄
        return if (mode == 1) CallNames.inList(contactList(c, 1), name, true) else !CallNames.inList(contactList(c, 2), name, false)
    }

    /** 外觀：0 跟隨系統、1 淺色、2 深色 */
    val THEMES: List<String> = listOf("跟隨系統", "淺色", "深色")
    fun theme(c: Context) = sp(c).getInt("theme", 0).coerceIn(0, 2)
    fun setTheme(c: Context, v: Int) = sp(c).edit().putInt("theme", v).apply()

    /** 配色：名稱與主色；顏色是 null 的是「跟隨桌布」（Material You） */
    val PALETTE_COLORS: List<Pair<String, String?>> = listOf(
        "LINE 綠" to "#06C755",
        "跟隨桌布" to null,
        "海洋藍" to "#1E88E5",
        "天空青" to "#00A5BF",
        "薄荷綠" to "#1FA392",
        "森林綠" to "#2E7D32",
        "薰衣草紫" to "#7E57C2",
        "葡萄紫" to "#8E24AA",
        "櫻花粉" to "#E8537F",
        "珊瑚紅" to "#F0605A",
        "夕陽橘" to "#F57C00",
        "琥珀金" to "#C98A00",
        "酒紅" to "#AD1457",
        "石墨灰" to "#546E7A",
        // 亮色。存的是第幾個，新的只能加在最後面
        "亮黃" to "#FFD600",
        "檸檬綠" to "#C6E000",
        "螢光綠" to "#39E600",
        "青蘋果" to "#8BE04E",
        "亮青" to "#00E5D0",
        "冰藍" to "#40C4FF",
        "亮藍" to "#2979FF",
        "亮紫" to "#B388FF",
        "亮粉" to "#FF6FB5",
        "桃紅" to "#FF2D78",
        "蜜桃" to "#FF9E80",
        "亮橘" to "#FF9100",
    )
    /** 從第幾個開始是亮色 */
    const val PALETTE_BRIGHT = 14
    val PALETTES: List<String> get() = PALETTE_COLORS.map { it.first }
    fun palette(c: Context) = sp(c).getInt("palette", 0).coerceIn(0, PALETTE_COLORS.size - 1)
    fun setPalette(c: Context, v: Int) = sp(c).edit().putInt("palette", v).apply()

    /** 設定精靈是否完成過 */
    fun setupDone(c: Context) = sp(c).getBoolean("setupDone", false)
    fun setSetupDone(c: Context, v: Boolean) = sp(c).edit().putBoolean("setupDone", v).apply()

    /** 播放時跳過靜音 */
    fun skipSilence(c: Context) = sp(c).getBoolean("skipSilence", false)
    fun setSkipSilence(c: Context, v: Boolean) = sp(c).edit().putBoolean("skipSilence", v).apply()

    /** 標籤清單（可在設定裡編輯） */
    fun tagList(c: Context): List<String> {
        val raw = sp(c).getString("tagList", null) ?: return listOf("客戶", "家人", "朋友", "工作")
        return raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
    fun setTagList(c: Context, list: List<String>) =
        sp(c).edit().putString("tagList", list.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")).apply()

    /** 常錯字，一行一組「錯=對」（見 FixWords） */
    fun fixWords(c: Context): String = sp(c).getString("fixWords", "") ?: ""
    fun setFixWords(c: Context, v: String) = sp(c).edit().putString("fixWords", v).apply()

    /** 播放時小聲放大 */
    fun boost(c: Context) = sp(c).getBoolean("boost", false)
    fun setBoost(c: Context, v: Boolean) = sp(c).edit().putBoolean("boost", v).apply()

    /** 字體大小（A- / A+） */
    val FONT_SCALES: List<Float> = listOf(0.85f, 1.0f, 1.15f, 1.3f, 1.5f)
    fun fontIndex(c: Context) = sp(c).getInt("fontIdx", 1).coerceIn(0, FONT_SCALES.size - 1)
    fun setFontIndex(c: Context, v: Int) = sp(c).edit().putInt("fontIdx", v).apply()
    fun fontScale(c: Context) = FONT_SCALES[fontIndex(c)]

    /** 連續幾通網路通話認不出是哪個 App（偵測失效提醒用） */
    fun unknownStreak(c: Context) = sp(c).getInt("unknownStreak", 0)
    fun setUnknownStreak(c: Context, v: Int) = sp(c).edit().putInt("unknownStreak", v).apply()

    /** 上次跳「服務沒執行」提醒的時間（避免一直跳） */
    fun lastAlert(c: Context) = sp(c).getLong("lastAlert", 0L)
    /** 上次提醒啟動 Shizuku 是第幾次開機 */
    fun remindedBoot(c: Context) = sp(c).getInt("remindedBoot", -1)
    fun setRemindedBoot(c: Context, v: Int) = sp(c).edit().putInt("remindedBoot", v).apply()
    fun setLastAlert(c: Context, v: Long) = sp(c).edit().putLong("lastAlert", v).apply()
}

/** 普通電話：通話結束後從通話紀錄找出對方的聯絡人名稱或號碼 */
object PhoneInfo {
    fun canRead(c: Context) =
        c.checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    /** 找出跟這段錄音對得上的通話：聯絡人名稱，沒有就回傳號碼；找不到回傳 null。要在背景執行緒呼叫 */
    fun lookup(c: Context, callStartMs: Long, recMs: Long): String? {
        if (!canRead(c)) return null
        try {
            val proj = arrayOf(
                android.provider.CallLog.Calls.NUMBER,
                android.provider.CallLog.Calls.CACHED_NAME,
                android.provider.CallLog.Calls.DATE,
                android.provider.CallLog.Calls.DURATION,
                android.provider.CallLog.Calls.TYPE,
            )
            val list = ArrayList<CallNames.LogEntry>()
            c.contentResolver.query(
                android.provider.CallLog.Calls.CONTENT_URI, proj,
                "${android.provider.CallLog.Calls.DATE} >= ?", arrayOf((callStartMs - 5 * 60_000L).toString()),
                "${android.provider.CallLog.Calls.DATE} DESC"
            )?.use { cur ->
                while (cur.moveToNext() && list.size < 10) {
                    val number = cur.getString(0)?.trim().orEmpty()
                    val cached = cur.getString(1)?.trim().orEmpty()
                    list += CallNames.LogEntry(
                        "$cached\n$number", cur.getLong(2), cur.getLong(3) * 1000, cur.getInt(4) == android.provider.CallLog.Calls.OUTGOING_TYPE
                    )
                }
            }
            val hit = CallNames.match(list, callStartMs, recMs) ?: return null
            val (cached, number) = hit.who.split('\n', limit = 2)
            // 通訊錄現在的名字優先（紀錄裡的可能是舊的）
            val name = if (number.isNotEmpty()) contactName(c, number) else null
            return name ?: cached.ifEmpty { number.ifEmpty { null } }
        } catch (e: Exception) {
            RecLog.d(c, "讀取通話紀錄失敗：${e.message}")
        }
        return null
    }

    private fun contactName(c: Context, number: String): String? {
        if (c.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            val uri = Uri.withAppendedPath(
                android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)
            )
            c.contentResolver.query(uri, arrayOf(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { cur -> if (cur.moveToFirst()) cur.getString(0)?.trim()?.takeIf { it.isNotEmpty() } else null }
        } catch (_: Exception) {
            null
        }
    }
}

/** 錄音的星號與備註（以 MediaStore 的 id 為 key，改檔名也不會掉） */
object Meta {
    private fun sp(c: Context) = c.getSharedPreferences("meta", Context.MODE_PRIVATE)

    fun starred(c: Context, id: Long) = sp(c).getBoolean("s$id", false)
    fun setStar(c: Context, id: Long, v: Boolean) {
        if (v) sp(c).edit().putBoolean("s$id", true).apply() else sp(c).edit().remove("s$id").apply()
    }

    fun note(c: Context, id: Long): String? = sp(c).getString("n$id", null)?.takeIf { it.isNotBlank() }
    fun setNote(c: Context, id: Long, text: String) {
        if (text.isBlank()) sp(c).edit().remove("n$id").apply() else sp(c).edit().putString("n$id", text.trim()).apply()
    }

    /** 書籤：錄音中的時間點（毫秒），由小到大 */
    fun marks(c: Context, id: Long): List<Long> =
        (sp(c).getString("m$id", "") ?: "").split(',').mapNotNull { it.trim().toLongOrNull() }.sorted()
    fun setMarks(c: Context, id: Long, list: List<Long>) {
        val v = list.distinct().sorted().joinToString(",")
        if (v.isEmpty()) sp(c).edit().remove("m$id").apply() else sp(c).edit().putString("m$id", v).apply()
    }
    fun addMark(c: Context, id: Long, ms: Long) = setMarks(c, id, marks(c, id) + ms)
    fun removeMark(c: Context, id: Long, ms: Long) = setMarks(c, id, marks(c, id).filter { it != ms })

    /** 標籤（一通可以有多個） */
    fun tags(c: Context, id: Long): List<String> =
        (sp(c).getString("t$id", "") ?: "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    fun setTags(c: Context, id: Long, list: List<String>) {
        val v = list.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")
        if (v.isEmpty()) sp(c).edit().remove("t$id").apply() else sp(c).edit().putString("t$id", v).apply()
    }

    /** 刪錄音時一起清掉它的資料 */
    fun clear(c: Context, id: Long) {
        sp(c).edit().remove("s$id").remove("n$id").remove("m$id").remove("t$id").apply()
    }
}

/** 必要設定的檢查（首頁、設定精靈共用） */
object Checks {
    private fun granted(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun mic(c: Context) = granted(c, android.Manifest.permission.RECORD_AUDIO)
    fun notifPerm(c: Context) = granted(c, android.Manifest.permission.POST_NOTIFICATIONS)
    fun media(c: Context) = granted(c, android.Manifest.permission.READ_MEDIA_AUDIO)
    fun callLog(c: Context) = granted(c, android.Manifest.permission.READ_CALL_LOG)
    fun permissions(c: Context) = mic(c) && notifPerm(c) && (!Prefs.recordPhone(c) || callLog(c))

    fun accessibilityOn(c: Context) = Access.enabled(c)
    fun accessibilityRunning() = RecorderAccessibilityService.instance != null
    fun accessibility(c: Context) = accessibilityOn(c) && accessibilityRunning()

    fun notifListener(c: Context): Boolean = try {
        c.getSystemService(android.app.NotificationManager::class.java)
            .isNotificationListenerAccessGranted(android.content.ComponentName(c, LineNotificationListener::class.java))
    } catch (_: Exception) {
        false
    }

    fun battery(c: Context) =
        c.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)

    /** 能自動偵測的必要項目：(名稱, 是否完成) */
    fun list(c: Context): List<Pair<String, Boolean>> = listOf(
        "權限" to permissions(c),
        "無障礙服務" to accessibility(c),
        "通知存取" to notifListener(c),
        "電池不最佳化" to battery(c),
    )

    fun missing(c: Context) = list(c).count { !it.second }
}

/** 無障礙服務有沒有在系統設定裡打開 */
object Access {
    fun enabled(c: Context): Boolean {
        val s = android.provider.Settings.Secure.getString(
            c.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return s.split(':').any {
            val cn = android.content.ComponentName.unflattenFromString(it)
            cn != null && cn.packageName == c.packageName && cn.className == RecorderAccessibilityService::class.java.name
        }
    }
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
            f.appendText("${fmt.format(Date())} $level ${msg.replace('\n', ' ').replace('\r', ' ')}\n")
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
            val m = line.substring(17)
            // v1.3.17 以前把短暫中斷也記成問題，改當成細節
            return Entry(line.substring(0, 14), if (m.startsWith("⚠ 通知監聽中斷")) 'D' else line[15], m)
        }
        if (line.length >= 14) {
            val m = line.substring(14).trim()
            return Entry(line.substring(0, 14), levelOf(m), m)
        }
        return Entry("", 'I', line)
    }

    private var problemsKey = ""
    private var problems = 0

    /** 今天的警告與錯誤數量；紀錄沒變就用上次算好的 */
    @Synchronized
    fun todayProblems(c: Context): Int {
        val today = SimpleDateFormat("MM-dd", Locale.TAIWAN).format(Date())
        val f = file(c)
        val key = "$today|${f.length()}|${f.lastModified()}"
        if (key != problemsKey) {
            problems = read(c).lineSequence().filter { it.startsWith(today) }.map { parse(it) }.count { it.level == 'W' || it.level == 'E' }
            problemsKey = key
        }
        return problems
    }

    @Synchronized
    fun clear(c: Context) {
        try { file(c).delete() } catch (_: Exception) {}
    }
}

/** 通話狀態（通知監聽和無障礙服務共用） */
object CallState {
    const val LINE_PKG = "jp.naver.line.android"

    /** 普通電話（不是真的套件名稱，只當作分類用） */
    const val PHONE = "phone"

    /** 系統電話 App：用它們的通話通知抓對方名字或號碼 */
    val PHONE_PKGS: Set<String> = setOf(
        "com.android.incallui",
        "com.android.contacts",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.android.server.telecom",
        "com.android.phone",
        "com.samsung.android.incallui",
    )

    /** 支援的通話軟體：套件名稱 → 顯示名稱（顯示名稱也是檔名開頭，不能有底線） */
    val APPS: Map<String, String> = linkedMapOf(
        LINE_PKG to "LINE",
        PHONE to "電話",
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

    /** 同一個名稱的所有套件（例如 Messenger 和 Messenger Lite） */
    fun pkgsOfLabel(label: String): List<String> = APPS.entries.filter { it.value == label }.map { it.key }

    @Volatile var callNotifPkg: String? = null      // 目前有通話通知的 App
    @Volatile var lastCallNotifPkg: String? = null
    @Volatile var callNotifTime = 0L
    @Volatile var fgApp: String? = null              // 最近在前景的通話軟體
    @Volatile var fgAppTime = 0L
    @Volatile var callerName: String? = null
    @Volatile var callerNameAt = 0L
    @Volatile var phoneCaller: String? = null           // 普通電話的對方名字／號碼
        set(v) { field = v; phoneCallerAt = System.currentTimeMillis() }
    @Volatile private var phoneCallerAt = 0L

    /** 沒有在通話時呼叫：超過 1 分鐘的電話名字是上一通（未接）留下的。通知監聽斷線時收不到「通知消失」，要靠這裡清 */
    fun dropOldPhone() {
        if (phoneCaller != null && System.currentTimeMillis() - phoneCallerAt > 60_000) phoneCaller = null
    }
    @Volatile var screenCaller: String? = null          // 從通話畫面讀到的對方名字
    @Volatile var screenCallerPkg: String? = null
    @Volatile var lastNotifDebug: String? = null        // 最近一則通話通知的內容（抓不到名字時寫進紀錄）
    @Volatile var listener: (() -> Unit)? = null

    fun changed() { listener?.invoke() }

    /** 這個通話軟體目前抓到的對方名字 */
    fun callerFor(app: String?): String? = when {
        app == null -> null
        app == PHONE -> phoneCaller
        else -> callerName ?: screenCaller?.takeIf { screenCallerPkg == app }
    }

    /** 新的一通網路通話開始：丟掉上一通（或聽語音訊息時）留下的名字，這一通的通知剛給的才留著 */
    fun newCall() {
        screenCaller = null
        screenCallerPkg = null
        if (callNotifPkg == null && System.currentTimeMillis() - callerNameAt > 90_000) callerName = null
    }

    fun clearCaller() {
        callerName = null
        screenCaller = null
        screenCallerPkg = null
        lastNotifDebug = null
    }

    /** 看起來像對方名字嗎 */
    fun isNameLike(s: String?): Boolean = CallNames.isNameLike(s, APPS.values)

    /** 電話通知的標題能不能當名字（「來電」「通話中」這種不行） */
    fun isPhoneName(s: String?): Boolean = CallNames.isPhoneName(s, APPS.values)

    /** 從通話通知找對方名字：通話人資料 → 標題 → 內文（都要像人名才用） */
    fun callerFromNotification(n: Notification): String? {
        val ex = n.extras ?: return null
        val person = try {
            @Suppress("DEPRECATION")
            ex.getParcelable<android.app.Person>(Notification.EXTRA_CALL_PERSON)?.name?.toString()?.let { CallNames.clean(it) }
        } catch (_: Exception) {
            null
        }
        if (isNameLike(person)) return person
        val title = titleOf(n)
        if (isNameLike(title)) return title
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.let { CallNames.clean(it) }
        if (text != null && text.length <= 30 && isNameLike(text)) return text
        return null
    }

    fun noteCallNotif(pkg: String, n: Notification) {
        lastCallNotifPkg = pkg
        callNotifTime = System.currentTimeMillis()
        val text = n.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        lastNotifDebug = "${labelOf(pkg)}「${titleOf(n) ?: ""}｜${text.take(40)}」"
        callerFromNotification(n)?.let { callerName = it; callerNameAt = callNotifTime }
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
        n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.let { CallNames.clean(it) }?.takeIf { it.isNotEmpty() }

    fun isCallNotification(n: Notification): Boolean {
        if (n.category == Notification.CATEGORY_MISSED_CALL) return false
        // 標題可能就是對方名字，只看內文；標題本身寫「未接來電」時也算
        val body = n.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (CallNames.isOverText(body) || CallNames.isOverText(titleOf(n).orEmpty())) return false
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

/** 錄音檔存放：內部儲存空間/Recordings/通話錄音/（舊版錄在 Recordings/LINE錄音/，清單會一起顯示） */
object Storage {
    const val REL = "Recordings/通話錄音/"
    private const val OLD_REL = "Recordings/LINE錄音/"

    data class Rec(val id: Long, val uri: Uri, val name: String, val dateSec: Long, val durationMs: Long, val size: Long, val expiresSec: Long = 0)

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

    /** 存文字檔到 Documents/通話錄音（系統不准把文字檔放進 Recordings）；同名時系統會自動加 (1)。失敗回傳 null */
    fun saveText(c: Context, displayName: String, text: String): Uri? {
        var uri: Uri? = null
        return try {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/通話錄音/")
            }
            uri = c.contentResolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v) ?: error("系統沒有建立檔案")
            (c.contentResolver.openOutputStream(uri) ?: error("打不開檔案")).use { it.write(text.toByteArray()) }
            uri
        } catch (e: Exception) {
            RecLog.i(c, "⚠ 逐字稿存檔失敗：${e.message}")
            uri?.let { delete(c, it) }
            null
        }
    }

    /** 實際存成的檔名 */
    fun nameOf(c: Context, uri: Uri): String? = try {
        c.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    /** 讓檔案正式出現在錄音資料夾；改名失敗時用原本的檔名再試一次 */
    fun finish(c: Context, uri: Uri, newName: String? = null): Boolean {
        for (name in listOf(newName, null)) {
            try {
                val v = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                    if (name != null) put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                }
                if (c.contentResolver.update(uri, v, null, null) > 0) return true
            } catch (e: Exception) {
                RecLog.i(c, "⚠ 完成檔案失敗：${e.message}")
            }
        }
        return false
    }

    fun delete(c: Context, uri: Uri) {
        try { c.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
    }

    /** 改檔名（自己錄的檔案才改得動，別的會丟 SecurityException） */
    fun rename(c: Context, uri: Uri, newName: String) {
        val v = ContentValues().apply { put(MediaStore.Audio.Media.DISPLAY_NAME, newName) }
        c.contentResolver.update(uri, v, null, null)
    }

    /** 刪除超過保留天數、沒加星號的錄音；回傳刪掉幾個（要在背景執行緒呼叫） */
    fun cleanup(c: Context): Int {
        Trash.prune(c)
        val days = Prefs.keepDays(c)
        if (days <= 0) return 0
        val cutoff = System.currentTimeMillis() / 1000 - days * 86400L
        var n = 0
        for (r in list(c)) {
            if (r.dateSec >= cutoff || Meta.starred(c, r.id)) continue
            try {
                if (c.contentResolver.delete(r.uri, null, null) > 0) { n++; Meta.clear(c, r.id); Transcriber.clear(c, r.id) }
            } catch (_: Exception) {
            }
        }
        if (n > 0) RecLog.i(c, "自動清理：刪掉 $n 個超過 $days 天的錄音（加星號的保留）")
        return n
    }

    private val durations = java.util.concurrent.ConcurrentHashMap<Long, Pair<Long, Long>>()   // 編號 → (檔案大小, 長度)

    /** 補上還沒有長度資料的錄音長度（要在背景執行緒呼叫） */
    fun withDurations(c: Context, list: List<Rec>): List<Rec> = list.map { rec ->
        val known = durations[rec.id]?.takeIf { it.first == rec.size }?.second
        if (rec.durationMs > 0) rec else if (known != null) rec.copy(durationMs = known) else {
            val mmr = android.media.MediaMetadataRetriever()
            val d = try {
                mmr.setDataSource(c, rec.uri)
                mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } catch (_: Exception) {
                0L
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
            if (d > 0) durations[rec.id] = rec.size to d
            rec.copy(durationMs = d)
        }
    }

    enum class Place { GONE, TRASHED, LIVE }

    /** 這個錄音在哪裡：已經刪掉、在回收桶、還在清單；查不出來回傳 null */
    fun placeOf(c: Context, id: Long): Place? = try {
        val b = android.os.Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
        c.contentResolver.query(android.content.ContentUris.withAppendedId(collection(), id), arrayOf(MediaStore.MediaColumns.IS_TRASHED), b, null)
            ?.use { if (!it.moveToFirst()) Place.GONE else if (it.getInt(0) == 1) Place.TRASHED else Place.LIVE }
    } catch (_: Exception) {
        null
    }

    /** 錄音清單；trashed = true 時只列回收桶裡的 */
    fun list(c: Context, trashed: Boolean = false): List<Rec> {
        val out = mutableListOf<Rec>()
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_EXPIRES,
        )
        try {
            c.contentResolver.query(
                collection(), proj,
                android.os.Bundle().apply {
                    putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?")
                    putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(REL.trimEnd('/') + "%", OLD_REL.trimEnd('/') + "%"))
                    putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.Audio.Media.DATE_ADDED} DESC")
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
                }, null
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    out += Rec(
                        id = id,
                        uri = android.content.ContentUris.withAppendedId(collection(), id),
                        name = (cur.getString(1) ?: "").replace(Regex("^\\.trashed-\\d+-"), ""),
                        dateSec = cur.getLong(2),
                        durationMs = cur.getLong(3),
                        size = cur.getLong(4),
                        expiresSec = cur.getLong(5),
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

    fun show(c: Context, who: String, startMs: Long = System.currentTimeMillis(), marks: Int = 0) {
        if (c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "錄音中提示", NotificationManager.IMPORTANCE_LOW))
            val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("正在錄音")
                .setContentText(if (marks > 0) "$who · 已標記 $marks 個重點" else who)
                .setOngoing(true)
                .setShowWhen(true)
                .setWhen(startMs)
                .setUsesChronometer(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .addAction(
                    Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_star_outline), "標記重點",
                        ActionReceiver.pi(c, ActionReceiver.MARK)
                    ).build()
                )
                .addAction(
                    Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_close), "這通不要錄",
                        ActionReceiver.pi(c, ActionReceiver.CANCEL)
                    ).build()
                )
                .build()
            nm.notify(ID, n)
        } catch (_: Exception) {
        }
    }

    fun hide(c: Context) {
        try { c.getSystemService(NotificationManager::class.java).cancel(ID) } catch (_: Exception) {}
    }

    private fun canPost(c: Context) =
        c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** 錄完的通知，點了直接播放 */
    fun showDone(c: Context, text: String, uri: Uri, title: String = "已錄好", unnamed: Boolean = false) {
        if (!canPost(c)) return
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("done", "錄音完成", NotificationManager.IMPORTANCE_LOW))
            val i = Intent(c, RecordingsActivity::class.java)
                .putExtra(RecordingsActivity.EXTRA_PLAY, uri.toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pi = PendingIntent.getActivity(c, uri.hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val nid = 2000 + (System.currentTimeMillis() % 100000).toInt()
            val n = Notification.Builder(c, "done")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(if (unnamed) "$title，沒有對方名字" else title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .apply {
                    if (unnamed) {
                        val ni = Intent(c, RecordingsActivity::class.java)
                            .putExtra(RecordingsActivity.EXTRA_NAME, uri.toString()).putExtra(RecordingsActivity.EXTRA_NID, nid)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        addAction(
                            Notification.Action.Builder(
                                android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_edit), "補名字",
                                PendingIntent.getActivity(c, "name$uri".hashCode(), ni, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                            ).build()
                        )
                    }
                }
                .addAction(
                    Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_star), "加星號",
                        ActionReceiver.pi(c, ActionReceiver.STAR, uri, nid)
                    ).build()
                )
                .addAction(
                    Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_delete), "刪除",
                        ActionReceiver.pi(c, ActionReceiver.DELETE, uri, nid)
                    ).build()
                )
                .build()
            nm.notify(nid, n)
        } catch (_: Exception) {
        }
    }

    /** 錄音服務沒在執行的提醒 */
    fun showAlert(c: Context, text: String, title: String = "⚠️ 通話錄音沒有在待命") {
        if (!canPost(c)) return
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("alert", "服務提醒", NotificationManager.IMPORTANCE_HIGH))
            val pi = PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(c, "alert")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(3, n)
        } catch (_: Exception) {
        }
    }

    /** 重開機後 Shizuku 還沒啟動；點了直接打開 Shizuku */
    fun showShizuku(c: Context) {
        if (!canPost(c)) return
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("alert", "服務提醒", NotificationManager.IMPORTANCE_HIGH))
            val open = c.packageManager.getLaunchIntentForPackage(FarVoice.SHIZUKU_PKG) ?: Intent(c, MainActivity::class.java)
            val text = "用耳機通話會錄不到對方。點這裡打開 Shizuku，按「啟動」"
            nm.notify(4, Notification.Builder(c, "alert")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("⚠️ Shizuku 還沒啟動")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, 4, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build())
        } catch (_: Exception) {
        }
    }

    fun hideShizuku(c: Context) {
        try { c.getSystemService(NotificationManager::class.java).cancel(4) } catch (_: Exception) {}
    }

    fun hideAlert(c: Context) {
        try { c.getSystemService(NotificationManager::class.java).cancel(3) } catch (_: Exception) {}
    }
}

fun fmtDur(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
    else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}
