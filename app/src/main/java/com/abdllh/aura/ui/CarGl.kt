package com.abdllh.aura.ui

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.ETC1
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.TextureView
import android.view.Window
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.system.SystemProps
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import java.util.zip.CRC32

/**
 * The frames (SPEC.md section 10): `assets/car/car-stage.json` is what each of the 180 stands on in the frame's own px, its lower hull (4 points, x ascending), which the shader's floor, shadow and mirror
 * stand on. It goes into the bake's name ([CarEtc]), so it stays as it was baked. Where they stand on the screen is `car-place.json`, read at draw time (CHANGES.md section 3): the car has more room at one
 * smaller scale, and each frame's small [dx] keeps a broadside car inside the free area. Screen px = ([x] + [dx], [y]) + [scale] * frame px; frame 108, the showroom angle, has dx 0. The crisp copy of a car
 * at rest is made at that scale, in [restBox], 1:1 on the screen.
 */
class CarTable private constructor(j: JSONObject, place: JSONObject, lights: org.json.JSONArray?) {
    val width = j.getJSONArray("textureSize").getInt(0)
    val height = j.getJSONArray("textureSize").getInt(1)
    val box = j.getJSONArray("textureBox").let { a -> FloatArray(4) { a.getDouble(it).toFloat() } }
    val defaultFrame = j.getInt("defaultFrame")
    val count: Int
    /** A frame in the file: its colours in ETC1, and behind them how much of each 2 x 2 px the car covers, a byte each. */
    val rgbBytes: Int get() = ETC1.getEncodedDataSize(width, height)
    val maskW get() = width / 2
    val maskH get() = height / 2
    val frameBytes: Int get() = rgbBytes + maskW * maskH
    val scale = (place.getDouble("scale") / j.getDouble("scale")).toFloat()
    val x = place.getJSONArray("origin").getDouble(0).toFloat() - j.getJSONArray("origin").getDouble(0).toFloat() * scale
    val y = place.getJSONArray("origin").getDouble(1).toFloat() - j.getJSONArray("origin").getDouble(1).toFloat() * scale
    /** The one height on screen and in the frame that is the same: the shader's dolly turns round it. */
    val pivotY = y / (1f - scale)
    val dx: FloatArray
    /** The same place for the frame as it was rendered, 2560 x 1440 ([CarCamera]): its corner on the screen, before [dx], and its scale. What is drawn live over a frame stands there. */
    val masterScale = place.getDouble("scale").toFloat()
    val masterX = place.getJSONArray("origin").getDouble(0).toFloat()
    val masterY = place.getJSONArray("origin").getDouble(1).toFloat()
    /** x0, y0, x1, y1 on the screen. */
    val restBox = place.getJSONArray("restBox").let { a -> IntArray(4) { a.getInt(it) } }
    /** Where the crisp copy of frame [i] starts: it goes with the frame's [dx], in whole px. (Up to 2.0.0-beta.16 it stood still, and the nose of a car left broadside ran out of it in stripes.) */
    fun restX(i: Int): Int = restBox[0] + Math.floor(dx[i].toDouble()).toInt()
    val restW = restBox[2] - restBox[0]
    val restH = restBox[3] - restBox[1]
    val hullX: Array<FloatArray>
    val hullY: Array<FloatArray>
    /** The lit lamps, the front pair and the rear pair, then the four tyres where they touch the floor: x, y and how much of each is seen (tools/car3d/lamps.py). */
    val lamps: Array<FloatArray>

    init {
        val f = j.getJSONArray("frames")
        val d = place.getJSONArray("dx")
        count = f.length()
        dx = FloatArray(count) { d.getDouble(it).toFloat() }
        hullX = Array(count) { FloatArray(4) }
        hullY = Array(count) { FloatArray(4) }
        for (i in 0 until count) {
            val h = f.getJSONObject(i).getJSONArray("hull")
            for (k in 0 until 4) {
                val p = h.getJSONArray(k)
                hullX[i][k] = p.getDouble(0).toFloat()
                hullY[i][k] = p.getDouble(1).toFloat()
            }
            flatten(hullX[i], hullY[i], 0, 1, -2f)
            flatten(hullX[i], hullY[i], 3, 2, 2f)
        }
        lamps = Array(count) { i -> lights?.optJSONArray(i).let { a -> FloatArray(24) { k -> a?.optDouble(k, 0.0)?.toFloat() ?: 0f } } }
    }

    /**
     * The line the car stands on, without its steep ends. Seen from the front or the back the outline goes up the car's flank there, where nothing touches the floor, and the shade that follows the line stood
     * beside it as a thin upright line: from a slope of 1.2 on, the end [e] comes to the tyre [n] beside it, and is there at 3.
     */
    private fun flatten(x: FloatArray, y: FloatArray, e: Int, n: Int, gap: Float) {
        val slope = Math.abs(y[n] - y[e]) / Math.abs(x[n] - x[e]).coerceAtLeast(1f)
        val t = ((slope - 1.2f) / 1.8f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        x[e] += (x[n] + gap - x[e]) * t
        y[e] += (y[n] - y[e]) * t
    }

    companion object {
        private var one: CarTable? = null
        private var tried = false

        /** Null when the file is not there or cannot be read: no car, the wall stays whole. */
        @Synchronized
        fun of(ctx: Context): CarTable? {
            if (!tried) {
                tried = true
                one = try {
                    fun text(name: String) = ctx.assets.open("car/$name").use { it.readBytes().toString(Charsets.UTF_8) }
                    CarTable(JSONObject(text("car-stage.json")), JSONObject(text("car-place.json")), try { org.json.JSONArray(text("car-lamps.json")) } catch (_: Throwable) { null })
                } catch (t: Throwable) {
                    Log.w("AuraCar", "no car table: $t")
                    null
                }
            }
            return one
        }
    }
}

/** The numbers of section 10's table that go to the shader. */
internal class CarLook(dark: Boolean) {
    val shadow: Int = if (dark) 0xFF020306.toInt() else 0xFF394353.toInt()
    val sharp = if (dark) .85f else .74f
    val wide = if (dark) .55f else .40f
    /** The floor shines (tools/car3d/room.py): how much of the car is seen in it, how far down, how soft where it touches and how much softer with every px. */
    val r = if (dark) .56f else .46f
    val tau = if (dark) 46f else 52f
    val r0 = 1.6f
    val r1 = .13f
    val tint = if (dark) floatArrayOf(.88f, .91f, 1f) else floatArrayOf(.94f, .96f, .99f)
    /** The light in the room, on the car and on what the floor shows of it. */
    val cast = RoomLight.of(dark).cast
    /** How far the lit lamps shine round themselves: nothing by day, when they only are lit. */
    val glow = if (dark) 1f else 0f
}

/**
 * The bake's order: from [first], the showroom angle, coarse to fine: frames 32 apart, then 16, 8, 4, 2 and 1. What has been baked so covers the whole turn from its first frames, and each new
 * one halves a gap, so a car with a part of its frames can already turn ([CarGlView] draws the nearest that is in).
 */
internal object CarBakeOrder {
    fun of(count: Int, first: Int): IntArray {
        val out = IntArray(count)
        val seen = BooleanArray(count)
        var at = 0
        var stride = 32
        while (stride >= 1) {
            var d = 0
            while (d < count) {
                val i = Math.floorMod(first + d, count)
                if (!seen[i]) { seen[i] = true; out[at++] = i }
                d += stride
            }
            stride /= 2
        }
        return out
    }
}

/**
 * The turntable's frames for the GPU: what ships is each frame's WebP (assets/car/frames-<theme>, tools/car3d/edges.py): its alpha is how much of a pixel the car covers, and under it are only the car's
 * own colours, which go on past its edge. The first run decodes and runs ETC1 on the colours, into no_backup/car-etc-<hash>.bin, with the alpha beside them at half the size: 152,304 B a frame, 27.4 MB
 * a theme, all of it resident in the GPU, so turning the car costs no copies and no uploads. (Up to 2.0.0-beta.16 a key colour stood for the alpha: by day a turning car had a light seam round it.)
 *
 * On the unit a frame is about 380 ms of a core (its Screen check: ETC1 of 512 x 512 in 444 ms), so this can be met: it starts with the first start, whoever asks ([want]), on every core up to
 * [MAX_THREADS] at background priority; it belongs to no view, so no panel, Screen check or new window costs it anything; and the file is good from its first frame on: each frame has its CRC in a table
 * behind the frames, so a process that dies, or a unit that loses power, costs the frames on their way and no more. The table goes and the header comes when the last frame is in; only then is it the
 * finished file [valid] knows, the same as ever. The theme that shows goes first, frame by frame, also if it changes in the middle; the other follows at leisure, so the change at dusk finds it ready.
 * Who wants the frames gets each as it is ready ([watch]).
 */
object CarEtc {
    private const val TAG = "AuraCar"
    private const val MAGIC = 0x33435445 // "ETC3": not the format, this file's third life (the edges beside the colours, no key)
    const val HEADER = 32
    private const val VERSION = 4
    /** The unit's firmware says it has 8 cores and it has 4 (ro.sys.cputype QuadCore-T507, with /proc/cpuinfo doubled): more threads than this only wait for each other. */
    private const val MAX_THREADS = 4
    /** The first theme is drawing by now: no hurry for the other. */
    private const val LEISURE_MS = 3000L
    private const val ROOM_BESIDES = 64L * 1024 * 1024

    /** Who wants a theme's frames: [ready] on its handler, for what is there when it asks and then for each frame as it comes. */
    fun interface Frames {
        fun ready(file: File, frames: IntArray)
    }

    /** Where one theme's bake stands. Under [lock]. */
    private class Bake(val dark: Boolean) {
        val name = if (dark) "night" else "day"
        var file: File? = null
        var done: BooleanArray? = null // (null: its file has not been looked at yet in this process)
        var claimed = BooleanArray(0)
        var baked = 0
        var earlier = 0
        var complete = false
        var error: String? = null
        var bakingMs = 0L
    }

    private class Watch(val dark: Boolean, val on: Handler, val to: Frames)

    private val lock = Object()
    private val day = Bake(false)
    private val night = Bake(true)
    private val watches = ArrayList<Watch>()
    private var wanted = true
    private var builder: Thread? = null
    private var cleaned = false
    private var order: IntArray? = null
    private val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_THREADS)

    private fun bakeOf(dark: Boolean) = if (dark) night else day

