package com.chi828.callrec

/** 分辨「對方名字」和通話畫面上的按鈕、狀態文字（只用 Kotlin 標準功能，方便單獨測試） */
object CallNames {
    /** 文字裡有這些字就不是人名 */
    private val PARTS = listOf(
        "通話", "通话", "語音", "语音", "视讯", "視訊", "視頻", "视频", "靜音", "静音", "擴音", "扩音", "免持", "喇叭", "結束", "掛斷", "挂断",
        "撥號", "撥打", "拨打", "正在", "連線", "連接", "连接", "響鈴", "振鈴", "加密", "鍵盤", "键盘", "新增", "加入", "相機", "相机",
        "鏡頭", "镜头", "分享", "訊息", "消息", "返回", "最小化", "藍牙", "藍芽", "蓝牙", "耳機", "耳机", "聽筒", "听筒", "邀請", "邀请",
        "未接", "來電", "来电", "拒絕", "拒绝", "接聽", "接听", "麥克風", "麦克风", "關閉", "关闭", "開啟", "开启", "切換", "切换",
        "等待", "無回應", "无响应", "網路狀態", "網路不穩", "網路連線", "訊號", "螢幕", "屏幕", "錄音", "录音", "子母畫面", "背景效果", "濾鏡",
        "calling", "ringing", "connecting", "call", "mute", "speaker", "video", "camera", "audio", "encrypted",
        "end-to-end", "message", "bluetooth", "decline", "answer", "invite", "facebook", "http", "microphone", "turn on", "turn off",
        "earpiece", "headset", "share screen",
        "點選", "點一下", "點擊", "輕觸", "滑動", "点击", "轻触", "忽略", "稍後", "提醒", "封鎖", "檢舉", "查看", "號碼", "号码", "sim 卡", "sim卡",
    )
    /** 整段剛好是這些字才不算人名（名字裡可能出現，不能用「包含」） */
    private val WHOLE = setOf(
        "逛逛", "更多", "設定", "设置", "聊天", "特效", "取消", "確定", "确定", "完成", "關", "开", "開", "保留", "暫停", "暂停", "選單", "菜单", "效果",
        "背景", "表情", "貼圖", "人員", "成員", "主畫面", "略過", "知道了", "more", "settings", "chat", "effects", "hold", "end", "mic",
        "cancel", "ok", "done", "back", "menu", "keypad", "people",
    )
    private val TIMER = Regex("^[0-9:：.\\s]+$")

    private val INVISIBLE = Regex("[\\u200B\\u200E\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF\\p{Cntrl}]")
    private val STACKED = Regex("[\\u0300-\\u036F\\u1AB0-\\u1AFF\\u1DC0-\\u1DFF\\u20D0-\\u20E2\\u20E4-\\u20FF\\uFE20-\\uFE2F]")

