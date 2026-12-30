package com.chi828.callrec

import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaPlayer
import android.media.audiofx.DynamicsProcessing
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 全 App 共用一個播放器：切換分頁時繼續播放，每個分頁底部都有播放列。
 */
object PlayerHub {
    private var player: MediaPlayer? = null
    var rec: Storage.Rec? = null
        private set
    var title: String = ""
        private set
    var wave: FloatArray? = null
        private set
    private var silent: List<Pair<Long, Long>> = emptyList()
    var marks: List<Long> = emptyList()
        private set
    /** 每次播放或停止就加 1；背景分析看到變了就不用再算 */
    @Volatile private var turn = 0
    /** 最近分析過的 30 通（只在主執行緒用） */
    private val analyzed = object : LinkedHashMap<String, Pair<FloatArray, List<Pair<Long, Long>>>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<FloatArray, List<Pair<Long, Long>>>>?) = size > 30
    }
    private var tickKey = ""
    private var enhancer: android.media.audiofx.AudioEffect? = null
    var skippedMs = 0L
        private set

    val speeds = listOf(1.0f, 1.25f, 1.5f, 2.0f)
    var speedIdx = 0
        private set

    private val listeners = LinkedHashSet<() -> Unit>()
    private val h = Handler(Looper.getMainLooper())

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() { listeners.toList().forEach { it() } }

    val active: Boolean get() = player != null
    val isPlaying: Boolean get() = try { player?.isPlaying == true } catch (_: Exception) { false }
    val position: Int get() = try { player?.currentPosition ?: 0 } catch (_: Exception) { 0 }
    val duration: Int get() = try { player?.duration ?: 0 } catch (_: Exception) { 0 }
    fun isCurrent(uri: Uri) = rec?.uri == uri

    fun play(c: Context, r: Storage.Rec, displayTitle: String) {
        if (isCurrent(r.uri)) { toggle(); return }
        stop()
        val app = c.applicationContext
        try {
            val mp = MediaPlayer()
            mp.setDataSource(app, r.uri)
            mp.setOnCompletionListener {
                try { it.seekTo(0) } catch (_: Exception) {}
                changed()
            }
            mp.prepare()
            mp.start()
            player = mp
            rec = r
            title = displayTitle
            skippedMs = 0L
            wave = null
            silent = emptyList()
            marks = Meta.marks(app, r.id)
            applySpeed()
            applyBoost(app)
        } catch (e: Exception) {
            Toast.makeText(c, "無法播放：${e.message}", Toast.LENGTH_SHORT).show()
            stop()
            return
        }
        // 背景分析：聲波圖＋靜音段落。聽過的直接用上次的結果
        val key = "${r.id}|${r.size}"
        val known = analyzed[key]
        if (known != null) {
            wave = known.first
            silent = known.second
        } else {
            val my = turn
            Thread {
                val lv = Media.levels(app, r.uri) { my != turn } ?: return@Thread
                val res = Media.waveBins(lv) to Media.silentRanges(lv)
                h.post {
                    analyzed[key] = res
                    if (my == turn) {
                        wave = res.first
                        silent = res.second
                        changed()
                    }
                }
            }.start()
        }
        h.removeCallbacks(tick)
        h.post(tick)
        changed()
    }

    fun toggle() {
        val p = player ?: return
        try { if (p.isPlaying) p.pause() else p.start() } catch (_: Exception) {}
        changed()
    }

    fun stop() {
        turn++
        h.removeCallbacks(tick)
        try { enhancer?.release() } catch (_: Exception) {}
        enhancer = null
        marks = emptyList()
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
        rec = null
        wave = null
        silent = emptyList()
        changed()
    }

    fun seekTo(ms: Int) {
        try { player?.seekTo(ms.coerceIn(0, duration)) } catch (_: Exception) {}
        changed()
    }

    fun jump(deltaMs: Int) = seekTo(position + deltaMs)

    /** 在目前播放位置加書籤，回傳位置（毫秒） */
    fun addMarkHere(c: Context): Long {
        val r = rec ?: return -1
        val at = position.toLong()
        Meta.addMark(c, r.id, at)
        marks = Meta.marks(c, r.id)
        changed()
        return at
    }

    fun removeMark(c: Context, ms: Long) {
        val r = rec ?: return
        Meta.removeMark(c, r.id, ms)
        marks = Meta.marks(c, r.id)
        changed()
    }

    /** 小聲放大：只把小聲的部分拉高，大聲的維持差不多（不改原始檔） */
    fun applyBoost(c: Context) {
        val p = player ?: return
        try {
            val e = enhancer ?: if (Prefs.boost(c)) makeBooster(p.audioSessionId).also { enhancer = it } else return
            e.enabled = Prefs.boost(c)
        } catch (e: Exception) {
            RecLog.d(c, "放大無法啟用：${e.message}")
        }
    }

    private fun makeBooster(session: Int): android.media.audiofx.AudioEffect = try {
        val cfg = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION, 1, false, 0, true, 1, false, 0, true
        ).build()
        DynamicsProcessing(0, session, cfg).apply {
            // -45 dB 的小聲 → 約 -17 dB；-12 dB 的大聲 → 約 -11 dB；比 -70 dB 還小的雜音不放大
            setMbcBandAllChannelsTo(0, DynamicsProcessing.MbcBand(true, 20000f, 5f, 150f, 6f, -45f, 6f, -70f, 3f, 0f, 28f))
            setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -2f, 0f))
        }
    } catch (_: Exception) {
        // 手機不支援時用整段加大
        android.media.audiofx.LoudnessEnhancer(session).apply { setTargetGain(2000) }
    }

    fun cycleSpeed() {
        speedIdx = (speedIdx + 1) % speeds.size
        applySpeed()
        changed()
    }

    fun speedLabel() = "${speeds[speedIdx].toString().removeSuffix(".0")}×"

    private fun applySpeed() {
        val p = player ?: return
        try {
            val wasPlaying = p.isPlaying
            p.playbackParams = p.playbackParams.setSpeed(speeds[speedIdx])
            if (!wasPlaying) p.pause()
        } catch (_: Exception) {
        }
    }

    /** 每 0.25 秒：跳過靜音、更新畫面 */
    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            try {
                val ctxSkip = skipEnabled
                if (ctxSkip && p.isPlaying) {
                    val pos = p.currentPosition.toLong()
                    val r = silent.firstOrNull { pos >= it.first && pos < it.second - 400 }
                    if (r != null) {
                        p.seekTo((r.second - 200).toInt())
                        skippedMs += r.second - 200 - pos
                    }
                }
            } catch (_: Exception) {
            }
            // 暫停中什麼都沒變就不用重畫；逐字稿有變動時要更新按鈕
            val now = "$isPlaying|$position|${Transcriber.version}"
            if (now != tickKey) { tickKey = now; changed() }
            h.postDelayed(this, 250)
        }
    }

    /** 跳過靜音開關（由畫面設定，存在 Prefs） */
    var skipEnabled = false

    fun silentCount() = silent.size
    fun silentTotalSec() = silent.sumOf { it.second - it.first } / 1000
}

