package com.abdllh.aura.nav.offline

import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.abdllh.aura.nav.MapStyle
import com.abdllh.aura.nav.Places
import com.abdllh.aura.util.Prefs
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.BlockingQueue
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/**
 * The map's tiles and font glyphs, served on this device (http://127.0.0.1:47821): from the map pack inside the Kingdom,
 * else from the offline map when it has them, else from OpenFreeMap, and at the end from the pack again. The map style
 * points here instead of at OpenFreeMap, because OpenFreeMap publishes a new version of the planet every week under a
 * new address: tiles kept under those addresses (MapLibre's own offline regions) would stop being found a week after the
 * download. Here a tile is just z/x/y.
 *  - Inside the Kingdom's outline ([KsaOutline]) the pack is the map: a row it does not have is an empty tile (204: more
 *    than a third of z14 is), the internet is never asked, so a drive with a phone's hotspot on costs nothing.
 *  - Outside it the pack has only the sea and far shores: the internet first, the pack when there is none.
 *  - A fixed port keeps the addresses (and so MapLibre's cache of them) the same across restarts.
 *  - Small pools of background-priority threads: one answers from the disk, the others fetch online (tiles, glyphs),
 *    so a tile on disk never waits behind one that is being fetched. A zoom asks for dozens of tiles at once: until 1.11 each
 *    got a thread of its own at the UI thread's priority, and that burst competed with the gesture that caused it.
 *  - When the internet is down, OpenFreeMap is not asked again for half a minute (no 5-15 s waits per tile), and the
 *    tile address is refreshed in the background, never while a tile waits.
 */
object TileServer {
    private const val TAG = "AuraTiles"
    private const val PORT = 47821
    private const val TILEJSON = "https://tiles.openfreemap.org/planet"
    private const val FONTS = "https://tiles.openfreemap.org/fonts/"
    private const val KEY_TEMPLATE = "ofmTileTemplate"
    private const val KEY_TEMPLATE_AT = "ofmTileTemplateAt"
    private const val TEMPLATE_MAX_AGE_MS = 24 * 3600_000L
    private const val DOWN_PAUSE_MS = 30_000L

    @Volatile var port = 0; private set
    /** The offline map, when there is one (set by [OfflineMaps]). */
    @Volatile var store: TileStore? = null