    /**
     * 把名字整理乾淨：有人在名字上疊很多裝飾符號，看起來 5 個字，實際長度超過 40，
     * 會被當成不是人名，也不適合當檔名。一般的重音字母（é、ế）會保留。
     */
    fun clean(s: String): String {
        val t = java.text.Normalizer.normalize(INVISIBLE.replace(s, ""), java.text.Normalizer.Form.NFC)
        if (!STACKED.containsMatchIn(t)) return t.trim()
        val bare = STACKED.replace(java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD), "")
        return java.text.Normalizer.normalize(bare, java.text.Normalizer.Form.NFC).trim()
    }

    fun isNameLike(s: String?, apps: Collection<String>): Boolean {
        val t = s?.trim() ?: return false
        if (t.isEmpty() || t.length > 40 || TIMER.matches(t)) return false
        if (apps.any { it.equals(t, ignoreCase = true) }) return false
        val low = t.lowercase()
        return low !in WHOLE && PARTS.none { low.contains(it) }
    }

    /** 比對名單用：只留文字和數字，表情符號、空格、大小寫不同也算同一個人；全是符號的名字就照原樣比 */
    private fun key(s: String): String {
        val t = clean(s).lowercase()
        val k = StringBuilder()
        t.codePoints().forEach { if (Character.isLetterOrDigit(it)) k.appendCodePoint(it) }
        return k.ifEmpty { t }.toString()
    }

    /** 名單裡有沒有這個人。partial = true 時名字裡包含名單上的字也算 */
    fun inList(list: List<String>, name: String, partial: Boolean): Boolean {
        val n = key(name)
        return list.any { val k = key(it); k.isNotEmpty() && (n == k || (partial && n.contains(k))) }
    }

    private val OVER = listOf("未接", "missed", "已取消", "已結束", "已结束", "通話結束", "通话结束", "call ended", "無人接聽", "无人接听", "沒有接聽")

    /** 「未接來電」「通話已結束」這種通知：不是正在進行的通話，留在通知欄會害下一通套錯名字 */
    fun isOverText(s: String): Boolean = s.lowercase().let { t -> OVER.any { t.contains(it) } }

    /** 電話通知的標題能不能當名字：像人名，或是電話號碼 */
    fun isPhoneName(s: String?, apps: Collection<String>): Boolean {
        val t = s?.trim() ?: return false
        if (':' !in t && '：' !in t && t.count { it.isDigit() } >= 3 && t.all { it.isDigit() || it in "+-() #*" }) return true
        return isNameLike(t, apps)
    }

    private val MIC_TEXT = Regex("(關閉|開啟|关闭|开启)(麥克風|麦克风)|^靜音$|^静音$|^取消靜音$|^mute$|^unmute$", RegexOption.IGNORE_CASE)
    private val MIC = listOf("麥克風", "麦克风", "靜音", "静音", "microphone", "mute")
    private val SPEAKER = listOf("擴音", "扩音", "喇叭", "免持", "speaker")
    private val END = listOf("結束", "结束", "掛斷", "挂断", "拒絕", "拒绝", "接聽", "接听", "end call", "hang up", "decline", "answer")

    /**
     * 目前畫面是不是通話畫面。用橫幅接聽時，後面可能還停在聊天列表或別人的聊天室，不能從那裡抓名字。
     * texts = 畫面上看得到的字，descs = 按鈕的說明文字。
     */
    fun isCallScreen(texts: List<String>, descs: List<String>): Boolean {
        if (texts.any { MIC_TEXT.containsMatchIn(it.trim()) }) return true
        val all = (texts + descs).filter { it.length <= 20 }.map { it.lowercase() }
        return listOf(MIC, SPEAKER, END).count { g -> all.any { t -> g.any { it in t } } } >= 2
    }

    /** 通話紀錄的一筆 */
    data class LogEntry(val who: String, val dateMs: Long, val durMs: Long, val outgoing: Boolean)

    /**
     * 從通話紀錄找出跟這段錄音對得上的那一筆。新的紀錄常常晚幾秒才寫入，
     * 直接拿最新一筆會拿到上一通的名字。撥出：紀錄時間＝開始撥號；來電：紀錄時間＝開始響鈴，通話長度跟錄音差不多。
     */
    fun match(list: List<LogEntry>, startMs: Long, recMs: Long): LogEntry? = list.filter {
        if (it.outgoing) kotlin.math.abs(it.dateMs - startMs) < 15_000 && it.durMs <= recMs + 8000
        else it.dateMs in startMs - 120_000..startMs + 8000 && kotlin.math.abs(it.durMs - recMs) < 12_000 && it.dateMs + it.durMs > startMs
    }.maxByOrNull { it.dateMs }

    /** 畫面上的一段文字：高度、上緣位置（都是佔螢幕高度的比例）、是不是在按鈕裡 */
    data class Seen(val text: String, val height: Float, val top: Float, val inButton: Boolean)

    /** 挑出最像對方名字的：不在按鈕裡、在畫面上方 65% 內、字最大的；一樣大就選比較上面的 */
    fun pick(all: List<Seen>, apps: Collection<String>): String? = all
        .filter { !it.inButton && it.top < 0.65f && isNameLike(it.text, apps) }
        .sortedWith(compareByDescending<Seen> { (it.height * 100).toInt() }.thenBy { it.top })
        .firstOrNull()?.text

    /** v1.3.8 以前會把按鈕文字存成名字的檔案，顯示時當作沒有名字 */
    private val OLD_MISTAKES = Regex("^(關閉|開啟|关闭|开启)(麥克風|麦克风|鏡頭|镜头|相機|相机)$|^逛逛$")
    fun isOldMistake(label: String) = OLD_MISTAKES.matches(label)
}
