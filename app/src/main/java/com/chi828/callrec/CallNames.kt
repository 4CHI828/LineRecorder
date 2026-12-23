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
    )
    /** 整段剛好是這些字才不算人名（名字裡可能出現，不能用「包含」） */
    private val WHOLE = setOf(
        "更多", "設定", "设置", "聊天", "特效", "取消", "確定", "确定", "完成", "關", "开", "開", "保留", "暫停", "暂停", "選單", "菜单", "效果",
        "背景", "表情", "貼圖", "人員", "成員", "主畫面", "略過", "知道了", "more", "settings", "chat", "effects", "hold", "end", "mic",
        "cancel", "ok", "done", "back", "menu", "keypad", "people",
    )
    private val TIMER = Regex("^[0-9:：.\\s]+$")

    fun isNameLike(s: String?, apps: Collection<String>): Boolean {
        val t = s?.trim() ?: return false
        if (t.isEmpty() || t.length > 40 || TIMER.matches(t)) return false
        if (apps.any { it.equals(t, ignoreCase = true) }) return false
        val low = t.lowercase()
        return low !in WHOLE && PARTS.none { low.contains(it) }
    }

    /** 畫面上的一段文字：高度、上緣位置（都是佔螢幕高度的比例）、是不是在按鈕裡 */
    data class Seen(val text: String, val height: Float, val top: Float, val inButton: Boolean)

    /** 挑出最像對方名字的：不在按鈕裡、在畫面上方 65% 內、字最大的；一樣大就選比較上面的 */
    fun pick(all: List<Seen>, apps: Collection<String>): String? = all
        .filter { !it.inButton && it.top < 0.65f && isNameLike(it.text, apps) }
        .sortedWith(compareByDescending<Seen> { (it.height * 100).toInt() }.thenBy { it.top })
        .firstOrNull()?.text

    /** v1.3.8 以前會把按鈕文字存成名字的檔案，顯示時當作沒有名字 */
    private val OLD_MISTAKES = Regex("^(關閉|開啟|关闭|开启)(麥克風|麦克风|鏡頭|镜头|相機|相机)$")
    fun isOldMistake(label: String) = OLD_MISTAKES.matches(label)
}
