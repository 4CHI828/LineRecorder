package com.chi828.callrec

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.nio.ByteOrder

/** 把小聲的一方放大，另存成新檔（原始檔不動） */
object Louder {

    /** 回傳新檔；失敗回傳 null。progress 0～100，cancelled 回傳 true 就停止。要在背景執行緒呼叫 */
    fun make(c: Context, src: Uri, outName: String, progress: (Int) -> Unit, cancelled: () -> Boolean): Uri? {
        var out: Uri? = null
        var ok = false
        try {
            // 第一次：量整通的音量
            var meter: Leveler.Meter? = null
            var rate = 0
            decode(c, src, { progress(it * 4 / 10) }, cancelled) { s, len, sr ->
                rate = sr
                (meter ?: Leveler.Meter(sr).also { meter = it }).add(s, len)
            }
            val gains = meter?.finish()
            if (cancelled() || gains == null) return null

            // 第二次：套用後重新壓縮
            val target = Storage.create(c, outName) ?: return null
            out = target
            c.contentResolver.openFileDescriptor(target, "rw")?.use { pfd ->
                val enc = Encoder(pfd.fileDescriptor, rate)
                try {
                    val ap = Leveler.Applier(rate, gains)
                    decode(c, src, { progress(40 + it * 6 / 10) }, cancelled) { s, len, _ ->
                        ap.apply(s, len)
                        enc.write(s, len)
                    }
                    if (!cancelled()) ok = enc.finish()
                } finally {
                    enc.release()
                }
            }
        } catch (e: Exception) {
            ok = false
            RecLog.i(c, "⚠ 放大失敗：${e.javaClass.simpleName} ${e.message ?: ""}")
        }
        val u = out ?: return null
        if (ok && Storage.finish(c, u)) return u
        Storage.delete(c, u)
        return null
    }

    /** 把 Shizuku 抓到的對方聲音混進麥克風的錄音，寫到 out。沒有可用的對方聲音回傳 false */
    fun mixFar(c: Context, mic: Uri, far: java.io.File, out: java.io.File, phone: Boolean = false, zoneFile: java.io.File? = null, onSpeakers: (String) -> Unit = {}): Boolean {
        val scan = far.inputStream().buffered().use { FarDsp.scan(it) }
        if (scan.peak < 150) return false
        // 電話線路有時已經包含自己的聲音：再加上麥克風會變成兩層，那就改用線路的
        var replace: BooleanArray? = null
        var m: Leveler.Meter? = null
        decode(c, mic, {}, { false }) { s, len, sr -> (m ?: Leveler.Meter(sr).also { m = it }).add(s, len) }
        val micLv = m?.levels() ?: FloatArray(0)
        if (phone) {
            if (FarDsp.includesMe(micLv, scan.levels)) replace = FarDsp.activeZone(scan.levels)
            RecLog.i(c, if (replace != null) "電話線路已包含雙方聲音，直接使用" else "電話線路只有對方，跟麥克風合在一起")
        }
        // 記下每個時間是誰在講話，轉文字時標「我」和對方
        if (zoneFile?.exists() == true) try {
            val zone = Speakers.zone(zoneFile.readLines(), maxOf(micLv.size, scan.levels.size))
            onSpeakers(Speakers.timeline(micLv, scan.levels, zone, replace != null))
        } catch (e: Exception) {
            RecLog.d(c, "無法分辨說話的人：${e.message}")
        }
        java.io.RandomAccessFile(out, "rw").use { raf ->
            far.inputStream().buffered().use { ins ->
                var enc: Encoder? = null
                var mx: FarDsp.Mixer? = null
                try {
                    decode(c, mic, {}, { false }) { s, len, sr ->
                        (mx ?: FarDsp.Mixer(ins, scan.gains, sr, replace).also { mx = it }).mix(s, len)
                        (enc ?: Encoder(raf.fd, sr).also { enc = it }).write(s, len)
                    }
                    return enc?.finish() ?: false
                } finally {
                    enc?.release()
                }
            }
        }
    }

    /** 解碼成單聲道 16-bit，一段一段交給 onPcm(資料, 長度, 取樣率) */
    internal fun decode(c: Context, uri: Uri, progress: (Int) -> Unit, cancelled: () -> Boolean, onPcm: (ShortArray, Int, Int) -> Unit) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(c, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException("找不到聲音資料")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var pct = -1
            while (!cancelled()) {
                if (!inputDone) {
                    val ii = dec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val n = ex.readSampleData(dec.getInputBuffer(ii)!!, 0)
                        if (n < 0) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = dec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = dec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = dec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (oi >= 0) {
                    val end = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (info.size > 0) {
                        val ob = dec.getOutputBuffer(oi)!!
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        val sb = ob.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val all = ShortArray(sb.remaining())
                        sb.get(all)
                        val frames = all.size / ch
                        if (ch > 1) for (f in 0 until frames) {
                            var sum = 0
                            for (k in 0 until ch) sum += all[f * ch + k]
                            all[f] = (sum / ch).toShort()
                        }
                        onPcm(all, frames, rate)
                        if (durUs > 0) {
                            val p = (info.presentationTimeUs * 100 / durUs).toInt().coerceIn(0, 100)
                            if (p != pct) { pct = p; progress(p) }
                        }
                    }
                    dec.releaseOutputBuffer(oi, false)
                    if (end) return
                }
            }
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { ex.release() } catch (_: Exception) {}
        }
    }

    /** PCM → AAC → m4a */
    internal class Encoder(fd: java.io.FileDescriptor, private val rate: Int) {
        private val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        private val mux = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private var fed = 0L
        private var written = 0

        init {
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            f.setInteger(MediaFormat.KEY_BIT_RATE, if (rate >= 32000) 96000 else if (rate >= 22050) 48000 else 32000)
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
        }

        fun write(s: ShortArray, len: Int) {
            var off = 0
            while (off < len) {
                val ii = enc.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    val b = enc.getInputBuffer(ii)!!
                    b.clear()
                    val n = minOf(len - off, b.capacity() / 2)
                    b.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(s, off, n)
                    enc.queueInputBuffer(ii, 0, n * 2, fed * 1_000_000L / rate, 0)
                    fed += n
                    off += n
                }
                drain(false)
            }
        }

        fun finish(): Boolean {
            while (true) {
                val ii = enc.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    enc.queueInputBuffer(ii, 0, 0, fed * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                drain(false)
            }
            drain(true)
            if (written == 0) return false
            mux.stop()
            return true
        }

        private fun drain(toEnd: Boolean) {
            while (true) {
                val oi = enc.dequeueOutputBuffer(info, if (toEnd) 10_000 else 0)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = mux.addTrack(enc.outputFormat)
                    mux.start()
                } else if (oi >= 0) {
                    if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && track >= 0) {
                        mux.writeSampleData(track, enc.getOutputBuffer(oi)!!, info)
                        written++
                    }
                    enc.releaseOutputBuffer(oi, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                } else if (!toEnd) return
            }
        }

        fun release() {
            try { enc.stop() } catch (_: Exception) {}
            try { enc.release() } catch (_: Exception) {}
            try { mux.release() } catch (_: Exception) {}
        }
    }
}
