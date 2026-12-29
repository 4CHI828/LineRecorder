package com.chi828.callrec

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 所有畫面的共同基底：
 * - 套用 App 自己的字體大小，右上角有 A− / A+
 * - 套用配色（LINE 綠／跟隨桌布）
 * - 分頁畫面底部有「首頁／錄音／統計／設定」分頁列和共用播放列
 */
open class BaseActivity : Activity() {

    companion object {
        const val TAB_NONE = -1
        const val TAB_HOME = 0
        const val TAB_RECORDINGS = 1
        const val TAB_STATS = 2
        const val TAB_SETTINGS = 3
        private const val MENU_SMALLER = 9001
        private const val MENU_BIGGER = 9002
        private const val MENU_LOG = 9003
        private const val MENU_UPDATE = 9004

        private val TABS = listOf(
            Triple(R.drawable.ic_home, "首頁", MainActivity::class.java),
            Triple(R.drawable.ic_mic, "錄音", RecordingsActivity::class.java),
            Triple(R.drawable.ic_chart, "統計", StatsActivity::class.java),
            Triple(R.drawable.ic_settings, "設定", SettingsActivity::class.java),
        )
    }

    protected open val tab: Int = TAB_NONE
    /** 非分頁畫面也要顯示播放列時設成 true */
    protected open val showPlayer: Boolean = false
    protected var playerBar: PlayerBar? = null
    /** 從播放列轉好或刪除逐字稿時呼叫 */
    open fun onTranscriptChanged() {}

    override fun attachBaseContext(newBase: Context) {
        val cfg = Configuration(newBase.resources.configuration)
        cfg.fontScale = cfg.fontScale * Prefs.fontScale(newBase)
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.init(this)
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Ui.pageBg(this))
        window.navigationBarColor = Ui.surface(this)
        // 標題列和狀態列跟頁面同色，看起來是一整片
        @Suppress("DEPRECATION")
        window.statusBarColor = Ui.pageBg(this)
        actionBar?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Ui.pageBg(this)))
        actionBar?.elevation = 0f
        try {
            val light = !Ui.isDark(this)
            val flags = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) flags else 0, flags)
        } catch (_: Exception) {
        }
    }

    /** 放入畫面內容；分頁畫面會在下面加上播放列和分頁列 */
    protected fun setPage(content: View, fullPlayer: Boolean = false, onClip: ((Storage.Rec) -> Unit)? = null) {
        if (tab == TAB_NONE && !showPlayer) {
            setContentView(content)
            return
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        root.addView(content)
        root.addView(View(this).apply { setBackgroundColor(Ui.border(this@BaseActivity)) }, LinearLayout.LayoutParams(-1, 1))
        val bar = PlayerBar(this, fullPlayer, onClip)
        playerBar = bar
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        if (tab != TAB_NONE) root.addView(navBar(), LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun navBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Ui.surface(this@BaseActivity))
            setPadding(0, dp(6), 0, dp(6))
        }
        TABS.forEachIndexed { i, (icon, label, _) ->
            val on = i == tab
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
                background = ta.getDrawable(0)
                ta.recycle()
                setOnClickListener { goTab(i) }
                contentDescription = label
            }
            val pill = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                if (on) background = Ui.rounded(this@BaseActivity, Ui.tint(this@BaseActivity), 14)
                setPadding(dp(16), dp(3), dp(16), dp(3))
            }
            pill.addView(Ui.icon(this, icon, if (on) Ui.GREEN else Ui.muted(this), 22))
            item.addView(pill)
            item.addView(TextView(this).apply {
                text = label
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(if (on) Ui.GREEN else Ui.muted(this@BaseActivity))
                if (on) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(2), 0, 0)
            })
            bar.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        }
        return bar
    }

    /** 切換分頁：首頁一直留著，其他分頁切走就關掉，按返回會回到首頁 */
    protected fun goTab(i: Int) {
        if (i == tab) return
        val i2 = Intent(this, TABS[i].third)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        startActivity(i2)
        if (tab != TAB_HOME) finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    protected fun dp(v: Int) = Ui.dp(this, v)

    private val updateListener: () -> Unit = { if (!isFinishing && !isDestroyed) { invalidateOptionsMenu(); onUpdateState() } }

    /** 有沒有新版、下載進度有變動時呼叫 */
    protected open fun onUpdateState() {}

    override fun onResume() {
        super.onResume()
        UpdateHub.addListener(updateListener)
        UpdateHub.check(this)
        invalidateOptionsMenu()
        onUpdateState()
    }

    override fun onPause() {
        super.onPause()
        UpdateHub.removeListener(updateListener)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // 有新版：最前面顯示紅色「更新」，按了直接下載安裝
        val rel = UpdateHub.latest
        if (rel != null) {
            val label = if (UpdateHub.downloading) "更新 ${UpdateHub.percent}%" else "更新"
            val sp = android.text.SpannableString(label).apply {
                setSpan(android.text.style.ForegroundColorSpan(Ui.RED), 0, length, 0)
                setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, length, 0)
            }
            menu.add(0, MENU_UPDATE, 0, sp)
                .setTitleCondensed(sp)
                .setContentDescription("有新版 v${rel.version}，按一下直接更新")
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
        }
        // 運作紀錄（在 A− 前面；紀錄頁本身不顯示）
        if (this !is LogActivity) {
            menu.add(0, MENU_LOG, 1, "運作紀錄")
                .setIcon(Ui.drawable(this, R.drawable.ic_list, Ui.text(this), 24))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
        menu.add(0, MENU_SMALLER, 2, "A−").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, MENU_BIGGER, 3, "A+").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        MENU_UPDATE -> { UpdateHub.start(this); true }
        MENU_LOG -> { startActivity(Intent(this, LogActivity::class.java)); true }
        MENU_SMALLER -> { changeFont(-1); true }
        MENU_BIGGER -> { changeFont(1); true }
        else -> super.onOptionsItemSelected(item)
    }

    fun changeFont(delta: Int) {
        val cur = Prefs.fontIndex(this)
        val next = (cur + delta).coerceIn(0, Prefs.FONT_SCALES.size - 1)
        if (next == cur) {
            Toast.makeText(this, if (delta < 0) "已經是最小字了" else "已經是最大字了", Toast.LENGTH_SHORT).show()
            return
        }
        Prefs.setFontIndex(this, next)
        Toast.makeText(this, "字體大小 ${(Prefs.FONT_SCALES[next] * 100).toInt()}%", Toast.LENGTH_SHORT).show()
        recreate()
    }
}
