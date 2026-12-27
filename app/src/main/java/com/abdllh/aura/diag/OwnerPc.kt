package com.abdllh.aura.diag

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.security.NetworkSecurityPolicy
import android.util.Log
import com.abdllh.aura.nav.Places
import com.abdllh.aura.util.Prefs
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * The owner's own PC (tools/lyrics-server: a program there, reached through his own domain). It takes the Screen check's report
 * ([ScreenCheck]) and is the other end of the live link ([LiveLink]). Nothing here runs while no key (or no address) is set.
 *
 * Up to 2.0.0-beta.19 it looked songs up as well, and timed them from what the car sent it of the music. He dropped that: his
 * analysis site times the songs, and the unit reads what it publishes on GitHub ([com.abdllh.aura.music.LyricsSite]).
 *
 * Every request but the health check carries the PC's key (header X-Lyrics-Key), which its program prints when it starts. Calls
 * block: never on the main thread.
 */
object OwnerPc {
    private const val TAG = "AuraPc"

    /** Published through his domain on 2026-10-18: the address field starts with it, so only the key is typed on the screen. Nothing reaches it without the key. */
    private const val OWNER_ADDRESS = "https://lyric.abod50i.online"

    // (the two keep the names they had: 1.19.1 reads them after the way back)
    /** The address in Settings ("pc.example.com", "https://...", or for tests "10.0.2.2:8790"). */
    var address: String
        get() = Prefs.raw.getString("lyricsServer", OWNER_ADDRESS) ?: OWNER_ADDRESS
        set(v) { Prefs.raw.edit().putString("lyricsServer", v.trim()).apply() }

    var key: String
        get() = Prefs.raw.getString("lyricsServerKey", "") ?: ""
        set(v) { Prefs.raw.edit().putString("lyricsServerKey", v.trim().lowercase()).apply() }

    val configured: Boolean get() = base() != null && key.isNotBlank()

    /**
     * The address as the root of a URL. Without a scheme a name is taken as https (a domain behind a tunnel), an
     * address with a port or a bare IP as http (the PC on the same network, the emulator's 10.0.2.2).
     */
    fun base(): String? {
        val a = address.trim().trimEnd('/')
        if (a.isEmpty()) return null
        if (a.contains("://")) return a
        val hostPort = a.substringBefore('/')
        val host = hostPort.substringBefore(':')
        val local = hostPort.contains(':') || host == "localhost" || host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))
        return (if (local) "http://" else "https://") + a
    }

    /**
     * Plain http to another machine is refused by release builds (network_security.xml lets only this unit itself
     * through): such an address can never work there, and the owner is told to use the domain's https address.
     */
    fun cleartextBlocked(): Boolean {
        val b = base() ?: return false
        if (!b.startsWith("http://")) return false
        val host = try { Uri.parse(b).host } catch (_: Throwable) { null } ?: return false
        return try { !NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host) } catch (_: Throwable) { false }
    }

    enum class Check { OK, WRONG_KEY, NOT_IT, UNREACHABLE, CLEARTEXT, NO_ADDRESS }

    private val checker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Does the PC answer, and does it take the key? [done] on the main thread, with its program's version. */
    fun check(done: (Check, String) -> Unit) {
        val b = base()
        if (b == null) { done(Check.NO_ADDRESS, ""); return }
        if (cleartextBlocked()) { done(Check.CLEARTEXT, ""); return }
        checker.execute {
            val (res, info) = try {
                val h = request("GET", "$b/health", withKey = false, readMs = 10_000)
                val o = h.second.takeIf { h.first == 200 }?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (o?.optString("service") != "amri-lyrics") Check.NOT_IT to "HTTP ${h.first}"
                else {
                    val p = request("GET", "$b/api/ping", readMs = 10_000)
                    when (p.first) {
                        200 -> Check.OK to JSONObject(p.second).optString("version")
                        401 -> Check.WRONG_KEY to ""
                        else -> Check.NOT_IT to "HTTP ${p.first}"
                    }
                }
            } catch (t: Throwable) {
                Log.i(TAG, "check: $t")
                Check.UNREACHABLE to (t.javaClass.simpleName)
            }
            main.post { done(res, info) }
        }
    }

    /** The Screen check's report ([ScreenCheck]), JSON up to 2 MB: the PC's HTTP code. Blocking. */
    fun sendReport(json: ByteArray): Int {
        val b = base() ?: throw IllegalStateException("no PC is set")
        return request("POST", "$b/api/report", body = json, readMs = 30_000).first
    }

    /** A connection to the PC's [path] with the key on it, for who reads and writes for himself ([LiveLink]). Null: no PC is set. */
    fun connect(method: String, path: String, readMs: Int): HttpURLConnection? = base()?.let { open(method, it + path, true, readMs) }

    /**
     * One request on a connection of its own (a kept one went stale when the PC's program restarted: "unexpected end of
     * stream"); a question (GET) that fails that way is asked once more.
     */
    private fun request(method: String, url: String, withKey: Boolean = true, body: ByteArray? = null, readMs: Int): Pair<Int, String> = try {
        once(method, url, withKey, body, readMs)
    } catch (e: java.io.IOException) {
        if (method != "GET" || e is java.net.SocketTimeoutException) throw e
        Log.i(TAG, "$e: once more")
        once(method, url, withKey, body, readMs)
    }

    private fun once(method: String, url: String, withKey: Boolean, body: ByteArray?, readMs: Int): Pair<Int, String> {
        val c = open(method, url, withKey, readMs)
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            return code to text
        } finally {
            c.disconnect()
        }
    }

    private fun open(method: String, url: String, withKey: Boolean, readMs: Int): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = readMs
        c.requestMethod = method
        c.setRequestProperty("User-Agent", Places.USER_AGENT)
        c.setRequestProperty("Connection", "close")
        if (withKey) c.setRequestProperty("X-Lyrics-Key", key)
        return c
    }
}