    private fun pool(threads: Int, name: String, queue: BlockingQueue<Runnable> = LinkedBlockingQueue()) =
        ThreadPoolExecutor(threads, threads, 30L, TimeUnit.SECONDS, queue) { r ->
            Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, name).apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
    private val local = pool(3, "aura-tiles-disk")
    // Newest first: after a quick zoom or pan on a slow link the tiles of the view left behind were fetched before
    // those of the view now on the screen (MapLibre has given up on the old ones by then: see [gone]).
    private val online = pool(6, "aura-tiles-net", object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable) = offerFirst(e)
    })
    // (glyph ranges have their own: a missing one holds up the labels of every tile that needs it, and it must not
    // wait behind a zoom's worth of tile fetches)
    private val fonts = pool(2, "aura-glyphs-net")
    @Volatile private var template: String? = null
    @Volatile private var templateAt = 0L
    private val refreshing = AtomicBoolean(false)
    @Volatile private var lastRefreshTry = 0L
    /** Upstream is not asked before this (elapsed realtime): it just failed (no internet, a stalled hotspot). */
    @Volatile private var downUntil = 0L

    val running: Boolean get() = port != 0
    val tilesUrl: String get() = "http://127.0.0.1:$port/t/{z}/{x}/{y}.pbf"
    /** The pack's places: a source of their own, a tile layer no other server has. */
    val placesUrl: String get() = "http://127.0.0.1:$port/p/{z}/{x}/{y}.pbf"
    val glyphsUrl: String get() = "http://127.0.0.1:$port/f/{fontstack}/{range}.pbf"
    fun googleTilesUrl(dark: Boolean, arabic: Boolean): String =
        "http://127.0.0.1:$port/g/${if (dark) "d" else "l"}/${if (arabic) "ar" else "en"}/{z}/{x}/{y}.png"

    /** Small in-memory LRU cache for official Google 2D raster PNG tiles (~4 MB max). */
    private val googleCache = object : java.util.LinkedHashMap<String, ByteArray>(96, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > 72
    }
    /** OpenFreeMap has just failed (no internet, a stalled hotspot): what is outside the Kingdom comes from the pack for now. */
    val offline: Boolean get() = upstreamDown()

    @Synchronized
    fun start(): Boolean {
        if (port != 0) return true
        val ss = try {
            ServerSocket(PORT, 64, InetAddress.getByName("127.0.0.1"))
        } catch (t: Throwable) {
            try { ServerSocket(0, 64, InetAddress.getByName("127.0.0.1")) } catch (t2: Throwable) { Log.w(TAG, "no server: $t2"); return false }
        }
        port = ss.localPort
        template = Prefs.raw.getString(KEY_TEMPLATE, null)
        templateAt = Prefs.raw.getLong(KEY_TEMPLATE_AT, 0L)
        Thread({
            while (true) {
                try {
                    val s = ss.accept()
                    local.execute { serve(s) }
                } catch (t: Throwable) {
                    Log.w(TAG, "accept: $t")
                    try { Thread.sleep(200) } catch (_: InterruptedException) { }
                }
            }
        }, "aura-tiles").apply { isDaemon = true; start() }
        Log.i(TAG, "serving on $port")
        return true
    }

    /**
     * The screen check's own process (diag/): the main process serves, and this one only uses the address. True when
     * the server answers there; [running] and the addresses then hold here as well. Not on the main thread.
     */
    @Synchronized
    fun attach(): Boolean {
        if (port != 0) return true
        return try {
            Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", PORT), 1000) }
            port = PORT
            true
        } catch (t: Throwable) {
            Log.w(TAG, "no server to use: $t")
            false
        }
    }

    private class Reply(val code: Int, val body: ByteArray = ByteArray(0), val cache: Boolean = true)

    /** Answers from the disk at once; what has to come from the internet is handed to the online threads. */
    private fun serve(s: Socket) {
        var handed = false
        try {
            s.soTimeout = 20_000
            val inp = BufferedInputStream(s.getInputStream())
            val request = line(inp) ?: return
            while (true) { val h = line(inp) ?: break; if (h.isEmpty()) break } // headers: not needed
            val path = request.split(' ').getOrNull(1) ?: return
            val out = s.getOutputStream()
            val fetchIt = when {
                path.startsWith("/t/") -> tile(path, out)
                path.startsWith("/g/") -> googleTile(path, out)
                path.startsWith("/p/") -> { places(path, out); null }
                path.startsWith("/f/") -> glyphs(path, out)
                else -> { write(out, Reply(404, cache = false)); null }
            } ?: return
            handed = true
            (if (path.startsWith("/f/")) fonts else online).execute {
                s.use {
                    try { if (!gone(it)) fetchIt() } catch (t: Throwable) { Log.d(TAG, "serve: $t") }
                }
            }
        } catch (t: Throwable) {
            Log.d(TAG, "serve: $t")
        } finally {
            if (!handed) try { s.close() } catch (_: Throwable) { }
        }
    }

    /**
     * The asker hung up while its request waited (MapLibre cancels a tile it no longer needs by closing the connection):
     * nothing to fetch for it. Its whole request has been read, so a peek at the socket finds either its end or nothing.
     */
    private fun gone(s: Socket): Boolean = try {
        s.soTimeout = 1
        s.getInputStream().read() == -1
    } catch (_: SocketTimeoutException) {
        false // still open, waiting for its answer
    } catch (_: Throwable) {
        true // reset
    } finally {
        try { s.soTimeout = 20_000 } catch (_: Throwable) { }
    }

    /**
     * /t/z/x/y.pbf: from the pack inside the Kingdom, else from the store, else (what is returned, for the online threads)
     * streamed from OpenFreeMap; what that cannot give, from the pack after all. A pack that cannot be read counts as none.
     */
    private fun tile(path: String, out: OutputStream): (() -> Unit)? {
        val p = path.removePrefix("/t/").removeSuffix(".pbf").split('/')
        val z = p.getOrNull(0)?.toIntOrNull()
        val x = p.getOrNull(1)?.toIntOrNull()
        val y = p.getOrNull(2)?.toIntOrNull()
        if (z == null || x == null || y == null || z !in 0..22 || x !in 0 until (1 shl z) || y !in 0 until (1 shl z)) { write(out, Reply(404, cache = false)); return null }
        // (not stored twice: see MapStyle.afterLoad; without a date of expiry MapLibre has no reason to ask for it again)
        fun fromPack(): Reply? = PackTiles.base(z, x, y)?.let { if (it.isEmpty()) Reply(204, cache = false) else Reply(200, it, cache = false) }
        val liveOnline = com.abdllh.aura.nav.GoogleMapsApi.liveMapOnline && !upstreamDown() &&
            com.abdllh.aura.nav.offline.OfflineMaps.context?.let { com.abdllh.aura.nav.route.RouteChain.online(it) } == true
        if (!liveOnline && PackTiles.present && KsaOutline.touchesTile(z, x, y)) fromPack()?.let { write(out, it); return null }
        if (!liveOnline) {
            store?.let { st -> try { st.tile(TileMath.key(z, x, y)) } catch (_: Throwable) { null } }?.let {
                write(out, if (it.isEmpty()) Reply(204) else Reply(200, it)); return null
            }
        }
        val none = { fromPack() ?: store?.let { st -> try { st.tile(TileMath.key(z, x, y)) } catch (_: Throwable) { null } }?.let { if (it.isEmpty()) Reply(204) else Reply(200, it) } ?: Reply(503, cache = false) }
        if (upstreamDown()) { write(out, none()); return null }
        return {
            val t = tileTemplate()
            if (t == null || upstreamDown()) write(out, none())
            else stream(t.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y"), out, none)
        }
    }

    /** /g/{d|l}/{ar|en}/{z}/{x}/{y}.png: official Google Map Tiles API when configured & online; 204 offline so offline vector tiles show seamlessly. */
    private fun googleTile(path: String, out: OutputStream): (() -> Unit)? {
        if (!com.abdllh.aura.nav.GoogleMapsApi.hasKey) { writePng(out, null); return null }
        val p = path.removePrefix("/g/").removeSuffix(".png").split('/')
        if (p.size != 5) { writePng(out, null); return null }
        val dark = p[0] == "d"
        val arabic = p[1] == "ar"
        val z = p[2].toIntOrNull()
        val x = p[3].toIntOrNull()
        val y = p[4].toIntOrNull()
        if (z == null || x == null || y == null || z !in 0..21) { writePng(out, null); return null }
        val cacheKey = "${p[0]}_${p[1]}_$z/$x/$y"
        synchronized(googleCache) { googleCache[cacheKey] }?.let { writePng(out, it); return null }
        if (upstreamDown()) { writePng(out, null); return null }
        return {
            val data = com.abdllh.aura.nav.GoogleMapsApi.fetchMapTile(z, x, y, dark, arabic)
            if (data != null && data.isNotEmpty()) {
                synchronized(googleCache) { googleCache[cacheKey] = data }
                writePng(out, data)
            } else {
                writePng(out, null)
            }
        }
    }

    private fun writePng(out: OutputStream, data: ByteArray?) {
        val sb = StringBuilder()
        if (data == null || data.isEmpty()) {
            sb.append("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
            out.write(sb.toString().toByteArray(Charsets.US_ASCII))
            out.flush()
            return
        }
        sb.append("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${data.size}\r\nCache-Control: max-age=3600\r\nConnection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        out.write(data)
        out.flush()
    }

    /** /p/z/x/y.pbf: the pack's places, the only place they are; nothing here is an empty tile, the map draws without them. */
    private fun places(path: String, out: OutputStream) {
        val p = path.removePrefix("/p/").removeSuffix(".pbf").split('/')
        val z = p.getOrNull(0)?.toIntOrNull()
        val x = p.getOrNull(1)?.toIntOrNull()
        val y = p.getOrNull(2)?.toIntOrNull()
        val data = if (z == null || x == null || y == null || z !in 0..22) null else PackTiles.places(z, x, y)
        write(out, if (data == null || data.isEmpty()) Reply(204, cache = false) else Reply(200, data, cache = false))
    }

    /** /f/{fontstack}/{range}.pbf (the font stack URL-encoded by MapLibre); like [tile], the online part is returned. */
    private fun glyphs(path: String, out: OutputStream): (() -> Unit)? {
        val rest = path.removePrefix("/f/")
        val cut = rest.lastIndexOf('/')
        if (cut <= 0) { write(out, Reply(404, cache = false)); return null }
        var stack = URLDecoder.decode(rest.substring(0, cut), "UTF-8")
        val range = rest.substring(cut + 1).removeSuffix(".pbf")
        if (stack.startsWith(MapStyle.PACK_FONT)) {
            // a range the font has nothing in is no row (204: no internet could give it, no one else has this font)
            PackTiles.glyph("$stack/$range")?.let { write(out, if (it.isEmpty()) Reply(204) else Reply(200, it)); return null }
            // glyphs.db cannot be read: words in the other font rather than a map with no words
            stack = stack.replace(MapStyle.PACK_FONT, MapStyle.ONLINE_FONT).replace(MapStyle.PACK_HEAVY, MapStyle.ONLINE_HEAVY)
        }
        val name = "$stack/$range"
        store?.let { st -> try { st.glyph(name) } catch (_: Throwable) { null } }?.let { write(out, Reply(200, it)); return null }
        // not on the unit and no internet: "no glyphs here" lets the map draw (a missing range would hold up every
        // tile whose labels need it), asked again next time
        if (upstreamDown()) { write(out, Reply(204, cache = false)); return null }
        return {
            val r = fetch(glyphUrl(stack, range))
            if (r.code == 200) store?.let { st -> try { st.putGlyph(name, r.body) } catch (_: Throwable) { } } // small, kept for offline
            write(out, if (r.code == 503) Reply(204, cache = false) else r)
        }
    }

    fun glyphUrl(stack: String, range: String) = FONTS + URLEncoder.encode(stack, "UTF-8").replace("+", "%20") + "/$range.pbf"

    private fun upstreamDown() = SystemClock.elapsedRealtime() < downUntil

    private fun markDown() { downUntil = SystemClock.elapsedRealtime() + DOWN_PAUSE_MS }

    /**
     * OpenFreeMap's current tile address ("https://tiles.openfreemap.org/planet/<version>/{z}/{x}/{y}.pbf"). The last
     * one known is returned at once; when it is a day old a new one is looked up in the background.
     */
    fun tileTemplate(): String? {
        val known = template
        val now = System.currentTimeMillis()
        if (known != null) {
            if (now - templateAt >= TEMPLATE_MAX_AGE_MS && !upstreamDown() &&
                SystemClock.elapsedRealtime() - lastRefreshTry > 10 * 60_000L && refreshing.compareAndSet(false, true)) {
                lastRefreshTry = SystemClock.elapsedRealtime()
                online.execute { try { freshTemplate() } finally { refreshing.set(false) } }
            }
            return known
        }
        return if (upstreamDown()) null else freshTemplate()
    }

    /** Looks the tile address up now (the offline download starts with a current one); null without internet. */
    fun freshTemplate(): String? {
        val r = fetch(TILEJSON, json = true)
        if (r.code != 200) return null
        return try {
            val body = if (gzip(r.body)) GZIPInputStream(r.body.inputStream()).use { it.readBytes() } else r.body
            val t = JSONObject(String(body, Charsets.UTF_8)).getJSONArray("tiles").getString(0)
            val now = System.currentTimeMillis()
            template = t
            templateAt = now
            Prefs.raw.edit().putString(KEY_TEMPLATE, t).putLong(KEY_TEMPLATE_AT, now).apply()
            t
        } catch (t: Throwable) {
            Log.d(TAG, "tilejson: $t")
            null
        }
    }

    private fun open(url: String, json: Boolean = false): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 4000
        c.readTimeout = 8000
        c.setRequestProperty("User-Agent", Places.USER_AGENT)
        c.setRequestProperty("Accept-Encoding", "gzip") // set by hand: the body is not unpacked, it is kept as is
        if (json) c.setRequestProperty("Accept", "application/json")
        return c
    }

    /** One upstream request, buffered; the body as sent (gzip stays gzip). 503 when there is no internet. */
    private fun fetch(url: String, json: Boolean = false): Reply {
        var c: HttpURLConnection? = null
        return try {
            c = open(url, json)
            when (val code = c.responseCode) {
                200 -> Reply(200, c.inputStream.use { it.readBytes() })
                204 -> Reply(204)
                404 -> Reply(404)
                else -> Reply(if (code >= 500) 503 else code, cache = false)
            }
        } catch (t: Throwable) {
            markDown()
            Reply(503, cache = false)
        } finally {
            c?.disconnect()
        }
    }

    /** A tile from upstream passed on as it arrives (the map's own read timeout keeps running while it comes); [none]: what to answer if it does not. */
    private fun stream(url: String, out: OutputStream, none: () -> Reply) {
        var c: HttpURLConnection? = null
        try {
            c = open(url)
            val code = c.responseCode
            if (code != 200) {
                write(out, when (code) { 204 -> Reply(204); 404 -> Reply(404); else -> none() })
                return
            }
            val length = c.contentLengthLong
            if (length < 0) { write(out, Reply(200, c.inputStream.use { it.readBytes() })); return }
            val gz = c.contentEncoding.equals("gzip", ignoreCase = true)
            head(out, 200, length, gz, true)
            c.inputStream.use { it.copyTo(out, 16 * 1024) }
            out.flush()
        } catch (t: Throwable) {
            markDown()
            try { write(out, none()) } catch (_: Throwable) { } // (if nothing was sent yet)
        } finally {
            c?.disconnect()
        }
    }

    private fun gzip(b: ByteArray) = b.size > 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()

    private fun head(out: OutputStream, code: Int, length: Long, gz: Boolean, cache: Boolean) {
        val status = when (code) { 200 -> "OK"; 204 -> "No Content"; 404 -> "Not Found"; 503 -> "Service Unavailable"; else -> "Error" }
        val sb = StringBuilder("HTTP/1.1 $code $status\r\n")
        if (code == 200) {
            sb.append("Content-Type: application/x-protobuf\r\n")
            if (gz) sb.append("Content-Encoding: gzip\r\n")
        }
        sb.append("Content-Length: $length\r\n")
        // what is missing is asked for again (it may come with the internet or the download); the rest keeps a day
        sb.append(if (cache && code != 503) "Cache-Control: max-age=86400\r\n" else "Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
    }

    private fun write(out: OutputStream, r: Reply) {
        val body = if (r.code == 204) ByteArray(0) else r.body
        head(out, r.code, body.size.toLong(), gzip(body), r.cache)
        out.write(body)
        out.flush()
    }

    private fun line(inp: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = inp.read()
            if (c < 0) return if (b.size() == 0) null else b.toString("ISO-8859-1")
            if (c == '\n'.code) return b.toString("ISO-8859-1").trimEnd('\r')
            if (b.size() > 8192) return null
            b.write(c)
        }
    }
}
