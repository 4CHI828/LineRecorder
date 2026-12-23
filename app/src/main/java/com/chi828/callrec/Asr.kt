package com.chi828.callrec

import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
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
    const val MODEL = "model.int8.onnx"
    const val TOKENS = "tokens.txt"
    // 給 AsrService（只有完整版有）的代碼
    const val LOAD = 1
    const val DECODE = 2
    private const val SERVICE = "com.chi828.callrec.AsrService"
    private const val NAME = "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17"
    private const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$NAME.tar.bz2"
    private const val ARCHIVE_SIZE = 163_002_883L
    private const val MODEL_SIZE = 239_233_841L
    /** 解開後每個檔案的校驗碼；不一樣就不用 */
    private val SHA = mapOf(
        MODEL to "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
        TOKENS to "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
    )

    enum class State { NONE, DOWNLOADING, INSTALLING, READY }

    @Volatile var state = State.NONE
        private set
    @Volatile var percent = 0
        private set
    @Volatile var error: String? = null
        private set
    var onChange: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private var polling = false
    private fun changed() { main.post { onChange?.invoke() } }

    fun dir(c: Context) = File(c.noBackupFilesDir, "asr")
    private fun archive(c: Context) = File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "sensevoice.tar.bz2")

    fun installed(c: Context) = File(dir(c), MODEL).length() == MODEL_SIZE && File(dir(c), TOKENS).exists()

    fun text(c: Context): String { refresh(c); return when (state) {
        State.READY -> "已下載"
        State.DOWNLOADING -> "下載中 $percent%"
        State.INSTALLING -> "安裝中 $percent%"
        State.NONE -> if (error != null) "失敗" else "未下載"
    } }

    /** 看目前狀態；上次下載到一半的會接著處理 */
    fun refresh(c: Context) {
        if (state == State.INSTALLING) return
        if (installed(c)) { state = State.READY; return }
        val id = Prefs.asrDownload(c)
        if (id >= 0) { state = State.DOWNLOADING; poll(c.applicationContext, id) }
        else if (archive(c).length() == ARCHIVE_SIZE) install(c.applicationContext)      // 上次安裝到一半 App 被關掉
        else state = State.NONE
    }

    fun download(c: Context) {
        val app = c.applicationContext
        if (state == State.DOWNLOADING || state == State.INSTALLING || installed(app)) return
        error = null
        if (dir(app).apply { mkdirs() }.usableSpace < 700L * 1024 * 1024) {
            error = "手機空間不足，需要約 700 MB（安裝完只佔約 240 MB）"
            changed()
            return
        }
        try {
            archive(app).delete()
            val id = app.getSystemService(DownloadManager::class.java).enqueue(
                DownloadManager.Request(Uri.parse(URL)).setTitle("離線語音模型").setDescription("通話錄音-奇奇828")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, archive(app).name)
            )
            Prefs.setAsrDownload(app, id)
            percent = 0
            state = State.DOWNLOADING
            RecLog.i(app, "開始下載離線語音模型")
            poll(app, id)
        } catch (e: Exception) {
            error = "無法下載：${e.message}"
        }
        changed()
    }

    fun cancel(c: Context) {
        val id = Prefs.asrDownload(c)
        if (id >= 0) try { c.getSystemService(DownloadManager::class.java).remove(id) } catch (_: Exception) {}
        Prefs.setAsrDownload(c, -1)
        if (state == State.DOWNLOADING) state = State.NONE
        changed()
    }

    fun delete(c: Context) {
        dir(c).deleteRecursively()
        error = null
        state = State.NONE
        RecLog.i(c, "已刪除離線語音模型")
        changed()
    }

    /** 精簡版用不到模型：從完整版換過來時清掉，省下約 240 MB */
    fun cleanForLite(c: Context) {
        if (dir(c).exists()) { dir(c).deleteRecursively(); RecLog.i(c, "精簡版不含離線語音，已清掉下載的模型") }
    }

    private fun poll(c: Context, id: Long) {
        if (polling) return
        polling = true
        main.post(object : Runnable {
            override fun run() {
                if (Prefs.asrDownload(c) != id) { polling = false; return }
                val (status, pct) = Updater.progress(c, id)
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> { polling = false; Prefs.setAsrDownload(c, -1); install(c) }
                    DownloadManager.STATUS_FAILED -> {
                        polling = false
                        Prefs.setAsrDownload(c, -1)
                        state = State.NONE
                        error = "下載失敗，請檢查網路再試一次"
                        RecLog.i(c, "⚠ 離線語音模型下載失敗")
                        changed()
                    }
                    else -> { if (pct != percent) { percent = pct; changed() }; main.postDelayed(this, 1000) }
                }
            }
        })
    }

    private fun install(c: Context) {
        state = State.INSTALLING
        percent = 0
        changed()
        Thread {
            val tmp = File(c.noBackupFilesDir, "asr_tmp")
            try {
                val arc = archive(c)
                if (arc.length() != ARCHIVE_SIZE) throw IllegalStateException("下載的檔案不完整")
                tmp.deleteRecursively()
                tmp.mkdirs()
                var read = 0L
                val counting = object : java.io.FilterInputStream(arc.inputStream()) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
                        if (it > 0) { read += it; val p = (read * 100 / ARCHIVE_SIZE).toInt(); if (p != percent) { percent = p; changed() } }
                    }
                }
                counting.use { untar(Bzip2(it), tmp) }
                for (n in SHA.keys) if (!File(tmp, n).exists()) throw IllegalStateException("缺少 $n")
                dir(c).deleteRecursively()
                if (!tmp.renameTo(dir(c))) throw IllegalStateException("無法移動檔案")
                state = State.READY
                error = null
                RecLog.i(c, "離線語音模型安裝完成")
            } catch (e: Exception) {
                state = State.NONE
                error = "安裝失敗：${e.message}"
                RecLog.i(c, "⚠ 離線語音模型安裝失敗：${e.message}")
            } finally {
                tmp.deleteRecursively()
                archive(c).delete()
                changed()
            }
        }.start()
    }

    /** 只取需要的檔案，邊解邊算校驗碼 */
    private fun untar(ins: InputStream, out: File) {
        val head = ByteArray(512)
        val buf = ByteArray(1 shl 16)
        fun full(b: ByteArray, n: Int): Boolean { var o = 0; while (o < n) { val k = ins.read(b, o, n - o); if (k < 0) return false; o += k }; return true }
        while (full(head, 512) && head[0].toInt() != 0) {
            val name = String(head, 0, 100, Charsets.UTF_8).substringBefore('\u0000').substringAfterLast('/')
            var left = String(head, 124, 12, Charsets.US_ASCII).trim { it == ' ' || it == '\u0000' }.toLong(8)
            val pad = ((512 - left % 512) % 512).toInt()
            val want = SHA[name]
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

    /** 問要不要下載；other = 改用手機內建辨識 */
    fun askDownload(a: android.app.Activity, other: (() -> Unit)?) {
        val metered = try { a.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered } catch (_: Exception) { false }
        val b = AlertDialog.Builder(a).setTitle("下載離線語音模型？")
            .setMessage("比手機內建的辨識準、快，而且完全離線，聲音不會傳出去。\n\n第一次要下載約 160 MB，安裝後佔約 240 MB。支援國語、粵語、英文、日文、韓文，不支援台語。" +
                (if (metered) "\n\n⚠ 現在可能是用行動網路，建議連上 Wi-Fi 再下載。" else "") + (error?.let { "\n\n上次失敗：$it" } ?: ""))
            .setPositiveButton("下載") { _, _ ->
                download(a)
                android.widget.Toast.makeText(a, error ?: "開始下載，可以離開這個畫面。進度在「設定 → 工具 → 離線語音模型」", android.widget.Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("取消", null)
        if (other != null) b.setNeutralButton("先用手機內建的") { _, _ -> other() }
        b.show()
    }

    // ───────────── 跟辨識程序溝通 ─────────────

    /** 用完一定要 close()。除了建構以外都在背景執行緒呼叫 */
    class Client(private val c: Context) {
        private val latch = java.util.concurrent.CountDownLatch(1)
        @Volatile private var b: IBinder? = null
        private val conn = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName?, s: IBinder?) { b = s; latch.countDown() }
            override fun onServiceDisconnected(n: ComponentName?) { b = null }
        }
        private val bound = c.bindService(Intent().setClassName(c, SERVICE), conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)

        /** 載入模型；失敗會丟例外 */
        fun load() {
            if (!bound || !latch.await(15, java.util.concurrent.TimeUnit.SECONDS)) throw IllegalStateException("辨識程式沒有啟動")
            val r = call(LOAD) { it.writeString(dir(c).path) }
            if (r.isNotEmpty()) throw IllegalStateException(r)
        }

        fun decode(pcm: File, from: Long, count: Int): String {
            val r = call(DECODE) { it.writeString(pcm.path); it.writeLong(from); it.writeInt(count) }
            if (!r.startsWith("+")) throw IllegalStateException(r)
            return r.substring(1)
        }

        private fun call(code: Int, fill: (Parcel) -> Unit): String {
            val s = b ?: throw IllegalStateException("辨識程式中斷了，可能是手機記憶體不足")
            val d = Parcel.obtain()
            val r = Parcel.obtain()
            try {
                fill(d)
                s.transact(code, d, r, 0)
                return r.readString() ?: ""
            } catch (_: android.os.DeadObjectException) {
                throw IllegalStateException("辨識程式中斷了，可能是手機記憶體不足")
            } finally {
                d.recycle()
                r.recycle()
            }
        }

        fun close() { try { if (bound) c.unbindService(conn) } catch (_: Exception) {} }
    }
}
