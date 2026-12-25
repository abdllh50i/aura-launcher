package com.abdllh.aura.diag

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.music.LyricsServer
import com.abdllh.aura.nav.CarLocation
import com.abdllh.aura.system.CarLamps
import com.abdllh.aura.system.CarLink
import com.abdllh.aura.system.DriveState
import com.abdllh.aura.system.Front
import com.abdllh.aura.system.LocalAdb
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * The live link (2.0.0-beta.18, asked for by the owner): while HE has it switched on (Settings > Car and system), his own PC sees this unit's screen, reads what the car and AMRI say, and tries things
 * on it, instead of a report after the fact. The other end is tools/lyrics-server/live.py.
 *
 *  - Off until he switches it on, and there at all only where his own server and its key are set. It goes off by itself after [HOURS] hours; until then it lives through a restart of AMRI or of the unit.
 *  - While it is on, a sign in the strip says so on every screen, and leads to the switch.
 *  - Nothing listens here: the unit asks the server, over https with the key, whether there is something to do, and takes it from nowhere else. What there is to do comes from that PC's disk; the server
 *    has no way in for it from the network.
 *  - What is asked for runs in the unit's root shell ([LocalAdb]). What touches the screen or changes something is marked so by the PC's side, and refused here while the car moves ([work]).
 */
object LiveLink {
    /** [WAITING]: on, and the PC has not answered lately. */
    enum class State { OFF, WAITING, LINKED }

    const val HOURS = 3
    private const val TAG = "AuraLive"
    private const val LENGTH_MS = HOURS * 3_600_000L
    private const val UNTIL = "until"
    private const val LAST = "last"
    private const val HEARD_MS = 45_000L
    /** The server holds a question for 22 s. */
    private const val POLL_MS = 45_000
    private const val PAUSE_MAX_MS = 15_000L
    private const val HANDS = 4
    private const val MOVING = "the car is moving: looking only"

    private class Done(val ok: Boolean, val type: String, val data: ByteArray)

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val hands = Executors.newFixedThreadPool(HANDS) { r -> Thread(r, "aura-live-hand").apply { isDaemon = true } }
    private lateinit var app: Context
    private lateinit var kept: SharedPreferences
    @Volatile private var asker: Thread? = null
    @Volatile private var line: HttpURLConnection? = null
    @Volatile private var last = ""
    /** The PC has answered since it was last away: the next question may wait there. */
    @Volatile private var met = false

    /** The main thread's. */
    var state = State.OFF
        private set

    /** His own server is set, and may be reached. */
    val possible: Boolean get() = LyricsServer.configured && !LyricsServer.cleartextBlocked()

    /** When it goes off by itself (the clock's ms); 0: it is off. */
    var until = 0L
        private set

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun init(ctx: Context) {
        app = ctx.applicationContext
        kept = app.getSharedPreferences("aura_live", Context.MODE_PRIVATE)
        until = kept.getLong(UNTIL, 0L)
        last = kept.getString(LAST, "").orEmpty()
        if (until != 0L) begin()
    }

    /** The switch. The main thread. */
    fun set(on: Boolean) {
        if (!on) { end("switched off in the car"); return }
        until = System.currentTimeMillis() + LENGTH_MS
        kept.edit().putLong(UNTIL, until).apply()
        begin()
    }

    private fun begin() {
        if (asker == null) {
            met = false
            val t = Thread({ ask() }, "aura-live").apply { isDaemon = true }
            asker = t
            t.start()
        }
        tell(State.WAITING)
    }

    private fun end(why: String) {
        if (until == 0L && asker == null) return
        until = 0L
        kept.edit().putLong(UNTIL, 0L).apply()
        asker = null
        val open = line
        // (the PC hears it at once, and the question that still waits there is let go)
        Thread({
            try { open?.disconnect() } catch (_: Throwable) { }
            try { post("/api/live/poll", said().put("bye", why), 8000) } catch (t: Throwable) { Log.i(TAG, "bye: $t") }
        }, "aura-live-bye").apply { isDaemon = true; start() }
        main.removeCallbacks(quiet)
        LiveCard.hide()
        tell(State.OFF)
    }

