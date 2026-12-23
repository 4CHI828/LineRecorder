package com.chi828.callrec

import java.io.InputStream

/**
 * 讀 AAC（ADTS）檔。每一小格都自帶標頭，檔案斷在哪裡，前面的都還能用。
 * 只用 Java 標準功能，方便單獨測試。
 */
object Adts {
    private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    const val SAMPLES_PER_FRAME = 1024

    data class Info(val sampleRate: Int, val channels: Int, val objectType: Int, val rateIndex: Int) {
        /** m4a 需要的解碼設定（AudioSpecificConfig） */
        fun csd(): ByteArray {
            val v = (objectType shl 11) or (rateIndex shl 7) or (channels shl 3)
            return byteArrayOf((v shr 8).toByte(), v.toByte())
        }
    }

    /**
     * 依序讀出每一格：onFrame(格式, 緩衝區, 起點, 長度)，不含標頭。
     * 中間有壞掉的資料會跳過，結尾不完整的一格會略過。回傳讀到幾格。
     */
    fun read(input: InputStream, onFrame: (Info, ByteArray, Int, Int) -> Unit): Long {
        val buf = ByteArray(64 * 1024)
        var start = 0
        var end = 0
        var eof = false
        var count = 0L
        var first: Info? = null
        while (true) {
            if (end - start < 8200 && !eof) {      // 一格最長 8191 位元組
                System.arraycopy(buf, start, buf, 0, end - start)
                end -= start
                start = 0
                while (end < buf.size) {
                    val n = input.read(buf, end, buf.size - end)
                    if (n < 0) { eof = true; break }
                    end += n
                }
            }
            if (end - start < 7) return count
            val info = header(buf, start)
            val len = if (info != null) frameLength(buf, start) else 0
            val hdr = if ((buf[start + 1].toInt() and 1) == 1) 7 else 9
            if (info == null || len <= hdr || (first != null && info != first)) { start++; continue }
            if (start + len > end) {
                if (eof) return count              // 結尾那格沒寫完
                start++
                continue
            }
            // 後面還有資料時，下一格也要對得上，避免把聲音內容誤認成標頭
            if (end - start - len >= 7 && header(buf, start + len) == null) { start++; continue }
            if (first == null) first = info
            onFrame(info, buf, start + hdr, len - hdr)
            count++
            start += len
        }
    }

    private fun u(b: Byte) = b.toInt() and 0xff

    private fun header(b: ByteArray, i: Int): Info? {
        if (u(b[i]) != 0xff || (u(b[i + 1]) and 0xf6) != 0xf0) return null
        val rateIdx = (u(b[i + 2]) shr 2) and 15
        val ch = ((u(b[i + 2]) and 1) shl 2) or (u(b[i + 3]) shr 6)
        if (rateIdx >= RATES.size || ch == 0) return null
        return Info(RATES[rateIdx], ch, (u(b[i + 2]) shr 6) + 1, rateIdx)
    }

    private fun frameLength(b: ByteArray, i: Int) =
        ((u(b[i + 3]) and 3) shl 11) or (u(b[i + 4]) shl 3) or (u(b[i + 5]) shr 5)
}
