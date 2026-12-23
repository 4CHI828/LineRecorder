package com.chi828.callrec

import java.io.InputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 對方聲音的處理（只用 Kotlin 標準功能，方便單獨測試） */
object FarDsp {
    const val RATE = 16000                       // 暫存檔的取樣率（單聲道 16-bit）

    /** 48000 → 16000：先濾掉高頻再每 3 個取 1 個 */
    class Down3 {
        private val taps = FloatArray(33).also { h ->
            var sum = 0f
            val fc = 7200.0 / 48000
            for (i in h.indices) {
                val x = i - 16
                val s = if (x == 0) 2 * fc else sin(2 * PI * fc * x) / (PI * x)
                h[i] = (s * (0.54 - 0.46 * cos(2 * PI * i / 32))).toFloat()
                sum += h[i]
            }
            for (i in h.indices) h[i] /= sum
        }
        private val hist = FloatArray(33)
        private var w = 0
        private var phase = 0

        /** 結果寫進 out（little-endian 16-bit），回傳幾個位元組 */
        fun process(s: ShortArray, len: Int, out: ByteArray): Int {
            var o = 0
            for (i in 0 until len) {
                hist[w] = s[i].toFloat()
                w = (w + 1) % 33
                if (++phase == 3) {
                    phase = 0
                    var a = 0f
                    var k = w
                    for (t in taps) { a += t * hist[k]; k = (k + 1) % 33 }
                    val v = a.coerceIn(-32768f, 32767f).toInt()
                    out[o++] = v.toByte()
                    out[o++] = (v shr 8).toByte()
                }
            }
            return o
        }
    }

    /** 讀 16-bit little-endian，回傳讀到幾個取樣（0 = 結束） */
    fun readShorts(ins: InputStream, out: ShortArray): Int {
        val b = ByteArray(out.size * 2)
        var n = 0
        while (n < b.size) {
            val r = ins.read(b, n, b.size - n)
            if (r < 0) break
            n += r
        }
        for (i in 0 until n / 2) out[i] = ((b[i * 2].toInt() and 0xff) or (b[i * 2 + 1].toInt() shl 8)).toShort()
        return n / 2
    }

    /** 先看整通：回傳 (最大音量, 每一格的放大倍率) */
    fun scan(ins: InputStream): Pair<Int, FloatArray> {
        val m = Leveler.Meter(RATE)
        val s = ShortArray(8192)
        var peak = 0
        while (true) {
            val n = readShorts(ins, s)
            if (n == 0) break
            for (i in 0 until n) { val a = kotlin.math.abs(s[i].toInt()); if (a > peak) peak = a }
            m.add(s, n)
        }
        return peak to m.finish(maxFloorDb = -60f)
    }

    /** 把對方的聲音依時間加到麥克風的聲音上（取樣率不同時內插） */
    class Mixer(private val far: InputStream, gains: FloatArray, private val micRate: Int) {
        private val ap = Leveler.Applier(RATE, gains)
        private val buf = ShortArray(4096)
        private var len = 0
        private var base = 0L          // buf[0] 是第幾個取樣
        private var prev = 0           // buf 前一個取樣
        private var pos = 0L
        private var end = false

        private fun at(i: Long): Int {
            while (!end && i >= base + len) {
                if (len > 0) prev = buf[len - 1].toInt()
                base += len
                len = readShorts(far, buf)
                if (len == 0) end = true else ap.apply(buf, len)
            }
            val k = (i - base).toInt()
            return if (k == -1) prev else if (k in 0 until len) buf[k].toInt() else 0
        }

        fun mix(s: ShortArray, n: Int) {
            for (i in 0 until n) {
                val num = pos * RATE
                val idx = num / micRate
                val f = (num % micRate).toFloat() / micRate
                val b = at(idx + 1)
                val a = at(idx)
                s[i] = (s[i] + a + (b - a) * f).coerceIn(-32768f, 32767f).toInt().toShort()
                pos++
            }
        }
    }
}
