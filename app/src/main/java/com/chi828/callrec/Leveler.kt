package com.chi828.callrec

import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 把一通電話裡小聲的一方拉大、大聲的一方維持不變。
 * 先看完整通的音量（每 10 毫秒一格），再算每一格要放大多少。只用 Kotlin 標準功能，方便單獨測試。
 */
object Leveler {
    private const val TARGET_DB = -20f      // 說話聲拉到這個音量
    private const val MAX_GAIN_DB = 36f
    private const val NOISE_DB = -52f       // 背景雜音放大後最多到這裡

    fun blockSize(sampleRate: Int) = sampleRate / 100

    /** 收集每一格的平均音量和最大音量 */
    class Meter(sampleRate: Int) {
        private val size = blockSize(sampleRate)
        private var rms = FloatArray(6000)
        private var peak = FloatArray(6000)
        private var count = 0
        private var n = 0
        private var sum = 0.0
        private var pk = 0f

        fun add(s: ShortArray, len: Int) {
            for (i in 0 until len) {
                val v = s[i] / 32768f
                sum += (v * v).toDouble()
                val a = if (v < 0) -v else v
                if (a > pk) pk = a
                if (++n == size) flush()
            }
        }

        private fun flush() {
            if (count == rms.size) { rms = rms.copyOf(count * 2); peak = peak.copyOf(count * 2) }
            rms[count] = sqrt(sum / n).toFloat()
            peak[count] = pk
            count++
            n = 0; sum = 0.0; pk = 0f
        }

        /** maxFloorDb：背景雜音最多當成多大聲（來源本身很乾淨時設低一點，小聲的人聲才不會被當成雜音） */
        /** 每 10 毫秒的平均音量 */
        fun levels(): FloatArray { if (n > 0) flush(); return rms.copyOf(count) }

        fun finish(maxFloorDb: Float = 0f): FloatArray {
            if (n > 0) flush()
            return gains(rms.copyOf(count), peak.copyOf(count), maxFloorDb)
        }
    }

    private fun db(v: Float) = if (v < 1e-5f) -100f else 20f * log10(v)

    /** 每一格的放大倍率 */
    fun gains(rms: FloatArray, peak: FloatArray, maxFloorDb: Float = 0f): FloatArray {
        val n = rms.size
        if (n == 0) return FloatArray(0)
        val lv = FloatArray(n) { db(rms[it]) }
        val sorted = lv.filter { it > -95f }.sorted()
        if (sorted.isEmpty()) return FloatArray(n) { 1f }
        val floor = minOf(sorted[sorted.size / 10], maxFloorDb)                         // 背景雜音
        val near = slide(lv, 15, max = true)                         // 前後 0.15 秒內最大，音節之間不會忽大忽小
        val g = FloatArray(n)
        for (i in 0 until n) {
            val full = (TARGET_DB - near[i]).coerceIn(0f, MAX_GAIN_DB)
            val noise = minOf(full, (NOISE_DB - floor).coerceAtLeast(0f))
            val speech = ((near[i] - floor - 4f) / 6f).coerceIn(0f, 1f)   // 比雜音大多少才算說話
            val want = 10f.pow((noise + (full - noise) * speech) / 20f)
            // 最大音量不能爆掉
            g[i] = if (peak[i] > 0f) minOf(want, maxOf(1f, 0.89f / peak[i])) else want
        }
        // 先取附近最小再平均：變化平順，而且不會超過上面的上限
        return average(slide(g, 5, max = false), 5)
    }

    private fun slide(a: FloatArray, r: Int, max: Boolean) = FloatArray(a.size) { i ->
        var v = a[i]
        for (k in maxOf(0, i - r)..minOf(a.size - 1, i + r)) if (if (max) a[k] > v else a[k] < v) v = a[k]
        v
    }

    private fun average(a: FloatArray, r: Int) = FloatArray(a.size) { i ->
        val from = maxOf(0, i - r)
        val to = minOf(a.size - 1, i + r)
        var s = 0f
        for (k in from..to) s += a[k]
        s / (to - from + 1)
    }

    /** 依序套用倍率（格與格之間平滑過渡） */
    class Applier(sampleRate: Int, private val gains: FloatArray, start: Long = 0L) {
        private val size = blockSize(sampleRate)
        private var pos = start

        fun apply(s: ShortArray, len: Int) {
            if (gains.isEmpty()) return
            for (i in 0 until len) {
                val b = (pos / size).toInt().coerceAtMost(gains.size - 1)
                val f = (pos % size).toFloat() / size
                val next = gains[minOf(b + 1, gains.size - 1)]
                val v = s[i] * (gains[b] + (next - gains[b]) * f)
                s[i] = v.coerceIn(-32768f, 32767f).toInt().toShort()
                pos++
            }
        }
    }
}
