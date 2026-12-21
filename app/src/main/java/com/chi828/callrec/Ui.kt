package com.chi828.callrec

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** 共用的介面樣式 */
object Ui {
    val GREEN = Color.parseColor("#06C755")
    val RED = Color.parseColor("#E53935")
    val ORANGE = Color.parseColor("#FB8C00")
    val BLUE = Color.parseColor("#1E88E5")
    val GRAY = Color.parseColor("#757575")
    val CARD = Color.parseColor("#1A808080")

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun rounded(c: Context, color: Int, radiusDp: Int = 16) = GradientDrawable().apply {
        cornerRadius = dp(c, radiusDp).toFloat()
        setColor(color)
    }

    fun card(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(c, CARD, 16)
        setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 12) }
    }

    fun title(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 0, 0, dp(c, 6))
    }

    fun note(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        textSize = 12.5f
        alpha = 0.7f
        setPadding(0, dp(c, 6), 0, dp(c, 2))
    }

    fun button(c: Context, text: String, color: Int = GREEN, onClick: () -> Unit): Button = Button(c).apply {
        this.text = text
        isAllCaps = false
        setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(color)
        setOnClickListener { onClick() }
    }

    fun tint(b: Button, color: Int) {
        b.backgroundTintList = ColorStateList.valueOf(color)
    }
}
