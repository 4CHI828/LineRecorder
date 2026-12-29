package com.chi828.callrec

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** 共用的介面樣式 */
object Ui {
    val LINE_GREEN = Color.parseColor("#06C755")

    /** 主色：LINE 綠，或跟隨桌布的 Material You 顏色（每個畫面開啟時由 init 設定） */
    var GREEN = LINE_GREEN
        private set

    /** 當底色用的主色（按鈕、狀態卡、開關）。亮色配色在白天模式下，GREEN 會加深成看得清楚的字色，這個維持原本的亮色 */
    var FILL = LINE_GREEN
        private set

    /** 放在這個底色上的字：亮色用深色字，其他用白字 */
    fun on(bg: Int) = Tone.on(bg)

    val RED = Color.parseColor("#E53935")
    val ORANGE = Color.parseColor("#FB8C00")
    val BLUE = Color.parseColor("#1E88E5")
    val GRAY = Color.parseColor("#757575")
    val STAR = Color.parseColor("#F5A623")
    val CARD = Color.parseColor("#1A808080")

    fun init(c: Context) {
        FILL = paletteColor(c, Prefs.palette(c))
        GREEN = if (isDark(c)) FILL else Tone.onLight(FILL)
    }

    /** 第 i 個配色的主色 */
    fun paletteColor(c: Context, i: Int): Int {
        val hex = Prefs.PALETTE_COLORS.getOrNull(i)?.second
        if (hex != null) return Color.parseColor(hex)
        return try { c.getColor(android.R.color.system_accent1_500) } catch (_: Exception) { LINE_GREEN }
    }

    /** 把顏色調暗（factor 0～1，越小越暗） */
    fun shade(color: Int, factor: Float): Int = Color.rgb(
        (Color.red(color) * factor).toInt().coerceIn(0, 255),
        (Color.green(color) * factor).toInt().coerceIn(0, 255),
        (Color.blue(color) * factor).toInt().coerceIn(0, 255),
    )

