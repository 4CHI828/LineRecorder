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
