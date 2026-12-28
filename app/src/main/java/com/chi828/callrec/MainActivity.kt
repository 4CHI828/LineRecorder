package com.chi828.callrec

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 首頁：狀態卡（錄音中動畫＋即時音量）、今天的數字、最近錄音、設定提醒 */
class MainActivity : BaseActivity() {

    override val tab = TAB_HOME

    private lateinit var root: LinearLayout
    private lateinit var statusCard: LinearLayout
    private lateinit var statusIcon: ImageView
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var levelRow: LinearLayout
    private val levelBars = mutableListOf<View>()
    private val levelHistory = ArrayDeque<Float>()
    private var pulse: ObjectAnimator? = null
    private lateinit var todayCount: TextView
    private lateinit var todayDur: TextView
    private lateinit var recentBox: LinearLayout
    private lateinit var setupCard: LinearLayout
    private lateinit var setupText: TextView
    private lateinit var farCard: LinearLayout
    private lateinit var farText: TextView
    private lateinit var farSub: TextView
    private lateinit var updateCard: LinearLayout
    private lateinit var updateText: TextView

    private val h = Handler(Looper.getMainLooper())
    private var lastState = -1
    private var lastSaved = 0
    private var latest: Updater.Release? = null

    private val ticker = object : Runnable {
        override fun run() {
            updateLive()
            h.postDelayed(this, 250)
        }
    }

