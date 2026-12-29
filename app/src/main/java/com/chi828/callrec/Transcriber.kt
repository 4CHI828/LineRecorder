package com.chi828.callrec

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.LinearLayout
import java.io.File

/**
 * 語音轉文字（實驗）：把錄音切成小段，透過 pipe 餵給手機內建的語音辨識。
 * 需要 Android 13 以上；先用離線辨識，不行再用一般辨識。逐字稿存在 App 自己的資料夾。一般辨識可能會把聲音傳到語音服務的伺服器。
 */
object Transcriber {

    private fun dir(c: Context) = File(c.filesDir, "transcripts").apply { mkdirs() }
    private fun fileOf(c: Context, id: Long) = File(dir(c), "$id.txt")

    fun get(c: Context, id: Long): String? = fileOf(c, id).takeIf { it.exists() }?.readText()

    private class Cached(val time: Long, val len: Long, val text: String)
    private val cache = java.util.concurrent.ConcurrentHashMap<Long, Cached>()

    /** 全部的逐字稿；檔案沒變就不重讀 */
    fun all(c: Context): Map<Long, String> {
        val out = HashMap<Long, String>()
        dir(c).listFiles()?.forEach { f ->
            val id = f.nameWithoutExtension.toLongOrNull() ?: return@forEach
            val time = f.lastModified()
            val len = f.length()
            val old = cache[id]?.takeIf { it.time == time && it.len == len }
            try { out[id] = (old ?: Cached(time, len, f.readText()).also { cache[id] = it }).text } catch (_: Exception) {}
        }
        cache.keys.retainAll(out.keys)
        return out
    }

    /** 逐字稿有變動就加 1，播放列用來更新按鈕 */
    @Volatile var version = 0
        private set

    fun has(c: Context, id: Long) = fileOf(c, id).exists()

    fun delete(c: Context, id: Long) { fileOf(c, id).delete(); version++ }

    /** 錄音刪掉時：逐字稿和說話的人一起清 */
    fun clear(c: Context, id: Long) { delete(c, id); speakerFile(c, id).delete() }

    // 說話的人（見 Speakers）
    private fun speakerFile(c: Context, id: Long) = File(File(c.filesDir, "speakers").apply { mkdirs() }, "$id.txt")
    fun speakers(c: Context, id: Long): String? = speakerFile(c, id).takeIf { it.exists() }?.readText()?.takeIf { it.isNotEmpty() }
    fun setSpeakers(c: Context, id: Long, t: String) { try { speakerFile(c, id).writeText(t) } catch (_: Exception) {} }

    fun supported() = Build.VERSION.SDK_INT >= 33

    // ───────────── 介面 ─────────────

    /** 打開逐字稿；已經在看這一份就不用再開 */
    fun open(a: Activity, rec: Storage.Rec, find: String = "") {
        if (a is TranscriptActivity && a.rec.id == rec.id) return
        TranscriptActivity.open(a, rec, find)
    }

    /** 存下修改過的逐字稿 */
    fun save(c: Context, id: Long, text: String): Boolean = try {
        val f = fileOf(c, id)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(f).also { version++ }
    } catch (_: Exception) {
        false
    }

    /** model = 指定用哪個離線模型；null 就用平常選的 */
    fun start(a: Activity, rec: Storage.Rec, model: Asr.Model? = null, onDone: () -> Unit) {
        if (!BuildConfig.OFFLINE_ASR) { startBuiltIn(a, rec, onDone); return }
        val m = model ?: Asr.current(a)
        if (m != null) run(a, rec, m, onDone) else ModelDialog.show(a) { startBuiltIn(a, rec, onDone) }
    }

    private fun startBuiltIn(a: Activity, rec: Storage.Rec, onDone: () -> Unit) {
        val instead = if (BuildConfig.OFFLINE_ASR) "請改用離線模型。" else "可以到「設定 → 關於 → App 版本」換成含離線語音的完整版。"
        val msg = when {
            !supported() -> "手機內建的語音轉文字需要 Android 13 以上，$instead"
            !SpeechRecognizer.isRecognitionAvailable(a) && !SpeechRecognizer.isOnDeviceRecognitionAvailable(a) ->
                "這支手機找不到語音辨識服務，$instead"
            else -> null
        }
        if (msg != null) AlertDialog.Builder(a).setMessage(msg).setPositiveButton("知道了", null).show() else run(a, rec, null, onDone)
    }

