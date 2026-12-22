package com.chi828.callrec

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** 錄音檔處理：找靜音段落、截取片段 */
object Media {

    /**
     * 找出長於 minMs 的靜音段落，回傳 (開始毫秒, 結束毫秒)。
     * 解碼整個檔案量每一小段的音量，門檻依這通的背景噪音自動調整。要在背景執行緒呼叫。
     */
    fun silentRanges(c: Context, uri: Uri, minMs: Long = 1500): List<Pair<Long, Long>> {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        val times = ArrayList<Long>()
        val peaks = ArrayList<Int>()
        try {
            ex.setDataSource(c, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return emptyList()
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return emptyList()
            val dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var guard = 0
            while (!outputDone && guard < 2_000_000) {
                guard++
                if (!inputDone) {
                    val ii = dec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val ib = dec.getInputBuffer(ii)
                        val size = if (ib != null) ex.readSampleData(ib, 0) else -1
                        if (size < 0) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(ii, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = dec.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    val ob = dec.getOutputBuffer(oi)
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        val sb = ob.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        var peak = 0
                        var i = 0
                        val n = sb.remaining()
                        while (i < n) {
                            val v = abs(sb.get(i).toInt())
                            if (v > peak) peak = v
                            i += 4
                        }
                        times.add(info.presentationTimeUs / 1000)
                        peaks.add(peak)
                    }
                    dec.releaseOutputBuffer(oi, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }
            }
        } catch (e: Exception) {
            RecLog.d(c, "分析靜音失敗：${e.message}")
            return emptyList()
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { ex.release() } catch (_: Exception) {}
        }
        if (peaks.isEmpty()) return emptyList()

        // 門檻：背景噪音（最安靜的 10%）的 2.5 倍，限制在合理範圍
        val sorted = peaks.sorted()
        val floor = sorted[sorted.size / 10]
        val threshold = (floor * 2.5).toInt().coerceIn(300, 3000)

        val out = ArrayList<Pair<Long, Long>>()
        var start = -1L
        for (k in peaks.indices) {
            val t = times[k]
            if (peaks[k] < threshold) {
                if (start < 0) start = t
            } else {
                if (start >= 0 && t - start >= minMs) out += start to t
                start = -1L
            }
        }
        val last = times.last()
        if (start >= 0 && last - start >= minMs) out += start to last
        return out
    }

    /** 截取 startMs～endMs 存成新錄音（不重新壓縮），回傳新檔的 Uri。要在背景執行緒呼叫 */
    fun clip(c: Context, src: Uri, startMs: Long, endMs: Long, outName: String): Uri? {
        val ex = MediaExtractor()
        var muxer: MediaMuxer? = null
        var out: Uri? = null
        var ok = false
        try {
            ex.setDataSource(c, src, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val target = Storage.create(c, outName) ?: return null
            out = target
            c.contentResolver.openFileDescriptor(target, "w")?.use { pfd ->
                val mux = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = mux
                val t = mux.addTrack(fmt)
                mux.start()
                ex.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val buf = ByteBuffer.allocate(512 * 1024)
                val info = MediaCodec.BufferInfo()
                var first = -1L
                var count = 0
                while (true) {
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    val pts = ex.sampleTime
                    if (pts > endMs * 1000) break
                    if (first < 0) first = pts
                    val flags = if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, size, pts - first, flags)
                    mux.writeSampleData(t, buf, info)
                    count++
                    ex.advance()
                }
                mux.stop()
                ok = count > 0
            }
        } catch (e: Exception) {
            RecLog.i(c, "⚠ 截取片段失敗：${e.message}")
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            try { ex.release() } catch (_: Exception) {}
        }
        val result = out ?: return null
        return if (ok) {
            Storage.finish(c, result)
            result
        } else {
            Storage.delete(c, result)
            null
        }
    }

    /** 片段檔名用的時間：5秒、1分05秒 */
    fun clipLabel(ms: Long): String {
        val s = ms / 1000
        return if (s >= 60) "${s / 60}分${"%02d".format(s % 60)}秒" else "${s}秒"
    }
}
