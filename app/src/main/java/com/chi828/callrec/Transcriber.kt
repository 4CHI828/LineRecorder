package com.chi828.callrec

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.LinearLayout
import java.io.File
import java.io.OutputStream

/**
 * 語音轉文字（實驗）：把錄音解碼成 PCM，透過 pipe 餵給手機內建的語音辨識。
 * 需要 Android 13 以上；先用離線辨識，不行再用一般辨識。逐字稿存在 App 自己的資料夾。一般辨識可能會把聲音傳到語音服務的伺服器。
 */
object Transcriber {

    private fun dir(c: Context) = File(c.filesDir, "transcripts").apply { mkdirs() }
    private fun fileOf(c: Context, id: Long) = File(dir(c), "$id.txt")

    fun get(c: Context, id: Long): String? = fileOf(c, id).takeIf { it.exists() }?.readText()

    fun all(c: Context): Map<Long, String> {
        val out = HashMap<Long, String>()
        dir(c).listFiles()?.forEach { f ->
            f.nameWithoutExtension.toLongOrNull()?.let { id -> try { out[id] = f.readText() } catch (_: Exception) {} }
        }
        return out
    }

    /** 逐字稿有變動就加 1，播放列用來更新按鈕 */
    @Volatile var version = 0
        private set

    fun has(c: Context, id: Long) = fileOf(c, id).exists()

    fun delete(c: Context, id: Long) { fileOf(c, id).delete(); version++ }

    fun supported() = Build.VERSION.SDK_INT >= 33

    // ───────────── 介面 ─────────────

    fun showDialog(a: Activity, rec: Storage.Rec, text: String, onChanged: () -> Unit) {
        val tv = TextView(a).apply {
            this.text = text
            textSize = 15f
            setTextIsSelectable(true)
            setTextColor(Ui.text(a))
            val p = (16 * a.resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, p / 2)
        }
        val scroll = ScrollView(a).apply { addView(tv) }
        AlertDialog.Builder(a)
            .setTitle("逐字稿 · ${RecInfo.callerOf(rec.name)}")
            .setView(scroll)
            .setPositiveButton("複製") { _, _ ->
                (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("逐字稿", text))
                Toast.makeText(a, "已複製", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("更多") { _, _ ->
                val items = arrayOf("分享文字", "重新轉換", "刪除逐字稿")
                AlertDialog.Builder(a).setItems(items) { _, w ->
                    when (w) {
                        0 -> a.startActivity(Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_SUBJECT, "逐字稿 · ${RecInfo.callerOf(rec.name)}")
                                .putExtra(Intent.EXTRA_TEXT, text), "分享逐字稿"))
                        1 -> start(a, rec, onChanged)
                        2 -> { delete(a, rec.id); onChanged() }
                    }
                }.show()
            }
            .setNegativeButton("關閉", null)
            .show()
    }

