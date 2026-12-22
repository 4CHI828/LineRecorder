package com.chi828.callrec

import android.Manifest
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.NotificationManager
import android.app.StatusBarManager
import android.app.UiModeManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : BaseActivity() {

    companion object {
        private const val REQ_EXPORT = 31
        private const val REQ_IMPORT = 32
    }

    private lateinit var root: LinearLayout
    private lateinit var statusCard: LinearLayout
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var statsText: TextView
    private lateinit var recBtn: Button
    private lateinit var logBtn: Button
    private lateinit var updateBtn: Button
    private lateinit var setupHeader: TextView
    private lateinit var setupBody: LinearLayout
    private var setupExpanded: Boolean? = null

    private val checks = mutableListOf<() -> Boolean>()
    private val refreshers = mutableListOf<() -> Unit>()
    private val h = Handler(Looper.getMainLooper())

    private var latest: Updater.Release? = null
    private var downloadId = -1L
    private var checking = false

    private val ticker = object : Runnable {
        override fun run() {
            updateLive()
            h.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_name)
        val sv = ScrollView(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(32))
        }
        sv.addView(root)
        setContentView(sv)
        build()
        askPermissions()
        checkUpdate(silent = true)
        WatchdogJob.schedule(this)
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
        h.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        h.removeCallbacks(ticker)
    }

    // ───────────── 備份與還原 ─────────────

    private fun exportSettings() {
        val name = "LINE錄音設定_" + SimpleDateFormat("yyyy-MM-dd", Locale.TAIWAN).format(Date()) + ".json"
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
                    ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) }
                    RecLog.i(ctx, "已匯出設定")
                    "已匯出設定"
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

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshAll()
    }

    private fun refreshAll() {
        refreshers.forEach { it() }
        updateSetupHeader()
        updateStats()
        updateLive()
    }

    // ───────────── 畫面 ─────────────

    private fun build() {
        // 狀態卡
        statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            setOnClickListener {
                if (RecorderAccessibilityService.instance == null) open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        statusTitle = TextView(this).apply {
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        statusSub = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, dp(2), 0, 0)
        }
        statsText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.WHITE)
            alpha = 0.9f
            setPadding(0, dp(10), 0, 0)
        }
        statusCard.addView(statusTitle)
        statusCard.addView(statusSub)
        statusCard.addView(statsText)
        root.addView(statusCard)

        // 快捷按鈕
        val quick = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
        recBtn = Ui.button(this, "🎧 錄音清單", Ui.GREEN) {
            startActivity(Intent(this, RecordingsActivity::class.java))
        }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) } }
        logBtn = Ui.button(this, "📋 運作紀錄", Ui.BLUE) {
            startActivity(Intent(this, LogActivity::class.java))
        }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4); marginEnd = dp(4) } }
        val statsBtn = Ui.button(this, "📊 統計", Ui.ORANGE) {
            startActivity(Intent(this, StatsActivity::class.java))
        }.apply { layoutParams = LinearLayout.LayoutParams(0, -2, 0.8f).apply { marginStart = dp(4) } }
        quick.addView(recBtn)
        quick.addView(logBtn)
        quick.addView(statsBtn)
        root.addView(quick)

        // 必要設定（全部完成時自動收起）
        val setupCard = Ui.card(this)
        setupHeader = Ui.title(this, "").apply {
            setOnClickListener {
                setupExpanded = setupBody.visibility != View.VISIBLE
                updateSetupHeader()
            }
        }
        setupBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setupCard.addView(setupHeader)
        setupCard.addView(setupBody)
        root.addView(setupCard)

        statusRow(setupBody, "麥克風權限", { granted(Manifest.permission.RECORD_AUDIO) }, "授權") { askPermissions(true) }
        statusRow(setupBody, "通知權限", { granted(Manifest.permission.POST_NOTIFICATIONS) }, "授權") { askPermissions(true) }
        accessibilityRow(setupBody)
        phonePermRow(setupBody)
        statusRow(setupBody, "通知存取（抓 LINE 來電名稱）", { notifListenerOn() }, "開啟") {
            open(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(this, LineNotificationListener::class.java).flattenToString()
                ),
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            )
        }
        statusRow(setupBody, "電池不最佳化", { batteryOk() }, "設定") {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        manualRow(setupBody, "小米自啟動（請手動確認）", "前往") {
            open(
                Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                appDetails()
            )
        }
        manualRow(setupBody, "省電策略改「無限制」", "前往") { open(appDetails()) }
        setupBody.addView(Ui.note(this,
            "• 無障礙服務是灰色不能開：應用程式資訊 →「⋮」→「允許受限設定」\n" +
                "• 多工畫面把本 App 卡片往下拉鎖定，比較不會被清掉\n" +
                "• 有裝 Cube ACR 的話，先關掉它的無障礙服務"))

        // 錄音設定
        val setCard = Ui.card(this)
        setCard.addView(Ui.title(this, "⚙️ 錄音設定"))
        root.addView(setCard)
        switchRow(setCard, "自動錄 LINE 通話", Prefs.enabled(this)) { Prefs.setEnabled(this, it); updateLive() }
        spinnerRow(setCard, "音源", Prefs.SOURCES.map { it.second },
            Prefs.SOURCES.indexOfFirst { it.first == Prefs.source(this) }.coerceAtLeast(0)) {
            Prefs.setSource(this, Prefs.SOURCES[it].first)
        }
        switchRow(setCard, "錄不到聲音時自動換音源", Prefs.autoFallback(this)) { Prefs.setAutoFallback(this, it) }
        spinnerRow(setCard, "接通後延遲開始", Prefs.DELAYS.map { if (it == 0) "立即" else "${it / 1000.0} 秒" },
            Prefs.DELAYS.indexOf(Prefs.startDelayMs(this)).coerceAtLeast(0)) {
            Prefs.setStartDelayMs(this, Prefs.DELAYS[it])
        }
        switchRow(setCard, "也錄其他通話軟體（WhatsApp、Messenger、Telegram…）", Prefs.allVoip(this)) { Prefs.setAllVoip(this, it); updateLive() }
        switchRow(setCard, "也錄普通電話", Prefs.recordPhone(this)) {
            Prefs.setRecordPhone(this, it)
            updateLive()
            if (it) askPermissions(true)
            if (it) Toast.makeText(this, "打一通電話測試看看，如果只錄到自己，可以試試開擴音或換音源", Toast.LENGTH_LONG).show()
        }
        spinnerRow(setCard, "藍芽耳機時", listOf("音源跟一般相同") + Prefs.SOURCES.map { it.second },
            Prefs.SOURCES.indexOfFirst { it.first == Prefs.btSource(this) } + 1) {
            Prefs.setBtSource(this, if (it == 0) -1 else Prefs.SOURCES[it - 1].first)
        }
        spinnerRow(setCard, "錄音品質", Prefs.QUALITIES.map { it.label }, Prefs.qualityIndex(this)) {
            Prefs.setQualityIndex(this, it)
        }
        switchRow(setCard, "錄音時畫面右上角顯示紅點", Prefs.overlay(this)) { Prefs.setOverlay(this, it) }
        switchRow(setCard, "錄音時顯示通知", Prefs.notify(this)) { Prefs.setNotify(this, it) }
        switchRow(setCard, "錄完跳通知（點了直接播放）", Prefs.doneNotify(this)) { Prefs.setDoneNotify(this, it) }

        // 錄音對象
        val whoCard = Ui.card(this)
        whoCard.addView(Ui.title(this, "👥 錄音對象"))
        root.addView(whoCard)
        spinnerRow(whoCard, "要錄誰", Prefs.CONTACT_MODES, Prefs.contactMode(this).coerceIn(0, 2)) {
            Prefs.setContactMode(this, it)
            refreshAll()
        }
        val listBtn = Ui.button(this, "", Ui.GRAY) { editContacts() }
        whoCard.addView(listBtn)
        whoCard.addView(Ui.note(this, "名字跟 LINE 通話通知上顯示的一樣，一行一個。也可以在錄音清單長按某一通，選「以後不錄」。"))
        refreshers += {
            val n = Prefs.contactList(this).size
            listBtn.text = "編輯名單（$n 人）"
            listBtn.visibility = if (Prefs.contactMode(this) == 0) View.GONE else View.VISIBLE
        }

        // 儲存空間
        val keepCard = Ui.card(this)
        keepCard.addView(Ui.title(this, "🗂 自動清理"))
        root.addView(keepCard)
        spinnerRow(keepCard, "保留", Prefs.KEEP_DAYS.map { if (it == 0) "永久保留" else "最近 $it 天" },
            Prefs.KEEP_DAYS.indexOf(Prefs.keepDays(this)).coerceAtLeast(0)) {
            Prefs.setKeepDays(this, Prefs.KEEP_DAYS[it])
        }
        keepCard.addView(Ui.note(this, "超過天數的錄音會在每次錄完後自動刪除，加了星號的不會刪。"))

        // 快速設定磚
        val tileCard = Ui.card(this)
        tileCard.addView(Ui.title(this, "⚡ 快速設定按鈕"))
        tileCard.addView(Ui.note(this, "加到下拉選單後，一眼就能看到是否待命；點一下可以手動開始／停止錄音，長按打開 App。"))
        tileCard.addView(Ui.button(this, "加到下拉快速設定", Ui.GREEN) { addTile() })
        root.addView(tileCard)

        // 麥克風測試
        val testCard = Ui.card(this)
        testCard.addView(Ui.title(this, "🎤 麥克風測試"))
        val testOut = Ui.note(this, "用目前選的音源錄 5 秒，看有沒有收到聲音")
        val testBtn = Ui.button(this, "開始試錄 5 秒", Ui.GRAY) {}
        testBtn.setOnClickListener { testRecord(testBtn, testOut) }
        testCard.addView(testBtn)
        testCard.addView(testOut)
        root.addView(testCard)

        // 外觀
        val lookCard = Ui.card(this)
        lookCard.addView(Ui.title(this, "🎨 外觀"))
        root.addView(lookCard)
        spinnerRow(lookCard, "深色模式", Prefs.THEMES, Prefs.theme(this)) {
            if (it != Prefs.theme(this)) {
                Prefs.setTheme(this, it)
                applyTheme(it)
            }
        }

        val fontRow = rowLayout()
        val fontLabel = TextView(this).apply {
            text = "字體大小 ${(Prefs.fontScale(this@MainActivity) * 100).toInt()}%"
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        fontRow.addView(fontLabel)
        fontRow.addView(Ui.button(this, "A−", Ui.GRAY) { changeFont(-1) }.apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) }
        })
        fontRow.addView(Ui.button(this, "A+", Ui.GRAY) { changeFont(1) })
        lookCard.addView(fontRow)
        lookCard.addView(Ui.note(this, "每個畫面右上角也有 A− / A+。"))

        // 備份與還原
        val bakCard = Ui.card(this)
        bakCard.addView(Ui.title(this, "💾 設定備份"))
        val bakRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bakRow.addView(Ui.button(this, "匯出設定", Ui.BLUE) { exportSettings() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) }
        })
        bakRow.addView(Ui.button(this, "匯入設定", Ui.GRAY) { importSettings() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) }
        })
        bakCard.addView(bakRow)
        bakCard.addView(Ui.note(this, "包含所有設定、錄音對象名單、星號和備註。換機時先把錄音檔搬過去，再匯入設定。"))
        root.addView(bakCard)

        // 關於與更新
        val aboutCard = Ui.card(this)
        aboutCard.addView(Ui.title(this, "ℹ️ 版本 v${BuildConfig.VERSION_NAME}"))
        updateBtn = Ui.button(this, "🔄 檢查更新", Ui.GRAY) { onUpdateClick() }
        aboutCard.addView(updateBtn)
        aboutCard.addView(Ui.note(this, "錄音檔位置：內部儲存空間 / ${Storage.REL.trimEnd('/')}"))
        root.addView(aboutCard)
    }

    private fun updateLive() {
        val title: String
        val sub: String
        val color: Int
        when {
            !Prefs.enabled(this) -> {
                title = "⏸ 已暫停"; sub = "自動錄音已關閉，可在下方設定打開"; color = Ui.GRAY
            }
            RecorderAccessibilityService.instance == null -> {
                title = "❌ 錄音服務沒有執行"; sub = "點這裡開啟無障礙服務"; color = Ui.RED
            }
            RecorderAccessibilityService.isRecording -> {
                title = "🔴 正在錄音  ${fmtDur(RecorderAccessibilityService.elapsedMs)}"
                sub = RecorderAccessibilityService.currentWho ?: ""; color = Ui.RED
            }
            else -> {
                title = "🟢 待命中"
                val what = mutableListOf(if (Prefs.allVoip(this)) "LINE 和其他通話軟體" else "LINE")
                if (Prefs.recordPhone(this)) what += "普通電話"
                sub = "${what.joinToString("、")}通話時會自動錄音"
                color = Ui.GREEN
            }
        }
        statusTitle.text = title
        statusSub.text = sub
        statusCard.background = Ui.rounded(this, color, 18)
    }

    private fun updateStats() {
        val ctx = applicationContext
        Thread {
            val list = Storage.list(ctx)
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val startOfDay = cal.timeInMillis / 1000
            val today = list.count { it.dateSec >= startOfDay }
            val last = list.firstOrNull()
            val problems = RecLog.todayProblems(ctx)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val lastText = if (last != null)
                    " · 最後一通 " + SimpleDateFormat("M/d HH:mm", Locale.TAIWAN).format(Date(last.dateSec * 1000)) else ""
                statsText.text = "今天錄了 $today 通$lastText"
                recBtn.text = "🎧 錄音清單（${list.size}）"
                logBtn.text = if (problems > 0) "📋 運作紀錄（⚠$problems）" else "📋 運作紀錄"
                Ui.tint(logBtn, if (problems > 0) Ui.ORANGE else Ui.BLUE)
            }
        }.start()
    }

    private fun updateSetupHeader() {
        val ok = checks.count { it() }
        val total = checks.size
        val allOk = ok == total
        val expanded = setupExpanded ?: !allOk
        setupBody.visibility = if (expanded) View.VISIBLE else View.GONE
        val head = if (allOk) "✅ 必要設定全部完成" else "⚠️ 必要設定 $ok/$total 完成"
        setupHeader.text = head + (if (expanded) "   ▲" else "   ▼")
        setupHeader.setTextColor(if (allOk) Ui.GREEN else Ui.ORANGE)
    }

    /** 有開「也錄普通電話」才顯示：通話紀錄權限（電話錄音檔名用） */
    private fun phonePermRow(parent: LinearLayout) {
        val row = rowLayout()
        val tv = TextView(this).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        val btn = Ui.button(this, "授權", Ui.GREEN) { askPermissions(true) }
        row.addView(tv); row.addView(btn); parent.addView(row)
        checks += { !Prefs.recordPhone(this) || granted(Manifest.permission.READ_CALL_LOG) }
        refreshers += {
            val on = Prefs.recordPhone(this)
            val ok = granted(Manifest.permission.READ_CALL_LOG)
            row.visibility = if (on) View.VISIBLE else View.GONE
            tv.text = "${if (ok) "✅" else "❌"} 通話紀錄、聯絡人（電話錄音檔名用）"
            btn.visibility = if (ok) View.GONE else View.VISIBLE
        }
    }

    private fun accessibilityRow(parent: LinearLayout) {
        val row = rowLayout()
        val tv = TextView(this).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        val btn = Ui.button(this, "前往", Ui.GREEN) { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        row.addView(tv); row.addView(btn); parent.addView(row)
        checks += { accessibilityOn() && RecorderAccessibilityService.instance != null }
        refreshers += {
            val on = accessibilityOn()
            val running = RecorderAccessibilityService.instance != null
            tv.text = when {
                on && running -> "✅ 無障礙服務"
                on -> "⚠️ 無障礙服務已開但沒執行，請關掉再開"
                else -> "❌ 無障礙服務（找「${getString(R.string.app_name)}」）"
            }
            btn.visibility = if (on && running) View.GONE else View.VISIBLE
        }
    }

    /** 只改這個 App 的深淺色，系統會記住，重開 App 也一樣 */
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

    private fun editContacts() {
        val et = EditText(this).apply {
            setText(Prefs.contactList(this@MainActivity).joinToString("\n"))
            hint = "一行一個名字"
            minLines = 5
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(et, LinearLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(this)
            .setTitle(if (Prefs.contactMode(this) == 1) "只錄這些人" else "這些人不錄")
            .setView(box)
            .setPositiveButton("儲存") { _, _ ->
                Prefs.setContactList(this, et.text.toString().lines())
                refreshAll()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun addTile() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(this, RecTileService::class.java),
                    "LINE錄音",
                    Icon.createWithResource(this, R.drawable.ic_stat),
                    mainExecutor
                ) { result ->
                    val msg = when (result) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "已加到快速設定"
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "已經加過了"
                        else -> "沒有加入。可以下拉快速設定 → 編輯，手動把「LINE錄音」拖進去"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
                return
            } catch (_: Exception) {
            }
        }
        Toast.makeText(this, "請下拉快速設定 → 編輯，把「LINE錄音」拖進去", Toast.LENGTH_LONG).show()
    }

    // ───────────── 更新 ─────────────

    private fun onUpdateClick() {
        val rel = latest
        when {
            downloadId >= 0 -> Toast.makeText(this, "下載中，請稍候", Toast.LENGTH_SHORT).show()
            rel != null && Updater.isNewer(rel.version, BuildConfig.VERSION_NAME) -> confirmUpdate(rel)
            else -> checkUpdate(silent = false)
        }
    }

    private fun checkUpdate(silent: Boolean) {
        if (checking) return
        checking = true
        if (!silent) updateBtn.text = "檢查中…"
        Thread {
            val result = try { Result.success(Updater.fetchLatest()) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                checking = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                val rel = result.getOrNull()
                if (rel != null && Updater.isNewer(rel.version, BuildConfig.VERSION_NAME)) {
                    latest = rel
                    updateBtn.text = "⬆️ 有新版 v${rel.version}，點這裡更新"
                    Ui.tint(updateBtn, Ui.ORANGE)
                    if (!silent) confirmUpdate(rel)
                } else {
                    updateBtn.text = "🔄 檢查更新"
                    if (!silent) {
                        val msg = if (rel != null) "已經是最新版 v${BuildConfig.VERSION_NAME}"
                        else "檢查失敗：${result.exceptionOrNull()?.message ?: "未知錯誤"}"
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    }
                }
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
            open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        try {
            downloadId = Updater.download(this, rel)
        } catch (e: Exception) {
            Toast.makeText(this, "無法下載：${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        updateBtn.isEnabled = false
        val poll = object : Runnable {
            override fun run() {
                val (status, pct) = Updater.progress(this@MainActivity, downloadId)
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        updateBtn.text = "✅ 下載完成，開啟安裝…"
                        updateBtn.isEnabled = true
                        try { Updater.install(this@MainActivity, downloadId) } catch (e: Exception) {
                            Toast.makeText(this@MainActivity, "無法開啟安裝：${e.message}", Toast.LENGTH_LONG).show()
                        }
                        downloadId = -1L
                    }
                    DownloadManager.STATUS_FAILED -> {
                        updateBtn.text = "❌ 下載失敗，點這裡重試"
                        updateBtn.isEnabled = true
                        downloadId = -1L
                    }
                    else -> {
                        updateBtn.text = "下載中… $pct%"
                        h.postDelayed(this, 500)
                    }
                }
            }
        }
        h.post(poll)
    }

    // ───────────── 小工具 ─────────────

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun rowLayout() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
    }

    private fun statusRow(parent: LinearLayout, label: String, check: () -> Boolean, btnText: String, action: () -> Unit) {
        val row = rowLayout()
        val tv = TextView(this).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        val btn = Ui.button(this, btnText, Ui.GREEN) { action() }
        row.addView(tv); row.addView(btn); parent.addView(row)
        checks += check
        refreshers += {
            val ok = check()
            tv.text = "${if (ok) "✅" else "❌"} $label"
            btn.visibility = if (ok) View.GONE else View.VISIBLE
        }
    }

    private fun manualRow(parent: LinearLayout, label: String, btnText: String, action: () -> Unit) {
        val row = rowLayout()
        row.addView(TextView(this).apply {
            text = "⬜ $label"
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(Ui.button(this, btnText, Ui.GRAY) { action() })
        parent.addView(row)
    }

    private fun switchRow(parent: LinearLayout, label: String, value: Boolean, onChange: (Boolean) -> Unit) {
        parent.addView(Switch(this).apply {
            text = label
            isChecked = value
            minimumHeight = dp(48)
            setOnCheckedChangeListener { _, v -> onChange(v) }
        })
    }

    private fun spinnerRow(parent: LinearLayout, label: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
        val row = rowLayout()
        row.addView(TextView(this).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(12) }
        })
        val sp = Spinner(this).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options)
        sp.setSelection(selected)
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, position: Int, id: Long) = onSelect(position)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        row.addView(sp)
        parent.addView(row)
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions(force: Boolean = false) {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_MEDIA_AUDIO)
        if (Prefs.recordPhone(this)) perms += listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS)
        val need = perms.filter { !granted(it) }
        if (need.isEmpty()) return
        val sp = getSharedPreferences("settings", MODE_PRIVATE)
        // 每個權限問過一次、又被拒絕到不再跳視窗，才改開設定頁
        val blocked = force && need.all { sp.getBoolean("asked_$it", false) && !shouldShowRequestPermissionRationale(it) }
        sp.edit().apply { need.forEach { putBoolean("asked_$it", true) } }.apply()
        if (blocked) open(appDetails()) else requestPermissions(need.toTypedArray(), 1)
    }

    private fun accessibilityOn(): Boolean {
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return s.split(':').any {
            val cn = ComponentName.unflattenFromString(it)
            cn != null && cn.packageName == packageName && cn.className == RecorderAccessibilityService::class.java.name
        }
    }

    private fun notifListenerOn(): Boolean = try {
        getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(this, LineNotificationListener::class.java))
    } catch (_: Exception) {
        false
    }

    private fun batteryOk() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun appDetails() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    private fun open(vararg intents: Intent) {
        for (i in intents) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
        Toast.makeText(this, "打不開設定頁，請手動到系統設定找", Toast.LENGTH_LONG).show()
    }

    private fun testRecord(btn: Button, out: TextView) {
        if (!granted(Manifest.permission.RECORD_AUDIO)) { askPermissions(true); return }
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
            out.text = "❌ ${Prefs.sourceName(src)} 無法錄音：${e.message ?: e.javaClass.simpleName}"
            return
        }
        btn.isEnabled = false
        var max = 0
        var n = 0
        val tick = object : Runnable {
            override fun run() {
                max = maxOf(max, try { r.maxAmplitude } catch (_: Exception) { 0 })
                n++
                if (n < 10) {
                    btn.text = "錄音中… ${5 - n / 2} 秒"
                    out.text = "請對手機說話（目前音量 $max）"
                    h.postDelayed(this, 500)
                } else {
                    try { r.stop() } catch (_: Exception) {}
                    r.release()
                    f.delete()
                    btn.isEnabled = true
                    btn.text = "開始試錄 5 秒"
                    out.text = if (max > 0) "✅ ${Prefs.sourceName(src)} 有收到聲音（最大音量 $max）"
                    else "❌ ${Prefs.sourceName(src)} 完全沒有聲音，請換別的音源"
                }
            }
        }
        h.postDelayed(tick, 500)
    }
}