    fun asset(dark: Boolean, i: Int) = "car/frames-${if (dark) "night" else "day"}/frame_%03d.webp".format(java.util.Locale.ROOT, i)

    /** [dark] first from now on, and the bake goes if anything is left to bake; whoever asks again after a failure asks for another try. Any thread. */
    fun want(ctx: Context, dark: Boolean) {
        val app = ctx.applicationContext
        val t = CarTable.of(app) ?: return
        synchronized(lock) {
            wanted = dark
            val a = bakeOf(dark)
            val o = bakeOf(!dark)
            a.error = null
            if (builder == null && (!a.complete || (!o.complete && o.error == null))) {
                builder = Thread({ work(app, t) }, "car-etc").apply { isDaemon = true; start() }
            }
        }
    }

    /** [to] gets the frames of [dark], from now until [unwatch]; and [dark] goes first. Any thread. */
    fun watch(ctx: Context, dark: Boolean, on: Handler, to: Frames) {
        synchronized(lock) {
            watches.add(Watch(dark, on, to))
            val b = bakeOf(dark)
            val f = b.file
            val d = b.done
            if (f != null && d != null && b.baked > 0) {
                val now = d.indices.filter { d[it] }.toIntArray()
                on.post { to.ready(f, now) }
            }
        }
        want(ctx, dark)
    }

    fun unwatch(to: Frames) {
        synchronized(lock) { watches.removeAll { it.to === to } }
    }

    /** The bake of [dark] stopped on an error, and nobody has asked again. */
    fun failed(dark: Boolean): Boolean = synchronized(lock) { bakeOf(dark).error != null }

    /** Where it stands, for the Screen check's report. Any thread. */
    fun report(): JSONObject = synchronized(lock) {
        fun of(b: Bake) = JSONObject()
            .put("file", b.file?.name ?: JSONObject.NULL)
            .put("looked", b.done != null)
            .put("baked", b.baked)
            .put("earlier", b.earlier)
            .put("complete", b.complete)
            .put("bakingMs", b.bakingMs)
            .put("error", b.error ?: JSONObject.NULL)
        JSONObject()
            .put("threads", threads)
            .put("coresSaid", Runtime.getRuntime().availableProcessors())
            .put("running", builder != null)
            .put("first", bakeOf(wanted).name)
            .put("day", of(day))
            .put("night", of(night))
    }

    // (under the lock)
    private fun tell(b: Bake, f: File, frames: IntArray) {
        for (w in watches) if (w.dark == b.dark) w.on.post { w.to.ready(f, frames) }
    }

    private fun work(ctx: Context, t: CarTable) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            var last: Bake? = null
            while (true) {
                val b = synchronized(lock) {
                    val a = bakeOf(wanted)
                    val o = bakeOf(!wanted)
                    when {
                        !a.complete && a.error == null -> a
                        !o.complete && o.error == null -> o
                        else -> { builder = null; null }
                    }
                } ?: return
                if (last != null && last !== b && synchronized(lock) { b.dark != wanted }) Thread.sleep(LEISURE_MS)
                last = b
                bake(ctx, t, b)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "frames: $e")
        } finally {
            synchronized(lock) { if (builder === Thread.currentThread()) builder = null }
        }
    }

    // (the table and every frame's length: what changes when the bake changes. Off the main thread)
    private fun fileFor(ctx: Context, t: CarTable, dark: Boolean): File {
        var h = ctx.assets.open("car/car-stage.json").use { it.readBytes() }.contentHashCode()
        for (i in 0 until t.count) h = 31 * h + ctx.assets.open(asset(dark, i)).use { it.available() }
        h = 31 * h + (if (dark) 1 else 0)
        h = 31 * h + VERSION
        return File(ctx.noBackupFilesDir, "car-etc-%08x.bin".format(java.util.Locale.ROOT, h))
    }

    private fun valid(f: File, t: CarTable): Boolean {
        if (!f.isFile || f.length() != HEADER + t.frameBytes.toLong() * t.count) return false
        return try {
            RandomAccessFile(f, "r").use { r ->
                val h = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                r.channel.read(h, 0)
                h.flip()
                h.int == MAGIC && h.int == t.count && h.int == t.width && h.int == t.height
            }
        } catch (_: Throwable) {
            false
        }
    }

    /** A frame's pixels as the GPU takes them: the colours as RGB888, whatever the alpha. */
    private fun colours(px: IntArray, out: ByteArray) {
        var o = 0
        for (p in px) { out[o] = (p shr 16).toByte(); out[o + 1] = (p shr 8).toByte(); out[o + 2] = p.toByte(); o += 3 }
    }

    /** And their alpha at half the size, each byte the mean of 2 x 2. */
    private fun cover(px: IntArray, w: Int, h: Int, out: ByteBuffer) {
        for (y in 0 until h / 2) {
            var i = 2 * y * w
            for (x in 0 until w / 2) {
                out.put((((px[i] ushr 24) + (px[i + 1] ushr 24) + (px[i + w] ushr 24) + (px[i + w + 1] ushr 24) + 2) shr 2).toByte())
                i += 2
            }
        }
    }

    /** The crisp copy of a car at rest: RGB888 and a byte of alpha a pixel, top row first. */
    class Rest(val rgb: ByteArray, val alpha: ByteArray)

    /**
     * The crisp copy for a resting car, in the size of [CarTable.restBox]: frame 108 from the retouched `rest-<theme>.webp`, another angle from its frame, drawn where it stands on the screen. Colours
     * and alpha are each brought there by themselves: the colours go on past the edge, so nothing dark comes into it when the car moves by half a pixel.
     */
    fun rest(ctx: Context, t: CarTable, dark: Boolean, i: Int): Rest? = try {
        val name = if (i == t.defaultFrame) "car/rest-${if (dark) "night" else "day"}.webp" else asset(dark, i)
        val bmp = ctx.assets.open(name).use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inPremultiplied = false })
        }!!
        val px = IntArray(t.restW * t.restH)
        val rgb = ByteArray(px.size * 3)
        if (i == t.defaultFrame) {
            bmp.getPixels(px, 0, t.restW, 0, 0, t.restW, t.restH)
            colours(px, rgb)
        } else {
            fun placed(b: Bitmap) {
                val out = Bitmap.createBitmap(t.restW, t.restH, Bitmap.Config.ARGB_8888)
                android.graphics.Canvas(out).apply {
                    translate(t.x + t.dx[i] - t.restX(i), t.y - t.restBox[1])
                    scale(t.scale, t.scale)
                    drawBitmap(b, t.box[0], t.box[1], android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                }
                out.getPixels(px, 0, t.restW, 0, 0, t.restW, t.restH)
                out.recycle()
                b.recycle()
            }
            val mask = bmp.extractAlpha()
            bmp.setHasAlpha(false)
            placed(bmp)
            colours(px, rgb)
            placed(mask)
        }
        bmp.recycle()
        Rest(rgb, ByteArray(px.size) { (px[it] ushr 24).toByte() })
    } catch (e: Throwable) {
        Log.w(TAG, "rest frame $i: $e")
        null
    }

    /** The wall under the GL rect, the same pixels the window shows. RGB888. */
    fun wallRgb(ctx: Context, dark: Boolean): Pair<Int, ByteArray>? = try {
        val bmp = ctx.assets.open("surfaces/wall-gl${RoomLight.of(dark).part}-${if (dark) "night" else "day"}.png").use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false }) }!!
        val w = bmp.width
        val px = IntArray(w * bmp.height)
        bmp.getPixels(px, 0, w, 0, 0, w, bmp.height)
        bmp.recycle()
        val out = ByteArray(px.size * 3)
        var o = 0
        for (p in px) { out[o++] = (p shr 16).toByte(); out[o++] = (p shr 8).toByte(); out[o++] = p.toByte() }
        w to out
    } catch (e: Throwable) {
        Log.w(TAG, "wall: $e")
        null
    }

    /** One visit to a theme's bake: until it is whole, or the other theme is wanted more; what it has done stays either way. */
    private fun bake(ctx: Context, t: CarTable, b: Bake) {
        val t0 = SystemClock.elapsedRealtime()
        try {
            val f = open(ctx, t, b)
            // (with nothing to bake not in a start's first second: then it waits for the other theme's turn, which reads that theme's name anyway)
            if (!cleaned && synchronized(lock) { !b.complete || b.dark != wanted }) {
                cleaned = true
                clean(ctx, t)
            }
            val before = synchronized(lock) {
                if (b.complete) return
                b.claimed.fill(false)
                b.baked
            }
            Log.i(TAG, "frames (${b.name}): $before of ${t.count} there, on $threads threads")
            RandomAccessFile(f, "rw").use { out ->
                val ch = out.channel
                var failure: Throwable? = null
                val workers = (0 until threads).map { part -> Thread({ encode(ctx, t, b, f, ch) }, "car-etc-$part") }
                workers.forEach { it.setUncaughtExceptionHandler { _, e -> failure = e }; it.start() }
                workers.forEach { it.join() }
                failure?.let { throw it }
                // (not all of them: the other theme is wanted first now, and this one's turn comes again)
                if (synchronized(lock) { b.baked == t.count }) {
                    finish(out, t)
                    synchronized(lock) { b.complete = true }
                    Log.i(TAG, "frames (${b.name}) built in ${b.bakingMs + SystemClock.elapsedRealtime() - t0} ms, ${b.earlier} of ${t.count} from an earlier run")
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "frames (${b.name}): $e")
            synchronized(lock) { b.error = e.toString() }
        } finally {
            synchronized(lock) { b.bakingMs += SystemClock.elapsedRealtime() - t0 }
        }
    }

    /** A theme's file as it stands, and who waits for it told: finished, begun in an earlier run (each frame against its CRC), or a new one. */
    private fun open(ctx: Context, t: CarTable, b: Bake): File {
        val known = synchronized(lock) {
            val k = b.file
            if (k != null && b.done != null) return k
            k
        }
        val f = known ?: fileFor(ctx, t, b.dark)
        val done = BooleanArray(t.count)
        val whole = valid(f, t)
        when {
            whole -> done.fill(true)
            f.length() == fullSize(t) -> readMarks(f, t, done)
            else -> {
                val dir = f.parentFile ?: throw IllegalStateException("no folder")
                if (dir.usableSpace < fullSize(t) + ROOM_BESIDES) throw IllegalStateException("no room for the frames")
                RandomAccessFile(f, "rw").use { it.setLength(0L); it.setLength(fullSize(t)) }
            }
        }
        val n = done.count { it }
        synchronized(lock) {
            b.file = f
            b.done = done
            b.claimed = BooleanArray(t.count)
            b.baked = n
            b.earlier = n
            b.complete = whole
            if (n > 0) tell(b, f, done.indices.filter { done[it] }.toIntArray())
        }
        return f
    }

    private fun marksAt(t: CarTable) = HEADER + t.frameBytes.toLong() * t.count

    private fun fullSize(t: CarTable) = marksAt(t) + 4L * t.count

    private fun readFully(ch: FileChannel, buf: ByteBuffer, from: Long) {
        var at = from
        while (buf.hasRemaining()) {
            val n = ch.read(buf, at)
            if (n <= 0) throw IllegalStateException("short read")
            at += n
        }
        buf.flip()
    }

    /** Which frames an earlier run finished: a frame that did not reach the disk, whatever its mark says, does not match it, and is baked again. */
    private fun readMarks(f: File, t: CarTable, done: BooleanArray) {
        RandomAccessFile(f, "r").use { r ->
            val ch = r.channel
            val marks = ByteBuffer.allocate(4 * t.count).order(ByteOrder.LITTLE_ENDIAN)
            readFully(ch, marks, marksAt(t))
            val buf = ByteBuffer.allocateDirect(t.frameBytes)
            val crc = CRC32()
            for (i in 0 until t.count) {
                val m = marks.getInt(4 * i)
                if (m == 0) continue
                buf.clear()
                readFully(ch, buf, HEADER + i.toLong() * t.frameBytes)
                crc.reset()
                crc.update(buf)
                if (crc.value.toInt() == m) done[i] = true
            }
        }
    }

    /** The next frame for a worker, or -1: none left, or the other theme comes first now. */
    private fun claim(t: CarTable, b: Bake): Int = synchronized(lock) {
        val first = bakeOf(wanted)
        if (first !== b && !first.complete && first.error == null) return -1
        val done = b.done ?: return -1
        val o = order ?: CarBakeOrder.of(t.count, t.defaultFrame).also { order = it }
        for (i in o) if (!done[i] && !b.claimed[i]) { b.claimed[i] = true; return i }
        -1
    }

    /** A worker: decode, ETC1 and the edges, the frame and its mark, and whoever waits told. */
    private fun encode(ctx: Context, t: CarTable, b: Bake, f: File, ch: FileChannel) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        // (emulator tests: a frame as long as on the unit)
        val slow = if (BuildConfig.DEBUG) SystemProps.get("debug.aura.car.bakems").toLongOrNull() else null
        val px = IntArray(t.width * t.height)
        val rgb = ByteArray(px.size * 3)
        val inBuf = ByteBuffer.allocateDirect(rgb.size).order(ByteOrder.nativeOrder())
        val outBuf = ByteBuffer.allocateDirect(t.frameBytes).order(ByteOrder.nativeOrder())
        val mark = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        val crc = CRC32()
        // (not premultiplied: under an alpha of 0 the colours are wanted too)
        val o = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888; inPremultiplied = false }
        var reuse: Bitmap? = null
        try {
            while (true) {
                val i = claim(t, b)
                if (i < 0) break
                if (slow != null) Thread.sleep(slow)
                val bytes = ctx.assets.open(asset(b.dark, i)).use { it.readBytes() }
                o.inBitmap = reuse
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o) ?: throw IllegalStateException("decode $i")
                if (bmp.width != t.width || bmp.height != t.height) throw IllegalStateException("frame $i size")
                reuse = bmp
                bmp.getPixels(px, 0, t.width, 0, 0, t.width, t.height)
                colours(px, rgb)
                inBuf.clear(); inBuf.put(rgb); inBuf.flip()
                outBuf.clear()
                ETC1.encodeImage(inBuf, t.width, t.height, 3, t.width * 3, outBuf)
                outBuf.limit(t.frameBytes); outBuf.position(t.rgbBytes)
                cover(px, t.width, t.height, outBuf)
                outBuf.position(0); outBuf.limit(t.frameBytes)
                crc.reset()
                crc.update(outBuf)
                outBuf.position(0)
                var at = HEADER + i.toLong() * t.frameBytes
                while (outBuf.hasRemaining()) at += ch.write(outBuf, at)
                mark.clear()
                mark.putInt(crc.value.toInt())
                mark.flip()
                ch.write(mark, marksAt(t) + 4L * i)
                synchronized(lock) {
                    b.done?.set(i, true)
                    b.baked++
                    tell(b, f, intArrayOf(i))
                }
            }
        } finally {
            reuse?.recycle()
        }
    }

    /** The last frame is in. In this order: if the unit goes off in the middle, a look at the file finds either the marks, all good, or the finished file. */
    private fun finish(out: RandomAccessFile, t: CarTable) {
        val ch = out.channel
        ch.force(false)
        val head = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
        head.putInt(MAGIC).putInt(t.count).putInt(t.width).putInt(t.height).putInt(t.frameBytes)
        head.rewind()
        ch.write(head, 0)
        out.setLength(marksAt(t))
        ch.force(true)
    }

    /** Older sets go: these two themes' files stay, begun or finished. */
    private fun clean(ctx: Context, t: CarTable) {
        val keep = listOf(day, night).map { b ->
            synchronized(lock) { b.file }?.name ?: fileFor(ctx, t, b.dark).also { f -> synchronized(lock) { if (b.file == null) b.file = f } }.name
        }
        ctx.noBackupFilesDir.listFiles()?.filter { it.name.startsWith("car-etc-") && it.name !in keep }?.forEach { it.delete() }
    }
}

