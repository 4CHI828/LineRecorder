package com.chi828.callrec

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

/**
 * 一通錄音的暫存資料。錄音中先寫在 App 內部的暫存資料夾，可以分成好幾段（換音源、錄音器出錯時接著錄），
 * 錄完再合成一個 m4a。info.json 隨時存著，App 中途被關掉也知道這通是誰、什麼時候的。
 */
class RecSession(
    val dir: File,
    var uri: Uri?,
    var app: String?,
    var prefix: String,
    val stamp: String,
    val startMs: Long,
    val manual: Boolean,
    var caller: String?,
) {
    val marks = mutableListOf<Long>()
    var attempts = 0
    private var nextSeg = 0

    val fileName: String get() = Storage.safe(listOfNotNull(prefix, caller, stamp).joinToString("_")) + ".m4a"

    fun newSegment() = File(dir, "seg%03d.aac".format(java.util.Locale.US, nextSeg++))

    fun segments(): List<File> =
        dir.listFiles { f -> f.name.startsWith("seg") && f.length() > 0 }?.sortedBy { it.name } ?: emptyList()

    @Synchronized
    fun save() {
        try {
            val j = JSONObject()
                .put("uri", uri?.toString() ?: "").put("app", app ?: "").put("prefix", prefix)
                .put("stamp", stamp).put("startMs", startMs).put("manual", manual)
                .put("caller", caller ?: "").put("attempts", attempts).put("marks", JSONArray(marks.toList()))
            val tmp = File(dir, "info.tmp")
            tmp.writeText(j.toString())
            tmp.renameTo(File(dir, "info.json"))
        } catch (_: Exception) {
        }
    }

    companion object {
        fun load(dir: File): RecSession? = try {
            val j = JSONObject(File(dir, "info.json").readText())
            fun s(k: String) = j.optString(k).takeIf { it.isNotEmpty() }
            RecSession(
                dir, s("uri")?.let { Uri.parse(it) }, s("app"), j.getString("prefix"), j.getString("stamp"),
                j.getLong("startMs"), j.optBoolean("manual"), s("caller")
            ).apply {
                attempts = j.optInt("attempts")
                val a = j.optJSONArray("marks")
                if (a != null) for (i in 0 until a.length()) marks += a.getLong(i)
            }
        } catch (_: Exception) {
            null
        }
    }
}

/** 暫存資料夾：建立、合成 m4a、救回中斷的錄音 */
object Vault {
    /** 每存好一通就加 1，首頁用來知道要更新 */
    @Volatile var saved = 0

    private fun root(c: Context) = File(c.noBackupFilesDir, "rec").apply { mkdirs() }

    /** 這次執行中建立的（正在錄或正在合成），救援時不能碰 */
    private val mine = java.util.Collections.synchronizedSet(HashSet<String>())

    fun freeMb(c: Context): Long = try { root(c).usableSpace / (1024 * 1024) } catch (_: Exception) { Long.MAX_VALUE }

    fun newDir(c: Context): File? {
        val name = "r" + System.currentTimeMillis()
        mine += name
        val d = File(root(c), name)
        return if (d.mkdirs()) d else null
    }

    fun discard(c: Context, s: RecSession) {
        s.dir.deleteRecursively()
        s.uri?.let { Storage.delete(c, it) }
    }

    /**
     * 合成一個 m4a 並放到錄音資料夾（不重新壓縮，音質不變）。成功才刪暫存。
     * 回傳長度（毫秒）；0 = 沒有聲音資料；-1 = 失敗（暫存保留，下次啟動再試）。要在背景執行緒呼叫。
     */
    fun finish(c: Context, s: RecSession): Long {
        val segs = s.segments()
        if (segs.isEmpty()) return 0
        var target = s.uri
        if (target == null || !canWrite(c, target)) {
            target = Storage.create(c, s.fileName) ?: return failed(c, s, "無法建立檔案")
            s.uri = target
            s.save()
        }
        val ms = try {
            mux(c, segs, target)
        } catch (e: Exception) {
            RecLog.i(c, "⚠ 轉成 m4a 失敗（${e.javaClass.simpleName} ${e.message ?: ""}），改存原始聲音")
            try {
                copyRaw(c, segs, target)
            } catch (e2: Exception) {
                return failed(c, s, "${e2.javaClass.simpleName} ${e2.message ?: ""}")
            }
        }
        if (ms <= 0) return 0
        addFarVoice(c, s, segs, target)
        if (!Storage.finish(c, target, s.fileName)) return failed(c, s, "無法完成檔案")
        if (s.marks.isNotEmpty()) {
            try { Meta.setMarks(c, android.content.ContentUris.parseId(target), s.marks.map { it.coerceIn(0, ms) }) } catch (_: Exception) {}
        }
        s.dir.deleteRecursively()
        return ms
    }

