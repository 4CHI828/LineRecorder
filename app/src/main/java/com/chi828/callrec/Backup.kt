package com.chi828.callrec

import android.content.Context
import org.json.JSONObject

/**
 * 設定備份／還原：把所有設定、名單、星號、備註和逐字稿存成一個 JSON 檔，換機時匯入。
 * 星號和備註以「檔名」對應，錄音檔一起搬到新手機就能對回去。
 */
object Backup {
    private val SKIP = setOf("asrDownload", "asrDownloadModel", "lastAlert", "unknownStreak", "asked", "remindedBoot")

    /** 要在背景執行緒呼叫 */
    fun export(c: Context): String {
        Prefs.splitContacts(c)
        val root = JSONObject()
        root.put("app", "通話錄音-奇奇828")
        root.put("version", BuildConfig.VERSION_NAME)
        root.put("exportedAt", System.currentTimeMillis())

        val st = JSONObject()
        for ((k, v) in c.getSharedPreferences("settings", Context.MODE_PRIVATE).all) {
            if (k in SKIP || k.startsWith("asked_")) continue
            val o = JSONObject()
            when (v) {
                is Boolean -> { o.put("t", "b"); o.put("v", v) }
                is Int -> { o.put("t", "i"); o.put("v", v) }
                is Long -> { o.put("t", "l"); o.put("v", v) }
                is Float -> { o.put("t", "f"); o.put("v", v.toDouble()) }
                is String -> { o.put("t", "s"); o.put("v", v) }
                else -> continue
            }
            st.put(k, o)
        }
        root.put("settings", st)

        val meta = JSONObject()
        for (r in Storage.list(c)) {
            val star = Meta.starred(c, r.id)
            val note = Meta.note(c, r.id)
            val tags = Meta.tags(c, r.id)
            val marks = Meta.marks(c, r.id)
            val text = Transcriber.get(c, r.id)
            val who = Transcriber.speakers(c, r.id)      // 重新轉換時標出「我」和對方要用
            if (!star && note == null && tags.isEmpty() && marks.isEmpty() && text == null && who == null) continue
            val o = JSONObject()
            o.put("star", star)
            if (note != null) o.put("note", note)
            if (tags.isNotEmpty()) o.put("tags", tags.joinToString("\n"))
            if (marks.isNotEmpty()) o.put("marks", marks.joinToString(","))
            if (text != null) o.put("transcript", text)
            if (who != null) o.put("speakers", who)
            meta.put(r.name, o)
        }
        root.put("recordings", meta)
        return root.toString(2)
    }

    /** 回傳結果說明；格式不對會丟例外。要在背景執行緒呼叫 */
    fun restore(c: Context, text: String): String {
        val root = JSONObject(text)
        // 舊版（LINE錄音-奇奇828）匯出的設定檔也能匯入
        if (root.optString("app") !in setOf("通話錄音-奇奇828", "LINE錄音-奇奇828")) throw IllegalArgumentException("這不是通話錄音的設定檔")

        var nSettings = 0
        val st = root.optJSONObject("settings")
        if (st != null) {
            Prefs.splitContacts(c)      // 手機上的先分好，才不會跟備份檔裡的混在一起
            val ed = c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            for (k in st.keys()) {
                val o = st.optJSONObject(k) ?: continue
                when (o.optString("t")) {
                    "b" -> ed.putBoolean(k, o.getBoolean("v"))
                    "i" -> ed.putInt(k, o.getInt("v"))
                    "l" -> ed.putLong(k, o.getLong("v"))
                    "f" -> ed.putFloat(k, o.getDouble("v").toFloat())
                    "s" -> ed.putString(k, o.getString("v"))
                    else -> continue
                }
                nSettings++
            }
            ed.apply()
            Prefs.splitContacts(c)
        }

        var nMeta = 0
        var nMissing = 0
        var nText = 0
        var nKept = 0
        val meta = root.optJSONObject("recordings")
        if (meta != null) {
            val byName = Storage.list(c).associateBy { it.name }
            for (name in meta.keys()) {
                val o = meta.optJSONObject(name) ?: continue
                val rec = byName[name]
                if (rec == null) { nMissing++; continue }
                // 只加不拿掉：匯出之後才加的星號要留著
                if (o.optBoolean("star", false)) Meta.setStar(c, rec.id, true)
                if (o.has("note")) Meta.setNote(c, rec.id, o.optString("note"))
                if (o.has("tags")) Meta.setTags(c, rec.id, o.optString("tags").lines())
                if (o.has("marks")) Meta.setMarks(c, rec.id, o.optString("marks").split(',').mapNotNull { it.trim().toLongOrNull() })
                if (o.has("speakers") && Transcriber.speakers(c, rec.id) == null) Transcriber.setSpeakers(c, rec.id, o.optString("speakers"))
                if (o.has("transcript")) {
                    // 手機上已經有的不蓋掉：可能比備份新，或是改過字
                    val t = o.optString("transcript")
                    val now = Transcriber.get(c, rec.id)
                    if (now == null) { if (Transcriber.save(c, rec.id, t)) nText++ } else if (now != t) nKept++
                }
                nMeta++
            }
        }
        val missing = if (nMissing > 0) "，另有 $nMissing 筆的錄音檔不在這支手機上" else ""
        val kept = if (nKept > 0) "（$nKept 份手機上已經有，沒有蓋掉）" else ""
        return "已還原 $nSettings 項設定、$nMeta 筆錄音的星號／備註／標籤／書籤、$nText 份逐字稿$kept$missing"
    }
}
