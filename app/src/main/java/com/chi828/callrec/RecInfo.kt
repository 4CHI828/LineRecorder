package com.chi828.callrec

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/** 從錄音檔名解析資料：App_名字_yyyy-MM-dd_HH-mm-ss.m4a */
object RecInfo {
    private val iconCache = HashMap<String, Drawable?>()

    fun appOf(fileName: String): String {
        val prefix = fileName.substringBefore('_', "")
        return when {
            prefix.isEmpty() -> "其他"
            prefix == "VoIP" -> "網路通話"
            else -> prefix
        }
    }

    /** 對方名字；沒有時回傳「LINE 通話」這類文字 */
    fun callerOf(fileName: String): String {
        var n = fileName.removeSuffix(".m4a").substringAfter('_', "")
        n = if (n.length >= 19) n.dropLast(19).trimEnd('_') else ""
        return n.ifBlank { "${appOf(fileName)} 通話" }
    }

    fun hasCaller(fileName: String): Boolean {
        val c = callerOf(fileName)
        return !c.endsWith(" 通話") && c != RecorderAccessibilityService.MANUAL_LABEL
    }

    /** 截取的片段或放大過的複本：統計時不重複算 */
    fun isClip(fileName: String) = isLouder(fileName) || fileName.contains("（片段") || fileName.contains("_片段")

    fun isLouder(fileName: String) = fileName.contains("（放大）") || fileName.contains("_放大_")

    /** 通話軟體的 App 圖示；電話、手動錄音、找不到的回傳 null（改用頭像） */
    fun appIcon(c: Context, label: String): Drawable? {
        if (label == CallState.labelOf(CallState.PHONE)) return null
        return iconCache.getOrPut(label) {
            for (p in CallState.pkgsOfLabel(label)) {
                try { return@getOrPut c.packageManager.getApplicationIcon(p) } catch (_: Exception) {}
            }
            null
        }
    }

    /**
     * 錄音的圖示：通話軟體用 App 圖示，電話和其他用名字第一個字的頭像。
     * 回傳可重複使用的 FrameLayout，用 bind() 換內容。
     */
    fun iconView(c: Context, sizeDp: Int = 36): FrameLayout = FrameLayout(c).apply {
        val s = Ui.dp(c, sizeDp)
        addView(ImageView(c), FrameLayout.LayoutParams(s, s))
        addView(Ui.avatar(c, "?", sizeDp).apply { layoutParams = FrameLayout.LayoutParams(s, s) })
    }

    fun bind(c: Context, frame: FrameLayout, fileName: String) {
        val img = frame.getChildAt(0) as ImageView
        val av = frame.getChildAt(1) as TextView
        val d = appIcon(c, appOf(fileName))
        if (d != null) {
            img.setImageDrawable(d)
            img.visibility = View.VISIBLE
            av.visibility = View.GONE
        } else {
            val name = if (hasCaller(fileName)) callerOf(fileName) else appOf(fileName)
            av.text = name.trim().take(1).ifEmpty { "?" }
            (av.background as? android.graphics.drawable.GradientDrawable)?.setColor(Ui.avatarColor(name))
            av.visibility = View.VISIBLE
            img.visibility = View.GONE
        }
    }
}
