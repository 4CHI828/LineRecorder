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
}