    private val playerListener: () -> Unit = { refreshRecentPlaying() }
    private var recent: List<Storage.Rec> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_name)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(20))
        }
        setPage(ScrollView(this).apply { addView(root) })
        build()
        WatchdogJob.schedule(this)
        checkUpdate()
        if (!Prefs.setupDone(this)) startActivity(Intent(this, SetupActivity::class.java))
    }

    override fun onResume() {
        super.onResume()
        lastState = -1
        refreshStats()
        refreshSetup()
        FarVoice.onChange = { refreshFar() }
        FarVoice.connect()
        refreshFar()
        h.post(ticker)
        PlayerHub.addListener(playerListener)
    }

    override fun onPause() {
        super.onPause()
        h.removeCallbacks(ticker)
        FarVoice.onChange = null
        PlayerHub.removeListener(playerListener)
    }

    // ───────────── 畫面 ─────────────

    private fun build() {
        // 狀態卡
        statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            setOnClickListener {
                if (RecorderAccessibilityService.instance == null) startActivity(Intent(this@MainActivity, SetupActivity::class.java))
            }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusIcon = ImageView(this)
        head.addView(statusIcon, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(8) })
        statusTitle = TextView(this).apply {
            textSize = 21f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        head.addView(statusTitle)
        statusCard.addView(head)
        statusSub = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, dp(4), 0, 0)
        }
        statusCard.addView(statusSub)

        // 即時音量條（錄音中才顯示）
        levelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            visibility = View.GONE
        }
        repeat(24) {
            val v = View(this).apply { background = Ui.rounded(this@MainActivity, Color.argb(220, 255, 255, 255), 2) }
            levelBars += v
            levelRow.addView(v, LinearLayout.LayoutParams(0, dp(3), 1f).apply { marginEnd = dp(3) })
        }
        statusCard.addView(levelRow, LinearLayout.LayoutParams(-1, dp(28)).apply { topMargin = dp(10) })
        root.addView(statusCard)

        // 今天的數字
        val nums = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        fun metric(label: String, iconRes: Int): TextView {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = Ui.cardBg(this@MainActivity)
                setPadding(dp(10), dp(12), dp(10), dp(12))
            }
            box.addView(android.widget.FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Ui.tint(this@MainActivity))
                }
                addView(ImageView(this@MainActivity).apply {
                    setImageDrawable(Ui.drawable(this@MainActivity, iconRes, Ui.GREEN, 18))
                    scaleType = ImageView.ScaleType.CENTER
                }, android.widget.FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { bottomMargin = dp(6) })
            val v = TextView(this).apply {
                textSize = 22f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.text(this@MainActivity))
                gravity = Gravity.CENTER
                text = "–"
            }
            box.addView(v)
            box.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(Ui.muted(this@MainActivity))
                gravity = Gravity.CENTER
            })
            nums.addView(box, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(5); marginStart = dp(5) })
            return v
        }
        todayCount = metric("今天通數", R.drawable.ic_phone)
        todayDur = metric("今天時長", R.drawable.ic_delay)
        root.addView(nums)

        // 有新版
        updateCard = Ui.card(this).apply {
            visibility = View.GONE
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_UPDATE, true)) }
        }
        val uRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        uRow.addView(Ui.icon(this, R.drawable.ic_rocket, Ui.ORANGE, 22).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) }
        })
        updateText = TextView(this).apply { textSize = 14f; setTextColor(Ui.text(this@MainActivity)) }
        uRow.addView(updateText, LinearLayout.LayoutParams(0, -2, 1f))
        uRow.addView(Ui.icon(this, R.drawable.ic_chevron, Ui.muted(this), 20))
        updateCard.addView(uRow)
        root.addView(updateCard)

        // 設定提醒
        setupCard = Ui.card(this).apply {
            setOnClickListener { startActivity(Intent(this@MainActivity, SetupActivity::class.java)) }
        }
        val sRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sRow.addView(ImageView(this).apply { tag = "icon" }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) })
        setupText = TextView(this).apply { textSize = 14f }
        sRow.addView(setupText, LinearLayout.LayoutParams(0, -2, 1f))
        sRow.addView(Ui.icon(this, R.drawable.ic_chevron, Ui.muted(this), 20))
        setupCard.addView(sRow)
        root.addView(setupCard)

        // Shizuku 狀態（有安裝或開了功能才顯示）
        farCard = Ui.card(this).apply {
            visibility = View.GONE
            setOnClickListener { onFarClick() }
        }
        val fRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fRow.addView(ImageView(this).apply { tag = "icon" }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) })
        val fMid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        farText = TextView(this).apply { textSize = 14f }
        farSub = TextView(this).apply { textSize = 12.5f; setTextColor(Ui.muted(this@MainActivity)) }
        fMid.addView(farText)
        fMid.addView(farSub)
        fRow.addView(fMid, LinearLayout.LayoutParams(0, -2, 1f))
        fRow.addView(Ui.icon(this, R.drawable.ic_chevron, Ui.muted(this), 20))
        farCard.addView(fRow)
        root.addView(farCard)

        // 最近錄音
        val recentHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        recentHead.addView(Ui.section(this, "最近錄音"), LinearLayout.LayoutParams(0, -2, 1f))
        recentHead.addView(TextView(this).apply {
            text = "全部 ›"
            textSize = 13f
            setTextColor(Ui.GREEN)
            setPadding(dp(8), dp(16), dp(6), dp(2))
            setOnClickListener { goTab(TAB_RECORDINGS) }
        })
        root.addView(recentHead)
        recentBox = Ui.card(this).apply { setPadding(dp(12), dp(4), dp(12), dp(4)) }
        root.addView(recentBox)
    }

    private fun updateLive() {
        val svc = RecorderAccessibilityService.instance
        val state = when {
            !Prefs.enabled(this) -> 0
            svc == null -> 1
            RecorderAccessibilityService.isRecording -> 2
            else -> 3
        }
        if (state != lastState) {
            lastState = state
            val (color, icon) = when (state) {
                0 -> Ui.GRAY to R.drawable.ic_pause_circle
                1 -> Ui.RED to R.drawable.ic_warn
                2 -> Ui.RED to R.drawable.ic_record
                else -> Ui.FILL to R.drawable.ic_check
            }
            statusCard.background = Ui.gradient(this, color)
            statusTitle.setTextColor(Ui.on(color))
            statusSub.setTextColor(Ui.on(color))
            statusIcon.setImageDrawable(Ui.drawable(this, icon, Ui.on(color), 14))
            levelRow.visibility = if (state == 2) View.VISIBLE else View.GONE
            pulse?.cancel()
            statusIcon.alpha = 1f
            if (state == 2) {
                statusIcon.setImageDrawable(Ui.rounded(this, Color.WHITE, 7))
                pulse = ObjectAnimator.ofFloat(statusIcon, "alpha", 1f, 0.2f).apply {
                    duration = 600
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    start()
                }
            } else {
                levelHistory.clear()
            }
            if (state == 3) refreshStats()
        }
        if (Vault.saved != lastSaved) { lastSaved = Vault.saved; refreshStats() }   // 掛斷後要幾秒才存好
        when (state) {
            0 -> { statusTitle.text = "已暫停"; statusSub.text = "自動錄音已關閉，到「設定」打開" }
            1 -> { statusTitle.text = "錄音服務沒有執行"; statusSub.text = "點這裡重新設定" }
            2 -> {
                statusTitle.text = "正在錄音  ${fmtDur(RecorderAccessibilityService.elapsedMs)}"
                val route = RecorderAccessibilityService.route
                statusSub.text = (RecorderAccessibilityService.currentWho ?: "") + if (route.isNotEmpty()) " · $route" else ""
                pushLevel(RecorderAccessibilityService.level)
            }
            else -> {
                statusTitle.text = "待命中"
                val what = mutableListOf(if (Prefs.allVoip(this)) "LINE 和其他通話軟體" else "LINE")
                if (Prefs.recordPhone(this)) what += "普通電話"
                statusSub.text = "${what.joinToString("、")}通話時會自動錄音"
            }
        }
    }

    /** 即時音量：最新的在右邊，往左捲動 */
    private fun pushLevel(amp: Int) {
        val v = (Math.sqrt(amp / 32767.0)).toFloat().coerceIn(0.05f, 1f)
        levelHistory.addLast(v)
        while (levelHistory.size > levelBars.size) levelHistory.removeFirst()
        val maxH = dp(28)
        val pad = levelBars.size - levelHistory.size
        levelBars.forEachIndexed { i, bar ->
            val lv = if (i < pad) 0.05f else levelHistory.elementAt(i - pad)
            val lp = bar.layoutParams as LinearLayout.LayoutParams
            lp.height = (maxH * lv).toInt().coerceAtLeast(dp(3))
            bar.layoutParams = lp
        }
    }

    private fun refreshStats() {
        val ctx = applicationContext
        Thread {
            Storage.cleanup(ctx)
            val list = Storage.list(ctx)
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val start = cal.timeInMillis / 1000
            val today = Storage.withDurations(ctx, list.filter { it.dateSec >= start && !RecInfo.isClip(it.name) })
            val top = Storage.withDurations(ctx, list.take(3))
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                todayCount.text = "${today.size}"
                todayDur.text = fmtDur(today.sumOf { it.durationMs })
                recent = top
                renderRecent()
            }
        }.start()
    }

    private fun renderRecent() {
        recentBox.removeAllViews()
        if (recent.isEmpty()) {
            recentBox.addView(Ui.note(this, "還沒有錄音。LINE 通話時會自動錄起來。").apply { setPadding(0, dp(12), 0, dp(12)) })
            return
        }
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.TAIWAN)
        recent.forEachIndexed { i, r ->
            if (i > 0) recentBox.addView(Ui.divider(this))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                tag = r.uri
                setOnClickListener { PlayerHub.play(this@MainActivity, r, titleOf(r)) }
            }
            val ic = RecInfo.iconView(this, 36)
            RecInfo.bind(this, ic, r.name)
            row.addView(ic, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
            val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            mid.addView(TextView(this).apply {
                text = RecInfo.callerOf(r.name)
                textSize = 15f
                maxLines = 1
                setTextColor(Ui.text(this@MainActivity))
            })
            mid.addView(TextView(this).apply {
                text = "${RecInfo.appOf(r.name)} · ${fmt.format(Date(r.dateSec * 1000))}" +
                    if (r.durationMs > 0) " · ${fmtDur(r.durationMs)}" else ""
                textSize = 12.5f
                setTextColor(Ui.muted(this@MainActivity))
            })
            row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(ImageView(this).apply { tag = "play" }, LinearLayout.LayoutParams(dp(26), dp(26)))
            recentBox.addView(row)
        }
        refreshRecentPlaying()
    }

    private fun refreshRecentPlaying() {
        for (i in 0 until recentBox.childCount) {
            val row = recentBox.getChildAt(i) as? LinearLayout ?: continue
            val uri = row.tag as? android.net.Uri ?: continue
            val play = row.findViewWithTag<ImageView>("play") ?: continue
            val on = PlayerHub.isCurrent(uri) && PlayerHub.isPlaying
            play.setImageDrawable(Ui.drawable(this, if (on) R.drawable.ic_pause else R.drawable.ic_play, Ui.GREEN, 26))
        }
    }

    private fun titleOf(r: Storage.Rec) = "${RecInfo.callerOf(r.name)} · ${RecInfo.appOf(r.name)}"

    private fun refreshSetup() {
        val missing = Checks.missing(this)
        val icon = setupCard.findViewWithTag<ImageView>("icon")
        if (missing == 0) {
            setupText.text = "必要設定全部完成"
            setupText.setTextColor(Ui.GREEN)
            icon?.setImageDrawable(Ui.drawable(this, R.drawable.ic_shield, Ui.GREEN, 22))
        } else {
            setupText.text = "還有 $missing 項必要設定沒完成，點這裡用設定精靈完成"
            setupText.setTextColor(Ui.ORANGE)
            icon?.setImageDrawable(Ui.drawable(this, R.drawable.ic_warn, Ui.ORANGE, 22))
        }
    }

    private fun refreshFar() {
        if (isFinishing || isDestroyed) return
        val st = FarVoice.state(this)
        if (st == FarVoice.State.NOT_INSTALLED && !Prefs.farVoice(this)) { farCard.visibility = View.GONE; return }
        farCard.visibility = View.VISIBLE
        val (title, sub, color) = when (st) {
            FarVoice.State.READY -> Triple("Shizuku 執行中", "耳機通話會另外錄對方的聲音", Ui.GREEN)
            FarVoice.State.CONNECTING -> Triple("Shizuku 執行中，正在連線…", "等幾秒就好", Ui.ORANGE)
            FarVoice.State.FAILED -> Triple("Shizuku 執行中，但沒辦法錄對方", "點這裡看原因", Ui.RED)
            FarVoice.State.OFF -> Triple("Shizuku 執行中，功能沒打開", "點這裡打開耳機通話錄對方", Ui.GRAY)
            FarVoice.State.NO_PERMISSION -> Triple("Shizuku 執行中，還沒授權", "點這裡授權", Ui.ORANGE)
            FarVoice.State.NOT_RUNNING -> Triple("Shizuku 沒有在執行", "用耳機時可能只錄得到自己，點這裡打開 Shizuku 啟動", Ui.RED)
            FarVoice.State.NOT_INSTALLED -> Triple("找不到 Shizuku", "點這裡安裝", Ui.RED)
        }
        farText.text = title
        farText.setTextColor(color)
        farSub.text = sub
        farCard.findViewWithTag<ImageView>("icon")?.setImageDrawable(
            Ui.drawable(this, if (st == FarVoice.State.READY) R.drawable.ic_check else if (color == Ui.GRAY) R.drawable.ic_info else R.drawable.ic_warn, color, 22))
    }

    private fun onFarClick() {
        val open = if (FarVoice.state(this) == FarVoice.State.NOT_RUNNING) packageManager.getLaunchIntentForPackage(FarVoice.SHIZUKU_PKG) else null
        startActivity(open ?: Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_FAR, true))
    }

    private fun checkUpdate() {
        Thread {
            val rel = try { Updater.fetchLatest() } catch (_: Exception) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (rel != null && Updater.isNewer(rel.version, BuildConfig.VERSION_NAME)) {
                    latest = rel
                    updateText.text = "有新版 v${rel.version}，點這裡更新"
                    updateCard.visibility = View.VISIBLE
                }
            }
        }.start()
    }
}
