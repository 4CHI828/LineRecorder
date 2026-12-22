package com.chi828.callrec

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 設定精靈：一步一步完成必要設定。完成的步驟會自動打勾。 */
class SetupActivity : BaseActivity() {

    private class Step(
        val icon: Int,
        val title: String,
        val body: String,
        val actionText: String?,
        val done: (() -> Boolean)?,        // null = 無法自動判斷（要自己按「設定好了」）
        val action: () -> Unit,
    )

    private lateinit var steps: List<Step>
    private var index = 0

    private lateinit var dots: LinearLayout
    private lateinit var iconView: ImageView
    private lateinit var titleView: TextView
    private lateinit var bodyView: TextView
    private lateinit var stateView: TextView
    private lateinit var actionBtn: Button
    private lateinit var backBtn: Button
    private lateinit var nextBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "設定精靈"
        Prefs.setSetupDone(this, true)       // 只在第一次打開 App 時自動跳出
        steps = buildSteps()
        index = savedInstanceState?.getInt("i", 0) ?: 0

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(16), dp(22), dp(20))
        }
        dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        root.addView(dots, LinearLayout.LayoutParams(-1, -2))

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(28), 0, dp(12))
        }
        iconView = ImageView(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.tint(this@SetupActivity)) }
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        content.addView(iconView, LinearLayout.LayoutParams(dp(88), dp(88)))
        titleView = TextView(this).apply {
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.text(this@SetupActivity))
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(10))
        }
        content.addView(titleView, LinearLayout.LayoutParams(-1, -2))
        bodyView = TextView(this).apply {
            textSize = 15f
            setTextColor(Ui.muted(this@SetupActivity))
            setLineSpacing(0f, 1.25f)
        }
        content.addView(bodyView, LinearLayout.LayoutParams(-1, -2))
        stateView = TextView(this).apply {
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(6))
        }
        content.addView(stateView, LinearLayout.LayoutParams(-1, -2))
        actionBtn = Ui.button(this, "", Ui.GREEN) { steps[index].action() }
        content.addView(actionBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        backBtn = Ui.button(this, "上一步", Ui.GRAY) { go(index - 1) }
        nextBtn = Ui.button(this, "下一步", Ui.GREEN) { next() }
        nav.addView(backBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        nav.addView(nextBtn, LinearLayout.LayoutParams(0, -2, 1.4f).apply { marginStart = dp(6) })
        root.addView(nav)
        setPage(root)
        show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("i", index)
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        show()
    }

    private fun buildSteps(): List<Step> = listOf(
        Step(R.drawable.ic_mic, "歡迎使用 LINE錄音",
            "接下來會帶你完成幾個設定，大約 2 分鐘。\n\n全部完成後，LINE 通話時就會自動錄音，不用每次手動按。",
            null, null) {},
        Step(R.drawable.ic_shield, "允許權限",
            "• 麥克風：錄音一定要\n• 通知：顯示「錄音中」和「已錄好」\n• 音樂和音訊：在清單裡看到之前的錄音" +
                (if (Prefs.recordPhone(this)) "\n• 通話紀錄、聯絡人：普通電話的檔名用聯絡人名稱" else ""),
            "允許權限", { Checks.permissions(this) }) { askPerms() },
        Step(R.drawable.ic_access, "開啟無障礙服務",
            "這是錄到通話聲音的關鍵。\n\n按下面的按鈕 → 找「${getString(R.string.app_name)}」→ 開啟。\n\n如果是灰色不能開：到「應用程式資訊」→ 右上角「⋮」→「允許受限設定」，再回來開。",
            "前往無障礙設定", { Checks.accessibility(this) }) {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        },
        Step(R.drawable.ic_notif, "開啟通知存取",
            "讓 App 看到 LINE 等通話軟體的來電通知，用來判斷是誰打來的，存檔時會用對方名字當檔名。",
            "前往通知存取設定", { Checks.notifListener(this) }) {
            open(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(this, LineNotificationListener::class.java).flattenToString()
                ),
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            )
        },
        Step(R.drawable.ic_battery, "電池不最佳化",
            "避免手機為了省電把錄音服務關掉，這是「常常沒錄到」最常見的原因。",
            "設定電池", { Checks.battery(this) }) {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        },
        Step(R.drawable.ic_bolt, "小米自啟動、省電無限制",
            "小米手機還有兩個地方要設定（App 沒辦法自動檢查）：\n\n1. 自啟動：打開\n2. 應用程式資訊 → 省電策略：無限制\n\n另外建議在多工畫面把本 App 的卡片往下拉鎖定。",
            "前往自啟動設定", null) {
            open(
                Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        },
        Step(R.drawable.ic_tile, "加入快速設定按鈕（選擇性）",
            "下拉選單會多一顆「LINE錄音」，一眼看出是否待命，也能手動開始／停止錄音。",
            "加入快速設定", null) { addTile() },
        Step(R.drawable.ic_check, "設定完成",
            "之後 LINE 通話時會自動錄音。\n\n如果有一通沒錄到，到「設定 → 運作紀錄」看原因，或把紀錄分享給開發者。",
            null, null) {},
    )

    private fun go(i: Int) {
        index = i.coerceIn(0, steps.size - 1)
        show()
    }

    private fun next() {
        if (index == steps.size - 1) {
            Prefs.setSetupDone(this, true)
            finish()
            return
        }
        go(index + 1)
    }

    private fun show() {
        if (!::steps.isInitialized || !::dots.isInitialized) return
        val s = steps[index]
        iconView.setImageDrawable(Ui.drawable(this, s.icon, Ui.GREEN, 48))
        titleView.text = s.title
        bodyView.text = s.body
        val done = s.done?.invoke()
        when (done) {
            true -> { stateView.text = "✓ 已完成"; stateView.setTextColor(Ui.GREEN) }
            false -> { stateView.text = "尚未完成"; stateView.setTextColor(Ui.ORANGE) }
            null -> stateView.text = ""
        }
        stateView.visibility = if (done == null) View.GONE else View.VISIBLE
        if (s.actionText != null && done != true) {
            actionBtn.visibility = View.VISIBLE
            actionBtn.text = s.actionText
        } else {
            actionBtn.visibility = View.GONE
        }
        backBtn.visibility = if (index == 0) View.INVISIBLE else View.VISIBLE
        nextBtn.text = when {
            index == 0 -> "開始"
            index == steps.size - 1 -> "完成"
            done == false -> "先跳過"
            s.done == null && s.actionText != null -> "設定好了，下一步"
            else -> "下一步"
        }
        Ui.tint(nextBtn, if (done == false) Ui.GRAY else Ui.GREEN)

        dots.removeAllViews()
        steps.forEachIndexed { i, st ->
            val ok = st.done?.invoke() == true
            val color = when {
                i == index -> Ui.GREEN
                ok -> Ui.tint(this, Ui.GREEN, 110)
                else -> Ui.border(this)
            }
            dots.addView(View(this).apply { background = Ui.rounded(this@SetupActivity, color, 4) },
                LinearLayout.LayoutParams(if (i == index) dp(22) else dp(8), dp(8)).apply { marginEnd = dp(5) })
        }
    }

    private fun askPerms() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_MEDIA_AUDIO)
        if (Prefs.recordPhone(this)) perms += listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS)
        val need = perms.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (need.isEmpty()) { show(); return }
        val sp = getSharedPreferences("settings", MODE_PRIVATE)
        val blocked = need.all { sp.getBoolean("asked_$it", false) && !shouldShowRequestPermissionRationale(it) }
        sp.edit().apply { need.forEach { putBoolean("asked_$it", true) } }.apply()
        if (blocked) {
            Toast.makeText(this, "請在「權限」裡手動允許", Toast.LENGTH_LONG).show()
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } else {
            requestPermissions(need.toTypedArray(), 1)
        }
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
                        else -> "沒有加入，之後可以在「設定」再加"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
                return
            } catch (_: Exception) {
            }
        }
        Toast.makeText(this, "請下拉快速設定 → 編輯，把「LINE錄音」拖進去", Toast.LENGTH_LONG).show()
    }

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
}
