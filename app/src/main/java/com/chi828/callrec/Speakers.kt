package com.chi828.callrec

/**
 * 分辨是自己還是對方在講話（只用 Kotlin 標準功能，方便單獨測試）。
 * 只有用耳機、而且 Shizuku 有抓到對方聲音的時段才分得出來：麥克風＝自己，線路＝對方。
 * 結果是一個字串，每個字代表 0.1 秒：0 沒人或不知道、1 自己、2 對方。
 */
object Speakers {
    const val NONE = '0'
    const val ME = '1'
    const val OTHER = '2'

    private fun p95(v: List<Float>): Float = if (v.isEmpty()) 0f else v.sorted()[(v.size * 95 / 100).coerceAtMost(v.size - 1)]

    /**
     * mic、far：每 10 毫秒的音量；zone：每 10 毫秒是不是在用耳機；
     * lineHasMe：線路的聲音本來就有自己（普通電話常見）。
     */
    fun timeline(mic: FloatArray, far: FloatArray, zone: BooleanArray, lineHasMe: Boolean): String {
        val n = minOf(maxOf(mic.size, far.size), zone.size)
        fun m(i: Int) = if (i < mic.size) mic[i] else 0f
        fun f(i: Int) = if (i < far.size) far[i] else 0f
        val inZone = (0 until n).filter { zone[it] }
        val mRef = maxOf(p95(inZone.map { m(it) }), 0.02f)
        val fRef = maxOf(p95(inZone.map { f(it) }.filter { it > 0f }), 0.01f)
        val out = StringBuilder(n / 10 + 1)
        var i = 0
        while (i < n) {
            var a = 0f
            var b = 0f
            var c = 0
            for (k in i until minOf(i + 10, n)) if (zone[k]) { a = maxOf(a, m(k)); b = maxOf(b, f(k)); c++ }
            val me = a / mRef
            val other = b / fRef
            out.append(when {
                c < 5 -> NONE
                lineHasMe -> if (me > 0.2f) ME else if (other > 0.12f) OTHER else NONE
                me <= 0.12f && other <= 0.12f -> NONE
                me > other -> ME
                else -> OTHER
            })
            i += 10
        }
        return out.toString()
    }

    /** 這段時間主要是誰在講；看不出來回傳 null */
    fun who(t: String, fromMs: Long, toMs: Long): Char? {
        val a = (fromMs / 100).toInt().coerceIn(0, t.length)
        val b = ((toMs + 99) / 100).toInt().coerceIn(a, t.length)
        var me = 0
        var other = 0
        for (i in a until b) if (t[i] == ME) me++ else if (t[i] == OTHER) other++
        return if (me + other < 2) null else if (me >= other) ME else OTHER
    }

    /** 換人講話的地方也切開（換過去的人要講 0.4 秒以上才算） */
    fun split(parts: List<SpeechPrep.Part>, t: String): List<SpeechPrep.Part> = parts.flatMap { p ->
        val out = ArrayList<SpeechPrep.Part>()
        var from = p.from
        var cur = NONE
        var lastTalk = p.from / 10
        var i = p.from / 10
        val end = minOf(p.to / 10, t.length)
        while (i < end) {
            val c = t[i]
            if (c == NONE) { i++; continue }
            if (cur == NONE) cur = c
            else if (c != cur) {
                // 後面 0.6 秒內，新的人佔 4 格以上
                val win = t.substring(i, minOf(i + 6, end))
                if (win.count { it == c } >= 4) {
                    val cut = (lastTalk + 1 + i) * 10 / 2
                    if (cut - from >= 30 && p.to - cut >= 30) { out += SpeechPrep.Part(from, cut, true); from = cut }
                    cur = c
                } else { i++; continue }
            }
            lastTalk = i
            i++
        }
        out += SpeechPrep.Part(from, p.to, p.speech)
        out
    }

    /** 「開始格 1或0」的變化紀錄 → 每一格是不是在用耳機 */
    fun zone(lines: List<String>, n: Int): BooleanArray {
        val out = BooleanArray(n)
        var at = 0
        var on = false
        for (l in lines) {
            val p = l.trim().split(' ')
            val i = p.getOrNull(0)?.toIntOrNull() ?: continue
            for (k in at until minOf(i, n)) out[k] = on
            at = i.coerceIn(0, n)
            on = p.getOrNull(1) == "1"
        }
        for (k in at until n) out[k] = on
        return out
    }
}
