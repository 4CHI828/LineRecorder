package com.chi828.callrec

import kotlin.math.pow

/** 顏色的明暗計算（不用 Android 的東西，方便單獨測試）。亮色配色靠這個決定字要用白色還是深色 */
object Tone {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val INK = 0xFF1B1D1B.toInt()

    /** 白字對比低於這個就看不清楚。原本的 14 種配色都在這以上，外觀不變 */
    private const val MIN_WHITE = 2.2
    private const val MIN_TEXT = 3.0

    private fun ch(c: Int, shift: Int): Double {
        val v = ((c shr shift) and 0xff) / 255.0
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun light(c: Int) = 0.2126 * ch(c, 16) + 0.7152 * ch(c, 8) + 0.0722 * ch(c, 0)

    fun contrast(a: Int, b: Int): Double {
        val x = light(a); val y = light(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    fun isBright(c: Int) = contrast(c, WHITE) < MIN_WHITE

    /** 放在這個底色上的字和圖示用什麼顏色 */
    fun on(bg: Int) = if (isBright(bg)) INK else WHITE

    fun shade(c: Int, f: Float): Int {
        fun s(shift: Int) = ((((c shr shift) and 0xff) * f).toInt().coerceIn(0, 255)) shl shift
        return 0xFF000000.toInt() or s(16) or s(8) or s(0)
    }

    /** 白色背景上寫字用的顏色：太亮就慢慢加深，直到看得清楚 */
    fun onLight(c: Int): Int {
        if (!isBright(c)) return c
        var f = 1f
        while (f > 0.3f) { f -= 0.02f; val d = shade(c, f); if (contrast(d, WHITE) >= MIN_TEXT) return d }
        return shade(c, f)
    }
}
