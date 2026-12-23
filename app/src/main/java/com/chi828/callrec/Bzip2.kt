package com.chi828.callrec

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** 解開 .bz2（只用 Kotlin 標準功能）。用來解語音模型的下載檔 */
class Bzip2(private val src: InputStream) : InputStream() {
    private var bitBuf = 0L
    private var bitCnt = 0
    private val inBuf = ByteArray(1 shl 16)
    private var inPos = 0
    private var inLen = 0

    private val blockMax: Int
    private val tt: IntArray
    private var count = 0          // 這一塊還剩幾個位元組（RLE 之前）
    private var tPos = 0
    private var runByte = -1
    private var runLen = 0
    private var repeat = 0
    private var done = false

    init {
        if (bits(8) != 'B'.code || bits(8) != 'Z'.code || bits(8) != 'h'.code) throw IOException("不是 bz2 檔")
        blockMax = (bits(8) - '0'.code) * 100_000
        if (blockMax !in 100_000..900_000) throw IOException("bz2 檔頭不對")
        tt = IntArray(blockMax)
    }

    private fun bits(n: Int): Int {
        while (bitCnt < n) {
            if (inPos == inLen) { inLen = src.read(inBuf); inPos = 0; if (inLen <= 0) throw EOFException("檔案不完整") }
            bitBuf = (bitBuf shl 8) or (inBuf[inPos++].toLong() and 0xff)
            bitCnt += 8
        }
        bitCnt -= n
        return ((bitBuf ushr bitCnt) and ((1L shl n) - 1)).toInt()
    }

    private fun nextBlock(): Boolean {
        val a = bits(24)
        val b = bits(24)
        bits(16); bits(16)                                     // CRC（完整性另外用 SHA-256 檢查）
        if (a == 0x177245 && b == 0x385090) return false       // 結尾
        if (a != 0x314159 || b != 0x265359) throw IOException("bz2 資料損壞")
        if (bits(1) == 1) throw IOException("不支援的 bz2 格式")
        val orig = bits(24)

        val used = bits(16)
        val seq = ByteArray(256)
        var nUse = 0
        for (i in 0 until 16) if (used and (0x8000 ushr i) != 0) {
            val m = bits(16)
            for (j in 0 until 16) if (m and (0x8000 ushr j) != 0) seq[nUse++] = (i * 16 + j).toByte()
        }
        val alpha = nUse + 2
        val groups = bits(3)
        val nSel = bits(15)
        if (groups !in 2..6 || nSel == 0) throw IOException("bz2 資料損壞")
        val order = IntArray(groups) { it }
        val sel = IntArray(nSel) {
            var j = 0
            while (bits(1) == 1) if (++j >= groups) throw IOException("bz2 資料損壞")
            val v = order[j]
            while (j > 0) { order[j] = order[j - 1]; j-- }
            order[0] = v
            v
        }
        // 各組的 Huffman 表
        val limit = Array(groups) { IntArray(22) }
        val base = Array(groups) { IntArray(22) }
        val perm = Array(groups) { IntArray(258) }
        val minLen = IntArray(groups)
        for (g in 0 until groups) {
            var len = bits(5)
            val lens = IntArray(alpha) {
                while (bits(1) == 1) { len += if (bits(1) == 0) 1 else -1 }
                if (len !in 1..20) throw IOException("bz2 資料損壞")
                len
            }
            val mn = lens.min()
            val mx = lens.max()
            minLen[g] = mn
            var p = 0
            for (l in mn..mx) for (s in 0 until alpha) if (lens[s] == l) perm[g][p++] = s
            var code = 0
            var idx = 0
            for (l in mn..mx) {
                val c = lens.count { it == l }
                base[g][l] = idx - code                        // perm 的位置 = 碼 + base
                code += c
                idx += c
                limit[g][l] = code - 1                         // 這個長度最大的碼
                code = code shl 1
            }
            for (l in 0 until mn) limit[g][l] = -1
            for (l in mx + 1..21) limit[g][l] = Int.MAX_VALUE
        }

        // MTF ＋ 執行長度
        val mtf = ByteArray(256)
        System.arraycopy(seq, 0, mtf, 0, nUse)
        val freq = IntArray(256)
        var n = 0
        var gi = -1
        var left = 0
        var g = 0
        var run = 0
        var weight = 1
        while (true) {
            if (left == 0) { if (++gi >= nSel) throw IOException("bz2 資料損壞"); g = sel[gi]; left = 50 }
            left--
            var l = minLen[g]
            var code = bits(l)
            while (code > limit[g][l]) { if (++l > 20) throw IOException("bz2 資料損壞"); code = (code shl 1) or bits(1) }
            val sym = perm[g][code + base[g][l]]
            if (sym <= 1) { run += weight shl sym; weight = weight shl 1; continue }
            if (run > 0) {
                val v = mtf[0].toInt() and 0xff
                if (n + run > blockMax) throw IOException("bz2 資料損壞")
                java.util.Arrays.fill(tt, n, n + run, v)
                freq[v] += run
                n += run
                run = 0
                weight = 1
            }
            if (sym == alpha - 1) break
            val i = sym - 1
            val v = mtf[i]
            System.arraycopy(mtf, 0, mtf, 1, i)
            mtf[0] = v
            if (n >= blockMax) throw IOException("bz2 資料損壞")
            tt[n++] = v.toInt() and 0xff
            freq[v.toInt() and 0xff]++
        }
        if (orig >= n) throw IOException("bz2 資料損壞")
        // 還原 BWT
        val start = IntArray(256)
        var sum = 0
        for (i in 0 until 256) { start[i] = sum; sum += freq[i] }
        for (i in 0 until n) { val c = tt[i] and 0xff; tt[start[c]] = tt[start[c]] or (i shl 8); start[c]++ }
        tPos = tt[orig] ushr 8
        count = n
        runByte = -1
        runLen = 0
        return true
    }

    private fun raw(): Int { val e = tt[tPos]; tPos = e ushr 8; count--; return e and 0xff }

    override fun read(): Int {
        val b = ByteArray(1)
        return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
    }

    override fun read(out: ByteArray, off: Int, len: Int): Int {
        var o = 0
        while (o < len) {
            if (repeat > 0) { out[off + o++] = runByte.toByte(); repeat--; continue }
            if (count == 0) { if (done || !nextBlock()) { done = true; break } }
            val c = raw()
            if (c == runByte) runLen++ else { runByte = c; runLen = 1 }
            out[off + o++] = c.toByte()
            if (runLen == 4) { repeat = if (count > 0) raw() else 0; runLen = 0; if (repeat == 0) runByte = c }
        }
        return if (o == 0 && len > 0) -1 else o
    }
}