    private fun tell(s: State) {
        if (s == state) return
        state = s
        for (l in listeners) l()
    }

    private val quiet = Runnable { if (state == State.LINKED) tell(State.WAITING) }

    // ------------------------------------------------------------------------------------------ asking
    private fun ask() {
        val me = Thread.currentThread()
        var pause = 1000L
        while (asker === me) {
            val left = until - System.currentTimeMillis()
            if (left <= 0) { main.post { if (asker === me) end("its time is over") }; return }
            try {
                // (the unit's clock is years behind until it has heard the time; and the key may be typed later)
                if (left > LENGTH_MS + 60_000L || !possible) { Thread.sleep(PAUSE_MAX_MS); continue }
                val (code, body) = post("/api/live/poll", said().put("hello", !met), POLL_MS)
                if (asker !== me) return
                if (code != 200) { Log.i(TAG, "HTTP $code"); Thread.sleep(PAUSE_MAX_MS); continue }
                pause = 1000L
                met = true
                main.post { if (asker === me) { tell(State.LINKED); main.removeCallbacks(quiet); main.postDelayed(quiet, HEARD_MS) } }
                JSONObject(body).optJSONObject("do")?.let { take(it) }
            } catch (t: Throwable) {
                if (asker !== me) return
                met = false
                Log.i(TAG, "$t")
                try { Thread.sleep(pause) } catch (_: InterruptedException) { }
                pause = (pause * 2).coerceAtMost(PAUSE_MAX_MS)
            }
        }
    }

