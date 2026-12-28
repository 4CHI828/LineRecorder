package com.chi828.callrec

import android.app.DownloadManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** 離線語音模型的下載、安裝、刪除，還有跟辨識程序（AsrService）溝通 */
object Asr {
    // 給 AsrService（只有完整版有）的代碼
    const val LOAD = 1
    const val DECODE = 2
    private const val SERVICE = "com.chi828.callrec.AsrService"
    private const val BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/"

    /** 解開後的檔案：大小和校驗碼不一樣就不用 */
    class Part(val name: String, val size: Long, val sha: String)

    /** about 是給人看的說明；ramGb 是建議的手機記憶體 */
    class Model(val id: String, val name: String, val about: String, pack: String, val packSize: Long, val dirName: String, val archiveName: String, val ramGb: Int, val parts: List<Part>) {
        val url = "$BASE$pack.tar.bz2"
        val size = parts.sumOf { it.size }
    }

    // 新增的只能用新的 id；dirName 不能改，不然已經下載的會找不到
    val MODELS = listOf(
        Model("sense", "SenseVoice（快速）", "速度最快，平常用這個就夠。支援國語、粵語、英文、日文、韓文。",
            "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17", 163_002_883L, "asr", "sensevoice.tar.bz2", 0, listOf(
                Part("model.int8.onnx", 239_233_841L, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
                Part("tokens.txt", 315_894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
            )),
        Model("qwen3", "Qwen3-ASR（高精準）", "短句、含糊的話比較聽得對，有標點，中英夾雜也可以。時間大約是快速的 6 倍以上。",
            "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25", 878_702_423L, "asr_qwen3", "qwen3asr.tar.bz2", 8, listOf(
                Part("conv_frontend.onnx", 44_148_281L, "d22dc4423e0940e49884e903d2ea2f7e5567c14fc1aed97e4e26d6b8f208ef9e"),
                Part("encoder.int8.onnx", 182_491_662L, "60748d3e6744a57c9c91e1b17424a6c2990567e8adceb0783940c03ed98fa9d9"),
                Part("decoder.int8.onnx", 755_914_231L, "4f6885be5959ae26af3089d38ee7972c5fafbeeb1cf8d5e76eab6d8b61ca5771"),
                Part("merges.txt", 1_671_853L, "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5"),
                Part("tokenizer_config.json", 12_487L, "4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c"),
                Part("vocab.json", 2_776_833L, "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910"),
            )),
        Model("firered2", "FireRedASR2（國語）", "國語和中國各地口音。沒有標點，英文不準。時間大約是快速的 8 倍以上。",
            "sherpa-onnx-fire-red-asr2-zh_en-int8-2026-02-26", 838_589_068L, "asr_firered2", "firered2.tar.bz2", 8, listOf(
                Part("encoder.int8.onnx", 817_286_833L, "54048d66b6e8f3c80ea7ce95efe794587b0fd81d7271651d0decd3803852ae82"),
                Part("decoder.int8.onnx", 417_291_928L, "b840ce7196ae4a14d05ae84bbf56082b6b61ccec5610fda907dddbcea37354ff"),
                Part("tokens.txt", 79_172L, "1bc613de2112d257e61a349c3e72d1b1a9cf19c33d3ca954197ad2171e5ea07b"),
            )),
    )

    enum class Phase { IDLE, DOWNLOADING, INSTALLING }

    /** 正在下載或安裝的模型；一次只能一個 */
    @Volatile var active: Model? = null
        private set
    @Volatile var phase = Phase.IDLE
        private set
    @Volatile var percent = 0
        private set
    /** 上次失敗的是哪個、為什麼 */
    @Volatile var failed: Pair<Model, String>? = null
        private set
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    fun notifyChanged() = changed()
    private var pollId = -1L                      // 正在追蹤哪一個下載；取消後馬上下載別的，要換成追蹤新的
    private fun changed() { main.post { listeners.toList().forEach { it() } } }

    fun dir(c: Context, m: Model) = File(c.noBackupFilesDir, m.dirName)
    private fun archive(c: Context, m: Model) = File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), m.archiveName)
    fun installed(c: Context, m: Model) = m.parts.all { File(dir(c, m), it.name).length() == it.size }
    fun ready(c: Context) = MODELS.filter { installed(c, it) }

    /** 轉文字要用哪一個：選過的；沒選過或被刪掉就用裝好的第一個；都沒裝回傳 null */
    fun current(c: Context): Model? = ready(c).let { r -> r.firstOrNull { it.id == Prefs.asrModel(c) } ?: r.firstOrNull() }

    fun progressText() = when (phase) {
        Phase.DOWNLOADING -> "下載中 $percent%"
        Phase.INSTALLING -> "安裝中 $percent%"
        Phase.IDLE -> ""
    }

