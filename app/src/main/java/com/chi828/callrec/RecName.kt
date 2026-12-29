package com.chi828.callrec

/**
 * 解析錄音檔名：App_名字_yyyy-MM-dd_HH-mm-ss.m4a（只用 Kotlin 標準功能，方便單獨測試）。
 * 同名檔案系統會在後面加「 (1)」，也要認得。
 */
object RecName {
    private val STAMP = Regex("\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}")
    const val MANUAL = "手動錄音"

    private fun base(file: String) = file.removeSuffix(".m4a")

    fun stamp(file: String): String? = STAMP.findAll(base(file)).lastOrNull()?.value

    fun prefix(file: String): String = base(file).substringBefore('_', "")

    /** 檔名裡的名字部分（可能含「（片段 …）」「（放大）」）；沒有回傳空字串 */
    fun label(file: String): String {
        val b = base(file)
        val from = b.indexOf('_') + 1
        if (from == 0) return ""
        val at = STAMP.findAll(b).lastOrNull()?.range?.first ?: return ""
        val l = if (at <= from) "" else b.substring(from, at).trimEnd('_')
        return if (CallNames.isOldMistake(l)) "" else l
    }

    /** 錄過的人，次數多的在前面；同一個通話軟體（檔名開頭）的人優先 */
    fun frequent(files: List<String>, app: String): List<String> = files
        .mapNotNull { f -> person(f)?.let { it to (prefix(f) == app) } }
        .groupBy { it.first }.entries
        .sortedWith(compareByDescending<Map.Entry<String, List<Pair<String, Boolean>>>> { e -> e.value.any { it.second } }.thenByDescending { it.value.size })
        .map { it.key }

    /** 換名字後的名字部分：片段、放大的標示要留著，不然會被當成完整的一通。太長時縮短名字，檔名才不會切掉時間 */
    fun relabel(file: String, newName: String): String {
        val old = label(file)
        val at = listOf(old.indexOf("（片段"), old.indexOf("（放大）")).filter { it >= 0 }.minOrNull() ?: old.length
        val head = old.substring(0, at)
        // 沒有名字的片段：標示本來就在名字的位置
        val mark = (if (head == "放大" || head.startsWith("片段 ")) "（$head）" else "") + old.substring(at)
        val name = newName.substringBefore("（片段").substringBefore("（放大）").trim()
        if (name.isEmpty()) return old
        return name.take(minOf(40, 80 - prefix(file).length - 2 - 19 - mark.length).coerceAtLeast(1)) + mark
    }

    /** 真正的對方名字，去掉片段、放大的標示；沒有名字回傳 null */
    fun person(file: String): String? {
        val n = label(file).substringBefore("（片段").substringBefore("（放大）").trim()
        return n.takeIf { it.isNotEmpty() && it != "放大" && !it.startsWith("片段 ") && it != MANUAL && !it.endsWith(" 通話") }
    }
}
