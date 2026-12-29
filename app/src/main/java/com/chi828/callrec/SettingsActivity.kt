package com.chi828.callrec

import android.Manifest
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.StatusBarManager
import android.app.UiModeManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 設定分頁：分組、一行一項，點進去再選 */
class SettingsActivity : BaseActivity() {

    companion object {
        const val EXTRA_UPDATE = "update"
        const val EXTRA_FAR = "far"
        private const val REQ_EXPORT = 31
        private const val REQ_IMPORT = 32
    }

    override val tab = TAB_SETTINGS

    private lateinit var root: LinearLayout
    private val refreshers = mutableListOf<() -> Unit>()
    private val h = Handler(Looper.getMainLooper())

    private var latest: Updater.Release? = null
    private var updateState = ""
    private var downloadId = -1L
    private var checking = false
    private val asrListener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "設定"
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(24))
        }
        setPage(ScrollView(this).apply { addView(root) })
        build()
        if (savedInstanceState == null && intent?.getBooleanExtra(EXTRA_FAR, false) == true) farDialog()
        val wantUpdate = intent?.getBooleanExtra(EXTRA_UPDATE, false) == true
        checkUpdate(silent = !wantUpdate, confirm = wantUpdate)
    }

    override fun onResume() {
        super.onResume()
        FarVoice.onChange = { refresh() }
        FarVoice.connect()
        Asr.addListener(asrListener)
        refresh()
    }

    override fun onPause() {
        super.onPause()
        FarVoice.onChange = null
        Asr.removeListener(asrListener)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun refresh() = refreshers.forEach { it() }

    // ───────────── 畫面 ─────────────

    private fun build() {
        root.addView(foldAll())
        val rec = group("錄音")
        switchRow(rec, R.drawable.ic_chat, "自動錄 LINE 通話", null, { Prefs.enabled(this) }) { Prefs.setEnabled(this, it) }
        switchRow(rec, R.drawable.ic_apps, "也錄其他通話軟體", "WhatsApp、Messenger、Instagram、Telegram…", { Prefs.allVoip(this) }) { Prefs.setAllVoip(this, it) }
        switchRow(rec, R.drawable.ic_shield, "認不出來的通話也先錄", "看不出是哪個 App 時先錄起來，避免漏掉 LINE", { Prefs.recordUnknown(this) }) { Prefs.setRecordUnknown(this, it) }
        switchRow(rec, R.drawable.ic_phone, "也錄普通電話", "檔名會用聯絡人名稱或號碼", { Prefs.recordPhone(this) }) {
            Prefs.setRecordPhone(this, it)
            if (it) askPhonePerms()
        }
        choiceRow(rec, R.drawable.ic_source, "音源", Prefs.SOURCES.map { it.second },
            { Prefs.SOURCES.indexOfFirst { s -> s.first == Prefs.source(this) }.coerceAtLeast(0) }, sourceShort) {
            Prefs.setSource(this, Prefs.SOURCES[it].first)
        }
        choiceRow(rec, R.drawable.ic_bt, "藍芽耳機時的音源", listOf("跟一般相同") + Prefs.SOURCES.map { it.second },
            { Prefs.SOURCES.indexOfFirst { s -> s.first == Prefs.btSource(this) } + 1 }, listOf("跟一般相同") + sourceShort) {
            Prefs.setBtSource(this, if (it == 0) -1 else Prefs.SOURCES[it - 1].first)
        }
        actionRow(rec, R.drawable.ic_users, "耳機通話錄對方（實驗）", "透過 Shizuku，藍芽耳機也錄得到對方", {
            when (FarVoice.state(this)) {
                FarVoice.State.READY -> "開"
                FarVoice.State.CONNECTING -> "連線中"
                FarVoice.State.FAILED -> "不支援"
                FarVoice.State.OFF -> "關"
                else -> if (Prefs.farVoice(this)) "未啟動" else "關"
            }
        }) { farDialog() }
        switchRow(rec, R.drawable.ic_refresh, "錄不到聲音時自動換音源", "找到能用的會記住", { Prefs.autoFallback(this) }) { Prefs.setAutoFallback(this, it) }
        choiceRow(rec, R.drawable.ic_delay, "接通後延遲開始", Prefs.DELAYS.map { if (it == 0) "立即" else "${it / 1000.0} 秒" },
            { Prefs.DELAYS.indexOf(Prefs.startDelayMs(this)).coerceAtLeast(0) }) {
            Prefs.setStartDelayMs(this, Prefs.DELAYS[it])
        }
        choiceRow(rec, R.drawable.ic_tune, "錄音品質", Prefs.QUALITIES.map { it.label }, { Prefs.qualityIndex(this) },
            Prefs.QUALITIES.map { it.label.substringBefore('（') }) {
            Prefs.setQualityIndex(this, it)
        }

        val hint = group("提示")
        switchRow(hint, R.drawable.ic_eye, "錄音時畫面右上角顯示紅點", null, { Prefs.overlay(this) }) { Prefs.setOverlay(this, it) }
        switchRow(hint, R.drawable.ic_bell, "錄音時顯示通知", null, { Prefs.notify(this) }) { Prefs.setNotify(this, it) }
        switchRow(hint, R.drawable.ic_notif, "錄完跳通知", "點通知直接播放", { Prefs.doneNotify(this) }) { Prefs.setDoneNotify(this, it) }

        val who = group("對象與儲存")
        choiceRow(who, R.drawable.ic_users, "錄音對象", Prefs.CONTACT_MODES, { Prefs.contactMode(this).coerceIn(0, 2) }) {
            Prefs.setContactMode(this, it)
            if (it != 0 && Prefs.contactList(this).isEmpty()) editContacts()
        }
        val listRow = actionRow(who, R.drawable.ic_block, "編輯名單", "名字跟通話通知上顯示的一樣，一行一個",
            { "${Prefs.contactList(this).size} 人" }) { editContacts() }
        refreshers += { listRow.visibility = if (Prefs.contactMode(this) == 0) View.GONE else View.VISIBLE }
        actionRow(who, R.drawable.ic_tag, "管理標籤", "錄音清單可以依標籤篩選", { "${Prefs.tagList(this).size} 個" }) { editTags() }
        choiceRow(who, R.drawable.ic_clean, "自動清理", Prefs.KEEP_DAYS.map { if (it == 0) "永久保留" else "保留最近 $it 天" },
            { Prefs.KEEP_DAYS.indexOf(Prefs.keepDays(this)).coerceAtLeast(0) }) {
            Prefs.setKeepDays(this, Prefs.KEEP_DAYS[it])
        }

        val play = group("播放")
        switchRow(play, R.drawable.ic_boost, "小聲放大", "播放時只拉高小聲的部分，例如藍芽通話的對方", { Prefs.boost(this) }) {
            Prefs.setBoost(this, it)
            PlayerHub.applyBoost(this)
        }

        val look = group("外觀")
        actionRow(look, R.drawable.ic_palette, "配色", null, { Prefs.PALETTES[Prefs.palette(this)] }) { pickPalette() }
        choiceRow(look, R.drawable.ic_moon, "深色模式", Prefs.THEMES, { Prefs.theme(this) }) {
            Prefs.setTheme(this, it)
            applyTheme(it)
        }
        choiceRow(look, R.drawable.ic_text, "字體大小", Prefs.FONT_SCALES.map { "${(it * 100).toInt()}%" }, { Prefs.fontIndex(this) }) {
            if (it != Prefs.fontIndex(this)) {
                Prefs.setFontIndex(this, it)
                recreate()
            }
        }

        val tools = group("工具")
        actionRow(tools, R.drawable.ic_wizard, "設定精靈", "一步一步完成權限、無障礙、電池等設定",
            { val n = Checks.missing(this); if (n == 0) "全部完成" else "$n 項未完成" }) {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        actionRow(tools, R.drawable.ic_tile, "加到下拉快速設定", "顯示待命狀態，點一下手動開始／停止錄音", { "" }) { addTile() }
        actionRow(tools, R.drawable.ic_widget, "加到桌面小工具", "顯示狀態、今天幾通、最近一通", { "" }) { addWidget() }
        if (BuildConfig.OFFLINE_ASR) actionRow(tools, R.drawable.ic_transcribe, "離線語音模型", "選要下載和使用的模型，聲音不會傳出去", { Asr.text(this) }) { ModelDialog.show(this) }
        actionRow(tools, R.drawable.ic_edit, "常錯字更正", "轉成文字後自動換成對的字，例如人名、公司名",
            { val n = FixWords.list(this).size; if (n > 0) "$n 組" else "" }) {
            FixWords.edit(this, "以後轉成文字會自動更正。") { refresh(); FixWords.offerOld(this) }
        }
        actionRow(tools, R.drawable.ic_delete, "回收桶", "刪除的錄音會保留 30 天，可以還原", { "" }) {
            startActivity(Intent(this, TrashActivity::class.java))
        }
        actionRow(tools, R.drawable.ic_test, "麥克風測試", "用目前的音源試錄 5 秒", { "" }) { micTest() }
        actionRow(tools, R.drawable.ic_list, "運作紀錄", "查為什麼某通沒錄到",
            { val n = RecLog.todayProblems(this); if (n > 0) "今天 $n 個問題" else "" }) {
            startActivity(Intent(this, LogActivity::class.java))
        }
        actionRow(tools, R.drawable.ic_backup, "匯出設定", "設定、名單、星號、備註、標籤、書籤、逐字稿存成一個檔案", { "" }) { exportSettings() }
        actionRow(tools, R.drawable.ic_restore, "匯入設定", "換機時用", { "" }) { importSettings() }

        val about = group("關於")
        actionRow(about, R.drawable.ic_rocket, "檢查更新", null, { updateState.ifEmpty { "v${BuildConfig.VERSION_NAME}" } }) { onUpdateClick() }
        actionRow(about, R.drawable.ic_apps, "App 版本", if (BuildConfig.OFFLINE_ASR) "含離線語音引擎" else "不含離線語音，檔案比較小",
            { if (BuildConfig.OFFLINE_ASR) "完整版" else "精簡版" }) { editionDialog() }
        actionRow(about, R.drawable.ic_info, "專案頁面", "github.com/${Updater.REPO}", { "" }) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${Updater.REPO}"))) } catch (_: Exception) {}
        }
        root.addView(Ui.note(this, "錄音檔位置：內部儲存空間 / ${Storage.REL.trimEnd('/')}").apply { setPadding(dp(6), dp(12), 0, 0) })
    }

    /** 音源的短名稱：「VOICE_RECOGNITION（語音辨識）」→「語音辨識」 */
    private val sourceShort: List<String>
        get() = Prefs.SOURCES.map { it.second.substringAfter('（', it.second).removeSuffix("）") }

    private fun group(title: String): LinearLayout {
        val card = Ui.card(this).apply {
            setPadding(dp(14), dp(2), dp(14), dp(2))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        }
        val arrow = Ui.icon(this, R.drawable.ic_chevron, Ui.GREEN, 20)
        // 整條都可以按：點一下收起來或打開
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(0, 0, dp(10), 0)
            addView(Ui.section(this@SettingsActivity, title).apply { textSize = 15f; setPadding(dp(6), dp(10), 0, dp(6)) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(arrow)
            setOnClickListener {
                val f = Prefs.folded(this@SettingsActivity)
                Prefs.setFolded(this@SettingsActivity, if (title in f) f - title else f + title)
                refresh()
            }
        }
        groups += title
        refreshers += {
            val shut = title in Prefs.folded(this)
            card.visibility = if (shut) View.GONE else View.VISIBLE
            arrow.rotation = if (shut) 0f else 90f
            head.contentDescription = "$title，${if (shut) "已收起，點一下打開" else "已打開，點一下收起"}"
        }
        root.addView(head)
        root.addView(card)
        return card
    }

    private val groups = ArrayList<String>()

    private fun foldAll(): View = TextView(this).apply {
        textSize = 13.5f
        gravity = android.view.Gravity.END
        setTextColor(Ui.GREEN)
        setPadding(dp(12), dp(12), dp(10), dp(4))
        refreshers += { text = if (Prefs.folded(this@SettingsActivity).containsAll(groups)) "全部打開" else "全部收起" }
        setOnClickListener {
            val all = Prefs.folded(this@SettingsActivity).containsAll(groups)
            Prefs.setFolded(this@SettingsActivity, if (all) emptySet() else groups.toSet())
            refresh()
        }
    }

    private fun addToCard(card: LinearLayout, row: View) {
        if (card.childCount > 0) card.addView(Ui.divider(this))
        card.addView(row)
    }

    private fun actionRow(card: LinearLayout, icon: Int, title: String, sub: String?, value: () -> String, onClick: () -> Unit): View {
        val (row, _, valueView) = Ui.settingRow(this, icon, title, sub)
        row.addView(Ui.icon(this, R.drawable.ic_chevron, Ui.muted(this), 18))
        row.setOnClickListener { onClick() }
        refreshers += { valueView.text = value() }
        addToCard(card, row)
        return row
    }

    /** short：右邊顯示用的短名稱（選單裡還是顯示完整名稱） */
    private fun choiceRow(
        card: LinearLayout, icon: Int, title: String, options: List<String>, selected: () -> Int,
        short: List<String>? = null, onPick: (Int) -> Unit,
    ) {
        val (row, _, valueView) = Ui.settingRow(this, icon, title, null)
        row.addView(Ui.icon(this, R.drawable.ic_chevron, Ui.muted(this), 18))
        row.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(options.toTypedArray(), selected()) { d, which ->
                    d.dismiss()
                    onPick(which)
                    refresh()
                }
                .setNegativeButton("取消", null)
                .show()
        }
        refreshers += { valueView.text = (short ?: options).getOrElse(selected()) { "" } }
        addToCard(card, row)
    }

    private fun switchRow(card: LinearLayout, icon: Int, title: String, sub: String?, get: () -> Boolean, set: (Boolean) -> Unit) {
        val (row, _, valueView) = Ui.settingRow(this, icon, title, sub)
        valueView.visibility = View.GONE
        val sw = Switch(this)
        Ui.styleSwitch(this, sw)
        row.addView(sw)
        var binding = false
        sw.setOnCheckedChangeListener { _, v -> if (!binding) { set(v); refresh() } }
        row.setOnClickListener { sw.toggle() }
        refreshers += { binding = true; sw.isChecked = get(); binding = false }
        addToCard(card, row)
    }

    // ───────────── 各項功能 ─────────────

    private fun granted(p: String) = checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun askPhonePerms() {
        val need = listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS).filter { !granted(it) }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 2)
    }

    private fun applyTheme(i: Int) {
        val mode = when (i) {
            1 -> UiModeManager.MODE_NIGHT_NO
            2 -> UiModeManager.MODE_NIGHT_YES
            else -> UiModeManager.MODE_NIGHT_AUTO
        }
        try {
            getSystemService(UiModeManager::class.java).setApplicationNightMode(mode)
        } catch (e: Exception) {
            Toast.makeText(this, "無法切換：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /** 配色選擇：一格一個色塊，選好馬上套用 */
    private fun pickPalette() {
        val grid = android.widget.GridLayout(this).apply {
            columnCount = 4
            setPadding(dp(12), dp(12), dp(12), dp(4))
        }
        var dlg: AlertDialog? = null
        val cur = Prefs.palette(this)
        fun head(t: String) = grid.addView(Ui.section(this, t), android.widget.GridLayout.LayoutParams().apply {
            columnSpec = android.widget.GridLayout.spec(0, 4)
        })
        Prefs.PALETTE_COLORS.forEachIndexed { i, (name, hex) ->
            if (i == 0) head("標準") else if (i == Prefs.PALETTE_BRIGHT) head("亮色")
            val color = Ui.paletteColor(this, i)
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
                isClickable = true
                setOnClickListener {
                    dlg?.dismiss()
                    if (i != cur) {
                        Prefs.setPalette(this@SettingsActivity, i)
                        recreate()
                    }
                }
            }
            val dot = android.widget.FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    if (hex == null) {
                        // 跟隨桌布：用三種桌布色做成漸層
                        colors = intArrayOf(
                            color,
                            try { getColor(android.R.color.system_accent2_400) } catch (_: Exception) { color },
                            try { getColor(android.R.color.system_accent3_400) } catch (_: Exception) { color },
                        )
                        gradientType = android.graphics.drawable.GradientDrawable.SWEEP_GRADIENT
                    } else setColor(color)
                    if (i == cur) setStroke(dp(3), Ui.text(this@SettingsActivity))
                }
            }
            if (i == cur) {
                dot.addView(android.widget.ImageView(this).apply {
                    setImageDrawable(Ui.drawable(this@SettingsActivity, R.drawable.ic_check, Ui.on(color), 24))
                    scaleType = android.widget.ImageView.ScaleType.CENTER
                }, android.widget.FrameLayout.LayoutParams(-1, -1))
            }
            cell.addView(dot, LinearLayout.LayoutParams(dp(46), dp(46)))
            cell.addView(TextView(this).apply {
                text = name
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                setTextColor(if (i == cur) Ui.text(this@SettingsActivity) else Ui.muted(this@SettingsActivity))
                setPadding(0, dp(4), 0, 0)
            })
            grid.addView(cell, android.widget.GridLayout.LayoutParams().apply {
                width = 0
                columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
            })
        }
        dlg = AlertDialog.Builder(this)
            .setTitle("配色")
            .setView(ScrollView(this).apply { addView(grid) })
            .setNegativeButton("取消", null)
            .show()
    }

    private fun editContacts() {
        val mode = Prefs.contactMode(this)
        val et = EditText(this).apply {
            setText(Prefs.contactList(this@SettingsActivity, mode).joinToString("\n"))
            hint = "一行一個名字"
            minLines = 5
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(et, LinearLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(this)
            .setTitle(if (mode == 1) "只錄這些人" else "這些人不錄")
            .setView(box)
            .setPositiveButton("儲存") { _, _ ->
                Prefs.setContactList(this, mode, et.text.toString().lines())
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 依目前狀態告訴使用者下一步 */
    private fun farDialog() {
        val b = AlertDialog.Builder(this).setTitle("耳機通話錄對方（實驗）")
        when (FarVoice.state(this)) {
            FarVoice.State.NOT_INSTALLED -> b.setMessage(
                "用耳機時，對方的聲音不經過手機喇叭，一般錄音只收得到自己。裝 Shizuku 之後，可以直接從系統拿到對方的聲音。\n\n" +
                    "請先安裝 Shizuku（免費），照它的說明用「無線偵錯」啟動，再回到這裡。\n\n" +
                    "Shizuku 會給授權的 App 比較高的權限，請只授權你信任的 App。")
                .setPositiveButton("下載 Shizuku") { _, _ -> openUrl("https://shizuku.rikka.app/download/") }
                .setNegativeButton("取消", null)
            FarVoice.State.NOT_RUNNING -> b.setMessage("Shizuku 沒有在執行。請打開 Shizuku 按「啟動」，再回到這裡。\n\n手機重新開機後要再啟動一次。")
                .setPositiveButton("打開 Shizuku") { _, _ ->
                    packageManager.getLaunchIntentForPackage(FarVoice.SHIZUKU_PKG)?.let { startActivity(it) }
                }
                .setNegativeButton("取消", null)
            FarVoice.State.NO_PERMISSION -> b.setMessage("Shizuku 已經在執行，還要允許這個 App 使用它。")
                .setPositiveButton("授權") { _, _ -> Prefs.setFarVoice(this, true); FarVoice.requestPermission() }
                .setNegativeButton("取消", null)
            FarVoice.State.OFF -> b.setMessage("Shizuku 已經準備好，可以打開了。")
                .setPositiveButton("打開") { _, _ -> FarVoice.setEnabled(this, true) }
                .setNegativeButton("取消", null)
            FarVoice.State.CONNECTING -> b.setMessage("正在連線，請稍等幾秒再點一次。")
                .setPositiveButton("知道了") { _, _ -> FarVoice.connect() }
                .setNegativeButton("關閉功能") { _, _ -> FarVoice.setEnabled(this, false) }
            FarVoice.State.FAILED -> b.setMessage("目前沒辦法使用，原本的錄音不受影響。\n\n原因（請截圖或分享運作紀錄）：\n${FarVoice.lastError}")
                .setPositiveButton("再試一次") { _, _ -> FarVoice.setEnabled(this, true) }
                .setNegativeButton("關閉功能") { _, _ -> FarVoice.setEnabled(this, false) }
            FarVoice.State.READY -> b.setMessage("已準備好。用耳機通話時會另外錄對方的聲音，錄完自動合在一起。\n\nLINE 等網路通話和普通電話都可以（普通電話要另外打開「也錄普通電話」）。\n\n按「測試」會播 2 秒嗶聲，確認網路通話可以用。")
                .setPositiveButton("測試") { _, _ ->
                    val app = applicationContext
                    Toast.makeText(this, "測試中…", Toast.LENGTH_SHORT).show()
                    Thread {
                        val (ok, msg) = FarVoice.selfTest(app)
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) AlertDialog.Builder(this)
                                .setTitle(if (ok) "✅ 測試成功" else "❌ 測試失敗").setMessage(msg)
                                .setPositiveButton("知道了", null).show()
                        }
                    }.start()
                }
                .setNeutralButton("關閉功能") { _, _ -> FarVoice.setEnabled(this, false) }
                .setNegativeButton("返回", null)
        }
        b.show()
    }

    private fun editionDialog() {
        val full = BuildConfig.OFFLINE_ASR
        AlertDialog.Builder(this).setTitle(if (full) "換成精簡版？" else "換成完整版？")
            .setMessage(
                (if (full) "目前是完整版（約 14 MB）。\n\n精簡版約 2.6 MB，不含離線語音，「轉文字」只能用手機內建的辨識。已下載的語音模型會一起刪掉。"
                else "目前是精簡版（約 2.6 MB）。\n\n完整版約 14 MB，「轉文字」可以用離線模型，比較準，聲音也不會傳出去。模型要另外下載，160 MB 起。") +
                    "\n\n錄音、設定、逐字稿都會留著。換過去之後，更新也會跟著那一版。"
            )
            .setPositiveButton("下載並安裝") { _, _ -> UpdateHub.switchEdition(this) }
            .setNegativeButton("取消", null).show()
    }

    private fun openUrl(u: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) {}
    }

    private fun editTags() {
        val et = EditText(this).apply {
            setText(Prefs.tagList(this@SettingsActivity).joinToString("\n"))
            hint = "一行一個標籤，例如：客戶"
            minLines = 4
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(et, LinearLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(this)
            .setTitle("管理標籤")
            .setMessage("一行一個。刪掉的標籤不會從已經加上的錄音移除。")
            .setView(box)
            .setPositiveButton("儲存") { _, _ ->
                Prefs.setTagList(this, et.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct())
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun addWidget() {
        val mgr = android.appwidget.AppWidgetManager.getInstance(this)
        if (mgr != null && mgr.isRequestPinAppWidgetSupported) {
            mgr.requestPinAppWidget(ComponentName(this, WidgetProvider::class.java), null, null)
        } else {
            AlertDialog.Builder(this)
                .setMessage("在桌面空白處長按 → 小工具 → 找「通話錄音-奇奇828」，拖到桌面就可以。")
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    private fun addTile() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(this, RecTileService::class.java),
                    "通話錄音",
                    Icon.createWithResource(this, R.drawable.ic_stat),
                    mainExecutor
                ) { result ->
                    val msg = when (result) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "已加到快速設定"
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "已經加過了"
                        else -> "沒有加入。可以下拉快速設定 → 編輯，手動把「通話錄音」拖進去"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
                return
            } catch (_: Exception) {
            }
        }
        Toast.makeText(this, "請下拉快速設定 → 編輯，把「通話錄音」拖進去", Toast.LENGTH_LONG).show()
    }

    private fun micTest() {
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
            return
        }
        val src = Prefs.source(this)
        val f = File(cacheDir, "test.m4a")
        val r = MediaRecorder(this as Context)
        try {
            r.setAudioSource(src)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            try { r.release() } catch (_: Exception) {}
            Toast.makeText(this, "${Prefs.sourceName(src)} 無法錄音：${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            return
        }
        val tv = TextView(this).apply { textSize = 15f; setPadding(dp(24), dp(16), dp(24), dp(8)) }
        val dlg = AlertDialog.Builder(this).setTitle("麥克風測試").setView(tv).setCancelable(false).setPositiveButton("關閉", null).create()
        dlg.show()
        var max = 0
        var n = 0
        val tick = object : Runnable {
            override fun run() {
                max = maxOf(max, try { r.maxAmplitude } catch (_: Exception) { 0 })
                n++
                if (n < 10) {
                    tv.text = "請對手機說話…還剩 ${5 - n / 2} 秒\n目前音量 $max"
                    h.postDelayed(this, 500)
                } else {
                    try { r.stop() } catch (_: Exception) {}
                    r.release()
                    f.delete()
                    tv.text = if (max > 0) "有收到聲音（最大音量 $max）\n音源：${Prefs.sourceName(src)}"
                    else "完全沒有聲音，請換別的音源\n音源：${Prefs.sourceName(src)}"
                }
            }
        }
        h.post(tick)
    }

    // ───────────── 備份與還原 ─────────────

    private fun exportSettings() {
        val name = "通話錄音設定_" + SimpleDateFormat("yyyy-MM-dd", Locale.TAIWAN).format(Date()) + ".json"
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, name)
        try { startActivityForResult(i, REQ_EXPORT) } catch (e: Exception) {
            Toast.makeText(this, "無法開啟存檔畫面：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun importSettings() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        try { startActivityForResult(i, REQ_IMPORT) } catch (e: Exception) {
            Toast.makeText(this, "無法開啟選檔畫面：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        val ctx = applicationContext
        when (requestCode) {
            REQ_EXPORT -> Thread {
                val msg = try {
                    val text = Backup.export(ctx)
                    (ctx.contentResolver.openOutputStream(uri, "wt") ?: error("打不開檔案")).use { it.write(text.toByteArray()) }
                    RecLog.i(ctx, "已匯出設定和逐字稿")
                    "已匯出設定和逐字稿"
                } catch (e: Exception) {
                    "匯出失敗：${e.message}"
                }
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
            }.start()
            REQ_IMPORT -> Thread {
                val result = try {
                    val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: throw IllegalStateException("讀不到檔案")
                    Result.success(Backup.restore(ctx, text))
                } catch (e: Exception) {
                    Result.failure(e)
                }
                runOnUiThread {
                    val ok = result.getOrNull()
                    if (ok != null) {
                        RecLog.i(this, "匯入設定：$ok")
                        Toast.makeText(this, ok, Toast.LENGTH_LONG).show()
                        applyTheme(Prefs.theme(this))
                        recreate()
                    } else {
                        Toast.makeText(this, "匯入失敗：${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    // ───────────── 更新 ─────────────

    private fun onUpdateClick() {
        val rel = latest
        when {
            downloadId >= 0 -> Toast.makeText(this, "下載中，請稍候", Toast.LENGTH_SHORT).show()
            rel != null && Updater.isNewer(rel.version, BuildConfig.VERSION_NAME) -> confirmUpdate(rel)
            else -> checkUpdate(silent = false, confirm = true)
        }
    }

    private fun checkUpdate(silent: Boolean, confirm: Boolean) {
        if (checking) return
        checking = true
        if (!silent) { updateState = "檢查中…"; refresh() }
        Thread {
            val result = try { Result.success(Updater.fetchLatest()) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                checking = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                val rel = result.getOrNull()
                if (rel != null && Updater.isNewer(rel.version, BuildConfig.VERSION_NAME)) {
                    latest = rel
                    updateState = "有新版 v${rel.version}"
                    if (confirm) confirmUpdate(rel)
                } else {
                    updateState = ""
                    if (!silent) {
                        val msg = if (rel != null) "已經是最新版 v${BuildConfig.VERSION_NAME}"
                        else "檢查失敗：${result.exceptionOrNull()?.message ?: "未知錯誤"}"
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    }
                }
                refresh()
            }
        }.start()
    }

    private fun confirmUpdate(rel: Updater.Release) {
        AlertDialog.Builder(this)
            .setTitle("更新到 v${rel.version}？")
            .setMessage(rel.notes.ifBlank { "目前版本 v${BuildConfig.VERSION_NAME}" })
            .setPositiveButton("下載並安裝") { _, _ -> startDownload(rel) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun startDownload(rel: Updater.Release) {
        if (!packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "請允許「安裝未知應用程式」，再回來按一次更新", Toast.LENGTH_LONG).show()
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
            }
            return
        }
        try {
            downloadId = Updater.download(this, rel)
        } catch (e: Exception) {
            Toast.makeText(this, "無法下載：${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        val poll = object : Runnable {
            override fun run() {
                val (status, pct) = Updater.progress(this@SettingsActivity, downloadId)
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        updateState = "下載完成"
                        try { Updater.install(this@SettingsActivity, downloadId) } catch (e: Exception) {
                            Toast.makeText(this@SettingsActivity, "無法開啟安裝：${e.message}", Toast.LENGTH_LONG).show()
                        }
                        downloadId = -1L
                    }
                    DownloadManager.STATUS_FAILED -> {
                        updateState = "下載失敗，點一下重試"
                        downloadId = -1L
                    }
                    else -> {
                        updateState = "下載中 $pct%"
                        h.postDelayed(this, 500)
                    }
                }
                refresh()
            }
        }
        h.post(poll)
    }
}
