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

    data class Release(val version: String, val apkUrl: String, val notes: String)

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
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name").endsWith(".apk")) {
                    url = a.getString("browser_download_url"); break
                }
            }
            if (url.isEmpty()) throw IOException("這個版本沒有 APK 檔")
            return Release(version, url, json.optString("body", ""))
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
        val req = DownloadManager.Request(Uri.parse(rel.apkUrl))
            .setTitle("LINE錄音-奇奇828 v${rel.version}")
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
