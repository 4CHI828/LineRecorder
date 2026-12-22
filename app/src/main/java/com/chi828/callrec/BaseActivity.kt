package com.chi828.callrec

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast

/**
 * 所有畫面的共同基底：套用 App 自己的字體大小，右上角有 A− / A+ 可以調整。
 */
open class BaseActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        val cfg = Configuration(newBase.resources.configuration)
        cfg.fontScale = cfg.fontScale * Prefs.fontScale(newBase)
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_SMALLER, 0, "A−").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, MENU_BIGGER, 1, "A+").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        MENU_SMALLER -> { changeFont(-1); true }
        MENU_BIGGER -> { changeFont(1); true }
        else -> super.onOptionsItemSelected(item)
    }

    protected fun changeFont(delta: Int) {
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

    companion object {
        private const val MENU_SMALLER = 9001
        private const val MENU_BIGGER = 9002
    }
}
