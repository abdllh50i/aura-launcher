package com.abdllh.aura.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.Window
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.home.HomeActivity
import com.abdllh.aura.system.SystemProps
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Frosted glass for what lies over words: a sheet, a menu, a dialog, a message (docs/DEV.md, "Liquid glass"). Android 10 cannot blur a window's own content as it moves, so what is under such a surface is taken once, as it
 * opens, and the surface stands on that picture: the window's last frame, over the map's where that shows, copied by the GPU at a quarter of the size and blurred here, off the main thread. It is asked for before the surface
 * shows, so the surface is never in its own picture, and waits for it [WAIT_MS] at most; after that, or where a copy is refused, it is the solid one it was before.
 */
object Frost {
    /** What is under a surface, blurred: [area] of the window in px, in a small [picture]. */
    class Shot(@JvmField val area: Rect, @JvmField val picture: Bitmap)

    private val main = Handler(Looper.getMainLooper())
    private val worker by lazy {
        Executors.newSingleThreadExecutor { r -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY); r.run() }, "frost") }
    }
    private val off = BuildConfig.DEBUG && SystemProps.get("debug.aura.glass") == "0"
    /** The picture did not come, or too late, this many times in a row: from [MISSED_MOST] on nothing waits for one until [againAt] (uptimeMillis). */
    private var inARow = 0
    private var againAt = 0L
    private var taken = 0
    private var missed = 0
    private var lastMs = 0L
    private var mostMs = 0L

    /** For the screen check: how many were asked for and how many of them came too late or not at all, and how long the last and the slowest took. */
    fun report(): JSONObject = JSONObject().put("taken", taken).put("missed", missed).put("lastMs", lastMs).put("mostMs", mostMs)

    private var warmed = false

    /** Once, at a quiet moment after a start. The first picture takes many times what the others do (threads, classes, the arithmetic not compiled yet, the copy's shader), and the first sheet would have come without it. */
    fun ready() {
        val win = HomeActivity.current?.window
        if (warmed || off || win == null) return
        warmed = true
        worker.execute {
            try {
                repeat(4) { FrostMath.blurred(IntArray(120 * 126), null, 120, 126, NIGHT, 0) }
                shoot(win, null, Rect(16, 48, 496, 552), true, 0)
            } catch (t: Throwable) { Log.w(TAG, "not ready: $t") }
        }
    }

    /**
     * The picture of what is under [area] (the window's px) now, to [then] on the main thread: soon, or null at once when there is none to be had, or one screen is just giving way to another. [veil]: a color that comes
     * over the window with the surface (a dialog's scrim), and so lies between the two.
     */
    fun take(area: Rect, veil: Int = 0, then: (Shot?) -> Unit) {
        val a = HomeActivity.current
        val shell = if (a != null && !a.isFinishing && !a.moving && !off && SystemClock.uptimeMillis() >= againAt) a.rootOrNull else null
        val win = a?.window
        if (shell == null || win == null || shell.width == 0 || !shell.isAttachedToWindow || !shell.isShown) return then(null)
        val at = Rect(area).apply { inset(-ROOM, -ROOM) }
        if (!at.intersect(0, 0, shell.width, shell.height)) return then(null)
        val hole = shell.mapHole()
        val map = if (!shell.mapHost.covered && (hole == null || Rect.intersects(hole, at))) surfaceIn(shell.mapHost) else null
        val dark = Palette.dark
        var told = false
        fun tell(s: Shot?) {
            if (told) return
            told = true
            then(s)
        }
        main.postDelayed({ tell(null) }, WAIT_MS)
        worker.execute {
            val from = SystemClock.uptimeMillis()
            val p = try { shoot(win, map, at, dark, veil) } catch (t: Throwable) { Log.w(TAG, "none: $t"); null }
            val ms = SystemClock.uptimeMillis() - from
            if (BuildConfig.DEBUG) Log.i(TAG, "${at.width()}x${at.height()} in $ms ms${if (map != null) ", over the map" else ""}")
            main.post {
                taken++
                if (p == null || told) {
                    missed++
                    if (++inARow >= MISSED_MOST) againAt = SystemClock.uptimeMillis() + REST_MS // (then one more try, and as long again if that is late too)
                } else inARow = 0
                lastMs = ms
                mostMs = maxOf(mostMs, ms)
                tell(p?.let { Shot(at, it) })
            }
        }
    }

    private fun surfaceIn(v: View): SurfaceView? {
        if (v is SurfaceView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) surfaceIn(v.getChildAt(i))?.let { return it }
        return null
    }

    // ------------------------------------------------------------------------------------------ the worker
    private fun shoot(win: Window, map: SurfaceView?, at: Rect, dark: Boolean, veil: Int): Bitmap? {
        val w = (at.width() + STEP - 1) / STEP
        val h = (at.height() + STEP - 1) / STEP
        val top = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (!copied { done, on -> PixelCopy.request(win, at, top, done, on) }) return null
        var low: IntArray? = null
        if (map != null) {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            if (!copied { done, on -> PixelCopy.request(map, at, b, done, on) }) return null
            low = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        }
        val px = IntArray(w * h).also { top.getPixels(it, 0, w, 0, 0, w, h) }
        val ow = (w + 1) / 2
        val oh = (h + 1) / 2
        return Bitmap.createBitmap(FrostMath.blurred(px, low, w, h, if (dark) NIGHT else DAY, veil), ow, oh, Bitmap.Config.ARGB_8888)
    }

    /** The copy itself is made in the call, which waits for the GPU: the reason it is not made on the main thread. */
    private fun copied(ask: (PixelCopy.OnPixelCopyFinishedListener, Handler) -> Unit): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        ask(PixelCopy.OnPixelCopyFinishedListener { r -> ok = r == PixelCopy.SUCCESS; latch.countDown() }, answers)
        return latch.await(LATE_MS, TimeUnit.MILLISECONDS) && ok
    }

    /** Where the copies are answered: not the main thread, which may be busy laying out the very surface that waits. */
    private val answers by lazy { Handler(android.os.HandlerThread("frost-answers").apply { start() }.looper) }

    /** A [Shot] as the ground of one surface: where the surface stands at rest, so a sheet that slides in takes its picture along. */
    internal class Ground(private val shot: Shot, radius: Int, private val winX: Int, private val winY: Int) {
        private val r = radius - .5f
        private val m = Matrix()
        private val shader = BitmapShader(shot.picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { shader = this@Ground.shader }

        /** The visible part of [b], which is [host]'s whole rect, with [inset] of room. */
        fun draw(c: Canvas, host: View?, b: Rect, inset: Int) {
            var x = winX
            var y = winY
            var v = host
            while (v != null) {
                x += v.left
                y += v.top
                v = v.parent as? View
                if (v != null) { x -= v.scrollX; y -= v.scrollY }
            }
            m.setScale(shot.area.width().toFloat() / shot.picture.width, shot.area.height().toFloat() / shot.picture.height)
            m.postTranslate((shot.area.left - x).toFloat(), (shot.area.top - y).toFloat())
            shader.setLocalMatrix(m)
            c.drawRoundRect(b.left + inset + .5f, b.top + inset + .5f, b.right - inset - .5f, b.bottom - inset - .5f, r, r, paint)
        }
    }

    private const val TAG = "AuraFrost"
    /** A surface comes this much later at most for its picture, on a press that shows by itself; most come in a frame or two. */
    private const val WAIT_MS = 80L
    private const val LATE_MS = 400L
    private const val MISSED_MOST = 3
    private const val REST_MS = 5 * 60_000L
    /** Round the surface, so its edges have something to blur with. */
    private const val ROOM = 24
    private const val STEP = 4
    /** As the map's glass has it: nav/MapGlass.kt. */
    private val NIGHT = floatArrayOf(1.35f, 1.12f, .024f)
    private val DAY = floatArrayOf(1.4f, 1f, 0f)
}

