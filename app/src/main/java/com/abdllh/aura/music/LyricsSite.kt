package com.abdllh.aura.music

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * The owner's own analysis site (beta 19): his PC listens to a song there and finds when each word, and each letter in it, is
 * sung. He wants the car's screen to light the words as the site does, so a song it has is shown with the site's own times:
 *
 * - from his server ([LyricsServer.analysis]), which reads the site's songs on the same PC: the letters' times are only there;
 * - else, his PC off, from what the site publishes (a file per song on GitHub): where each word begins, and the pauses.
 *
 * Naghm has the same songs from the published files, but keeps a song for three months, and one analysed again meanwhile is
 * timed otherwise by now (49 of his 110 songs were, half of their words more than 0.15 s elsewhere). So a song of Naghm's is
 * asked about here at every play, by its own video, and what the site says is kept on the unit: it shows at once the next time,
 * also without internet. How it takes the place of what Naghm sends is [LyricsEngine.over].
 */
internal object LyricsSite {
    private const val TAG = "AuraLyricsSite"
    /** What the site publishes, song by song. */
    private const val PUBLISHED = "https://raw.githubusercontent.com/abdllh50i/naghm-lyrics/main"
    private val VIDEO = Regex("[A-Za-z0-9_-]{6,20}")
    /** A song is not asked about again sooner than this (songs skipped to and fro). */
    private const val AGAIN_MS = 60_000L
    private const val KEPT = 500

    private val disk = Executors.newSingleThreadExecutor()
    /** Apart from the disk: what is kept of the next song does not wait for an answer about this one. */
    private val net = Executors.newSingleThreadExecutor()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var wanted = ""
    /** The lyrics on the screen, for [report]. */
    @Volatile var shown: Lyrics.Result? = null
    private val answers = java.util.concurrent.ConcurrentHashMap<String, Int>()
    @Volatile private var tookMs = 0L
    private val asked = HashMap<String, Long>() // (on [net] alone)

    /**
     * [song] null: the site has none. [server]: the owner's server says so, which knows the site's songs as they are now.
     * [sure]: it is this very recording; else only one of its title, no better than words somebody has for the recording itself.
     */
    class Answer(val song: LyricsEngine.SiteSong?, val server: Boolean, val sure: Boolean = true)

    /**
     * What the site has on the song of the video [vid], which plays now: [got] on the main thread with what is kept here, then
     * once more if the site has something newer, or (null) has it no more. [again]: ask even if it was asked a moment ago.
     */
    fun of(c: Context, vid: String, title: String, artist: String, durationSec: Int, again: Boolean, got: (LyricsEngine.SiteSong?) -> Unit) {
        if (!VIDEO.matches(vid)) return
        val dir = File(c.applicationContext.cacheDir, "lyrics-site")
        wanted = vid
        disk.execute {
            val f = File(dir, "$vid.json")
            val kept = read(f)
            if (kept != null) main.post { got(kept) }
            net.execute {
                val now = SystemClock.elapsedRealtime()
                // (skipped meanwhile; or asked a moment ago)
                if (wanted != vid || !again && asked[vid]?.let { now - it < AGAIN_MS } == true) return@execute
                val a = newest(vid, title, artist, durationSec) ?: return@execute
                asked[vid] = now
                val s = a.song
                if (s == null) {
                    if (kept != null && a.server) { f.delete(); main.post { got(null) } }
                    return@execute
                }
                val n = LyricsEngine.newer(s, kept, a.server) ?: return@execute
                Log.i(TAG, "$vid: ${n.lines.size} lines of ${n.site.at}${if (n.site.letters) ", with letters" else ""}" +
                    if (n.site.from > 0L) ", ${n.site.moved} ms after those of ${n.site.from}" else "")
                write(f, n)
                main.post { got(n) }
            }
        }
    }

    /**
     * The site's newest word on a song, by its video ([vid], "" when it is not known) or its names and length. Blocking. Null:
     * nobody could be asked.
     */
    fun newest(vid: String, title: String, artist: String, durationSec: Int): Answer? {
        val from = SystemClock.elapsedRealtime()
        val a = ask(vid, title, artist, durationSec)
        tookMs = SystemClock.elapsedRealtime() - from
        val by = if (a == null) "nobody" else (if (a.server) "server" else "published") + if (a.song == null) ": none" else if (a.song.site.letters) ": letters" else ": words"
        answers.merge(by, 1, Int::plus)
        return a
    }

    private fun ask(vid: String, title: String, artist: String, durationSec: Int): Answer? {
        try {
            LyricsServer.analysis(vid, title, artist, durationSec)?.let { body ->
                val s = LyricsEngine.parseSite(body)
                if (s != null || vid.isNotEmpty()) return Answer(s, server = true)
            }
        } catch (t: Throwable) {
            Log.d(TAG, "server: $t")
        }
        return try {
            if (vid.isNotEmpty()) Answer(published("by-vid/$vid")?.let { LyricsEngine.parseSite(it) }, server = false) else byTitle(title, artist, durationSec)
        } catch (t: Throwable) {
            Log.d(TAG, "published: $t")
            null
        }
    }

