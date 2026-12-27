package com.abdllh.aura.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.system.SystemProps
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Naghm, the owner's iPhone music app, says what it plays and exactly where the song is — what the unit's Bluetooth
 * module never tells (see [BtMusic]) — and takes seek / play / pause / next / previous from here. The unit is on the
 * iPhone's Personal Hotspot, so the phone is the Wi-Fi's gateway: Naghm listens there on TCP [PORT]. One JSON object
 * per line both ways (Naghm's CAR_LINK.md). Emulator: `setprop debug.aura.phonelink 10.0.2.2:47100`.
 *
 * Everything the screen reads is set on the main thread; the socket is read on [worker] and written on [writer].
 */
object PhoneLink {
    private const val TAG = "AuraPhoneLink"
    const val PORT = 47100
    /** Between two tries while Naghm is not there (a refused connection to the gateway costs nothing). */
    private const val RETRY_MS = 5_000L
    private const val PING_MS = 5_000L
    /** Naghm answers every ping: this long without a word and the connection is taken for dead. */
    private const val READ_TIMEOUT_MS = 16_000
    /** Naghm says a new song at once: this long without that and it did not take it. */
    private const val PLAY_ANSWER_MS = 4_000L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val writer = Executors.newSingleThreadExecutor()
    private val artLoader = Executors.newSingleThreadExecutor()
    private var app: Context? = null
    @Volatile private var socket: Socket? = null

    /** A connection is open and Naghm said hello. */
    var connected = false
        private set
    var id = ""
        private set
    var title = ""
        private set
    var artist = ""
        private set
    var artUrl = ""
        private set
    /** The song's cover as Naghm shows it (its own picture, not a catalogue's guess), or null while it loads. */
    var art: Bitmap? = null
        private set
    var durationMs = 0L
        private set
    var playing = false
        private set
    private var basePosMs = 0L
    private var baseAt = 0L
    /** Live iOS AVAudioSession Bluetooth output latency reported by Naghm (ms, 0 when unknown). */
    var outputLatencyMs = 0L
        private set
    /**
     * The lyrics' timing offset Naghm has for the song [id] (ms; positive: the lyrics earlier), or the one just sent there
     * ([sendLyricsOffset]). Naghm does not say who set it ([SyncOrigin.phoneWord]).
     */
    var lyricsOffsetMs = 0L
        private set
    private val sent = Sent()

    /**
     * An offset on its way to Naghm (beta 16): until Naghm says that one, what it had before is only what it said before it
     * got ours, and not the owner taking it back.
     */
    class Sent {
        private var last: Long? = null
        private val old = ArrayList<Long>()
        private fun same(a: Long, b: Long) = kotlin.math.abs(a - b) <= SyncOrigin.GRID_MS
        fun sent(ms: Long, before: Long) { old.add(before); last = ms }
        fun clear() { last = null; old.clear() }
        /** Naghm says [ms]: whether that is news. */
        fun news(ms: Long): Boolean {
            val l = last ?: return true
            if (!same(ms, l) && old.any { same(it, ms) }) return false
            clear()
            return true
        }
    }

    private fun offsetSaid(message: JSONObject, key: String) {
        if (!message.has(key) || message.isNull(key)) return
        val sec = message.optDouble(key, 0.0)
        if (sec.isNaN()) return
        val ms = Math.round(sec * 1000.0).coerceIn(-15_000L, 15_000L)
        if (sent.news(ms)) lyricsOffsetMs = ms
    }
    /** Measured TCP ping/pong round-trip time to the iPhone (ms), used to halve network clock lag. */
    var rttMs = 0L
        private set
    private var pingSentAt = 0L
    /**
     * 1.19 / 2.0-beta.9: the exact lyrics Naghm displays on the iPhone for [lyricsId] (titled [lyricsTitle]); null
     * while none came, or when Naghm confirmed it has none ([lyricsReceivedId] == [id]). beta 19: a song the owner's
     * analysis site has is shown with the site's own times, which Naghm's copy may be behind ([LyricsSite], [LyricsEngine.over]).
     */
    var lyrics: Lyrics.Result? = null
        private set
    /** What Naghm itself sent for the song [id], and what the site has on it: [lyrics] is made of the two. */
    private var naghms: Lyrics.Result? = null
    private var naghmSaid = false
    private var naghmsTranslations: Map<Int, String>? = null
    private var site: LyricsEngine.SiteSong? = null
    /** Naghm changed the song's lyrics while it plays: what the site had said till then ([Lyrics.Site.at]) is not to take their place. */
    private var siteAfter = -1L
    var lyricsId = ""
        private set
    var lyricsTitle = ""
        private set
    /** Track id for which Naghm most recently answered a `lyrics` packet (even if empty). */
    var lyricsReceivedId = ""
        private set
    /** Optional Arabic translations sent alongside Naghm's lyrics, by the lines of [lyrics]. */
    var lyricsTranslations: Map<Int, String>? = null
        private set
    /** For the Screen check's report: the link's last news (kept across restarts, for reports from the unit). */
    val note: String get() = com.abdllh.aura.util.Prefs.raw.getString("phoneLinkNote", "").orEmpty()
    private fun note(what: String) {
        try {
            val at = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date())
            com.abdllh.aura.util.Prefs.raw.edit().putString("phoneLinkNote", "$at  $what").apply()
        } catch (_: Throwable) {
        }
    }

    /** Naghm is there and has a song. */
    val active get() = connected && id.isNotEmpty() && title.isNotEmpty()

    /** Where Naghm's song is now (ms): its last report moved on by the time since. */
    fun positionMs(): Long {
        val p = if (playing) basePosMs + (SystemClock.elapsedRealtime() - baseAt) else basePosMs
        return if (durationMs > 0) p.coerceIn(0L, durationMs) else p.coerceAtLeast(0L)
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { for (l in listeners) l() }

    fun init(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        Thread(::worker, "aura-phonelink").apply { isDaemon = true; start() }
    }

    // ------------------------------------------------------------------------------------------ commands
    /** Moves Naghm's song to [ms]; the clock here goes there at once (Naghm confirms a moment later). */
    fun seek(ms: Long) {
        send(JSONObject().put("type", "seek").put("position", ms / 1000.0))
        basePosMs = ms.coerceAtLeast(0L)
        baseAt = SystemClock.elapsedRealtime()
        changed()
    }
    /** "play", "pause", "toggle", "next" or "previous". */
    fun control(what: String) = send(JSONObject().put("type", what))

    /** Syncs a per-song lyrics timing correction from the car screen back to Naghm on the iPhone. */
    fun sendLyricsOffset(songId: String, offsetMs: Long) {
        if (!connected || songId.isBlank()) return
        val clamped = offsetMs.coerceIn(-15_000L, 15_000L)
        if (songId == id) { sent.sent(clamped, lyricsOffsetMs); lyricsOffsetMs = clamped }
        send(JSONObject().put("type", "lyricsOffset").put("id", songId).put("offset", clamped / 1000.0))
    }

    /** The song Naghm was asked to play, until its word that it took it ([done]: true) or none came in time (false). */
    private var askedId = ""
    private var askedDone: ((Boolean) -> Unit)? = null
    private val askedNoAnswer = Runnable { asked(false) }

    /**
     * Naghm plays this song (a catalogue id, [YtMusic.search]'s; its `playSong`, CAR_LINK.md). [done] on the main thread:
     * whether Naghm then said it has that song, within [PLAY_ANSWER_MS]. Only the answer counts: a sent line says nothing
     * about a phone that is asleep.
     */
    fun playSong(song: YtMusic.Song, done: (Boolean) -> Unit) {
        if (!connected) { done(false); return }
        asked(false)
        askedId = song.id
        askedDone = done
        send(JSONObject().put("type", "playSong").put("id", song.id).put("title", song.title).put("artist", song.artist)
            .put("duration", song.sec).put("art", YtMusic.sized(song.thumb, 544)))
        main.postDelayed(askedNoAnswer, PLAY_ANSWER_MS)
    }

    private fun asked(took: Boolean) {
        main.removeCallbacks(askedNoAnswer)
        val d = askedDone ?: return
        note((if (took) "took" else "no answer to") + " playSong $askedId")
        askedDone = null
        askedId = ""
        d(took)
    }

    private fun send(message: JSONObject) {
        val s = socket ?: return
        writer.execute {
            try {
                val out = s.getOutputStream()
                out.write((message.toString() + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
            } catch (t: Throwable) {
                try { s.close() } catch (_: Throwable) { }
            }
        }
    }

    // ------------------------------------------------------------------------------------------ connection
    private fun worker() {
        while (true) {
            val target = target()
            if (target != null) {
                try { session(target.first, target.second) } catch (t: Throwable) { Log.d(TAG, "session: $t") }
            }
            try { Thread.sleep(RETRY_MS) } catch (_: InterruptedException) { }
        }
    }

    /** The phone: the Wi-Fi's gateway (the iPhone itself on its hotspot), or a debug build's chosen address. */
    private fun target(): Pair<String, Int>? {
        if (BuildConfig.DEBUG) {
            SystemProps.get("debug.aura.phonelink").split(":").takeIf { it.size == 2 }?.let { (h, p) ->
                p.toIntOrNull()?.let { return h to it }
            }
        }
        val wifi = app?.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        @Suppress("DEPRECATION")
        val gateway = try { wifi.dhcpInfo?.gateway ?: 0 } catch (_: Throwable) { 0 }
        if (gateway == 0) return null
        val ip = "${gateway and 0xFF}.${gateway shr 8 and 0xFF}.${gateway shr 16 and 0xFF}.${gateway ushr 24 and 0xFF}"
        return ip to PORT
    }

    private fun session(host: String, port: Int) {
        val s = Socket()
        try {
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), 3000)
            s.soTimeout = READ_TIMEOUT_MS
        } catch (t: Throwable) {
            try { s.close() } catch (_: Throwable) { }
            return
        }
        socket = s
        Log.i(TAG, "connected to $host:$port")
        send(JSONObject().put("type", "hello").put("app", "AMRI").put("name", Build.MODEL ?: "K2501")
            .put("version", BuildConfig.VERSION_NAME).put("protocol", 1))
        main.post(pinger)
        try {
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val message = try { JSONObject(line) } catch (_: Throwable) { continue }
                main.post { handle(message, host) }
            }
        } catch (t: Throwable) {
            Log.d(TAG, "read: $t")
        } finally {
            socket = null
            try { s.close() } catch (_: Throwable) { }
            main.post {
                main.removeCallbacks(pinger)
                val was = connected
                connected = false
                id = ""; title = ""; artist = ""; artUrl = ""; art = null; durationMs = 0L; playing = false
                outputLatencyMs = 0L; lyricsOffsetMs = 0L; sent.clear(); rttMs = 0L; pingSentAt = 0L
                forgetLyrics()
                if (was) { note("lost $host"); changed() }
            }
        }
    }

    private val pinger = object : Runnable {
        override fun run() {
            if (socket == null) return
            pingSentAt = SystemClock.elapsedRealtime()
            send(JSONObject().put("type", "ping"))
            main.postDelayed(this, PING_MS)
        }
    }

    private fun handle(message: JSONObject, host: String) {
        when (message.optString("type")) {
            "hello" -> {
                connected = true
                note("${message.optString("app", "Naghm")} ${message.optString("version")} at $host")
                changed()
            }
            "pong" -> {
                if (pingSentAt > 0L) {
                    val sample = (SystemClock.elapsedRealtime() - pingSentAt).coerceIn(0L, 400L)
                    rttMs = if (rttMs == 0L) sample else ((rttMs * 3L + sample) / 4L)
                    pingSentAt = 0L
                }
            }
            "state" -> {
                connected = true
                val newId = text(message, "id")
                val newArt = text(message, "art")
                if (newId != id) {
                    sent.clear()
                    lyricsOffsetMs = 0L
                    forgetLyrics()
                }
                val another = newId != id
                id = newId
                title = text(message, "title")
                artist = text(message, "artist")
                durationMs = (message.optDouble("duration", 0.0) * 1000).toLong().coerceAtLeast(0L)
                playing = message.optBoolean("playing", false)
                val halfRtt = if (playing) (rttMs / 2L).coerceIn(0L, 150L) else 0L
                basePosMs = ((message.optDouble("position", 0.0) * 1000).toLong() + halfRtt).coerceAtLeast(0L)
                baseAt = SystemClock.elapsedRealtime()
                if (message.has("outputLatency") && !message.isNull("outputLatency")) {
                    val lat = message.optDouble("outputLatency", 0.0)
                    if (!lat.isNaN() && lat >= 0.0) outputLatencyMs = (lat * 1000.0).toLong().coerceIn(0L, 1500L)
                }
                offsetSaid(message, "lyricsOffset")
                if (another) askSite()
                if (newArt != artUrl) { artUrl = newArt; art = null; loadArt(newArt) }
                changed()
                if (askedId.isNotEmpty() && newId == askedId) asked(true)
            }
            "lyrics" -> {
                // (a late word of the song before: that one's lyrics are not this one's)
                if (text(message, "id") != id) return
                val now = lyricsOf(message)
                val was = naghms
                naghms = now
                naghmSaid = true
                naghmsTranslations = LyricsEngine.parsePhoneTranslationsJson(message.toString())
                if (was != null && now != null && !Lyrics.sameLight(was.lines, now.lines)) {
                    // other lyrics than it sent for this very song before: he had it analysed just now, or chose others there
                    site?.takeIf { !LyricsEngine.agree(now.lines, it.lines) }?.let { siteAfter = it.site.at; site = null }
                    askSite(again = true)
                }
                lyricsTitle = text(message, "title")
                offsetSaid(message, "offset")
                join()
                changed()
            }
        }
    }

    private fun forgetLyrics() {
        lyrics = null; lyricsId = ""; lyricsTitle = ""; lyricsReceivedId = ""; lyricsTranslations = null
        naghms = null; naghmSaid = false; naghmsTranslations = null; site = null; siteAfter = -1L
    }

    /** What the owner's analysis site has on the song that plays: its word may come before Naghm's, or after. */
    private fun askSite(again: Boolean = false) {
        val c = app ?: return
        val vid = id
        LyricsSite.of(c, vid, title, artist, (durationMs / 1000).toInt(), again) { s ->
            if (vid != id || s != null && s.site.at <= siteAfter && naghms?.let { LyricsEngine.agree(it.lines, s.lines) } != true) return@of
            site = s
            join()
            changed()
        }
    }

    private fun join() {
        val n = naghms
        val r = LyricsEngine.over(n, site, id)
        // (the site's, known before Naghm said its own: they need not be waited for)
        lyricsReceivedId = if (naghmSaid || r != null) id else ""
        lyricsId = lyricsReceivedId
        if (lyricsTitle.isEmpty()) lyricsTitle = title
        lyrics = r
        lyricsTranslations = if (n == null || r == null) naghmsTranslations else LyricsEngine.under(naghmsTranslations, n.lines, r.lines)
    }

    /** Naghm's `lyrics` message as the screen's lyrics: each line at its time (seconds there, ms here), including optional word/syllable timings. */
    fun lyricsOf(message: JSONObject): Lyrics.Result? =
        LyricsEngine.parsePhoneLyricsJson(message.toString(), durationSec = (durationMs / 1000).toInt())

    /** A JSON string, "" for a missing value or null (optString would give "null"). */
    private fun text(o: JSONObject, key: String): String = if (o.isNull(key)) "" else o.optString(key, "")

    private fun loadArt(url: String) {
        if (!url.startsWith("https://")) return
        artLoader.execute {
            val bitmap = try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                c.inputStream.use { input ->
                    val bytes = input.readBytes()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= 600) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                }
            } catch (t: Throwable) { null }
            main.post { if (artUrl == url && bitmap != null) { art = bitmap; changed() } }
        }
    }
}