    /** 設定頁右邊顯示的字 */
    fun text(c: Context): String {
        refresh(c)
        return if (phase != Phase.IDLE) progressText() else current(c)?.name?.substringBefore('（') ?: if (failed != null) "失敗" else "未下載"
    }

    /** 看目前狀態；上次下載或安裝到一半的會接著處理 */
    fun refresh(c: Context) {
        if (phase == Phase.INSTALLING) return
        val id = Prefs.asrDownload(c)
        if (id >= 0) {
            active = MODELS.firstOrNull { it.id == Prefs.asrDownloadModel(c) } ?: MODELS[0]
            phase = Phase.DOWNLOADING
            poll(c.applicationContext, active!!, id)
            return
        }
        phase = Phase.IDLE
        active = null
        // 上次安裝到一半 App 被關掉
        MODELS.firstOrNull { !installed(c, it) && archive(c, it).length() == it.packSize }?.let { install(c.applicationContext, it) }
    }

    fun download(c: Context, m: Model) {
        val app = c.applicationContext
        refresh(app)
        if (phase != Phase.IDLE || installed(app, m)) return
        failed = null
        // 壓縮檔和解開的檔案會同時存在
        val need = ((m.packSize + m.size) * 1.05).toLong() + 100_000_000L
        if (app.noBackupFilesDir.usableSpace < need) {
            failed = m to "手機空間不足，安裝時需要約 ${mb(need)}（裝完只佔約 ${mb(m.size)}）"
            changed()
            return
        }
        try {
            archive(app, m).delete()
            val id = app.getSystemService(DownloadManager::class.java).enqueue(
                DownloadManager.Request(Uri.parse(m.url)).setTitle("離線語音模型 ${m.name}").setDescription("通話錄音-奇奇828")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, m.archiveName)
            )
            Prefs.setAsrDownload(app, id, m.id)
            percent = 0
            active = m
            phase = Phase.DOWNLOADING
            RecLog.i(app, "開始下載離線語音模型：${m.name}")
            poll(app, m, id)
        } catch (e: Exception) {
            failed = m to "無法下載：${e.message}"
        }
        changed()
    }

    fun mb(bytes: Long): String = if (bytes >= 1_000_000_000L) "%.1f GB".format(bytes / 1e9) else "${bytes / 1_000_000} MB"

    fun cancel(c: Context) {
        val id = Prefs.asrDownload(c)
        if (id >= 0) try { c.getSystemService(DownloadManager::class.java).remove(id) } catch (_: Exception) {}
        Prefs.setAsrDownload(c, -1, "")
        if (phase == Phase.DOWNLOADING) { phase = Phase.IDLE; active = null }
        changed()
    }

    fun delete(c: Context, m: Model) {
        dir(c, m).deleteRecursively()
        if (failed?.first === m) failed = null
        RecLog.i(c, "已刪除離線語音模型：${m.name}")
        changed()
    }

    /** 精簡版用不到模型：從完整版換過來時清掉，省下空間 */
    fun cleanForLite(c: Context) {
        val had = MODELS.filter { dir(c, it).exists() }
        had.forEach { dir(c, it).deleteRecursively() }
        // 下載或安裝到一半的
        val id = Prefs.asrDownload(c)
        if (id >= 0) {
            try { c.getSystemService(DownloadManager::class.java).remove(id) } catch (_: Exception) {}
            Prefs.setAsrDownload(c, -1, "")
        }
        MODELS.forEach { archive(c, it).delete() }
        File(c.noBackupFilesDir, "asr_tmp").deleteRecursively()
        if (had.isNotEmpty()) RecLog.i(c, "精簡版不含離線語音，已清掉下載的模型")
    }

    private fun poll(c: Context, m: Model, id: Long) {
        if (pollId == id) return
        pollId = id
        main.post(object : Runnable {
            override fun run() {
                if (pollId != id) return
                if (Prefs.asrDownload(c) != id) { pollId = -1; return }
                val (status, pct) = Updater.progress(c, id)
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> { pollId = -1; Prefs.setAsrDownload(c, -1, ""); install(c, m) }
                    DownloadManager.STATUS_FAILED -> {
                        pollId = -1
                        Prefs.setAsrDownload(c, -1, "")
                        phase = Phase.IDLE
                        active = null
                        failed = m to "下載失敗，請檢查網路再試一次"
                        RecLog.i(c, "⚠ 離線語音模型下載失敗：${m.name}")
                        changed()
                    }
                    else -> { if (pct != percent) { percent = pct; changed() }; main.postDelayed(this, 1000) }
                }
            }
        })
    }

    private fun install(c: Context, m: Model) {
        active = m
        phase = Phase.INSTALLING
        percent = 0
        changed()
        Thread {
            val tmp = File(c.noBackupFilesDir, "asr_tmp")
            try {
                val arc = archive(c, m)
                if (arc.length() != m.packSize) throw IllegalStateException("下載的檔案不完整")
                tmp.deleteRecursively()
                tmp.mkdirs()
                var read = 0L
                val counting = object : java.io.FilterInputStream(arc.inputStream()) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
                        if (it > 0) { read += it; val p = (read * 100 / m.packSize).toInt(); if (p != percent) { percent = p; changed() } }
                    }
                }
                counting.use { untar(Bzip2(it), tmp, m) }
                for (p in m.parts) if (File(tmp, p.name).length() != p.size) throw IllegalStateException("缺少 ${p.name}")
                dir(c, m).deleteRecursively()
                if (!tmp.renameTo(dir(c, m))) throw IllegalStateException("無法移動檔案")
                failed = null
                RecLog.i(c, "離線語音模型安裝完成：${m.name}")
            } catch (e: Exception) {
                failed = m to "安裝失敗：${e.message}"
                RecLog.i(c, "⚠ 離線語音模型安裝失敗（${m.name}）：${e.message}")
            } finally {
                tmp.deleteRecursively()
                archive(c, m).delete()
                active = null
                phase = Phase.IDLE
                changed()
            }
        }.start()
    }

    /** 只取需要的檔案，邊解邊算校驗碼 */
    private fun untar(ins: InputStream, out: File, m: Model) {
        val head = ByteArray(512)
        val buf = ByteArray(1 shl 16)
        fun full(b: ByteArray, n: Int): Boolean { var o = 0; while (o < n) { val k = ins.read(b, o, n - o); if (k < 0) return false; o += k }; return true }
        while (full(head, 512) && head[0].toInt() != 0) {
            val name = String(head, 0, 100, Charsets.UTF_8).substringBefore('\u0000').substringAfterLast('/')
            var left = String(head, 124, 12, Charsets.US_ASCII).trim { it == ' ' || it == '\u0000' }.toLong(8)
            val pad = ((512 - left % 512) % 512).toInt()
            val want = m.parts.firstOrNull { it.name == name }?.sha
            val md = MessageDigest.getInstance("SHA-256")
            val f = if (want != null) File(out, name).outputStream() else null
            try {
                while (left > 0) {
                    val n = minOf(left, buf.size.toLong()).toInt()
                    if (!full(buf, n)) throw IllegalStateException("檔案不完整")
                    f?.write(buf, 0, n)
                    if (want != null) md.update(buf, 0, n)
                    left -= n
                }
            } finally { f?.close() }
            if (want != null && md.digest().joinToString("") { "%02x".format(it) } != want) throw IllegalStateException("$name 校驗不符")
            if (!full(buf, pad)) break
        }
    }

    // ───────────── 跟辨識程序溝通 ─────────────

    private class Gone : IllegalStateException("辨識程式中斷了，可能是手機記憶體不足")

    /** 用完一定要 close()。除了建構以外都在背景執行緒呼叫 */
    class Client(private val c: Context, private val m: Model) {
        @Volatile private var b: IBinder? = null
        private val conn = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName?, s: IBinder?) { b = s }
            override fun onServiceDisconnected(n: ComponentName?) { b = null }
        }
        private val bound = c.bindService(Intent().setClassName(c, SERVICE), conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)

        /** 載入模型；失敗會丟例外 */
        fun load() {
            // 上一次的辨識程序可能正在結束：剛好連到它就等系統重開，再試一次
            for (i in 0..1) {
                waitReady()
                val r = try { call(LOAD) { it.writeString(m.id); it.writeString(dir(c, m).path) } } catch (e: Gone) { if (i == 1) throw e; b = null; continue }
                if (r.isNotEmpty()) throw IllegalStateException(r)
                return
            }
        }

        private fun waitReady() {
            val until = System.currentTimeMillis() + 15_000
            while (b?.isBinderAlive != true) {
                if (!bound || System.currentTimeMillis() > until) throw IllegalStateException("辨識程式沒有啟動")
                Thread.sleep(100)
            }
        }

        fun decode(pcm: File, from: Long, count: Int): String {
            val r = call(DECODE) { it.writeString(pcm.path); it.writeLong(from); it.writeInt(count) }
            if (!r.startsWith("+")) throw IllegalStateException(r)
            return r.substring(1)
        }

        private fun call(code: Int, fill: (Parcel) -> Unit): String {
            val s = b ?: throw Gone()
            val d = Parcel.obtain()
            val r = Parcel.obtain()
            try {
                fill(d)
                s.transact(code, d, r, 0)
                return r.readString() ?: ""
            } catch (_: android.os.DeadObjectException) {
                throw Gone()
            } finally {
                d.recycle()
                r.recycle()
            }
        }

        fun close() { try { if (bound) c.unbindService(conn) } catch (_: Exception) {} }
    }
}