    /** 這次的結果不完整、而且原本就有逐字稿：保留原本的 */
    private fun keepsOld(complete: Boolean, text: String, old: String?) = !complete && text.isNotBlank() && !old.isNullOrBlank()

    /** 離線辨識一次只能一個：同一個辨識程序只裝得下一個模型 */
    private val offlineTurn = java.util.concurrent.Semaphore(1)

    /** 正在轉的錄音；同一份不能同時轉兩次，會寫到同一個暫存檔。只在主執行緒用 */
    private val busy = HashSet<Long>()

    private fun run(a: Activity, rec: Storage.Rec, model: Asr.Model?, onDone: () -> Unit) {
        if (!busy.add(rec.id)) {
            Toast.makeText(a, "這通正在背景轉文字，轉好就會出現「逐字稿」", Toast.LENGTH_LONG).show()
            return
        }
        val pad = (20 * a.resources.displayMetrics.density).toInt()
        val status = TextView(a).apply { text = "準備中…"; textSize = 15f; setTextColor(Ui.text(a)) }
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        val time = TextView(a).apply { textSize = 13f; setTextColor(Ui.muted(a)) }
        val preview = TextView(a).apply { textSize = 13f; setTextColor(Ui.text(a)); maxLines = 6; setPadding(0, pad / 2, 0, 0) }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(status); addView(bar); addView(time); addView(preview)
        }
        val job = Job(a.applicationContext, rec, model)
        val dlg = AlertDialog.Builder(a)
            .setTitle("轉成文字（實驗）")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("停止") { _, _ -> job.cancel() }
            .show()
        dlg.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        job.onUpdate = {
            bar.progress = (job.fraction * 1000).toInt()
            status.text = job.status
            time.text = job.timeText()
            val p = job.preview()
            if (p.isNotBlank()) preview.text = p.takeLast(200)
        }
        job.onFinish = { raw, error, complete ->
            busy -= rec.id
            val text = FixWords.apply(a, raw)
            try { dlg.dismiss() } catch (_: Exception) {}
            val who = RecInfo.callerOf(rec.name)
            // 只轉了一部分時，不能蓋掉原本的逐字稿（可能是完整的，或改過字）
            val keepOld = keepsOld(complete, text, get(a, rec.id))
            val saved = text.isNotBlank() && !keepOld && save(a, rec.id, text)
            val used = "${job.engine}，花了 ${fmtDur(job.elapsed())}"
            RecLog.i(a, when {
                error != null -> "⚠ 轉成文字失敗（$used）：$error" + if (keepOld) "；原本的逐字稿沒有動" else if (saved) "；已存下前面轉好的部分" else ""
                keepOld -> "轉成文字停在一半（$used），原本的逐字稿沒有動：$who"
                text.isBlank() -> "已停止轉成文字：$who"
                !saved -> "⚠ 逐字稿存不進去，手機空間可能不足"
                !complete -> "逐字稿只轉了一部分：$who（${text.length} 字，$used）"
                else -> "逐字稿完成：$who（${text.length} 字，$used）"
            })
            if (!a.isFinishing && !a.isDestroyed) when {
                keepOld -> AlertDialog.Builder(a).setTitle(if (error != null) "轉到一半中斷了" else "只轉了一部分")
                    .setMessage((if (error != null) "$error\n\n" else "") + "原本的逐字稿沒有動。要改用這次轉好的前面部分嗎？原本的會被蓋掉。")
                    .setPositiveButton("保留原本的", null)
                    .setNegativeButton("改用這次的") { _, _ ->
                        if (save(a, rec.id, text)) { onDone(); open(a, rec) }
                        else Toast.makeText(a, "存不進去，手機空間可能不足", Toast.LENGTH_LONG).show()
                    }.show()
                saved && error != null -> {
                    onDone()
                    AlertDialog.Builder(a).setTitle("轉到一半中斷了").setMessage("$error\n\n前面轉好的部分已經存下來。")
                        .setPositiveButton("看逐字稿") { _, _ -> open(a, rec) }.setNegativeButton("關閉", null).show()
                }
                saved -> { onDone(); open(a, rec) }
                text.isNotBlank() -> AlertDialog.Builder(a).setTitle("逐字稿存不進去")
                    .setMessage("手機空間可能不足。先複製起來才不會不見，清出空間後再轉一次。")
                    .setPositiveButton("複製文字") { _, _ ->
                        a.getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("逐字稿", text))
                    }
                    .setNegativeButton("關閉", null).show()
                error != null -> AlertDialog.Builder(a).setTitle("沒辦法轉成文字").setMessage(error)
                    .setPositiveButton("知道了", null).show()
                else -> Toast.makeText(a, "已停止", Toast.LENGTH_SHORT).show()
            }
        }
        job.begin()
    }

    // ───────────── 實際辨識 ─────────────

    /**
     * 先轉成 16000 Hz 並把小聲的一方拉高，再從停頓的地方切成一句一句辨識。
     * 有些手機的辨識程式會中途停住不回應，所以每段都有時間限制：先放慢再試一次，還是不行就跳過。
     * 除了準備聲音和餵資料，其他都在主執行緒。
     */
    private class Job(val c: Context, val rec: Storage.Rec, val model: Asr.Model?) {
        private val offline = model != null
        private val main = Handler(Looper.getMainLooper())
        var onUpdate: () -> Unit = {}
        /** 文字、錯誤、是不是整段都轉完了 */
        var onFinish: (String, String?, Boolean) -> Unit = { _, _, _ -> }
        var engine = "準備聲音"
        var status = "準備聲音…"
        @Volatile var fraction = 0f

        private val began = System.currentTimeMillis()
        // 每次用不同的檔名：停止後馬上重轉時，舊的那次可能還在收尾
        private val pcm = File(c.cacheDir, "speech_${rec.id}_$began.pcm")
        private val pcmLv = File(pcm.path + ".lv")
        private var speechBegan = 0L
        private var parts: List<SpeechPrep.Part> = emptyList()
        private var gains = FloatArray(0)
        private var levels = FloatArray(0)    // 放大後的音量
        private var who: String? = null       // 每 0.1 秒是誰在講話
        private var raw = FloatArray(0)       // 原始音量
        private var retriedEmpty = -1         // 哪一段因為沒有結果重試過
        private var gaps = 0                  // 有人說話但沒有辨識出來的段數
        private val texts = java.util.TreeMap<Long, String>()     // 開始時間 → 文字
        private var index = 0
        private var doneMs = 0L
        private var totalMs = 1L
        private var skipped = 0
        private val missed = ArrayList<SpeechPrep.Part>()     // 第一輪沒有辨識出來的，最後再補一次
        private var second = false
        private var fails = 0                 // 連續幾段沒有回應或出錯
        private var lastError = ""

        private var onDevice = false
        private var slow = false              // 辨識程式跟不上時改用正常速度餵
        private var sr: SpeechRecognizer? = null
        private var readFd: ParcelFileDescriptor? = null
        @Volatile private var session = 0     // 第幾次辨識；舊的回呼一律不理
        @Volatile private var fedMs = 0L      // 這一段餵到哪
        private var partial = ""
        private val heard = StringBuilder()   // 這一段已經確定的文字
        private var lastSign = 0L             // 最後一次有動靜
        @Volatile private var over = false

        fun elapsed() = System.currentTimeMillis() - began

        fun timeText(): String {
            val used = "已經 ${fmtDur(elapsed())}"
            if (speechBegan == 0L) return used
            val did = doneMs + fedMs
            if (did < (if (offline) 3000 else 8000)) return "$used · 計算剩餘時間中…"
            val left = (System.currentTimeMillis() - speechBegan) * (totalMs - did).coerceAtLeast(0) / did
            return "$used · 大約還要 ${fmtDur(left + 1000)}"
        }

        fun preview() = (texts.values.joinToString("\n") + "\n" + heard + partial).trim()

        private val tick = object : Runnable {
            override fun run() {
                if (over) return
                if (speechBegan > 0) {
                    fraction = ((doneMs + fedMs).toFloat() / totalMs).coerceIn(0f, 1f)
                    status = "第 ${minOf(index + 1, parts.size)}／${parts.size} 段（$engine）" + (if (second) " · 補漏掉的" else "") + if (skipped > 0) " · 跳過 $skipped 段" else ""
                    // 12 秒完全沒動靜：當作卡住
                    if (!offline && System.currentTimeMillis() - lastSign > 12_000) partFailed("沒有回應")
                }
                if (!over) { onUpdate(); main.postDelayed(this, 500) }
            }
        }

        fun begin() {
            main.post(tick)
            Thread {
                try {
                    prepare()
                    if (offline) { runOffline(); return@Thread }
                    main.post {
                        if (over) return@post
                        if (parts.none { it.speech }) { finish("這段錄音沒有聲音，沒辦法轉成文字。"); return@post }
                        onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(c)
                        startEngine()
                    }
                } catch (e: Exception) {
                    main.post { finish("讀取錄音失敗：${e.message}") }
                } finally {
                    if (over) wipe()
                }
            }.start()
        }

        private fun wipe() { pcm.delete(); pcmLv.delete() }

        private fun prepare() {
            // 以前中途被關掉留下的
            c.cacheDir.listFiles { f -> f.name.startsWith("speech_") && System.currentTimeMillis() - f.lastModified() > 6 * 3_600_000L }?.forEach { it.delete() }
            var rs: SpeechPrep.Resampler? = null
            val meter = Leveler.Meter(SpeechPrep.RATE)
            pcm.outputStream().buffered(65536).use { out ->
                Louder.decode(c, rec.uri, { fraction = it / 100f }, { over }) { s, len, rate ->
                    val o = (rs ?: SpeechPrep.Resampler(rate).also { rs = it }).process(s, len)
                    meter.add(o, o.size)
                    out.write(bytes(o, o.size))
                }
            }
            if (over) return
            val lv = meter.levels()
            gains = meter.finish()
            levels = FloatArray(lv.size) { lv[it] * gains.getOrElse(it) { 1f } }
            raw = lv
            parts = SpeechPrep.sentences(levels, raw)
            who = speakers(c, rec.id)
            who?.let { parts = Speakers.split(parts, it) }
            if (offline) level()
            totalMs = parts.filter { it.speech }.sumOf { it.ms }.coerceAtLeast(1)
        }

        /** 把暫存檔換成放大過的（小聲的一方拉高） */
        private fun level() {
            val out = pcmLv
            val ap = Leveler.Applier(SpeechPrep.RATE, gains)
            val s = ShortArray(8192)
            pcm.inputStream().buffered(65536).use { i -> out.outputStream().buffered(65536).use { o ->
                while (true) { val n = FarDsp.readShorts(i, s); if (n == 0) break; ap.apply(s, n); o.write(bytes(s, n)) }
            } }
            if (!out.renameTo(pcm)) throw IllegalStateException("無法寫入暫存檔")
        }

        /** 離線模型：在背景一句一句轉，跟辨識程序要結果 */
        private fun runOffline() {
            if (over) return
            if (parts.isEmpty()) { main.post { finish("這段錄音沒有聲音，沒辦法轉成文字。") }; return }
            main.post { engine = model!!.name.substringBefore('（'); status = "載入模型…"; fraction = 0f }
            // 上一個停止後要等它收尾
            while (!offlineTurn.tryAcquire(300, java.util.concurrent.TimeUnit.MILLISECONDS)) if (over) return
            val client = try { Asr.Client(c, model!!) } catch (e: Exception) { offlineTurn.release(); throw e }
            try {
                client.load()
                main.post { speechBegan = System.currentTimeMillis() }
                val perBlock = SpeechPrep.RATE / 100
                for ((i, p) in parts.withIndex()) {
                    if (over) return
                    val t = client.decode(pcm, p.from.toLong() * perBlock, (p.to - p.from) * perBlock)
                    main.post {
                        if (over) return@post
                        // 只有標點符號：雜音，不算
                        if (t.any { it.isLetterOrDigit() }) put(p, t)
                        doneMs += p.ms
                        index = i + 1
                    }
                }
                main.post { finish(null) }
            } catch (e: Exception) {
                main.post { finish("離線模型出錯：${e.message}") }
            } finally {
                client.close()
                offlineTurn.release()
            }
        }

        private fun bytes(s: ShortArray, n: Int) = ByteArray(n * 2).also { b ->
            for (i in 0 until n) { b[i * 2] = s[i].toByte(); b[i * 2 + 1] = (s[i].toInt() shr 8).toByte() }
        }

        private fun startEngine() {
            engine = if (onDevice) "手機離線辨識" else "一般語音辨識"
            fraction = 0f
            index = 0
            doneMs = 0
            fails = 0
            skipped = 0
            slow = false
            retriedEmpty = -1
            gaps = 0
            missed.clear()
            second = false
            texts.clear()
            speechBegan = System.currentTimeMillis()
            startPart(0)
        }

        /** 開始辨識第 index 段 */
        private fun startPart(fromMs: Long) {
            while (index < parts.size && !parts[index].speech) index++
            if (index >= parts.size) {
                if (second || missed.isEmpty()) { finish(null); return }
                // 第二輪：漏掉的段落切小、用正常速度再聽一次
                second = true
                slow = true
                fails = 0
                skipped = 0
                gaps = 0
                val again = missed.flatMap { SpeechPrep.sentences(levels, raw, it.from, it.to) }
                RecLog.d(c, "回頭補 ${missed.size} 段沒有辨識出來的（切成 ${again.size} 句）")
                missed.clear()
                if (again.isEmpty()) { finish(null); return }
                parts = parts + again
                totalMs += again.sumOf { it.ms }
            }
            if (fromMs == 0L) heard.setLength(0)
            partial = ""
            fedMs = fromMs
            lastSign = System.currentTimeMillis()
            val my = ++session
            val part = parts[index]
            try {
                val pipe = ParcelFileDescriptor.createPipe()
                readFd = pipe[0]
                val r = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(c) else SpeechRecognizer.createSpeechRecognizer(c)
                sr = r
                r.setRecognitionListener(Listener(my))
                r.startListening(intent(pipe[0]))
                val pace = if (slow) 1.0 else 1.5
                Thread { feed(ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]), part, fromMs, my, pace) }.start()
            } catch (e: Exception) {
                partFailed("${e.javaClass.simpleName} ${e.message ?: ""}")
            }
        }

        private fun intent(fd: ParcelFileDescriptor) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, c.packageName)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, fd)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SpeechPrep.RATE)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
        }

        /** 照固定速度餵一段聲音，最後補一點靜音讓辨識程式知道說完了 */
        private fun feed(out: ParcelFileDescriptor.AutoCloseOutputStream, part: SpeechPrep.Part, fromMs: Long, my: Int, pace: Double) {
            try {
                out.use { o ->
                    java.io.RandomAccessFile(pcm, "r").use { f ->
                        val perMs = SpeechPrep.RATE / 1000
                        val first = (part.startMs + fromMs) * perMs
                        f.seek(first * 2)
                        var left = (part.ms - fromMs) * perMs
                        val ap = Leveler.Applier(SpeechPrep.RATE, gains, first)
                        val s = ShortArray(1600)                       // 0.1 秒
                        val ins = java.io.FileInputStream(f.fd)
                        val t0 = android.os.SystemClock.elapsedRealtime()
                        var sent = 0L
                        o.write(ByteArray(SpeechPrep.RATE * 2 / 5))         // 先給 0.2 秒靜音，第一個字才不會被吃掉
                        while (left > 0 && my == session && !over) {
                            val n = minOf(FarDsp.readShorts(ins, s).toLong(), left).toInt()
                            if (n == 0) break
                            ap.apply(s, n)
                            o.write(bytes(s, n))
                            left -= n
                            sent += n / perMs
                            if (my == session) { fedMs = fromMs + sent; lastSign = System.currentTimeMillis() }
                            val wait = (sent / pace).toLong() - (android.os.SystemClock.elapsedRealtime() - t0)
                            if (wait > 0) Thread.sleep(wait)
                        }
                        if (my == session && !over) o.write(ByteArray(SpeechPrep.RATE))      // 0.5 秒靜音
                    }
                }
            } catch (_: Exception) {
                // 辨識程式先關掉了：結果由回呼處理
            }
        }

        private inner class Listener(val my: Int) : RecognitionListener {
            private fun live() = my == session && !over
            private fun first(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
            private fun take(b: Bundle?) {
                // 最後結果是空的，或比畫面上已經出現的少很多：用畫面上的
                val t = first(b).let { if (partial.length > it.length * 3 / 2) partial else it }
                if (t.isNotEmpty()) { if (heard.isNotEmpty()) heard.append("，"); heard.append(t); partial = "" }
            }

            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                if (!live()) return
                lastSign = System.currentTimeMillis()
                first(partialResults).let { if (it.isNotEmpty()) partial = it }
            }
            override fun onSegmentResults(segmentResults: Bundle) {
                if (live()) { lastSign = System.currentTimeMillis(); take(segmentResults) }
            }
            override fun onEndOfSegmentedSession() { if (live()) partDone() }
            override fun onResults(results: Bundle?) {
                if (!live()) return
                take(results)
                partDone()
            }
            override fun onError(error: Int) {
                if (!live()) return
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) partDone()
                else partFailed(errorText(error))
            }
        }

        private fun close() {
            session++
            try { sr?.cancel() } catch (_: Exception) {}
            try { sr?.destroy() } catch (_: Exception) {}
            sr = null
            // 關掉讀取端，卡在寫入的執行緒就會結束
            try { readFd?.close() } catch (_: Exception) {}
            readFd = null
        }

        /** 記下一句，知道是誰講的就標出來 */
        private fun put(p: SpeechPrep.Part, text: String) {
            // 電話開頭的「喂」常被寫成「餵」
            val t = text.replace(Regex("餵{2,}")) { "喂".repeat(it.value.length) }.replace(Regex("^餵(?=[，。,？?！! ]|$)"), "喂")
            texts[p.startMs] = when (who?.let { Speakers.who(it, p.startMs, p.startMs + p.ms) }) {
                Speakers.ME -> "我：$t"
                Speakers.OTHER -> "${RecName.person(rec.name) ?: "對方"}：$t"
                else -> t
            }
        }

        /** 把這一段目前的文字存起來 */
        private fun keep() {
            val t = (heard.toString() + (if (heard.isNotEmpty() && partial.isNotEmpty()) "，" else "") + partial).trim()
            if (t.isNotEmpty()) put(parts[index], t)
            heard.setLength(0)
            partial = ""
        }

        private fun nextPart(delay: Long) {
            doneMs += parts[index].ms
            fedMs = 0
            index++
            lastSign = System.currentTimeMillis() + delay
            main.postDelayed({ if (!over) startPart(0) }, delay)
        }

        private fun partDone() {
            close()
            fails = 0
            if (heard.isEmpty() && partial.isEmpty() && parts[index].ms >= 700) {
                // 明明有人說話卻沒有字：再聽一次，還是沒有就記下來
                if (retriedEmpty != index) { retriedEmpty = index; retry(200); return }
                gaps++
                if (!second) missed += parts[index]
            }
            keep()
            nextPart(150)
        }

        private fun partFailed(why: String) {
            close()
            lastError = why
            RecLog.d(c, "轉文字第 ${index + 1} 段（$engine${if (slow) "，慢速" else ""}）：$why")
            val gotAny = heard.isNotEmpty() || partial.isNotEmpty()
            when {
                gotAny -> { keep(); fails = 0; nextPart(500) }              // 有一部分文字就留著
                texts.isEmpty() && onDevice && fails >= (if (why == "沒有回應") 1 else 0) && SpeechRecognizer.isRecognitionAvailable(c) -> {
                    RecLog.i(c, "⚠ 手機離線辨識不能用（$why），改用一般語音辨識")
                    onDevice = false
                    lastSign = System.currentTimeMillis()
                    main.postDelayed({ if (!over) startEngine() }, 500)
                }
                !slow -> { slow = true; fails++; retry() }                  // 放慢再試一次
                else -> {
                    skipped++
                    fails++
                    if (!second) missed += parts[index]
                    if (fails >= 4) finish("$why\n\n這支手機的$engine 可能不支援讀取錄音檔。") else nextPart(800)
                }
            }
        }

        private fun retry(delay: Long = 800) {
            fedMs = 0
            lastSign = System.currentTimeMillis() + delay
            main.postDelayed({ if (!over) startPart(0) }, delay)
        }

        fun cancel() {
            if (over) return
            if (speechBegan > 0 && index < parts.size) keep()
            finish(null)
        }

        private fun finish(error: String?) {
            if (over) return
            val complete = speechBegan > 0 && index >= parts.size
            over = true
            close()
            Thread { wipe() }.start()
            val body = texts.entries.joinToString("\n") { "[${fmtDur(it.key)}] ${it.value}" }
            val note = listOfNotNull(
                if (!complete) "只轉了前面一部分" else null, if (skipped + gaps > 0) "有 ${skipped + gaps} 段聽不出內容" else null
            ).joinToString("，")
            val text = if (body.isEmpty() || note.isEmpty()) body else "$body\n\n（$note）"
            onFinish(text, error ?: if (complete && body.isEmpty()) "這段錄音沒有辨識出文字。${if (skipped > 0) "\n$lastError" else ""}" else null, complete)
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
