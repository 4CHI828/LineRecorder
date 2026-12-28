package com.chi828.callrec

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import com.k2fsa.sherpa.onnx.OfflineFireRedAsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import java.io.File
import java.io.RandomAccessFile

/**
 * 離線語音辨識（sherpa-onnx，模型見 Asr.MODELS），在獨立程序 :asr 執行：
 * 模型很吃記憶體，分開才不會影響錄音服務；用完整個程序結束，記憶體馬上還給系統。
 */
class AsrService : Service() {

    private var rec: OfflineRecognizer? = null
    private var hant: Hant? = null
    private val TAGS = Regex("<[a-z|_]{1,12}>")      // FireRed 沒聲音時會輸出 <sil>

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                Asr.LOAD -> reply?.writeString(attempt { load(data.readString()!!, data.readString()!!); "" })
                Asr.DECODE -> {
                    val path = data.readString()!!
                    val from = data.readLong()
                    val count = data.readInt()
                    reply?.writeString(attempt { "+" + decode(path, from, count) })
                }
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        }
    }

    private fun attempt(f: () -> String): String = try { f() } catch (e: Throwable) { "${e.javaClass.simpleName} ${e.message ?: ""}".trim() }

    override fun onBind(intent: Intent?): IBinder = binder

    private var loaded = ""

    /** 用完程序就會結束；上一次還沒收完就換模型時，先放掉舊的再載入 */
    @Synchronized
    private fun load(id: String, dir: String) {
        if (rec != null && loaded == id) return
        rec?.release()
        rec = null
        loaded = ""
        hant = assets.open("s2t.dat").use { Hant(it) }
        fun f(name: String) = File(dir, name).path
        val cfg = when (id) {
            "sense" -> OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(model = f("model.int8.onnx"), language = "zh", useInverseTextNormalization = true),
                tokens = f("tokens.txt"),
            )
            // 每句最多 8 秒左右，200 個字夠用；設上限是怕它停不下來
            "qwen3" -> OfflineModelConfig(
                qwen3Asr = OfflineQwen3AsrModelConfig(
                    convFrontend = f("conv_frontend.onnx"), encoder = f("encoder.int8.onnx"), decoder = f("decoder.int8.onnx"),
                    tokenizer = dir, maxNewTokens = 200,
                ),
            )
            "firered2" -> OfflineModelConfig(
                fireRedAsr = OfflineFireRedAsrModelConfig(encoder = f("encoder.int8.onnx"), decoder = f("decoder.int8.onnx")),
                tokens = f("tokens.txt"),
            )
            else -> throw IllegalStateException("不認得的模型 $id")
        }
        cfg.numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        rec = OfflineRecognizer(null, OfflineRecognizerConfig(modelConfig = cfg))
        loaded = id
    }

    /** 檔案是 16000 Hz 單聲道 16-bit；前後各補一點靜音，字頭字尾比較不會漏 */
    @Synchronized
    private fun decode(path: String, from: Long, count: Int): String {
        val r = rec ?: throw IllegalStateException("模型還沒載入")
        val bytes = ByteArray(count * 2)
        val got = RandomAccessFile(path, "r").use { f ->
            f.seek(from * 2)
            var n = 0
            while (n < bytes.size) { val k = f.read(bytes, n, bytes.size - n); if (k < 0) break; n += k }
            n / 2
        }
        val pcm = FloatArray(got + 11200)
        for (i in 0 until got) pcm[3200 + i] = ((bytes[i * 2].toInt() and 0xff) or (bytes[i * 2 + 1].toInt() shl 8)).toShort() / 32768f
        val s = r.createStream()
        return try {
            s.acceptWaveform(pcm, SpeechPrep.RATE)
            r.decode(s)
            hant!!.convert(r.getResult(s).text.replace(TAGS, "").trim()).replace('臺', '台')
        } finally {
            s.release()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