/**
 * The car over the wall (SPEC.md section 10), GL ES 2 on its own thread: the rest frame and the wall's crop go in first, so it draws from its first frame, before any frame is baked; the
 * 180 ETC1 frames follow one per message, each as soon as [CarEtc] has it, and until all are in the nearest that is in stands for one that is not, with its own numbers. Floor light, shadow and
 * reflection are the shader's, so the floor is right at every angle. No stage in the frames, no CPU path. [CarStage] owns the motion and calls [render]. Its own frame time says which program: over
 * 24 ms for 30 frames the second, compiled with CHEAP_MIRROR; well under again, the first.
 */
class CarGlView(context: Context, dark: Boolean) : TextureView(context), TextureView.SurfaceTextureListener {
    class State {
        @JvmField var a = 0
        @JvmField var b = 0
        @JvmField var t = 0f
        @JvmField var shown = 1f
        @JvmField var rest = false
        @JvmField var restMix = 0f
        /** How far each part stands open, 0 to 1, in the order of [CarParts.NAMES]. */
        @JvmField val open = FloatArray(6)
        /** The lamps inside, 0 to 1. */
        @JvmField var dome = 1f
        /** And those outside: how far on the front ones are, 0 to 1, and the rear ones; and how far the high beam is on top of that. */
        @JvmField var front = 1f
        @JvmField var rear = 1f
        @JvmField var high = 0f
        /** The indicators' lamps on the car's left and on its right, 0 to 1. */
        @JvmField var left = 0f
        @JvmField var right = 0f
        fun copyFrom(o: State) {
            a = o.a; b = o.b; t = o.t; shown = o.shown; rest = o.rest; restMix = o.restMix; dome = o.dome
            front = o.front; rear = o.rear; high = o.high; left = o.left; right = o.right
            o.open.copyInto(open)
        }
    }

    /** The first frame is up (main thread): what stood in for the view can go. */
    var onReady: (() -> Unit)? = null
    /** The surface went away (main thread). */
    var onLost: (() -> Unit)? = null
    /** The GL path cannot be used at all (main thread). */
    var onFailed: (() -> Unit)? = null
    /** The crisp copy of frame [i] is in the GPU (main thread). */
    var onRestReady: ((Int) -> Unit)? = null
    /** All the frames are in the GPU (main thread): the car can turn. */
    var onFramesIn: (() -> Unit)? = null

    /** All the frames are in the GPU, or as many as ever will be ([uploadError]). */
    @Volatile var framesIn = false
        private set
    /** How many are in the GPU: from [COARSE_FRAMES] the car can turn, on what is in. */
    @Volatile var framesCount = 0
        private set
    /** When the last one went in (elapsedRealtime; 0: not yet), for the Screen check's report. */
    @Volatile var framesInAt = 0L
        private set
    /** What went wrong with the last frame that would not go in (diagnostics). */
    @Volatile var uploadError: String? = null
        private set
    /**
     * Frames drawn per second in the last run of draws closer than 100 ms apart (diagnostics): the car turning, but also the entrance's fade and the wall's, so this says nothing of whether it can turn.
     */
    @Volatile var fps = 0f
        private set
    /** Under the frame time's pressure it draws the cheap mirror (diagnostics). */
    @Volatile var cheap = false
        private set
    /** What opens is in the GPU: until then an open door does not show on the car. */
    @Volatile var partsIn = false
        private set
    /** Why it will not be (diagnostics), how fast the car was drawn with something moving on it, and at how many px to one of the screen. */
    @Volatile var partsError: String? = null
        private set
    @Volatile var partsFps = 0f
        private set
    @Volatile var partsFine = 0f
        private set
    /** What the lit lamps add to the turning frames is in the GPU (diagnostics); until then only the crisp copy has them. */
    @Volatile var lampsIn = false
        private set
    @Volatile var lampsError: String? = null
        private set

    private val table = CarTable.of(context)
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var gl: Handler? = null

    private val pending = State()
    private var posted = false            // guarded by pending
    private var hasState = false          // guarded by pending
    private val cur = State()             // GL thread
    @Volatile private var surface: SurfaceTexture? = null
    @Volatile private var vw = 0
    @Volatile private var vh = 0
    @Volatile private var failed = false
    @Volatile private var frameOver = false
    @Volatile private var isDark = dark
    @Volatile private var restFrame = -1
    private var restWanted = -1           // main thread
    private var detached = false

