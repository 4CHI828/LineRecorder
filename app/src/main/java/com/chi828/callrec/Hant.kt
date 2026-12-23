package com.chi828.callrec

import java.io.InputStream
import java.util.zip.GZIPInputStream

/** 簡體轉台灣繁體。字典來自 OpenCC（Apache License 2.0）：先詞後字，再換成台灣用語和用字 */
class Hant(dict: InputStream) {
    private class Table { val map = HashMap<String, String>(); var max = 1 }
    private val tables = Array(3) { Table() }

    init {
        // 每行：表號 \t 原文 \t 轉換後
        GZIPInputStream(dict).bufferedReader().forEachLine { l ->
            val a = l.indexOf('\t')
            val b = l.indexOf('\t', a + 1)
            if (a > 0 && b > 0) {
                val t = tables[l[0] - '0']
                val k = l.substring(a + 1, b)
                t.map[k] = l.substring(b + 1)
                if (k.length > t.max) t.max = k.length
            }
        }
    }

    fun convert(s: String): String = tables.fold(s) { text, t ->
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            var n = minOf(t.max, text.length - i)
            var hit: String? = null
            while (n > 0) { hit = t.map[text.substring(i, i + n)]; if (hit != null) break; n-- }
            if (hit != null) { out.append(hit); i += n } else out.append(text[i++])
        }
        out.toString()
    }
}