    fun start(a: Activity, rec: Storage.Rec, onDone: () -> Unit) {
        if (!supported()) {
            AlertDialog.Builder(a).setMessage("語音轉文字需要 Android 13 以上。").setPositiveButton("知道了", null).show()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(a) &&
            !(SpeechRecognizer.isOnDeviceRecognitionAvailable(a))) {
            AlertDialog.Builder(a)
                .setMessage("這支手機找不到語音辨識服務。可以到「設定 → 應用程式」確認「Google」或「語音服務」App 有沒有開啟。")
                .setPositiveButton("知道了", null).show()
            return
        }
        val pad = (20 * a.resources.displayMetrics.density).toInt()
        val status = TextView(a).apply { text = "準備中…"; textSize = 14f; setTextColor(Ui.text(a)) }
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val preview = TextView(a).apply { textSize = 13f; setTextColor(Ui.muted(a)); maxLines = 4 }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(status); addView(bar); addView(preview)
        }
        val job = Job(a.applicationContext, rec)
        val dlg = AlertDialog.Builder(a)
            .setTitle("轉成文字（實驗）")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("停止") { _, _ -> job.cancel() }
            .show()
        job.onProgress = { pct, text ->
            bar.progress = pct
            status.text = "辨識中… $pct%（${job.engineLabel}）"
            if (text.isNotBlank()) preview.text = text.takeLast(160)
        }
        job.onFinish = { text, error ->
            try { dlg.dismiss() } catch (_: Exception) {}
            if (!a.isFinishing) {
                when {
                    text.isNotBlank() -> {
                        fileOf(a, rec.id).writeText(text)
                        version++
                        RecLog.i(a, "逐字稿完成：${RecInfo.callerOf(rec.name)}（${text.length} 字）")
                        onDone()
                        showDialog(a, rec, text, onDone)
                    }
                    error != null -> AlertDialog.Builder(a).setTitle("沒辦法轉成文字").setMessage(error)
                        .setPositiveButton("知道了", null).show()
                    else -> Toast.makeText(a, "已停止", Toast.LENGTH_SHORT).show()
                }
            }
        }
        job.begin()
    }

    // ───────────── 實際辨識 ─────────────

    private class Job(val c: Context, val rec: Storage.Rec) {
        val main = Handler(Looper.getMainLooper())
        var onProgress: (Int, String) -> Unit = { _, _ -> }
        var onFinish: (String, String?) -> Unit = { _, _ -> }
        var engineLabel = ""

        private val parts = StringBuilder()
        private var recognizer: SpeechRecognizer? = null
        private var feeder: Thread? = null
        private var readFd: ParcelFileDescriptor? = null
        @Volatile private var cancelled = false
        @Volatile private var finished = false
        private var triedCloud = false
        @Volatile private var gen = 0          // 第幾次嘗試；上一次留下的執行緒不能影響這一次
        private var startedAt = 0L
        @Volatile private var progress = 0

        fun begin() {
            val onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(c)
            attempt(onDevice)
        }

        fun cancel() {
            cancelled = true
            cleanup()
            finish(null)
        }

        private fun attempt(onDevice: Boolean) {
            cleanup()
            if (!onDevice) triedCloud = true
            engineLabel = if (onDevice) "手機離線辨識" else "一般語音辨識"
            startedAt = System.currentTimeMillis()
            val my = ++gen
            progress = 0
            // 先解碼拿到取樣率，再開始辨識
            val pipe = ParcelFileDescriptor.createPipe()
            val readSide = pipe[0]
            readFd = readSide
            val out = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
            feeder = Thread {
                decode(out, my) { rate ->
                    main.post { if (my == gen) startRecognizer(onDevice, readSide, rate) }
                }
            }.apply { start() }
        }

        private fun startRecognizer(onDevice: Boolean, readSide: ParcelFileDescriptor, rate: Int) {
            if (cancelled || finished) return
            val sr = try {
                if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(c) else SpeechRecognizer.createSpeechRecognizer(c)
            } catch (e: Exception) {
                fail("沒辦法啟動語音辨識：${e.message}", canRetry = onDevice)
                return
            }
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onSegmentResults(segmentResults: Bundle) {
                    take(segmentResults)
                    onProgress(progress, parts.toString())
                }

                override fun onEndOfSegmentedSession() = finish(null)

                override fun onResults(results: Bundle?) {
                    if (results != null) take(results)
                    finish(null)
                }

                override fun onError(error: Int) {
                    if (finished || cancelled) return
                    // 已經有內容：當作完成
                    if (parts.isNotBlank() && error != SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) { finish(null); return }
                    val retry = onDevice && !triedCloud && SpeechRecognizer.isRecognitionAvailable(c)
                    fail(errorText(error), canRetry = retry)
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, rate)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
            }
            try {
                sr.startListening(intent)
            } catch (e: Exception) {
                fail("語音辨識啟動失敗：${e.message}", canRetry = onDevice)
            }
        }

        private fun take(b: Bundle) {
            val list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
            val t = list.firstOrNull()?.trim().orEmpty()
            if (t.isEmpty()) return
            if (parts.isNotEmpty()) parts.append(if (t.length > 20) "\n" else "，")
            parts.append(t)
        }

        private fun fail(msg: String, canRetry: Boolean) {
            if (canRetry) {
                RecLog.i(c, "⚠ 離線辨識失敗（$msg），改用一般語音辨識")
                parts.setLength(0)
                main.post { if (!cancelled) attempt(onDevice = false) }
                return
            }
            cleanup()
            finish(msg)
        }

        private fun finish(error: String?) {
            if (finished) return
            finished = true
            main.post {
                cleanup()
                val text = parts.toString().trim()
                if (cancelled) onFinish("", null)
                else onFinish(text, if (text.isEmpty()) (error ?: "這段錄音沒有辨識出文字。") else null)
            }
        }

        private fun cleanup() {
            try { recognizer?.cancel() } catch (_: Exception) {}
            try { recognizer?.destroy() } catch (_: Exception) {}
            recognizer = null
            feeder?.interrupt()
            feeder = null
            // 關掉讀取端，卡在寫入的解碼執行緒就會結束
            try { readFd?.close() } catch (_: Exception) {}
            readFd = null
        }

        /** 用 MediaCodec 解碼成 16-bit PCM，轉成單聲道寫進 pipe */
        private fun decode(out: OutputStream, my: Int, onFormat: (Int) -> Unit) {
            val ex = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                ex.setDataSource(c, rec.uri, null)
                var track = -1
                for (i in 0 until ex.trackCount) {
                    if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; break }
                }
                if (track < 0) { main.post { fail("找不到聲音資料", false) }; return }
                ex.selectTrack(track)
                val fmt = ex.getTrackFormat(track)
                val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else rec.durationMs * 1000
                codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
                codec.configure(fmt, null, null, 0)
                codec.start()
                var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var announced = false
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                while (!outputDone && !cancelled && !finished && my == gen && !Thread.currentThread().isInterrupted) {
                    if (!inputDone) {
                        val ii = codec.dequeueInputBuffer(10_000)
                        if (ii >= 0) {
                            val buf = codec.getInputBuffer(ii)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                                ex.advance()
                            }
                        }
                    }
                    val oi = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = codec.outputFormat
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            if (!announced) { announced = true; onFormat(of.getInteger(MediaFormat.KEY_SAMPLE_RATE)) }
                        }
                        oi >= 0 -> {
                            if (!announced) { announced = true; onFormat(fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)) }
                            if (info.size > 0) {
                                val buf = codec.getOutputBuffer(oi)!!
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                val bytes = ByteArray(info.size)
                                buf.get(bytes)
                                out.write(if (channels > 1) toMono(bytes, channels) else bytes)
                                if (durUs > 0) {
                                    val pct = (info.presentationTimeUs * 100 / durUs).toInt().coerceIn(0, 99)
                                    if (pct != progress) { progress = pct; main.post { if (!finished) onProgress(pct, parts.toString()) } }
                                }
                            }
                            codec.releaseOutputBuffer(oi, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } catch (e: Exception) {
                // pipe 被關掉（取消或辨識結束）時會丟例外，這是正常的
                if (!cancelled && !finished && my == gen && progress < 5) main.post { if (my == gen) fail("讀取錄音失敗：${e.message}", false) }
            } finally {
                try { codec?.stop() } catch (_: Exception) {}
                try { codec?.release() } catch (_: Exception) {}
                try { ex.release() } catch (_: Exception) {}
                try { out.close() } catch (_: Exception) {}
            }
        }

        private fun toMono(b: ByteArray, ch: Int): ByteArray {
            val frames = b.size / (2 * ch)
            val o = ByteArray(frames * 2)
            for (f in 0 until frames) {
                var sum = 0
                for (k in 0 until ch) {
                    val i = (f * ch + k) * 2
                    sum += (b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8)
                }
                val v = sum / ch
                o[f * 2] = (v and 0xff).toByte()
                o[f * 2 + 1] = (v shr 8).toByte()
            }
            return o
        }

        private fun errorText(e: Int) = when (e) {
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "語音辨識不支援中文（台灣）。可以到「設定 → 系統 → 語言與輸入 → 語音」下載中文離線語音後再試。"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "中文語音模型還沒下載好，請連上網路稍等一下再試。"
            SpeechRecognizer.ERROR_NO_MATCH -> "這段錄音沒有辨識出文字。"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "網路有問題，沒辦法辨識。"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "語音辨識服務沒有需要的權限。"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "語音辨識正在忙，請稍後再試。"
            SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT, SpeechRecognizer.ERROR_CLIENT -> "這支手機的語音辨識不支援讀取錄音檔（錯誤 $e）。"
            else -> "語音辨識發生錯誤（代碼 $e）。"
        }
    }
}