    /** 狀態卡用的斜向漸層 */
    fun gradient(c: Context, color: Int, radiusDp: Int = 22) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR, intArrayOf(color, shade(color, if (Tone.isBright(color)) 0.85f else 0.72f))
    ).apply { cornerRadius = dp(c, radiusDp).toFloat() }

    /** 開關用主色 */
    fun styleSwitch(c: Context, sw: android.widget.CompoundButton) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val sSwitch = sw as? android.widget.Switch ?: return
        sSwitch.thumbTintList = ColorStateList(states, intArrayOf(Color.WHITE, if (isDark(c)) Color.parseColor("#9AA09A") else Color.WHITE))
        sSwitch.trackTintList = ColorStateList(states, intArrayOf(FILL, if (isDark(c)) Color.parseColor("#3A3F3A") else Color.parseColor("#C9CEC9")))
    }

    fun isDark(c: Context) =
        (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun pageBg(c: Context) = if (isDark(c)) Color.parseColor("#121412") else Color.parseColor("#F4F6F4")
    fun surface(c: Context) = if (isDark(c)) Color.parseColor("#1E211E") else Color.WHITE
    fun border(c: Context) = if (isDark(c)) Color.parseColor("#2E322E") else Color.parseColor("#E4E7E4")
    fun muted(c: Context) = if (isDark(c)) Color.parseColor("#A3A8A3") else Color.parseColor("#6B716B")
    fun text(c: Context) = if (isDark(c)) Color.parseColor("#ECEEEC") else Color.parseColor("#1B1D1B")

    /** 主色的淡色背景（選中的分頁、標籤） */
    fun tint(c: Context, color: Int = GREEN, alpha: Int = 40) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun rounded(c: Context, color: Int, radiusDp: Int = 16) = GradientDrawable().apply {
        cornerRadius = dp(c, radiusDp).toFloat()
        setColor(color)
    }

    fun cardBg(c: Context) = GradientDrawable().apply {
        cornerRadius = dp(c, 18).toFloat()
        setColor(surface(c))
        setStroke(dp(c, 1).coerceAtLeast(1), border(c))
    }

    fun card(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg(c)
        setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 10) }
    }

    fun title(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 0, 0, dp(c, 6))
    }

    /** 分組小標題（綠色小字） */
    fun section(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(GREEN)
        setPadding(dp(c, 6), dp(c, 16), 0, dp(c, 2))
    }

    fun note(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(muted(c))
        setPadding(0, dp(c, 6), 0, dp(c, 2))
    }

    fun drawable(c: Context, res: Int, color: Int, sizeDp: Int = 20): Drawable? =
        c.getDrawable(res)?.mutate()?.apply {
            setTint(color)
            val s = dp(c, sizeDp)
            setBounds(0, 0, s, s)
        }

    fun icon(c: Context, res: Int, color: Int, sizeDp: Int = 22): ImageView = ImageView(c).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(color)
        layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
    }

    fun button(c: Context, text: String, color: Int = FILL, iconRes: Int = 0, onClick: () -> Unit): Button = Button(c).apply {
        this.text = text
        isAllCaps = false
        setTextColor(on(color))
        backgroundTintList = ColorStateList.valueOf(color)
        if (iconRes != 0) {
            setCompoundDrawablesRelative(drawable(c, iconRes, on(color), 18), null, null, null)
            compoundDrawablePadding = dp(c, 6)
        }
        setOnClickListener { onClick() }
    }

    fun tint(b: Button, color: Int) {
        b.backgroundTintList = ColorStateList.valueOf(color)
        b.setTextColor(on(color))
    }

    /** 名字第一個字的彩色圓形頭像 */
    fun avatarColor(name: String): Int {
        val colors = listOf("#8E6CD8", "#E5739B", "#F08A4B", "#2FA59A", "#4F8EDB", "#C2864A", "#7B9E3E", "#D65F5F")
        return Color.parseColor(colors[(name.hashCode() and 0x7fffffff) % colors.size])
    }

    fun avatar(c: Context, name: String, sizeDp: Int = 36): TextView = TextView(c).apply {
        text = name.trim().take(1).ifEmpty { "?" }
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(avatarColor(name))
        }
        layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
    }

    /** 設定頁的一行：圖示 + 標題（+ 說明）+ 右邊的值或開關 */
    fun settingRow(c: Context, iconRes: Int, title: String, sub: String? = null): Triple<LinearLayout, TextView, TextView> {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(c, 52)
            setPadding(0, dp(c, 6), 0, dp(c, 6))
            isClickable = true
            isFocusable = true
            val ta = c.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            background = ta.getDrawable(0)
            ta.recycle()
        }
        row.addView(icon(c, iconRes, muted(c), 22).apply {
            layoutParams = LinearLayout.LayoutParams(dp(c, 22), dp(c, 22)).apply { marginEnd = dp(c, 14) }
        })
        val mid = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val t = TextView(c).apply { text = title; textSize = 15f; setTextColor(Ui.text(c)) }
        val s = TextView(c).apply {
            textSize = 12.5f
            setTextColor(muted(c))
            visibility = if (sub == null) View.GONE else View.VISIBLE
            text = sub ?: ""
        }
        mid.addView(t)
        mid.addView(s)
        row.addView(mid)
        // 右邊的值：最多佔 40% 寬、一行，太長用「…」，不會把標題擠成一字一行
        val value = TextView(c).apply {
            textSize = 13.5f
            setTextColor(muted(c))
            gravity = Gravity.END
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = (c.resources.displayMetrics.widthPixels * 0.4f).toInt()
            setPadding(dp(c, 8), 0, 0, 0)
        }
        row.addView(value)
        return Triple(row, s, value)
    }

    /** 細分隔線 */
    fun divider(c: Context): View = View(c).apply {
        setBackgroundColor(border(c))
        layoutParams = LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(c, 36) }
    }
}

/** 文字有變才更新：設同樣的字也會讓整個畫面重排一次 */
internal fun android.widget.TextView.put(s: String) { if (text.toString() != s) text = s }