    private fun byTitle(title: String, artist: String, durationSec: Int): Answer {
        val (cleanTitle, cleanArtist) = LyricsEngine.splitArtistTitle(title, artist)
        for (h in listOf(cleanTitle, title).map { LyricsEngine.cloudTitleHash(it) }.filter { it.isNotEmpty() }.distinct()) {
            val p = published("by-title/$h")?.let { LyricsEngine.parseCloudCatalogJson(it, cleanArtist, durationSec) } ?: continue
            return Answer(LyricsEngine.SiteSong(p.vid, LyricsEngine.toLines(p), durationSec, Lyrics.Site(p.at)), server = false, sure = p.sure)
        }
        return Answer(null, server = false)
    }

    /** Null: there is no such file. */
    private fun published(name: String): String? {
        val (code, body) = Lyrics.http("$PUBLISHED/$name.json", connectMs = 4500, readMs = 6000)
        if (code == 404) return null
        if (code != 200) throw IllegalStateException("HTTP $code")
        return body
    }

    private fun read(f: File): LyricsEngine.SiteSong? = try {
        if (!f.isFile) null else Lyrics.parse(JSONObject(f.readText()))?.let { r ->
            f.setLastModified(System.currentTimeMillis()) // (the ones not played for longest go first)
            r.site?.let { LyricsEngine.SiteSong(r.vid, r.lines, r.durationSec, it) }
        }
    } catch (t: Throwable) {
        Log.i(TAG, "${f.name}: $t")
        null
    }

    private fun write(f: File, s: LyricsEngine.SiteSong) {
        try {
            val dir = f.parentFile!!
            dir.mkdirs()
            f.writeText(Lyrics.siteRecord(s, s.durationSec).toString())
            dir.listFiles()?.takeIf { it.size > KEPT }?.sortedByDescending { it.lastModified() }?.drop(KEPT)?.forEach { it.delete() }
        } catch (t: Throwable) {
            Log.i(TAG, "${f.name}: $t")
        }
    }

    /** For the Screen check: who answered how often, and whose times are on the screen. Counts and milliseconds, no song. */
    fun report(c: Context): JSONObject {
        val o = JSONObject().put("answers", JSONObject(answers.toMap() as Map<*, *>)).put("lastMs", tookMs).put("kept", File(c.applicationContext.cacheDir, "lyrics-site").list()?.size ?: 0)
        val r = shown ?: return o.put("shown", JSONObject.NULL)
        val timed = r.lines.filter { it.words != null }
        val s = JSONObject().put("source", r.source).put("lines", r.lines.size).put("timed", timed.size).put("words", timed.sumOf { it.words!!.size - 1 })
            .put("withAnEnd", timed.sumOf { l -> l.ends?.count { it >= 0L } ?: 0 }).put("withLetters", timed.sumOf { l -> l.steps?.count { it != null } ?: 0 })
        r.site?.let { s.put("site", JSONObject().put("at", it.at).put("letters", it.letters).put("later", it.later ?: JSONObject.NULL).put("from", it.from).put("moved", it.moved ?: JSONObject.NULL)) }
        return o.put("shown", s)
    }

    // ------------------------------------------------------------------------------------------ the corrections of a song's timing
    /** By the song's key, the analysis its correction ([Lyrics.savedOffset]) was made on; none: the lyrics of before there was one. */
    private fun madeOn(c: Context) = c.applicationContext.getSharedPreferences("aura_lyrics_site", Context.MODE_PRIVATE)

    /** A correction of the song was just made on these lines. */
    fun corrected(c: Context, title: String, artist: String, site: Lyrics.Site?) {
        val k = Lyrics.songKey(title, artist)
        val p = madeOn(c)
        if (site != null) p.edit().putLong(k, site.at).apply() else if (p.contains(k)) p.edit().remove(k).apply()
    }

    /**
     * Another analysis of a song shows than its correction was made on. Within a tenth of a second it is the same timing, and
     * the correction stays. Else what the owner set by hand goes with the words he set it by; one that was only found or guessed
     * goes: it was for times that were off, which the site has put right. True: the correction is another now.
     */
    fun settle(c: Context, title: String, artist: String, site: Lyrics.Site?): Boolean {
        if (site == null) return false
        val k = Lyrics.songKey(title, artist)
        val on = madeOn(c).getLong(k, 0L)
        if (on == site.at) return false
        val since = site.since(on) ?: return false
        madeOn(c).edit().putLong(k, site.at).apply()
        val offset = Lyrics.savedOffset(c, title, artist)
        val o = SyncOrigin.of(c, title, artist, offset)
        val next = SyncOrigin.onOtherTimes(o, since)
        if (next === o) return false
        Lyrics.setSavedOffset(c, title, artist, next.offsetMs)
        SyncOrigin.keep(c, title, artist, next)
        Log.i(TAG, "timing correction $offset (${o.kind}): these words are ${if (since == Lyrics.Site.OTHER) "others" else "$since ms later"}, now ${next.offsetMs}")
        return true
    }
}