    /** What the unit says of itself with every question: enough to know whether it may be touched. No place, no name. */
    private fun said(): JSONObject {
        val fix = CarLocation.last?.takeIf { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 10_000_000_000L && it.hasSpeed() }
        return JSONObject().put("app", BuildConfig.VERSION_NAME).put("last", last).put("left", ((until - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0L))
            .put("kmh", fix?.let { (it.speed * 3.6f).roundToInt() } ?: JSONObject.NULL).put("moving", DriveState.moving)
            .put("panel", Front.panel).put("front", Front.ownResumed)
            .put("screen", (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: JSONObject.NULL)
            .put("doors", CarLink.open ?: JSONObject.NULL).put("lamps", CarLamps.on ?: JSONObject.NULL).put("upS", SystemClock.elapsedRealtime() / 1000).put("pid", Process.myPid())
    }

    private fun post(path: String, o: JSONObject, readMs: Int) = post(path, o.toString().toByteArray(Charsets.UTF_8), readMs)

    private fun post(path: String, body: ByteArray, readMs: Int): Pair<Int, String> {
        val c = LyricsServer.connect("POST", path, readMs) ?: throw IllegalStateException("no server")
        val poll = path.endsWith("/poll")
        if (poll) line = c
        try {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            return code to (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
        } finally {
            if (poll && line === c) line = null
            c.disconnect()
        }
    }

    // ------------------------------------------------------------------------------------------ doing
    private fun take(c: JSONObject) {
        val id = c.optString("id")
        if (id.isEmpty() || id == last) return
        last = id
        kept.edit().putString(LAST, id).commit() // (before it is done: what ends this process must not come round again)
        hands.execute {
            val t0 = SystemClock.elapsedRealtime()
            val d = try { work(c) } catch (t: Throwable) { Done(false, "text", t.toString().toByteArray()) }
            val ms = SystemClock.elapsedRealtime() - t0
            for (n in 1..3) try {
                val (code, _) = post("/api/live/result?id=$id&ok=${if (d.ok) 1 else 0}&ms=$ms&type=${d.type}", d.data, 60_000)
                if (code != 200) Log.i(TAG, "result: HTTP $code")
                break
            } catch (t: Throwable) {
                Log.i(TAG, "result: $t")
                Thread.sleep(700L * n)
            }
        }
    }

    private fun work(c: JSONObject): Done = if (c.optBoolean("touch") && DriveState.moving) Done(false, "text", MOVING.toByteArray()) else when (val kind = c.optString("kind")) {
        "state" -> Done(true, "json", said().toString().toByteArray())
        "shot" -> shot(c.optBoolean("png"))
        "run" -> LocalAdb.bytes(c.getString("cmd"), c.optInt("timeout", 20_000)).let { r -> Done(r.ok, "text", if (r.ok) r.data else r.data + "\n${r.why}\n".toByteArray()) }
        "report" -> Done(true, "json", ScreenCheck.now(app, c.optJSONArray("parts") ?: JSONArray()).toByteArray())
        "put" -> put(c)
        "say" -> say(c)
        else -> Done(false, "text", "this version does not know '$kind'".toByteArray())
    }

    /** The whole screen as it is, whoever draws it: `screencap`'s bare pixels, made a JPEG here (its own PNG takes the unit's CPU three times as long and is five times the size). */
    private fun shot(png: Boolean): Done {
        val r = LocalAdb.bytes(if (png) "screencap -p" else "screencap", 15_000)
        if (!r.ok || r.data.size < 1000) return Done(false, "text", ("screencap: ${r.why} " + String(r.data, 0, r.data.size.coerceAtMost(200))).toByteArray())
        if (png) return Done(true, "png", r.data)
        val b = ByteBuffer.wrap(r.data).order(ByteOrder.LITTLE_ENDIAN)
        val w = b.getInt(0)
        val h = b.getInt(4)
        val head = r.data.size.toLong() - 4L * w * h // (12 bytes, and since Android 9 the colour space's 4)
        if (w !in 1..4096 || h !in 1..4096 || head !in 12L..16L) return Done(false, "text", "screencap: $w x $h in ${r.data.size} bytes".toByteArray())
        b.position(head.toInt())
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(b)
        val out = ByteArrayOutputStream(160_000)
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bmp.recycle()
        return Done(true, "jpg", out.toByteArray())
    }

    private fun put(c: JSONObject): Done {
        val id = c.getString("file").filter { it.isLetterOrDigit() || it == '-' }
        val f = File(File(app.getExternalFilesDir(null), "live").apply { mkdirs() }, id)
        try {
            val sum = MessageDigest.getInstance("SHA-256")
            val whole = c.getLong("bytes")
            var here = 0L
            var stuck = 0
            f.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (here < whole) {
                    // (over a phone's network it may break off: it goes on from there, and gives up where nothing comes any more)
                    val before = here
                    var why: IOException? = null
                    val con = LyricsServer.connect("GET", "/api/live/file?id=$id&from=$here", 60_000) ?: throw IllegalStateException("no server")
                    try {
                        con.inputStream.use { i -> while (true) { val n = i.read(buf); if (n < 0) break; sum.update(buf, 0, n); o.write(buf, 0, n); here += n } }
                    } catch (e: IOException) {
                        why = e
                    } finally {
                        con.disconnect()
                    }
                    if (here > before) stuck = 0 else if (++stuck > 4) throw why ?: IOException("nothing came after $here bytes")
                    if (here < whole) Thread.sleep(500L)
                }
            }
            val got = sum.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 0xFF) }
            if (!got.equals(c.getString("sha256"), true)) return Done(false, "text", "it came broken: ${f.length()} bytes".toByteArray())
            val to = "'" + c.getString("path").replace("'", "'\\''") + "'"
            val r = LocalAdb.run("mkdir -p \"\$(dirname $to)\" && cp '${f.path}' $to && chmod 644 $to && ls -l $to || echo FAILED", 120_000)
            return Done(r.ok && !r.output.endsWith("FAILED"), "text", r.output.toByteArray())
        } finally {
            f.delete()
        }
    }

    /** Words for whoever sits in the car, until he taps the card's button; the answer says whether and when he did. */
    private fun say(c: JSONObject): Done {
        val wait = c.optLong("wait", 20_000L)
        val t0 = SystemClock.elapsedRealtime()
        val tapped = CountDownLatch(1)
        main.post { LiveCard.show(app, c.optString("text")) { tapped.countDown() } }
        val yes = tapped.await(wait, TimeUnit.MILLISECONDS)
        if (!yes) main.post { LiveCard.hide() }
        return Done(yes, "text", (if (yes) "tapped after ${(SystemClock.elapsedRealtime() - t0) / 1000} s" else "nobody tapped it in ${wait / 1000} s").toByteArray())
    }
}