/** 聲波圖：已播放的部分用主色，點一下或拖動就跳到那個位置 */
class WaveView(c: Context) : View(c) {
    var bins: FloatArray? = null
        set(v) { field = v; invalidate() }
    var progress = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var onSeek: ((Float) -> Unit)? = null
    /** 書籤位置（0～1） */
    var marks: FloatArray = FloatArray(0)
        set(v) { field = v; invalidate() }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ORANGE }

    private val played = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rest = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        played.color = Ui.GREEN
        rest.color = Ui.border(context)
        val w = width.toFloat()
        val hgt = height.toFloat()
        val b = bins
        if (b == null || b.isEmpty()) {
            // 還在分析：畫一條進度線
            val y = hgt / 2
            rect.set(0f, y - 2, w, y + 2); canvas.drawRoundRect(rect, 2f, 2f, rest)
            rect.set(0f, y - 2, w * progress, y + 2); canvas.drawRoundRect(rect, 2f, 2f, played)
            drawMarks(canvas, w, hgt)
            return
        }
        drawBars(canvas, b, w, hgt)
        drawMarks(canvas, w, hgt)
    }

    private fun drawMarks(canvas: Canvas, w: Float, hgt: Float) {
        val r = hgt / 9
        for (m in marks) {
            val x = (w * m).coerceIn(r, w - r)
            canvas.drawRect(x - 1.5f, r, x + 1.5f, hgt, markPaint)
            canvas.drawCircle(x, r, r, markPaint)
        }
    }

    private fun drawBars(canvas: Canvas, b: FloatArray, w: Float, hgt: Float) {
        val n = b.size
        val step = w / n
        val bw = (step * 0.6f).coerceAtLeast(1.5f)
        for (i in 0 until n) {
            val bh = (hgt * b[i]).coerceAtLeast(3f)
            val x = i * step + (step - bw) / 2
            rect.set(x, (hgt - bh) / 2, x + bw, (hgt + bh) / 2)
            canvas.drawRoundRect(rect, bw / 2, bw / 2, if ((i + 0.5f) / n <= progress) played else rest)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                progress = (e.x / width.coerceAtLeast(1))
                return true
            }
            MotionEvent.ACTION_UP -> {
                onSeek?.invoke((e.x / width.coerceAtLeast(1)).coerceIn(0f, 1f))
                performClick()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean = super.performClick()
}

/**
 * 每個分頁底部的播放列。full = true 時多一排完整控制（錄音分頁用）。
 */
class PlayerBar(
    private val act: BaseActivity,
    private val full: Boolean,
    private val onClip: ((Storage.Rec) -> Unit)? = null,
) : LinearLayout(act) {

    private val titleView = TextView(act)
    private val timeView = TextView(act)
    private val wave = WaveView(act)
    private val playBtn = ImageButton(act)
    private val speedView = TextView(act)
    private val textBtn = TextView(act)
    private var textKey = ""
    private var shownIcon = 0
    private var skipBtn: TextView? = null
    private var boostBtn: TextView? = null
    private var marksRow: LinearLayout? = null
    private var marksScroll: android.widget.HorizontalScrollView? = null
    private var shownMarks: List<Long> = listOf(-1L)
    private val listener: () -> Unit = { refresh() }

    init {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Ui.surface(act))
        setPadding(dp(12), dp(8), dp(12), dp(8))
        visibility = View.GONE

        val top = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        playBtn.apply {
            background = null
            setPadding(0, 0, dp(6), 0)
            setOnClickListener { PlayerHub.toggle() }
        }
        top.addView(playBtn, LinearLayout.LayoutParams(dp(40), dp(40)))
        val mid = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        titleView.apply { textSize = 13.5f; maxLines = 1; setTypeface(typeface, Typeface.BOLD); setTextColor(Ui.text(act)) }
        timeView.apply { textSize = 11.5f; setTextColor(Ui.muted(act)) }
        mid.addView(titleView)
        mid.addView(timeView)
        top.addView(mid)
        textBtn.apply {
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(5), dp(10), dp(5))
            compoundDrawablePadding = dp(3)
            setOnClickListener { onText() }
        }
        top.addView(textBtn, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        speedView.apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.GREEN)
            setPadding(dp(10), dp(8), dp(6), dp(8))
            setOnClickListener { PlayerHub.cycleSpeed() }
        }
        top.addView(speedView)
        top.addView(iconBtn(R.drawable.ic_close) { PlayerHub.stop() })
        addView(top)

        wave.onSeek = { f -> PlayerHub.seekTo((PlayerHub.duration * f).toInt()) }
        addView(wave, LinearLayout.LayoutParams(-1, dp(34)).apply { topMargin = dp(4) })

        if (full) {
            val ctl = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            ctl.addView(iconBtn(R.drawable.ic_rewind) { PlayerHub.jump(-10_000) }, weighted())
            ctl.addView(iconBtn(R.drawable.ic_forward) { PlayerHub.jump(10_000) }, weighted())
            val sk = TextView(act).apply {
                gravity = Gravity.CENTER
                textSize = 12.5f
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener { toggleSkip() }
            }
            skipBtn = sk
            ctl.addView(sk, weighted(1.5f))
            val bo = TextView(act).apply {
                gravity = Gravity.CENTER
                textSize = 12.5f
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener { toggleBoost() }
            }
            boostBtn = bo
            ctl.addView(bo, weighted(1.1f))
            ctl.addView(iconBtn(R.drawable.ic_bookmark_add) {
                val at = PlayerHub.addMarkHere(act)
                if (at >= 0) Toast.makeText(act, "已加書籤 ${fmtDur(at)}", Toast.LENGTH_SHORT).show()
            }, weighted())
            if (onClip != null) ctl.addView(iconBtn(R.drawable.ic_cut) { PlayerHub.rec?.let { onClip?.invoke(it) } }, weighted())
            ctl.addView(iconBtn(R.drawable.ic_stop) { PlayerHub.stop() }, weighted())
            addView(ctl, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })

            // 書籤：點一下跳過去，長按刪除
            val mr = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            marksRow = mr
            val sc = android.widget.HorizontalScrollView(act).apply {
                isHorizontalScrollBarEnabled = false
                visibility = View.GONE
                addView(mr)
            }
            marksScroll = sc
            addView(sc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        }
        PlayerHub.skipEnabled = Prefs.skipSilence(act)
    }

    private fun dp(v: Int) = Ui.dp(act, v)
    private fun weighted(w: Float = 1f) = LinearLayout.LayoutParams(0, dp(40), w)

    private fun iconBtn(res: Int, onClick: () -> Unit) = ImageButton(act).apply {
        setImageDrawable(Ui.drawable(act, res, Ui.muted(act), 22))
        val ta = act.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
        background = ta.getDrawable(0)
        ta.recycle()
        setOnClickListener { onClick() }
    }

    /** 轉成文字；已經轉過就直接看 */
    private fun onText() {
        val r = PlayerHub.rec ?: return
        val done = { act.onTranscriptChanged(); refresh() }
        if (Transcriber.has(act, r.id)) { Transcriber.open(act, r); return }
        if (PlayerHub.isPlaying) PlayerHub.toggle()
        Transcriber.start(act, r, onDone = done)
    }

    private fun toggleBoost() {
        val on = !Prefs.boost(act)
        Prefs.setBoost(act, on)
        PlayerHub.applyBoost(act)
        Toast.makeText(act, if (on) "小聲放大：開，只拉高小聲的部分" else "小聲放大：關", Toast.LENGTH_SHORT).show()
        refresh()
    }

    private fun renderMarks() {
        val list = PlayerHub.marks
        if (list == shownMarks) return
        shownMarks = list
        val row = marksRow ?: return
        row.removeAllViews()
        marksScroll?.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        for (ms in list) {
            row.addView(TextView(act).apply {
                text = fmtDur(ms)
                textSize = 12.5f
                setTextColor(Ui.ORANGE)
                background = Ui.rounded(act, Ui.tint(act, Ui.ORANGE, 40), 12)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setCompoundDrawablesRelative(Ui.drawable(act, R.drawable.ic_bookmark, Ui.ORANGE, 13), null, null, null)
                compoundDrawablePadding = dp(3)
                setOnClickListener { PlayerHub.seekTo(ms.toInt()) }
                setOnLongClickListener {
                    PlayerHub.removeMark(act, ms)
                    Toast.makeText(act, "已刪除書籤 ${fmtDur(ms)}", Toast.LENGTH_SHORT).show()
                    true
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
    }

    private fun toggleSkip() {
        val on = !Prefs.skipSilence(act)
        Prefs.setSkipSilence(act, on)
        PlayerHub.skipEnabled = on
        val msg = if (on) {
            if (PlayerHub.silentCount() > 0) "會跳過 ${PlayerHub.silentCount()} 段靜音（共 ${PlayerHub.silentTotalSec()} 秒）"
            else "播放時會自動跳過超過 1.5 秒的靜音"
        } else "不跳過靜音"
        Toast.makeText(act, msg, Toast.LENGTH_SHORT).show()
        refresh()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        PlayerHub.addListener(listener)
        refresh()
    }

    override fun onDetachedFromWindow() {
        PlayerHub.removeListener(listener)
        super.onDetachedFromWindow()
    }

    fun refresh() {
        if (!PlayerHub.active) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        val pos = PlayerHub.position
        val dur = PlayerHub.duration
        titleView.put(PlayerHub.title)
        val skipped = if (PlayerHub.skippedMs >= 1000) "・已跳過 ${PlayerHub.skippedMs / 1000} 秒靜音" else ""
        timeView.put("${fmtDur(pos.toLong())} / ${fmtDur(dur.toLong())}$skipped")
        val icon = if (PlayerHub.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        if (icon != shownIcon) { shownIcon = icon; playBtn.setImageDrawable(Ui.drawable(act, icon, Ui.GREEN, 30)) }
        speedView.put(PlayerHub.speedLabel())
        val id = PlayerHub.rec?.id
        val key = "$id|${Transcriber.version}"
        if (id != null && key != textKey) {
            textKey = key
            val has = Transcriber.has(act, id)
            textBtn.text = if (has) "逐字稿" else "轉文字"
            textBtn.setTextColor(if (has) Ui.on(Ui.FILL) else Ui.GREEN)
            textBtn.background = Ui.rounded(act, if (has) Ui.FILL else Ui.tint(act), 14)
            textBtn.setCompoundDrawablesRelative(Ui.drawable(act, R.drawable.ic_transcribe, if (has) Ui.on(Ui.FILL) else Ui.GREEN, 15), null, null, null)
        }
        if (wave.bins !== PlayerHub.wave) wave.bins = PlayerHub.wave
        wave.progress = if (dur > 0) pos.toFloat() / dur else 0f
        val markFracs = if (dur > 0) PlayerHub.marks.map { (it.toFloat() / dur).coerceIn(0f, 1f) }.toFloatArray() else FloatArray(0)
        if (!markFracs.contentEquals(wave.marks)) wave.marks = markFracs
        boostBtn?.let {
            val on = Prefs.boost(act)
            it.put(if (on) "放大：開" else "放大：關")
            it.setTextColor(if (on) Ui.GREEN else Ui.muted(act))
        }
        renderMarks()
        skipBtn?.let {
            val on = Prefs.skipSilence(act)
            it.put(if (on) "跳靜音：開" else "跳靜音：關")
            it.setTextColor(if (on) Ui.GREEN else Ui.muted(act))
        }
    }
}