/** The arithmetic of [Frost], on plain arrays. */
internal object FrostMath {
    private const val R = 3

    /**
     * [px] (w x h, a color int each, the window's own, which has nothing where the map shows) over [low] (the map's), at half its size and blurred; with the map's glass's own strength of colour ([look]: saturation, gain,
     * lift), and [veil] over it all.
     */
    fun blurred(px: IntArray, low: IntArray?, w: Int, h: Int, look: FloatArray, veil: Int): IntArray {
        val ow = (w + 1) / 2
        val oh = (h + 1) / 2
        val c = Array(3) { FloatArray(ow * oh) }
        for (y in 0 until oh) for (x in 0 until ow) {
            var r = 0
            var g = 0
            var b = 0
            for (k in 0..3) {
                val i = minOf(h - 1, 2 * y + (k shr 1)) * w + minOf(w - 1, 2 * x + (k and 1))
                val p = px[i]
                val a = p ushr 24
                val q = if (low == null) p else low[i]
                val n = 255 - a
                r += (p shr 16 and 255) * a + (q shr 16 and 255) * n
                g += (p shr 8 and 255) * a + (q shr 8 and 255) * n
                b += (p and 255) * a + (q and 255) * n
            }
            val i = y * ow + x
            c[0][i] = r / 1020f
            c[1][i] = g / 1020f
            c[2][i] = b / 1020f
        }
        val t = FloatArray(ow * oh)
        for (f in c) repeat(3) {
            box(f, t, ow, oh)
            box(t, f, oh, ow)
        }
        val out = IntArray(ow * oh)
        val k = (veil ushr 24) / 255f
        for (i in out.indices) {
            val y = .3f * c[0][i] + .59f * c[1][i] + .11f * c[2][i]
            var v = 0xFF
            for (j in 0..2) {
                val x = (y + (c[j][i] - y) * look[0]) * look[1] + look[2] * 255f
                v = v shl 8 or (x + ((veil shr (16 - 8 * j) and 255) - x) * k + .5f).toInt().coerceIn(0, 255)
            }
            out[i] = v
        }
        return out
    }

    /** One pass of a box of [R] each way along the rows, written turned, so that the next pass goes down the columns. */
    private fun box(a: FloatArray, out: FloatArray, w: Int, h: Int) {
        val n = 1f / (2 * R + 1)
        for (y in 0 until h) {
            val at = y * w
            var s = a[at] * (R + 1)
            for (k in 1..R) s += a[at + minOf(k, w - 1)]
            for (x in 0 until w) {
                out[x * h + y] = s * n
                s += a[at + minOf(x + R + 1, w - 1)] - a[at + maxOf(x - R, 0)]
            }
        }
    }
}
