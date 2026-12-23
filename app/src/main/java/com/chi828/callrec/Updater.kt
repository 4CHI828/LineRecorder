package com.chi828.callrec

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 從 GitHub Releases 檢查新版、下載並開啟安裝畫面 */
object Updater {
    const val REPO = "4CHI828/LineRecorder"
    private const val APK_MIME = "application/vnd.android.package-archive"

    /** apkUrl 是跟目前同一版（完整版／精簡版）的安裝檔，otherUrl 是另一版的 */
    data class Release(val version: String, val apkUrl: String, val notes: String, val otherUrl: String? = null)

    /** 精簡版的檔名含「-lite-」 */
    private fun isLite(name: String) = name.contains("-lite-")

    /** 要在背景執行緒呼叫 */
    fun fetchLatest(): Release {
        val conn = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            val code = conn.responseCode
            if (code == 404) throw IOException("GitHub 上還沒有發布版本（或 repo 不是公開的）")
            if (code != 200) throw IOException("GitHub 回應 $code")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val version = json.getString("tag_name").removePrefix("v").removePrefix("V")
            val assets = json.getJSONArray("assets")
            var url = ""
            var other: String? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.getString("name")
                if (!name.endsWith(".apk")) continue
                val u = a.getString("browser_download_url")
                if (isLite(name) == !BuildConfig.OFFLINE_ASR) url = u else other = u
            }
            if (url.isEmpty()) throw IOException("這個版本沒有 APK 檔")
            return Release(version, url, json.optString("body", ""), other)
        } finally {
            conn.disconnect()
        }
    }

    fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val l = local.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    fun download(c: Context, rel: Release): Long {
        // 清掉以前下載的安裝檔
        try { c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.listFiles { f -> f.name.endsWith(".apk") }?.forEach { it.delete() } } catch (_: Exception) {}
        val req = DownloadManager.Request(Uri.parse(rel.apkUrl))
            .setTitle("通話錄音-奇奇828 v${rel.version}")
            .setMimeType(APK_MIME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(c, Environment.DIRECTORY_DOWNLOADS, "LineRecorder-v${rel.version}.apk")
        return c.getSystemService(DownloadManager::class.java).enqueue(req)
    }

    /** 回傳 (狀態, 進度 0-100)；狀態用 DownloadManager.STATUS_* */
    fun progress(c: Context, id: Long): Pair<Int, Int> {
        val dm = c.getSystemService(DownloadManager::class.java)
        dm.query(DownloadManager.Query().setFilterById(id))?.use { cur ->
            if (cur.moveToFirst()) {
                val status = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val done = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                val pct = if (total > 0) (done * 100 / total).toInt() else 0
                return status to pct
            }
        }
        return DownloadManager.STATUS_FAILED to 0
    }

    fun install(c: Context, id: Long) {
        val uri = c.getSystemService(DownloadManager::class.java).getUriForDownloadedFile(id)
            ?: throw IOException("找不到下載的檔案")
        c.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/**
 * 全 App 共用的更新狀態：每個畫面右上角有新版時顯示紅色「更新」，按了直接下載安裝。
 * 最多 30 分鐘檢查一次。
 */
object UpdateHub {
    @Volatile var latest: Updater.Release? = null
        private set
    @Volatile private var lastCheck = 0L
    @Volatile private var checking = false
    var downloadId = -1L
        private set
    var percent = 0
        private set
    val downloading get() = downloadId >= 0

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val listeners = mutableListOf<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = main.post { listeners.toList().forEach { it() } }

    fun check(c: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (checking || (!force && now - lastCheck < 30 * 60_000L)) return
        checking = true
        Thread {
            try {
                val rel = Updater.fetchLatest()
                latest = if (Updater.isNewer(rel.version, BuildConfig.VERSION_NAME)) rel else null
                lastCheck = System.currentTimeMillis()
            } catch (_: Exception) {
                // 沒網路之類的，下次開畫面再試
            } finally {
                checking = false
                changed()
            }
        }.start()
    }

    /** 換成另一版（完整版／精簡版）：下載最新的另一版並開啟安裝畫面 */
    fun switchEdition(a: android.app.Activity) {
        android.widget.Toast.makeText(a, "查詢中…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            val r = try { Result.success(Updater.fetchLatest()) } catch (e: Exception) { Result.failure(e) }
            main.post {
                if (a.isFinishing || a.isDestroyed) return@post
                val rel = r.getOrNull()
                val msg = when {
                    rel == null -> "查詢失敗：${r.exceptionOrNull()?.message}"
                    rel.otherUrl == null -> "最新版還沒有另一版的安裝檔"
                    Updater.isNewer(BuildConfig.VERSION_NAME, rel.version) -> "GitHub 上的版本比較舊，不能換"
                    else -> null
                }
                if (msg != null) android.widget.Toast.makeText(a, msg, android.widget.Toast.LENGTH_LONG).show()
                else start(a, rel!!.copy(apkUrl = rel.otherUrl!!))
            }
        }.start()
    }

    /** 直接下載並開啟安裝畫面 */
    fun start(a: android.app.Activity, which: Updater.Release? = latest) {
        val rel = which ?: return
        if (downloading) {
            android.widget.Toast.makeText(a, "下載中 $percent%，好了會自動跳出安裝", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (!a.packageManager.canRequestPackageInstalls()) {
            android.widget.Toast.makeText(a, "請允許「安裝未知應用程式」，再回來按一次「更新」", android.widget.Toast.LENGTH_LONG).show()
            try {
                a.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            } catch (_: Exception) {
            }
            return
        }
        val app = a.applicationContext
        try {
            downloadId = Updater.download(app, rel)
        } catch (e: Exception) {
            android.widget.Toast.makeText(a, "無法下載：${e.message}", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        percent = 0
        RecLog.i(app, "開始下載新版 v${rel.version}")
        android.widget.Toast.makeText(a, "開始下載 v${rel.version}", android.widget.Toast.LENGTH_SHORT).show()
        changed()
        val poll = object : Runnable {
            override fun run() {
                val (status, pct) = Updater.progress(app, downloadId)
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        try {
                            Updater.install(app, downloadId)
                        } catch (e: Exception) {
                            android.widget.Toast.makeText(app, "無法開啟安裝：${e.message}", android.widget.Toast.LENGTH_LONG).show()
                        }
                        downloadId = -1L
                    }
                    DownloadManager.STATUS_FAILED -> {
                        android.widget.Toast.makeText(app, "下載失敗，請再按一次「更新」", android.widget.Toast.LENGTH_LONG).show()
                        downloadId = -1L
                    }
                    else -> {
                        if (pct != percent) { percent = pct; changed() }
                        main.postDelayed(this, 500)
                        return
                    }
                }
                changed()
            }
        }
        main.post(poll)
    }
}