    // GL thread
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglCtx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var loaded = false
    @Volatile private var showing = false
    private var look = CarLook(dark)
    private var lookOfGl: Boolean? = null
    private var lightOfGl: RoomLight.Hour? = null
    private var full: Prog? = null
    private var thin: Prog? = null
    private var tex = IntArray(0)
    private var masks = IntArray(0)
    private var have = BooleanArray(0)
    private var restTex = 0
    private var restMask = 0
    private var wallTex = 0
    private var lampMap: CarLampMap? = null
    private var lampSheet = 0
    private var lampRest = 0
    private var lampFull: Prog? = null
    private var lampThin: Prog? = null
    private val lampBoxes = FloatArray(2 * CarLampMap.MOST * 4)
    private val lampPlaces = FloatArray(2 * CarLampMap.MOST * 4)
    private val lampRects = LampRects()
    private var lampQuads: FloatBuffer? = null
    private var quad: FloatBuffer? = null
    private var loadFile: RandomAccessFile? = null
    private var loadPath: File? = null
    private var loadBuf: ByteBuffer? = null
    private val loadQueue = ArrayDeque<Int>()
    private var queued = BooleanArray(0)
    private var pumping = false
    private var loadOver = false
    private var loadFailures = 0
    private var loadRun = 0
    private var watching: CarEtc.Frames? = null
    private var lastSwap = 0L
    private var motionFrames = 0
    private var motionStart = 0L
    private var overCount = 0
    private var underCount = 0
    private var parts: CarParts? = null
    private var partsWanted = false
    private var liveFrames = 0
    private var liveStart = 0L
    private var liveSlow = 0

    private class Prog(val id: Int) {
        fun u(n: String) = GLES20.glGetUniformLocation(id, n)
        val t = u("u_t")
        val shown = u("u_shown")
        val dolly = u("u_dolly")
        val hx = u("u_hx")
        val hy = u("u_hy")
        val tyreX = u("u_wx")
        val tyreY = u("u_wy")
        val tyreS = u("u_ws")
        val boxA = u("u_ba")
        val boxB = u("u_bb")
        val boxM = u("u_bm")
        val edgeA = u("u_ea")
        val edgeB = u("u_eb")
        val edgeM = u("u_em")
        val lampX = u("u_lx")
        val lampY = u("u_ly")
        val lampS = u("u_ls")
        val turnS = u("u_is")
        val beamX = u("u_bx")
        val beamO = u("u_bo")
        // (only of the one with "#define LAMPS")
        val on = u("u_on")
        val turnOn = u("u_it")
        val lampBox = u("u_lb")
        val lampAt = u("u_lt")
    }