    /** 有 Shizuku 抓到的對方聲音就混進去；失敗時保留只有麥克風的版本 */
    private fun addFarVoice(c: Context, s: RecSession, segs: List<File>, target: Uri) {
        val far = File(s.dir, FarVoice.FILE)
        if (far.length() < 32000) return
        val out = File(s.dir, "mix.m4a")
        out.delete()
        var touched = false
        var speakers: String? = null
        // 長通話要處理一陣子，別讓手機睡著
        val lock = try {
            c.getSystemService(android.os.PowerManager::class.java)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "callrec:mix").apply { acquire(20 * 60 * 1000L) }
        } catch (_: Exception) { null }
        try {
            if (!Louder.mixFar(c, target, far, out, phone = s.app == CallState.PHONE,
                    zoneFile = File(s.dir, FarVoice.ZONE)) { speakers = it }) return
            touched = true
            val o = c.contentResolver.openOutputStream(target, "rwt") ?: throw IllegalStateException("無法開啟檔案")
            o.use { d -> out.inputStream().use { it.copyTo(d) } }
            speakers?.let { Transcriber.setSpeakers(c, android.content.ContentUris.parseId(target), it) }
            RecLog.i(c, "已加入 Shizuku 錄到的對方聲音")
        } catch (e: Exception) {
            RecLog.i(c, "⚠ 對方聲音合成失敗，只保留麥克風的錄音：${e.javaClass.simpleName} ${e.message ?: ""}")
            if (touched) mux(c, segs, target)
        } finally {
            try { if (lock?.isHeld == true) lock.release() } catch (_: Exception) {}
        }
    }

    private fun failed(c: Context, s: RecSession, why: String): Long {
        s.attempts++
        s.save()
        RecLog.i(c, "❌ 存檔失敗（$why），聲音還保留在 App 裡，下次啟動會再試一次")
        return -1
    }

    private fun canWrite(c: Context, uri: Uri): Boolean = try {
        c.contentResolver.openFileDescriptor(uri, "rw")?.use { true } ?: false
    } catch (_: Exception) {
        false
    }

    private fun mux(c: Context, segs: List<File>, target: Uri): Long {
        val pfd = c.contentResolver.openFileDescriptor(target, "rwt") ?: throw IllegalStateException("無法開啟檔案")
        pfd.use { fd ->
            val muxer = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1
            var n = 0L
            var fmt: Adts.Info? = null
            val bi = MediaCodec.BufferInfo()
            // 一定要用 direct buffer：MediaMuxer 會忽略一般 ByteBuffer 的起點位移
            val sample = ByteBuffer.allocateDirect(8192)
            try {
                for (f in segs) f.inputStream().use { ins ->
                    Adts.read(ins) { info, b, off, len ->
                        if (track < 0) {
                            fmt = info
                            val mf = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, info.sampleRate, info.channels)
                            mf.setByteBuffer("csd-0", ByteBuffer.wrap(info.csd()))
                            track = muxer.addTrack(mf)
                            muxer.start()
                        }
                        if (info == fmt) {
                            bi.set(0, len, n * Adts.SAMPLES_PER_FRAME * 1_000_000L / info.sampleRate, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                            sample.clear()
                            sample.put(b, off, len)
                            sample.flip()
                            muxer.writeSampleData(track, sample, bi)
                            n++
                        }
                    }
                }
                if (track >= 0) muxer.stop()       // 寫入索引；空間不足會在這裡丟例外
            } finally {
                try { muxer.release() } catch (_: Exception) {}
            }
            val i = fmt ?: return 0
            return n * Adts.SAMPLES_PER_FRAME * 1000L / i.sampleRate
        }
    }

    private fun copyRaw(c: Context, segs: List<File>, target: Uri): Long {
        var n = 0L
        var rate = 44100
        for (f in segs) f.inputStream().use { n += Adts.read(it) { i, _, _, _ -> rate = i.sampleRate } }
        val out = c.contentResolver.openOutputStream(target, "rwt") ?: throw IllegalStateException("無法開啟檔案")
        out.use { o -> for (f in segs) f.inputStream().use { it.copyTo(o) } }
        return n * Adts.SAMPLES_PER_FRAME * 1000L / rate
    }

    /** App 啟動時呼叫：把上次沒存完的錄音救回來（要在背景執行緒呼叫） */
    fun recover(c: Context) {
        val dirs = root(c).listFiles { f -> f.isDirectory && f.name !in mine } ?: return
        for (d in dirs) {
            val s = RecSession.load(d)
            if (s == null) { d.deleteRecursively(); continue }
            if (!s.manual && s.app != null && Prefs.shouldRecord(c, s.caller) == false) { discard(c, s); continue }
            val bytes = s.segments().sumOf { it.length() }
            if (bytes < 4000) { discard(c, s); continue }     // 不到 1～2 秒
            val ms = finish(c, s)
            if (ms > 0) {
                val who = listOfNotNull(s.prefix, s.caller).joinToString(" · ")
                RecLog.i(c, "✅ 救回中斷的錄音：$who · ${fmtDur(ms)}")
                s.uri?.let { Notifier.showDone(c, "$who · ${fmtDur(ms)}", it, "救回一通中斷的錄音") }
                saved++
                WidgetProvider.refresh(c)
            } else if (ms == 0L) {
                discard(c, s)
            }
        }
    }
}
