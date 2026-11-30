package com.abdllh.aura.music

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * On-demand Arabic lyrics translator (triggered only when the user taps "ترجمة الكلمات للعربية" in the More sheet).
 * Translates non-Arabic lines in compact POST batches while guaranteeing strict 1:1 alignment with `Lyrics.Result.lines`,
 * and caches results on disk for instant toggling.
 */
internal object LyricsTranslator {
    private const val TAG = "AuraLyricsTr"
    private const val ENDPOINT = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=ar&dt=t"
    private val io = Executors.newSingleThreadExecutor()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun translate(
        ctx: Context,
        songKey: String,
        lines: List<Lyrics.Line>,
        done: (translations: Map<Int, String>?, alreadyArabic: Boolean, failed: Boolean) -> Unit
    ) {
        val app = ctx.applicationContext
        val targets = ArrayList<Pair<Int, String>>()
        for ((idx, line) in lines.withIndex()) {
            val cleaned = line.text.trim()
            if (cleaned.isEmpty() || LyricsEngine.isInterludeText(cleaned) || LyricsEngine.isMostlyArabic(cleaned)) continue
            targets.add(idx to cleaned)
        }
        if (targets.isEmpty()) {
            main.post { done(emptyMap(), true, false) }
            return
        }

        val cacheFile = File(File(app.cacheDir, "lyrics_ar"), "${hash("$songKey|${lines.size}")}.json")
        io.execute {
            readCache(cacheFile, lines.size)?.let { cached ->
                main.post { done(cached, false, false) }
                return@execute
            }

            try {
                val chunks = ArrayList<List<Pair<Int, String>>>()
                var current = ArrayList<Pair<Int, String>>()
                var chars = 0
                for (item in targets) {
                    if (current.isNotEmpty() && (current.size >= 16 || chars + item.second.length > 1100)) {
                        chunks.add(current)
                        current = ArrayList()
                        chars = 0
                    }
                    current.add(item)
                    chars += item.second.length + 1
                }
                if (current.isNotEmpty()) chunks.add(current)

                val out = HashMap<Int, String>(targets.size)
                for (chunk in chunks) {
                    val translated = translateBatch(chunk.map { it.second })
                    for (i in chunk.indices) {
                        val tr = translated.getOrNull(i)?.trim().orEmpty()
                        if (tr.isNotEmpty()) out[chunk[i].first] = tr
                    }
                }
                if (out.isEmpty()) {
                    main.post { done(null, false, true) }
                } else {
                    writeCache(cacheFile, lines.size, out)
                    main.post { done(out, false, false) }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "translate failed: $t")
                main.post { done(null, false, true) }
            }
        }
    }

    private fun translateBatch(lines: List<String>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val raw = postTranslate(lines.joinToString("\n"))
        val split = raw.split('\n').map { it.trim() }
        if (split.size == lines.size) return split
        if (lines.size == 1) return listOf(raw.trim())
        val mid = lines.size / 2
        return translateBatch(lines.subList(0, mid)) + translateBatch(lines.subList(mid, lines.size))
    }

    private fun postTranslate(text: String): String {
        val body = ("q=" + URLEncoder.encode(text, "UTF-8")).toByteArray(Charsets.UTF_8)
        val c = URL(ENDPOINT).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 8000
        c.readTimeout = 12000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10)")
        try {
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            if (code != 200) throw IllegalStateException("HTTP $code")
            val response = c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            return LyricsEngine.parseGoogleTranslateJson(response)
                ?: throw IllegalStateException("Unreadable translation response")
        } finally {
            c.disconnect()
        }
    }

    private fun readCache(file: File, lineCount: Int): Map<Int, String>? = try {
        if (!file.isFile) null
        else {
            val root = JSONObject(file.readText())
            if (root.optInt("count", -1) != lineCount) null
            else {
                val obj = root.optJSONObject("lines") ?: return null
                val out = HashMap<Int, String>(obj.length())
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val idx = k.toIntOrNull() ?: continue
                    val v = obj.optString(k).trim()
                    if (v.isNotEmpty()) out[idx] = v
                }
                if (out.isEmpty()) null else out
            }
        }
    } catch (_: Throwable) {
        null
    }

    private fun writeCache(file: File, lineCount: Int, map: Map<Int, String>) {
        try {
            file.parentFile?.mkdirs()
            val linesObj = JSONObject()
            for ((k, v) in map) linesObj.put(k.toString(), v)
            val root = JSONObject().put("count", lineCount).put("lines", linesObj)
            file.writeText(root.toString())
        } catch (_: Throwable) {
        }
    }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