    init {
        surfaceTextureListener = this
        isOpaque = false // (nothing drawn yet: what stands under it shows)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        detached = false
        if (table == null || failed || thread != null) return
        val t = HandlerThread("car-gl", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        thread = t
        gl = Handler(t.looper)
    }

    // TextureView tells about its surface going away (onSurfaceTextureDestroyed) after this: the GL thread is ended there, once it has let go of the surface
    override fun onDetachedFromWindow() {
        detached = true
        if (surface == null) quitThread()
        super.onDetachedFromWindow()
    }

    private fun quitThread() {
        val t = thread
        thread = null
        gl = null
        t?.quitSafely() // (what is queued, the release, still runs)
    }

    /** Shows [s] (main thread; also before anything is in, so the first frame is already the right one). */
    fun render(s: State) {
        val h = gl ?: return
        synchronized(pending) {
            pending.copyFrom(s)
            hasState = true
            if (posted) return
            posted = true
        }
        h.post(drawRunnable)
    }

    /** Prepares the crisp copy of frame [i] for a car at rest (main thread). */
    fun prepareRest(i: Int) {
        val h = gl ?: return
        val t = table ?: return
        if (i == restFrame) { main.post { if (restFrame == i) onRestReady?.invoke(i) }; return } // (still in the GPU)
        if (i == restWanted) return
        restWanted = i
        val dark = isDark
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val rest = CarEtc.rest(app, t, dark, i)
            if (rest == null || !h.post { uploadRest(i, rest, dark) }) main.post { if (restWanted == i) restWanted = -1 }
        }, "car-rest").apply { isDaemon = true; start() }
    }

    /** The other theme (main thread, in the swap's one frame): its wall, rest frame and numbers at once, its frames after them. */
    fun setDark(d: Boolean) {
        if (d == isDark) return
        isDark = d
        framesIn = false
        restWanted = -1
        gl?.post { applyLook() }
    }

    /** The same theme in another light ([RoomLight]): the wall and the numbers, nothing of the car's pictures. Main thread. */
    fun relight() {
        gl?.post {
            val dark = isDark
            if (!loaded || lookOfGl != dark || lightOfGl == RoomLight.of(dark)) return@post
            lightOfGl = RoomLight.of(dark)
            look = CarLook(dark)
            for (p in arrayOf(full, thin, lampFull, lampThin)) p?.let { statics(it) }
            CarEtc.wallRgb(app, dark)?.let { (w, rgb) -> upload(wallTex, GLES20.GL_NEAREST, w, rgb.size / 3 / w, rgb) }
            drawNow()
        }
    }

    /** The picture of the view as it is now, for the theme change's ghost. Main thread. */
    fun picture(): Bitmap? = try { if (isAvailable && showing) bitmap else null } catch (_: Throwable) { null }

    /** Is the GL drawing the car (any thread)? */
    val drawing: Boolean get() = showing && !failed

    /** The GL path cannot be used at all (any thread). */
    val broken: Boolean get() = failed

    // ------------------------------------------------------------------------------------------ TextureView
    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        surface = st; vw = w; vh = h
        FrameOver().start() // (this comes in the middle of drawing the window's frame)
    }

    /**
     * Lets the GL thread start once the window's frame being drawn is on the screen. Beside that frame, this thread's EGL set-up, program and uploads held the screen back: about 300 ms of 1200
     * on a loaded emulator. At the latest after [FRAME_WAIT_MS]: the car must not depend on the report coming.
     */
    private inner class FrameOver : Window.OnFrameMetricsAvailableListener, Runnable {
        private val win = if (BuildConfig.DEBUG && SystemProps.get("debug.aura.car.noreport") == "1") null else (context as? Activity)?.window
        private var done = false

        fun start() {
            frameOver = false
            main.postDelayed(this, FRAME_WAIT_MS)
            try { win?.addOnFrameMetricsAvailableListener(this, main) } catch (t: Throwable) { Log.w(TAG, "frame report: $t") }
        }

        override fun onFrameMetricsAvailable(w: Window, m: FrameMetrics, dropped: Int) {
            main.post(this) // (not from inside the window's own round of its listeners)
        }

        override fun run() {
            if (done) return
            done = true
            main.removeCallbacks(this)
            try { win?.removeOnFrameMetricsAvailableListener(this) } catch (_: Throwable) { }
            frameOver = true
            gl?.post { tryStart() }
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
        vw = w; vh = h
        gl?.post { drawNow() }
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        surface = null
        val h = gl ?: return true
        // the GL objects go first, then the surface (released by the GL thread, hence false); a new surface loads it all again. A view going away ends its GL thread after that.
        val posted = h.post { release(); try { st.release() } catch (_: Throwable) { } }
        if (detached) quitThread()
        return !posted
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    // ------------------------------------------------------------------------------------------ GL thread
    private fun fail(why: String) {
        Log.w(TAG, "GL car off: $why")
        failed = true
        main.post { visibility = GONE; onFailed?.invoke() }
    }

    private fun tryStart() {
        val st = surface ?: return
        val t = table ?: return
        if (!frameOver || eglCtx != EGL14.EGL_NO_CONTEXT || failed) return
        try {
            val t0 = SystemClock.elapsedRealtime()
            if (BuildConfig.DEBUG) debugHooks()
            initEgl(st)
            full = program(false)
            quad = ByteBuffer.allocateDirect(4 * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().also {
                it.put(floatArrayOf(RECT_X, RECT_Y, RECT_X + RECT_W, RECT_Y, RECT_X, RECT_Y + RECT_H, RECT_X + RECT_W, RECT_Y + RECT_H))
                it.flip()
            }
            GLES20.glEnableVertexAttribArray(0)
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
            val n = IntArray(3)
            GLES20.glGenTextures(3, n, 0)
            restTex = n[0]
            wallTex = n[1]
            restMask = n[2]
            tex = IntArray(t.count)
            masks = IntArray(t.count)
            have = BooleanArray(t.count)
            queued = BooleanArray(t.count)
            GLES20.glGenTextures(t.count, tex, 0)
            GLES20.glGenTextures(t.count, masks, 0)
            loaded = true
            applyLook()
            Log.i(TAG, "GL car up in ${SystemClock.elapsedRealtime() - t0} ms")
            drawRunnable.run()
            gl?.post { lampsUp() } // (after the first frame, which is there sooner without them: they come on in the entrance)
            if (cur.open.any { it > 0f }) wantParts() // (a door is open already: they do not wait for the frames)
        } catch (e: Throwable) {
            release()
            fail(e.toString())
        }
    }

    // emulator tests: a slow start, one that fails
    private fun debugHooks() {
        SystemProps.get("debug.aura.car.slow").toLongOrNull()?.let { Thread.sleep(it) }
        if (SystemProps.get("debug.aura.car.fail") == "1") throw IllegalStateException("debug.aura.car.fail")
    }

    private fun initEgl(st: SurfaceTexture) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        if (!EGL14.eglInitialize(display, v, 0, v, 1)) throw IllegalStateException("eglInitialize")
        val attrs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 0, EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attrs, 0, cfgs, 0, 1, n, 0) || n[0] < 1) throw IllegalStateException("eglChooseConfig")
        eglCtx = EGL14.eglCreateContext(display, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        if (eglCtx == EGL14.EGL_NO_CONTEXT) throw IllegalStateException("eglCreateContext")
        eglSurface = EGL14.eglCreateWindowSurface(display, cfgs[0], st, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) throw IllegalStateException("eglCreateWindowSurface")
        if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglCtx)) throw IllegalStateException("eglMakeCurrent")
    }

    private fun program(cheapMirror: Boolean, lamps: Boolean = false): Prog {
        val vs = shader(GLES20.GL_VERTEX_SHADER, VERTEX)
        val fs = shader(GLES20.GL_FRAGMENT_SHADER, (if (cheapMirror) "#define CHEAP_MIRROR\n" else "") + (if (lamps) "#define LAMPS\n" else "") + FRAGMENT)
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, vs)
        GLES20.glAttachShader(id, fs)
        GLES20.glBindAttribLocation(id, 0, "a_pos")
        GLES20.glLinkProgram(id)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("link: " + GLES20.glGetProgramInfoLog(id))
        val p = Prog(id)
        GLES20.glUseProgram(id)
        GLES20.glUniform1i(p.u("u_a"), 0)
        GLES20.glUniform1i(p.u("u_b"), 1)
        GLES20.glUniform1i(p.u("u_m"), 2)
        GLES20.glUniform1i(p.u("u_wall"), 3)
        GLES20.glUniform1i(p.u("u_aa"), 4)
        GLES20.glUniform1i(p.u("u_ab"), 5)
        GLES20.glUniform1i(p.u("u_am"), 6)
        if (lamps) {
            GLES20.glUniform1i(p.u("u_da"), 7)
            GLES20.glUniform1i(p.u("u_db"), 8)
        }
        GLES20.glUniform4f(p.u("u_rect"), RECT_X, RECT_Y, RECT_W, RECT_H)
        GLES20.glUniform4f(p.u("u_vr"), RECT_X, RECT_Y, RECT_W, RECT_H)
        statics(p)
        return p
    }

    /** What a theme says, in one program. */
    private fun statics(p: Prog) {
        val l = look
        GLES20.glUseProgram(p.id)
        fun rgb(n: String, c: Int) = GLES20.glUniform3f(p.u(n), ((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)
        rgb("u_shadow", l.shadow)
        GLES20.glUniform3f(p.u("u_tint"), l.tint[0] * l.cast[0], l.tint[1] * l.cast[1], l.tint[2] * l.cast[2])
        GLES20.glUniform3f(p.u("u_cast"), l.cast[0], l.cast[1], l.cast[2])
        GLES20.glUniform2f(p.u("u_sh"), l.sharp, l.wide)
        GLES20.glUniform4f(p.u("u_refl"), l.r, l.tau, l.r0, l.r1)
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("shader: " + GLES20.glGetShaderInfoLog(s))
        return s
    }

    private fun params(t: Int, filter: Int) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun upload(texture: Int, filter: Int, w: Int, h: Int, px: ByteArray, format: Int = GLES20.GL_RGB) {
        params(texture, filter)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        val buf = ByteBuffer.allocateDirect(px.size).order(ByteOrder.nativeOrder()).put(px)
        buf.flip()
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, format, w, h, 0, format, GLES20.GL_UNSIGNED_BYTE, buf)
    }

    private fun uploadRest(t: CarTable, r: CarEtc.Rest) {
        upload(restTex, GLES20.GL_LINEAR, t.restW, t.restH, r.rgb)
        upload(restMask, GLES20.GL_LINEAR, t.restW, t.restH, r.alpha, GLES20.GL_LUMINANCE)
    }

    /** The theme of now into the GPU: wall, rest frame, numbers; never both themes' frames in it (55 MB), so the old ones go and the new follow. */
    private fun applyLook() {
        val t = table ?: return
        if (!loaded) return
        val dark = isDark
        if (lookOfGl == dark) {
            // (a change and its undo before this ran: what is in the GPU is right, and [setDark] has taken framesIn away)
            framesIn = loadOver
            return
        }
        lookOfGl = dark
        lightOfGl = RoomLight.of(dark)
        look = CarLook(dark)
        for (p in arrayOf(full, thin, lampFull, lampThin)) p?.let { statics(it) }
        CarEtc.wallRgb(app, dark)?.let { (w, rgb) -> upload(wallTex, GLES20.GL_NEAREST, w, rgb.size / 3 / w, rgb) }
        CarEtc.rest(app, t, dark, t.defaultFrame)?.let { r ->
            uploadRest(t, r)
            restFrame = t.defaultFrame
            main.post { onRestReady?.invoke(t.defaultFrame) }
        }
        if (lampFull != null) lampSheets()
        closeLoad()
        have.fill(false)
        queued.fill(false)
        loadQueue.clear()
        loadOver = false
        loadFailures = 0
        framesCount = 0
        framesInAt = 0L
        framesIn = false
        // (the frames' textures keep their names: a new theme's upload replaces them, with no second set alive beside them beyond what is on its way)
        drawNow()
        val run = ++loadRun
        val h = gl ?: return
        watching?.let { CarEtc.unwatch(it) }
        val w = CarEtc.Frames { f, frames -> if (run == loadRun && loaded) takeFrames(f, frames, t) }
        watching = w
        CarEtc.watch(app, dark, h, w)
    }

    /** The program that knows the lamps, and what they add ([CarLampMap]). Any failure leaves them off, and the car as it is. */
    private fun lampsUp() {
        if (!loaded || lampFull != null) return
        try {
            val n = IntArray(2)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_IMAGE_UNITS, n, 0)
            if (n[0] < 9) throw IllegalStateException("${n[0]} textures")
            lampMap = CarLampMap.of(app) ?: throw IllegalStateException("no map")
            GLES20.glGenTextures(2, n, 0)
            lampRest = n[0]
            lampSheet = n[1]
            lampQuads = ByteBuffer.allocateDirect(lampRects.at.size / 4 * 12 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            lampFull = program(false, true)
            lampSheets()
            if (cur.rear > 0f) drawNow()
        } catch (e: Throwable) {
            noLamps(e)
        }
    }

    /** The crisp copy's light at once, that of the turning frames read beside this thread. */
    private fun lampSheets() {
        val m = lampMap ?: return
        val dark = isDark
        lampsIn = false
        try {
            upload(lampRest, GLES20.GL_LINEAR, m.restW, m.restH, CarLampMap.read(app, dark, true, m.restW, m.restH))
        } catch (e: Throwable) {
            noLamps(e)
            return
        }
        val h = gl ?: return
        val run = eglCtx
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                val px = CarLampMap.read(app, dark, false, m.sheetW, m.sheetH)
                h.post {
                    if (!loaded || eglCtx != run || dark != isDark) return@post
                    try {
                        upload(lampSheet, GLES20.GL_LINEAR, m.sheetW, m.sheetH, px)
                        val e = GLES20.glGetError()
                        if (e != GLES20.GL_NO_ERROR) throw IllegalStateException("0x" + Integer.toHexString(e))
                        lampsIn = true
                        if (cur.rear > 0f) drawNow()
                    } catch (e: Throwable) {
                        noLamps(e)
                    }
                }
            } catch (e: Throwable) {
                h.post { noLamps(e) }
            }
        }, "car-lamps").apply { isDaemon = true; start() }
    }

    private fun noLamps(e: Throwable) {
        Log.w(TAG, "lamps: $e")
        lampsError = e.toString()
        lampMap = null
        lampsIn = false
    }

    /** Frames that are ready, on their way to the GPU one per message, so a draw waits for one at most. A whole set at once (any start but the first): the spin's frames first (78 to 108, for the entrance), then the nearest to where the car stands. */
    private fun takeFrames(f: File, frames: IntArray, t: CarTable) {
        if (loadOver) return
        try {
            if (loadFile == null || loadPath != f) {
                closeLoad()
                loadFile = RandomAccessFile(f, "r")
                loadPath = f
                loadBuf = ByteBuffer.allocateDirect(t.frameBytes).order(ByteOrder.nativeOrder())
            }
        } catch (e: Throwable) {
            Log.w(TAG, "frames: $e")
            uploadError = e.toString()
            return
        }
        val inOrder = if (frames.size == 1) frames.asList() else {
            val spin = (t.defaultFrame downTo t.defaultFrame - SPIN_FRAMES).map { Math.floorMod(it, t.count) }
            val there = frames.toSet()
            spin.filter { it in there } + frames.filter { it !in spin }.sortedBy { i -> Math.floorMod(i - t.defaultFrame, t.count).let { minOf(it, t.count - it) } }
        }
        for (i in inOrder) if (!have[i] && !queued[i]) { queued[i] = true; loadQueue.addLast(i) }
        if (!pumping && loadQueue.isNotEmpty()) {
            pumping = true
            gl?.post(loadNext)
        }
    }

    private val loadNext: Runnable = object : Runnable {
        override fun run() {
            val t = table
            val r = loadFile
            val buf = loadBuf
            if (t == null || r == null || buf == null || !loaded || loadQueue.isEmpty()) { pumping = false; return }
            val i = loadQueue.removeFirst()
            try {
                var stale = 0
                while (stale++ < 8 && GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* (what an earlier call left says nothing of this frame) */ }
                buf.clear()
                var at = CarEtc.HEADER + i.toLong() * t.frameBytes
                while (buf.hasRemaining()) { val n = r.channel.read(buf, at); if (n <= 0) throw IllegalStateException("short read"); at += n }
                buf.flip()
                params(tex[i], GLES20.GL_LINEAR)
                buf.limit(t.rgbBytes)
                GLES20.glCompressedTexImage2D(GLES20.GL_TEXTURE_2D, 0, ETC1.ETC1_RGB8_OES, t.width, t.height, 0, t.rgbBytes, buf)
                params(masks[i], GLES20.GL_LINEAR)
                buf.limit(t.frameBytes)
                buf.position(t.rgbBytes)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, t.maskW, t.maskH, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, buf)
                val err = GLES20.glGetError()
                if (err != GLES20.GL_NO_ERROR) throw IllegalStateException("upload: 0x" + Integer.toHexString(err))
                have[i] = true
                framesCount++
                if (framesCount == COARSE_FRAMES) Log.i(TAG, "GL car: $COARSE_FRAMES frames in, it can turn")
                if (framesCount == t.count) {
                    pumping = false
                    loadDone(t)
                    return
                }
            } catch (e: Throwable) {
                // what is in stays, and stands in for what is not; this one goes to the back, a few times, and then it is clear that it will not go
                Log.w(TAG, "frames: $e")
                uploadError = e.toString()
                if (++loadFailures >= LOAD_FAILURES) {
                    pumping = false
                    loadDone(t)
                    return
                }
                loadQueue.addLast(i)
            }
            gl?.post(this)
        }
    }

    private fun loadDone(t: CarTable) {
        closeLoad()
        loadQueue.clear()
        loadOver = true
        framesInAt = SystemClock.elapsedRealtime()
        framesIn = true
        Log.i(TAG, "GL car: all ${t.count} frames in" + if (framesCount != t.count) " but ${t.count - framesCount}" else "")
        main.post { onFramesIn?.invoke() }
        gl?.postDelayed({ wantParts() }, PARTS_AFTER_MS)
        if (thin == null) gl?.post { try { thin = program(true); full?.let { GLES20.glUseProgram(it.id) } } catch (e: Throwable) { Log.w(TAG, "cheap program: $e") } }
    }

    /** What opens ([CarParts]), read beside this thread and taken in piece by piece, once for each life of the GL. Any failure leaves the car shut, as it was before there were doors on it. */
    private fun wantParts() {
        if (!loaded || partsWanted) return
        partsWanted = true
        val h = gl ?: return
        val run = eglCtx
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                val f = CarParts.read(app)
                h.post(object : Runnable {
                    var p: CarParts? = null
                    override fun run() {
                        if (!loaded || eglCtx != run) return
                        try {
                            val it = p ?: CarParts.of(f).also { p = it }
                            val more = it.loadNext(isDark)
                            stageArray() // (its buffers and the stage's array share a place)
                            if (more) { gl?.post(this); return }
                            parts = it
                            partsFine = it.fine
                            partsIn = true
                            Log.i(TAG, "GL car: its doors are in")
                            if (cur.open.any { o -> o > 0f }) drawNow()
                        } catch (e: Throwable) {
                            noParts(e)
                        }
                    }
                })
            } catch (e: Throwable) {
                h.post { noParts(e) }
            }
        }, "car-parts").apply { isDaemon = true; start() }
    }

    private fun noParts(e: Throwable) {
        Log.w(TAG, "doors: $e")
        partsError = e.toString()
        parts = null
        partsIn = false
        if (!loaded) return
        var stale = 0
        while (stale++ < 8 && GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* (nothing of it stays for the stage) */ }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        for (c in intArrayOf(GLES20.GL_DEPTH_TEST, GLES20.GL_STENCIL_TEST, GLES20.GL_BLEND, GLES20.GL_CULL_FACE, GLES20.GL_POLYGON_OFFSET_FILL)) GLES20.glDisable(c)
        GLES20.glColorMask(true, true, true, true)
        GLES20.glDepthMask(true)
        stageArray()
    }

    /** The stage's own quad back on attribute 0. */
    private fun stageArray() {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        for (i in 1..3) GLES20.glDisableVertexAttribArray(i)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
    }

    private fun closeLoad() {
        try { loadFile?.close() } catch (_: Throwable) { }
        loadFile = null
        loadPath = null
        loadBuf = null
    }

    /** Whether the frames [i] needs are in: the entrance's spin asks. */
    fun hasFrames(from: Int, to: Int): Boolean {
        val h = have
        if (framesIn) return true
        if (h.isEmpty()) return false
        var i = from
        while (i <= to) { if (!h[Math.floorMod(i, h.size)]) return false; i++ }
        return true
    }

    /** What stands for frame [k]: itself, or the nearest frame that is in; -1 while none is, and the rest frame stands in. */
    private fun standIn(k: Int): Int {
        if (have[k]) return k
        val n = have.size
        for (d in 1..n / 2) {
            val a = Math.floorMod(k - d, n)
            if (have[a]) return a
            val b = Math.floorMod(k + d, n)
            if (have[b]) return b
        }
        return -1
    }

    private fun uploadRest(i: Int, r: CarEtc.Rest, dark: Boolean) {
        val t = table ?: return
        if (!loaded || dark != isDark) { main.post { if (restWanted == i) restWanted = -1 }; return }
        try {
            uploadRest(t, r)
            restFrame = i
            main.post { if (restWanted == i) restWanted = -1; onRestReady?.invoke(i) }
        } catch (e: Throwable) {
            Log.w(TAG, "rest upload: $e")
        }
    }

    private val drawRunnable = Runnable {
        val any = synchronized(pending) {
            cur.copyFrom(pending)
            posted = false
            hasState
        }
        if (any) drawNow()
    }

    private fun drawNow() {
        val table = table ?: return
        if (!loaded || eglSurface == EGL14.EGL_NO_SURFACE || vw <= 0 || vh <= 0) return
        val s = cur
        val n = tex.size
        val ai = Math.floorMod(s.a, n)
        val bi = Math.floorMod(s.b, n)
        val p = if (cheap && thin != null) thin!! else full ?: return
        val crisp = s.rest && restFrame == ai && s.restMix > 0f
        // what is drawn, and its numbers, each frame's: with all the frames in, the frames asked for
        val sa = standIn(ai)
        val sb = if (bi == ai) sa else standIn(bi)
        val restAt = if (restFrame >= 0) restFrame else table.defaultFrame
        val mix = if (crisp) s.restMix else s.t
        val na = if (sa >= 0) sa else restAt
        val nb = if (crisp) ai else if (sb >= 0) sb else restAt
        val near = if (mix < .5f) na else nb
        val texA = if (sa >= 0) tex[sa] else restTex
        val texB = if (crisp || sb < 0) restTex else tex[sb]
        val texM = if (mix < .5f) texA else texB
        val at = table.x + table.dx[na] + (table.dx[nb] - table.dx[na]) * mix
        // what stands open, over it: at first more and more of it, so that nothing of the change from the picture to the drawing shows
        var wide = 0f
        for (o in s.open) if (o > wide) wide = o
        if (wide > 0f && parts == null) wantParts()
        val live = if (wide > 0f) parts else null
        if (live != null) try {
            val by = Math.floorMod(nb - na + n / 2, n) - n / 2
            live.paint((na + by * mix) * 360f / n, table.masterScale, table.masterX + at - table.x, table.masterY, s.open, s.dome, if (lampMap != null) s.rear else 0f, isDark, wallTex, look.cast)
            stageArray()
        } catch (e: Throwable) {
            noParts(e)
        }
        val on = s.shown > .004f && lampMap != null && (s.front > 0f || s.rear > 0f || s.left > 0f || s.right > 0f)
        fun dress(p: Prog) {
            GLES20.glUseProgram(p.id)
            val maskA = if (sa >= 0) masks[sa] else restMask
            val maskB = if (crisp || sb < 0) restMask else masks[sb]
            bind(0, texA)
            bind(1, texB)
            bind(2, texM)
            bind(3, wallTex)
            bind(4, maskA)
            bind(5, maskB)
            bind(6, if (mix < .5f) maskA else maskB)
            GLES20.glUniform1f(p.t, mix)
            GLES20.glUniform1f(p.shown, s.shown)
            GLES20.glUniform4f(p.dolly, table.scale, 0f, table.pivotY, at)
            // (each texture's rect in the frame's own px: the crisp copy stands still on the screen, whatever the numbers of the moment. And how its alpha is read: a frame's is at half its size, so the edge
            // is where it is half covered, as wide as a pixel; the crisp copy's is as it is)
            fun box(u: Int, edge: Int, texture: Int) {
                if (texture == restTex) GLES20.glUniform2f(edge, 0f, 1f) else GLES20.glUniform2f(edge, EDGE, 1f / (1f - 2f * EDGE))
                if (texture == restTex) GLES20.glUniform4f(u, (table.restX(restAt) - at) / table.scale, (table.restBox[1] - table.y) / table.scale, table.restW / table.scale, table.restH / table.scale)
                else GLES20.glUniform4f(u, table.box[0], table.box[1], table.box[2] - table.box[0], table.box[3] - table.box[1])
            }
            box(p.boxA, p.edgeA, texA)
            box(p.boxB, p.edgeB, texB)
            box(p.boxM, p.edgeM, texM)
            val hx = table.hullX[near]
            val hy = table.hullY[near]
            GLES20.glUniform4f(p.hx, hx[0], hx[1], hx[2], hx[3])
            GLES20.glUniform4f(p.hy, hy[0], hy[1], hy[2], hy[3])
            // (between two frames the lamps and the tyres are between their two places)
            val la = table.lamps[na]
            val lb = table.lamps[nb]
            fun lamp(i: Int) = la[i] + (lb[i] - la[i]) * mix
            val glow = if (on) look.glow * s.shown else 0f
            // (the high beam by day too: it is seen on the road then as well)
            val front = glow * s.front + (if (on) HIGH_GLOW * s.high * s.shown else 0f)
            GLES20.glUniform4f(p.lampX, lamp(0), lamp(3), lamp(6), lamp(9))
            GLES20.glUniform4f(p.lampY, lamp(1), lamp(4), lamp(7), lamp(10))
            GLES20.glUniform4f(p.lampS, lamp(2) * front, lamp(5) * front, lamp(8) * glow * s.rear, lamp(11) * glow * s.rear)
            GLES20.glUniform4f(p.turnS, lamp(2) * s.left * s.shown, lamp(5) * s.right * s.shown, lamp(8) * s.left * s.shown, lamp(11) * s.right * s.shown)
            GLES20.glUniform4f(p.tyreX, lamp(12), lamp(15), lamp(18), lamp(21))
            GLES20.glUniform4f(p.tyreY, lamp(13), lamp(16), lamp(19), lamp(22))
            GLES20.glUniform4f(p.tyreS, lamp(14), lamp(17), lamp(20), lamp(23))
            // the front lamps' light on the floor: the tyres say which way the car points there. One step ahead is a wheelbase, one aside the distance between two wheels
            val ux = (lamp(12) - lamp(18) + lamp(15) - lamp(21)) / 2f
            val uy = (lamp(13) - lamp(19) + lamp(16) - lamp(22)) / 2f
            val wx = (lamp(12) - lamp(15) + lamp(18) - lamp(21)) / 2f
            val wy = (lamp(13) - lamp(16) + lamp(19) - lamp(22)) / 2f
            val det = ux * wy - uy * wx
            val beam = if (Math.abs(det) < 1f) 0f else glow * s.front * BEAM + (if (on) HIGH_BEAM * s.high * s.shown else 0f)
            GLES20.glUniform4f(p.beamX, wy / det, -wx / det, -uy / det, ux / det)
            GLES20.glUniform3f(p.beamO, (lamp(12) + lamp(15)) / 2f, (lamp(13) + lamp(16)) / 2f, beam)
        }
        try {
            GLES20.glViewport(0, 0, vw, vh)
            dress(p)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            if (on) {
                val a = lampLight(0, table, if (sa >= 0) sa else restAt, sa < 0, at)
                val b = lampLight(1, table, if (crisp) ai else if (sb >= 0) sb else restAt, crisp || sb < 0, at)
                if (a || b) lampDraw(table, p === thin, if (a) 1f else 0f, if (b) 1f else 0f, mix, near, at, ::dress)
            }
            if (live != null && parts != null) live.lay((wide / PARTS_IN).coerceAtMost(1f), s.shown, wallTex, quad!!)
            if (!EGL14.eglSwapBuffers(display, eglSurface)) {
                // the surface or the context went away: what stands under the view shows until a new start succeeds
                Log.w(TAG, "swap failed: 0x" + Integer.toHexString(EGL14.eglGetError()))
                release()
                main.post { visibility = INVISIBLE }
                gl?.postDelayed({ tryStart() }, 500)
                return
            }
            if (!showing) {
                showing = true
                main.post { if (!failed) { visibility = VISIBLE; isOpaque = true; onReady?.invoke() } }
            }
            if (live != null) watchParts(live) else liveFrames = 0
            watchTime()
        } catch (e: Throwable) {
            release()
            fail("draw: $e")
        }
    }

    /** What the lamps add to one of the two pictures ([k] 0 or 1) into the boxes: of the turning frame [i], or of the crisp copy, if that is what [rest] says. False: there is nothing for it yet. */
    private fun lampLight(k: Int, t: CarTable, i: Int, rest: Boolean, at: Float): Boolean {
        val from = k * CarLampMap.MOST * 4
        lampBoxes.fill(0f, from, from + CarLampMap.MOST * 4)
        val m = lampMap ?: return false
        val own = rest && i == t.defaultFrame // (any other crisp copy is its frame's own picture)
        if (!own && !lampsIn) return false
        val b = if (own) m.rest else m.frames[i]
        val w = if (own) m.restW else m.sheetW
        val h = if (own) m.restH else m.sheetH
        // px of its picture to one of the frame's
        val px = if (own) t.scale else 1f
        val x0 = if (own) (t.restX(i) - at) / t.scale else t.box[0]
        val y0 = if (own) (t.restBox[1] - t.y) / t.scale else t.box[1]
        for (n in 0 until b.size / CarLampMap.STEP) {
            val o = from + n * 4
            val s = n * CarLampMap.STEP
            lampBoxes[o] = x0 + b[s] / px; lampBoxes[o + 1] = y0 + b[s + 1] / px; lampBoxes[o + 2] = b[s + 2] / px; lampBoxes[o + 3] = b[s + 3] / px
            lampPlaces[o] = b[s + 4].toFloat() / w; lampPlaces[o + 1] = b[s + 5].toFloat() / h; lampPlaces[o + 2] = px / w; lampPlaces[o + 3] = px / h
        }
        bind(7 + k, if (own) lampRest else lampSheet)
        return true
    }

    /** The stage once more, only where the lamps' light is, by the program that adds it: on the car and in what the floor shows of it. */
    private fun lampDraw(t: CarTable, cheapOne: Boolean, onA: Float, onB: Float, mix: Float, near: Int, at: Float, dress: (Prog) -> Unit) {
        val p = if (cheapOne) lampThin ?: program(true, true).also { lampThin = it } else lampFull ?: return
        val r = lampRects
        r.clear()
        val mirror = if (mix < .5f) 0 else 1
        for (k in 0..1) {
            if (if (k == 0) onA <= 0f || mix >= .999f else onB <= 0f || mix <= .001f) continue
            for (n in 0 until CarLampMap.MOST) {
                val o = (k * CarLampMap.MOST + n) * 4
                if (lampBoxes[o + 2] <= 0f) continue
                r.box(lampBoxes[o], lampBoxes[o + 1], lampBoxes[o + 2], lampBoxes[o + 3], t.scale, at, t.y)
                if (k == mirror) r.mirrored(lampBoxes[o], lampBoxes[o + 1], lampBoxes[o + 2], lampBoxes[o + 3], t.hullX[near], t.hullY[near], look.r0, look.r1, t.scale, at, t.y)
            }
        }
        val q = lampQuads ?: return
        if (r.count == 0) return
        dress(p)
        GLES20.glUniform4f(p.on, onA, onB, cur.front * (1f + HIGH_MORE * cur.high), cur.rear)
        GLES20.glUniform2f(p.turnOn, cur.left, cur.right)
        GLES20.glUniform4fv(p.lampBox, 2 * CarLampMap.MOST, lampBoxes, 0)
        GLES20.glUniform4fv(p.lampAt, 2 * CarLampMap.MOST, lampPlaces, 0)
        q.clear()
        for (i in 0 until r.count) {
            val x0 = r.at[i * 4]; val y0 = r.at[i * 4 + 1]; val x1 = r.at[i * 4 + 2]; val y1 = r.at[i * 4 + 3]
            q.put(x0).put(y0).put(x1).put(y0).put(x0).put(y1).put(x0).put(y1).put(x1).put(y0).put(x1).put(y1)
        }
        q.flip()
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, q)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6 * r.count)
        stageArray()
    }

    private fun bind(unit: Int, texture: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
    }

    /** The same of a car with something open on it: too slow for a while, and it is drawn with fewer px. */
    private fun watchParts(p: CarParts) {
        val now = SystemClock.uptimeMillis()
        val d = now - lastSwap
        if (d >= 100 || liveFrames == 0) {
            liveFrames = 1
            liveStart = now
            liveSlow = 0
            return
        }
        liveFrames++
        if (liveFrames > 10) partsFps = (liveFrames - 1) * 1000f / (now - liveStart).coerceAtLeast(1)
        liveSlow = if (d > PARTS_OVER_MS) liveSlow + 1 else (liveSlow - 1).coerceAtLeast(0)
        if (liveSlow >= PARTS_OVER_FRAMES) {
            liveSlow = 0
            if (p.slower()) {
                partsFine = p.fine
                Log.i(TAG, "the doors at ${p.fine} px: over $PARTS_OVER_MS ms a frame")
            }
        }
    }

    /** Draws closer than 100 ms apart are one motion: how fast, and whether the full mirror can be afforded. */
    private fun watchTime() {
        val now = SystemClock.uptimeMillis()
        val d = now - lastSwap
        if (d < 100) {
            if (motionFrames == 0) motionStart = lastSwap
            motionFrames++
            overCount = if (d > OVER_MS) overCount + 1 else (overCount - 1).coerceAtLeast(0)
            underCount = if (d < UNDER_MS) underCount + 1 else 0
            if (!cheap && overCount >= OVER_FRAMES && thin != null) {
                cheap = true
                overCount = 0
                underCount = 0
                Log.i(TAG, "the cheap mirror: over $OVER_MS ms a frame")
            } else if (cheap && underCount >= UNDER_FRAMES) {
                cheap = false
                overCount = 0
                underCount = 0
            }
        } else {
            if (motionFrames > 20) fps = motionFrames * 1000f / (lastSwap - motionStart).coerceAtLeast(1)
            motionFrames = 0
        }
        lastSwap = now
    }

    private fun release() {
        if (showing) main.post { isOpaque = false; onLost?.invoke() }
        showing = false
        loaded = false
        framesIn = false
        framesCount = 0
        framesInAt = 0L
        lookOfGl = null
        loadRun++
        watching?.let { CarEtc.unwatch(it) }
        watching = null
        closeLoad()
        loadQueue.clear()
        loadOver = false
        loadFailures = 0
        if (display != EGL14.EGL_NO_DISPLAY) {
            try {
                if (eglCtx != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroyContext(display, eglCtx) // (its textures and programs go with it)
                }
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
            } catch (_: Throwable) { }
        }
        eglCtx = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
        display = EGL14.EGL_NO_DISPLAY
        tex = IntArray(0)
        masks = IntArray(0)
        have = BooleanArray(0)
        restTex = 0
        restMask = 0
        wallTex = 0
        lampRest = 0
        lampSheet = 0
        lampFull = null
        lampThin = null
        lampMap = null
        lampsIn = false
        restFrame = -1
        full = null
        thin = null
        parts = null
        partsIn = false
        partsWanted = false
        liveFrames = 0
    }

    companion object {
        private const val TAG = "AuraCar"
        /** Longest the GL thread's start waits for the report that the window's frame is on the screen. */
        private const val FRAME_WAIT_MS = 1000L
        /** The view on screen (SPEC.md section 10). */
        const val RECT_X = 392f
        const val RECT_Y = 186f
        const val RECT_W = 632f
        const val RECT_H = 330f
        /** Frames from the showroom angle back to where the entrance's spin starts. */
        const val SPIN_FRAMES = 30
        /** From this many frames in the GPU a finger can turn the car: the bake's first frames, 32 apart ([CarBakeOrder]), under a second on the unit. */
        const val COARSE_FRAMES = 6
        /** A frame that would not go in is tried again, and so many of those are the end of it: the car turns on what is in. */
        private const val LOAD_FAILURES = 8
        private const val OVER_MS = 24L
        private const val OVER_FRAMES = 30
        private const val UNDER_MS = 18L
        private const val UNDER_FRAMES = 120
        /** What opens is taken in this long after the last frame, if nothing has asked for it before. */
        private const val PARTS_AFTER_MS = 2500L
        /** A frame's edge: from this much of its alpha to as much less than all of it. */
        private const val EDGE = .24f
        /** What the high beam is more than the dipped one: the light round the lamp, and the lamp. */
        private const val HIGH_GLOW = .9f
        /** The front lamps on the floor, and the high beam on top. */
        private const val BEAM = .46f
        private const val HIGH_BEAM = .30f
        private const val HIGH_MORE = .3f
        /** So far open, the drawing over the frame is all there. */
        private const val PARTS_IN = .035f
        private const val PARTS_OVER_MS = 42L
        private const val PARTS_OVER_FRAMES = 12

        private const val VERTEX = """
attribute vec2 a_pos;
uniform vec4 u_vr;
varying vec2 v_px;
void main() {
    v_px = a_pos;
    gl_Position = vec4((a_pos.x - u_vr.x) / u_vr.z * 2.0 - 1.0, 1.0 - (a_pos.y - u_vr.y) / u_vr.w * 2.0, 0.0, 1.0);
}"""

        // tools/car_stage.frag of the design, as proven by its shader_proof.mjs, but for each texture's own rect (u_ba, u_bb, u_bm); with "#define CHEAP_MIRROR" in front, the second program; with
        // "#define LAMPS" the one that adds the lit lamps to the picture and to what the floor shows of it, everything else to the letter the same: it is drawn over the first, in small rects
        private const val FRAGMENT = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D u_a, u_b;
uniform sampler2D u_m;
uniform sampler2D u_wall;
uniform sampler2D u_aa, u_ab, u_am;
uniform float u_t, u_shown;
uniform vec4 u_ba, u_bb, u_bm;
uniform vec2 u_ea, u_eb, u_em;
uniform vec4 u_rect;
uniform vec4 u_dolly;
uniform vec4 u_hx, u_hy;
uniform vec4 u_wx, u_wy, u_ws;
uniform vec3 u_shadow, u_tint, u_cast;
uniform vec2 u_sh;
uniform vec4 u_refl;
uniform vec4 u_lx, u_ly, u_ls;
uniform vec4 u_is;
uniform vec4 u_bx;
uniform vec3 u_bo;
varying vec2 v_px;
#ifdef LAMPS
uniform sampler2D u_da, u_db;
uniform vec4 u_lb[10], u_lt[10];
uniform vec4 u_on;
uniform vec2 u_it;
// the white of the front lamps and the red of the rear ones, each as far on as it is. While an indicator is lit its lamp's strip of light is amber in front (the lens over the strip stays as it is), and the heart of the lamp behind: so much of what is at p is
float turned;
vec3 level(vec3 s, vec2 p) {
  float red = clamp((s.r - s.b) * 3. / max(s.r, .01), 0., 1.);
  turned = 0.;
  if (u_it.x + u_it.y > .004) {
    vec4 x = p.x - u_lx, y = p.y - u_ly, r = x * x + y * y;
    vec2 e = (r.x < r.y ? vec2(x.x, y.x + 6.5) : vec2(x.y, y.y + 6.5)) * vec2(.05, .125);
    float front = (r.x < r.y ? u_it.x : u_it.y) * smoothstep(.7, 1.3, dot(e, e));
    float rear = (r.z < r.w ? u_it.x : u_it.y) * exp(-min(r.z, r.w) * .0035);
    turned = min(max(s.r, s.g) * 1.4, 1.) * mix(front, rear, red);
  }
  return s * mix(u_on.z, u_on.w, red);
}
vec3 amber(vec3 c, float a) { return mix(c, mix(vec3(1., .42, .02), vec3(1., .66, .18), turned) * a, turned); }
// what the lamps add at p of the one picture and of the other: five boxes each, in the frame's px, and where they lie in the sheet
vec3 addA(vec2 p) {
  vec3 s = vec3(0.);
  for (int i = 0; i < 5; i++) {
    vec2 q = p - u_lb[i].xy;
    if (q.x > 0. && q.y > 0. && q.x < u_lb[i].z && q.y < u_lb[i].w) s += texture2D(u_da, u_lt[i].xy + q * u_lt[i].zw).rgb;
  }
  s = level(s, p) * u_on.x;
  turned *= u_on.x;
  return s;
}
vec3 addB(vec2 p) {
  vec3 s = vec3(0.);
  for (int i = 5; i < 10; i++) {
    vec2 q = p - u_lb[i].xy;
    if (q.x > 0. && q.y > 0. && q.x < u_lb[i].z && q.y < u_lb[i].w) s += texture2D(u_db, u_lt[i].xy + q * u_lt[i].zw).rgb;
  }
  s = level(s, p) * u_on.y;
  turned *= u_on.y;
  return s;
}
vec3 addM(vec2 p) { return u_t < .5 ? addA(p) : addB(p); }
#endif

vec2 uvIn(vec4 b, vec2 p) { return (p - b.xy) / b.zw; }
float ground(float x) {
  if (x < u_hx.y) return mix(u_hy.x, u_hy.y, clamp((x - u_hx.x) / (u_hx.y - u_hx.x), 0., 1.));
  if (x < u_hx.z) return mix(u_hy.y, u_hy.z, (x - u_hx.y) / (u_hx.z - u_hx.y));
  return mix(u_hy.z, u_hy.w, clamp((x - u_hx.z) / (u_hx.w - u_hx.z), 0., 1.));
}
vec3 gmix(vec3 a, vec3 b, float s) { return sqrt(a * a * (1. - s) + b * b * s); }
// how much of the car is at q of a texture; past its rect, none
float cover(sampler2D m, vec2 e, vec2 q) {
  vec2 i = step(vec2(0.), q) * step(q, vec2(1.));
  return clamp((texture2D(m, q).r - e.x) * e.y, 0., 1.) * i.x * i.y;
}
// the light of the four lamps on what is round them: a bright heart and a wide breath, white in front, red behind; and an indicator's, amber laid over what is there, so it is seen on white by day
vec3 lit(vec3 c, vec2 p) {
  float turn = dot(u_is, vec4(1.));
  if (dot(u_ls, vec4(1.)) + turn < .004) return c;
  vec4 x = p.x - u_lx, y = (p.y - u_ly) * 1.2, r = x * x + y * y;
  vec4 g = u_ls * (exp(-r * vec4(.0022, .0022, .0036, .0036)) * vec4(.26, .26, .20, .20) + exp(-r * vec4(.0003, .0003, .0005, .0005)) * vec4(.11, .11, .10, .10));
  c += (1. - c) * (vec3(.82, .91, 1.) * (g.x + g.y) + vec3(1., .10, .07) * (g.z + g.w));
  if (turn > .004) c = mix(c, vec3(1., .55, .08), min(dot(u_is, exp(-r * .0032) * .3 + exp(-r * .0005) * .15), 1.));
  return c;
}
// the front lamps' light on the floor before the car: two cones that run into each other, brightest a little ahead of it. Not over the horizon, and gone before the view's edges
vec3 beam(vec3 c, vec2 p) {
  if (u_bo.z < .004) return c;
  vec2 q = p - u_bo.xy;
  float a = dot(q, u_bx.xy) - .30;
  if (a < 0.) return c;
  float b = dot(q, u_bx.zw), w = 1. / (.30 + .62 * a), l = (b - .40) * w, r = (b + .40) * w;
  float k = smoothstep(0., .28, a) * exp(-a * 1.6) * (exp(-l * l) + exp(-r * r)) * u_bo.z * smoothstep(326., 380., v_px.y);
  k *= clamp((v_px.x - u_rect.x) * .02, 0., 1.) * clamp((512. - v_px.y) * .03, 0., 1.);
  return c + (1. - c) * vec3(.78, .88, 1.) * k;
}
// a frame's car at p, premultiplied
vec4 car(sampler2D s, sampler2D m, vec4 b, vec2 e, vec2 p) {
  vec2 q = uvIn(b, p);
  float a = cover(m, e, q);
  return vec4(texture2D(s, q).rgb * u_cast * a, a);
}

void main() {
  vec2 p = (v_px - vec2(u_dolly.y + u_dolly.w, u_dolly.z)) / u_dolly.x + u_dolly.yz;
  vec4 f = car(u_a, u_aa, u_ba, u_ea, p);
#ifdef LAMPS
  vec3 add = addA(p);
  f.rgb = amber(f.rgb + add, f.a);
  if (u_t > .001) { vec4 g = car(u_b, u_ab, u_bb, u_eb, p); add = addB(p); g.rgb = amber(g.rgb + add, g.a); f = mix(f, g, u_t); }
#else
  if (u_t > .001) f = mix(f, car(u_b, u_ab, u_bb, u_eb, p), u_t);
#endif
  if (f.a * u_shown > .999) { gl_FragColor = vec4(lit(f.rgb, p), 1.); return; }

  vec3 c = beam(texture2D(u_wall, (v_px - u_rect.xy) / u_rect.zw).rgb, p);
  float gy = ground(p.x), d = p.y - gy;
  if (d > -58. && u_shown > .004) {
    float span = clamp((p.x - u_hx.x + 2.) / 24., 0., 1.) * clamp((u_hx.w - 8. - p.x) / 24., 0., 1.);
    // (over the ground line it is there for the body to stand in front of: at its two ends the body is not that tall, and up to 2.0.0-beta.14 it stood in the air beside the nose)
    float up = 14. + 44. * clamp((p.x - u_hx.x - 2.) / 14., 0., 1.) * clamp((u_hx.w - 8. - p.x) / 14., 0., 1.);
    float s = ((1. - smoothstep(-6., 12., d)) * u_sh.x + (1. - smoothstep(-22., 36., d)) * u_sh.y) * span * smoothstep(-up, -.65 * up, d);
    // (and darkest under the tyres)
    vec4 ex = (p.x - u_wx) / 32., ey = (p.y - 2. - u_wy) / 6.;
    s += .8 * dot(u_ws, exp(-.5 * (ex * ex + ey * ey)));
    // (and darker the farther in under the car: one flat colour there looked cut out of paper by day)
    c = gmix(c, u_shadow * (1. - .62 * smoothstep(-4., 30., -d)), clamp(s, 0., 1.) * u_shown);
    if (d > 0.) {
      float fade = clamp((512. - v_px.y) / 26., 0., 1.); fade = fade * fade * (3. - 2. * fade);
      // (where the car's line goes down the screen steeply, before its nose and behind its tail, the mirror is drawn out into streaks: less of it there)
      float st = (ground(p.x + 30.) - ground(p.x - 30.)) / 60.;
      float F = u_refl.x / (1. + 7. * st * st) * exp(-d / u_refl.y) * span * fade * u_shown;
      if (F > .004) {
        vec2 q = vec2(p.x, 2. * gy - p.y);
#ifdef CHEAP_MIRROR
        vec2 q1 = uvIn(u_bm, q);
        float k1 = cover(u_am, u_em, q1);
        if (k1 > .001) {
          vec3 m = texture2D(u_m, q1).rgb;
#ifdef LAMPS
          m += addM(q);
#endif
          c = gmix(c, m * u_tint, F * k1);
        }
#else
        float r = u_refl.z + u_refl.w * d;
        vec2 q1 = uvIn(u_bm, q + vec2(-.75, -.25) * r), q2 = uvIn(u_bm, q + vec2(.25, -.75) * r), q3 = uvIn(u_bm, q + vec2(.75, .25) * r), q4 = uvIn(u_bm, q + vec2(-.25, .75) * r);
        vec4 k = vec4(cover(u_am, u_em, q1), cover(u_am, u_em, q2), cover(u_am, u_em, q3), cover(u_am, u_em, q4));
        float ka = dot(k, vec4(1.));
        if (ka > .001) {
          vec3 m = texture2D(u_m, q1).rgb * k.x + texture2D(u_m, q2).rgb * k.y + texture2D(u_m, q3).rgb * k.z + texture2D(u_m, q4).rgb * k.w;
#ifdef LAMPS
          m += addM(q + vec2(-.75, -.25) * r) + addM(q + vec2(.25, -.75) * r) + addM(q + vec2(.75, .25) * r) + addM(q + vec2(-.25, .75) * r);
#endif
          c = gmix(c, m / ka * u_tint, F * ka * .25);
        }
#endif
      }
    }
  }
  gl_FragColor = vec4(lit(c * (1. - f.a * u_shown) + f.rgb * u_shown, p), 1.);
}"""
    }
}
