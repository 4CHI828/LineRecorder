package com.chi828.callrec

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** 語音辨識前的準備（只用 Kotlin 標準功能，方便單獨測試） */
object SpeechPrep {
    const val RATE = 16000

    /** 一段：從第幾格到第幾格（每格 10 毫秒）、有沒有人說話 */
    data class Part(val from: Int, val to: Int, val speech: Boolean) {
        val startMs get() = from * 10L
        val ms get() = (to - from) * 10L
    }

    /** 切成最多 max 秒的小段，切在最安靜的地方，免得把字切斷 */
    fun split(rms: FloatArray, minSec: Int = 15, maxSec: Int = 28): List<Part> {
        val out = ArrayList<Part>()
        var from = 0
        while (from < rms.size) {
            var to = rms.size
            if (rms.size - from > maxSec * 100) {
                // 0.3 秒平均音量最小的位置
                var best = Float.MAX_VALUE
                for (i in from + minSec * 100..from + maxSec * 100 - 30) {
                    var s = 0f
                    for (k in i until i + 30) s += rms[k]
                    if (s < best) { best = s; to = i + 15 }
                }
            }
            var max = 0f
            for (i in from until to) if (rms[i] > max) max = rms[i]
            out += Part(from, to, max > 0.0015f)      // 比 -56 dB 還小：當作沒人說話
            from = to
        }
        return out
    }

    /**
     * 切成一句一句：中間停頓超過 0.6 秒就分開，每句最多 14 秒。給「講完一句就結束」的辨識程式用，才不會漏掉後面的。
     * levels 是放大後的音量，from～to 以外的不管。
     */
    fun sentences(levels: FloatArray, from: Int = 0, to: Int = levels.size): List<Part> {
        val on = ArrayList<IntArray>()
        for (i in from until to) if (levels[i] > 0.012f) {
            val last = on.lastOrNull()
            if (last != null && i - last[1] <= 60) last[1] = i + 1 else on += intArrayOf(i, i + 1)
        }
        val out = ArrayList<Part>()
        for ((k, u) in on.withIndex()) {
            if (u[1] - u[0] < 15) continue                               // 不到 0.15 秒：雜音
            val a = maxOf(from, if (k > 0) on[k - 1][1] else 0, u[0] - 25)      // 前後多留 0.25 秒，字頭字尾才不會被切掉
            val b = minOf(to, if (k + 1 < on.size) on[k + 1][0] else to, u[1] + 25)
            if (b - a <= 1400) out += Part(a, b, true)
            else split(levels.copyOfRange(a, b), 7, 14).forEach { out += Part(a + it.from, a + it.to, true) }
        }
        return out
    }

    /** 任何取樣率 → 16000 */
    class Resampler(private val inRate: Int) {
        private val g = gcd(inRate, RATE)
        private val up = RATE / g
        private val down = inRate / g
        private val taps = if (inRate == RATE) 1 else (2 * ceil(12.0 * maxOf(1.0, inRate / RATE.toDouble()))).toInt()
        private val kernel = Array(if (inRate == RATE) 0 else up) { p -> FloatArray(taps).also { h ->
            val fc = minOf(1.0, RATE * 0.92 / inRate)          // 相對於輸入的奈奎斯特頻率
            var sum = 0f
            for (i in 0 until taps) {
                val x = i - (taps / 2 - 1) - p.toDouble() / up
                val s = if (x == 0.0) fc else sin(PI * fc * x) / (PI * x)
                val w = 0.5 + 0.5 * cos(PI * (x / (taps / 2.0)).coerceIn(-1.0, 1.0))
                h[i] = (s * w).toFloat()
                sum += h[i]
            }
            for (i in 0 until taps) h[i] /= sum
        } }
        private var buf = ShortArray(taps)       // 還要用到的舊資料
        private var have = taps / 2 - 1          // 開頭補靜音，時間才不會偏
        private var phase = 0

        fun process(s: ShortArray, len: Int): ShortArray {
            if (inRate == RATE) return s.copyOf(len)
            val all = ShortArray(have + len)
            System.arraycopy(buf, 0, all, 0, have)
            System.arraycopy(s, 0, all, have, len)
            val out = ShortArray(((len + taps).toLong() * up / down + 2).toInt())
            var o = 0
            var i = 0
            while (i + taps <= all.size) {
                val h = kernel[phase]
                var a = 0f
                for (k in 0 until taps) a += h[k] * all[i + k]
                out[o++] = a.coerceIn(-32768f, 32767f).toInt().toShort()
                phase += down
                i += phase / up
                phase %= up
            }
            have = all.size - i                  // 每次前進不超過 taps，不會跳過頭
            if (buf.size < have) buf = ShortArray(have)
            System.arraycopy(all, i, buf, 0, have)
            return out.copyOf(o)
        }

        private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
    }
}
