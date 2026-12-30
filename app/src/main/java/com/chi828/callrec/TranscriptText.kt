package com.chi828.callrec

/** 逐字稿的一行行文字：「[分:秒] 內容」。只用 Kotlin 標準功能，方便單獨測試 */
object TranscriptText {
    /** stamp = null：不是句子，例如最後的「（有 3 段聽不出內容）」或空行 */
    data class Line(val stamp: String?, val ms: Long, val text: String) {
        override fun toString() = if (stamp == null) text else "[$stamp] $text"
    }

    private val STAMPED = Regex("^\\[((?:(\\d+):)?(\\d{1,2}):(\\d{2}))] ?(.*)$")

    fun parse(t: String): List<Line> = t.lines().map { l ->
        val m = STAMPED.find(l) ?: return@map Line(null, -1, l)
        val (stamp, hh, mm, ss, text) = m.destructured
        Line(stamp, ((hh.toLongOrNull() ?: 0) * 3600 + mm.toLong() * 60 + ss.toLong()) * 1000, text)
    }

    fun format(lines: List<Line>): String = lines.joinToString("\n")

    /** 改掉第 i 句；內容不能有換行，不然會被當成另一行 */
    fun edit(lines: List<Line>, i: Int, text: String): List<Line> =
        lines.mapIndexed { k, l -> if (k == i) l.copy(text = text.replace(Regex("\\s*\\n\\s*"), " ").trim()) else l }

    /** 播到 pos 時是哪一句；還沒到第一句回傳 -1 */
    fun at(lines: List<Line>, pos: Long): Int = lines.indexOfLast { it.stamp != null && it.ms <= pos }

    // ───────────── 說話的人 ─────────────

    private const val ME = "我"
    const val OTHER = "對方"
    private val LABEL = Regex("^([^：:，。？！?!\\s][^：:，。？！?!]{0,39})[：:]")

    /**
     * 這份逐字稿裡代表「對方」的標示。改過名字的錄音，逐字稿裡可能還是舊名字：
     * 有標「我」時，另一個出現 3 次以上的開頭也算。
     */
    fun others(lines: List<Line>, person: String?): Set<String> {
        val out = linkedSetOf(OTHER)
        if (person != null) out += person
        val heads = lines.filter { it.stamp != null }.mapNotNull { LABEL.find(it.text)?.groupValues?.get(1) }
        if (ME in heads) heads.groupingBy { it }.eachCount().filter { it.key != ME && it.value >= 3 }.maxByOrNull { it.value }?.let { out += it.key }
        return out
    }

    private fun head(l: Line, others: Set<String>): String? =
        if (l.stamp == null) null else (others.sortedByDescending { it.length } + ME).firstOrNull { l.text.startsWith("$it：") || l.text.startsWith("$it:") }

    /** 這句標的是誰：Speakers.ME、OTHER、NONE（沒標） */
    fun who(l: Line, others: Set<String>): Char = when (head(l, others)) { null -> Speakers.NONE; ME -> Speakers.ME; else -> Speakers.OTHER }

    /** 去掉說話的人，只留內容 */
    fun words(l: Line, others: Set<String>): String = head(l, others)?.let { l.text.substring(it.length + 1).trimStart() } ?: l.text

    /** 把第 i 句標成 who；name 是對方要顯示的名字 */
    fun mark(lines: List<Line>, i: Int, who: Char, others: Set<String>, name: String): List<Line> = lines.mapIndexed { k, l ->
        if (k != i || l.stamp == null) l else l.copy(text = when (who) { Speakers.ME -> "$ME："; Speakers.OTHER -> "$name："; else -> "" } + words(l, others))
    }

    /** 整份的「我」和對方對調；沒標的不動 */
    fun swap(lines: List<Line>, others: Set<String>, name: String): List<Line> {
        var out = lines
        for (i in lines.indices) when (who(lines[i], others)) {
            Speakers.ME -> out = mark(out, i, Speakers.OTHER, others, name)
            Speakers.OTHER -> out = mark(out, i, Speakers.ME, others, name)
        }
        return out
    }

    // ───────────── 整理重點 ─────────────

    val AI_KINDS = listOf("重點和待辦", "只列待辦和約定", "完整通話紀錄")

    /** 給 AI 的說明加上逐字稿 */
    fun forAi(kind: Int, info: String, text: String): String {
        val want = when (kind) {
            1 -> "請只列出待辦事項和約定：誰要做什麼、時間、地點、金額。沒有提到的就不要列。"
            2 -> "請整理成一份通話紀錄，包含：談了哪些主題、雙方的說法、結論、待辦事項、還沒決定的事。"
            else -> "請先用 3～5 點整理重點，再列出待辦事項（誰要做什麼、什麼時候）。"
        }
        return "以下是一通電話的逐字稿。$want\n\n" +
            "請用繁體中文回答。逐字稿是手機自動辨識的，可能有錯字或漏字；看不懂的地方請標「不確定」，不要自己猜。" +
            "方括號裡是時間（分:秒），「我：」是我說的話。\n\n$info\n\n--- 逐字稿開始 ---\n$text\n--- 逐字稿結束 ---"
    }

    // ───────────── 搜尋 ─────────────

    /** 有這個字的是哪幾行 */
    fun find(lines: List<Line>, q: String): List<Int> =
        if (q.isBlank()) emptyList() else lines.indices.filter { lines[it].text.contains(q.trim(), ignoreCase = true) }

    /** 一行裡面每個符合的位置（開始、結束），用來標顏色 */
    fun ranges(text: String, q: String): List<IntRange> =
        if (q.isBlank()) emptyList() else Regex(Regex.escape(q.trim()), RegexOption.IGNORE_CASE).findAll(text).map { it.range }.toList()

    // ───────────── 常錯字 ─────────────

    private val ARROW = Regex("\\s*(?:=|＝|→|->)\\s*")

    /** 一行一組「錯的字=對的字」；看不懂的行放在 second。錯的字至少 2 個字，不然會改到不該改的 */
    fun parseFixes(t: String): Pair<List<Pair<String, String>>, List<String>> {
        val ok = LinkedHashMap<String, String>()
        val bad = ArrayList<String>()
        for (raw in t.lines()) {
            val l = raw.trim()
            if (l.isEmpty()) continue
            val p = l.split(ARROW, limit = 2)
            if (p.size == 2 && p[0].trim().length >= 2 && p[1].isNotBlank()) ok[p[0].trim()] = p[1].trim() else bad += l
        }
        return ok.toList() to bad
    }

    /** 更正整份逐字稿；時間不動。只換一次、長的優先，換好的字不會再被下一條改到 */
    fun fix(t: String, fixes: List<Pair<String, String>>): String {
        if (fixes.isEmpty()) return t
        val map = fixes.associate { it.first.lowercase() to it.second }
        val re = Regex(fixes.map { it.first }.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
        return format(parse(t).map { l -> if (l.stamp == null) l else l.copy(text = re.replace(l.text) { m -> map[m.value.lowercase()] ?: m.value }) })
    }
}
