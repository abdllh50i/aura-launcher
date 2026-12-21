package com.abdllh.aura.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import com.abdllh.aura.ui.Palette
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What the music screen stands in: the cover's own colours as soft lights, five of them, that drift while the song plays and turn into the next song's. Until
 * 2.0.0-beta.14 it was the cover's brightness in ONE hue, so a cover of violet, red and orange gave a brown and a grey one gave a blue.
 *
 * The arithmetic, with nothing of Android in it, so a test can hold it to its promise: whatever the cover, the words on it can be read, in both themes. Colours are mixed in OKLab, where the
 * middle of orange and violet is a red and not the grey that sRGB gives.
 */
internal object FieldMath {
    /** The picture is this small and stretched: a field this soft has nothing finer in it. */
    const val W = 48
    const val H = 28
    const val N = 5
    /** The cover's side when it is asked for its colours. */
    const val SIDE = 12

    /** Five lights: colour (OKLab), how strong, how wide, and where they are at home. [night]: the theme it was toned for. */
    class Look(val lab: FloatArray, val power: FloatArray, val wide: FloatArray, val at: FloatArray, val night: Boolean)

    /** What a theme allows: the lightness from the cover's darkest to its brightest colour, how much of its colour, at most and at least, and what lies under it all. */
    private class Tone(val low: Float, val high: Float, val chroma: Float, val chromaMax: Float, val chromaMin: Float, val base: FloatArray)
    private val NIGHT = Tone(.150f, .455f, .95f, .145f, .070f, floatArrayOf(.140f, -.002f, -.012f))
    private val DAY = Tone(.845f, .965f, .60f, .085f, .034f, floatArrayOf(.955f, -.002f, -.008f))

    /** Where the lights are at home: apart, so that each colour has a place of its own (a cover's colours lie over one another, mostly in its middle). */
    private val HOMES = floatArrayOf(.10f, .12f, .88f, .06f, .52f, .50f, .06f, .92f, .94f, .90f)
    private const val ASPECT = 1024f / 600f
    /** The brightest a light may be by night, as luminance: the lines under a title keep 4.5:1 on it. (Lightness alone is no measure of that: a green is brighter than a red of the same.) */
    private const val NIGHT_MOST = .066f

    // ---- colour
    private val LIN = FloatArray(256) { i -> val c = i / 255f; if (c <= .04045f) c / 12.92f else ((c + .055f) / 1.055f).pow(2.4f) }
    private const val OUT_STEPS = 4095
    private val OUT = ByteArray(OUT_STEPS + 1) { i ->
        val c = i / OUT_STEPS.toFloat()
        ((if (c <= .0031308f) c * 12.92f else 1.055f * c.pow(1 / 2.4f) - .055f) * 255f + .5f).toInt().coerceIn(0, 255).toByte()
    }

    fun lab(rgb: Int, out: FloatArray, o: Int) {
        val r = LIN[(rgb shr 16) and 0xFF]
        val g = LIN[(rgb shr 8) and 0xFF]
        val b = LIN[rgb and 0xFF]
        val l = cbrt(.4122214708f * r + .5363325363f * g + .0514459929f * b)
        val m = cbrt(.2119034982f * r + .6806995451f * g + .1073969566f * b)
        val s = cbrt(.0883024619f * r + .2817188376f * g + .6299787005f * b)
        out[o] = .2104542553f * l + .7936177850f * m - .0040720468f * s
        out[o + 1] = 1.9779984951f * l - 2.4285922050f * m + .4505937099f * s
        out[o + 2] = .0259040371f * l + .7827717662f * m - .8086757660f * s
    }

    private inline fun <R> linear(L: Float, a: Float, b: Float, then: (Float, Float, Float) -> R): R {
        val l = L + .3963377774f * a + .2158037573f * b
        val m = L - .1055613458f * a - .0638541728f * b
        val s = L - .0894841775f * a - 1.2914855480f * b
        val l3 = l * l * l
        val m3 = m * m * m
        val s3 = s * s * s
        return then(
            4.0767416621f * l3 - 3.3077115913f * m3 + .2309699292f * s3,
            -1.2684380046f * l3 + 2.6097574011f * m3 - .3413193965f * s3,
            -.0041960863f * l3 - .7034186147f * m3 + 1.7076147010f * s3
        )
    }

    private fun byte(v: Float) = OUT[(v.coerceIn(0f, 1f) * OUT_STEPS + .5f).toInt()].toInt() and 0xFF

    fun rgb(L: Float, a: Float, b: Float): Int = linear(L, a, b) { r, g, bl -> (0xFF shl 24) or (byte(r) shl 16) or (byte(g) shl 8) or byte(bl) }

    // ---- a cover's look
    /** [px]: the cover at [SIDE] x [SIDE]. The same cover always gives the same look. */
    fun look(px: IntArray, night: Boolean): Look {
        val n = px.size
        val p = FloatArray(n * 3)
        for (i in 0 until n) lab(px[i], p, i * 3)
        // five groups of its colours: the one nearest the middle of all, then each time the farthest from those there are, then the usual rounds
        val c = FloatArray(N * 3)
        val mean = FloatArray(3)
        for (i in 0 until n) for (k in 0..2) mean[k] += p[i * 3 + k] / n
        fun d2(i: Int, q: FloatArray, o: Int): Float {
            val x = p[i * 3] - q[o]; val y = p[i * 3 + 1] - q[o + 1]; val z = p[i * 3 + 2] - q[o + 2]
            return x * x + y * y + z * z
        }
        var pick = (0 until n).minByOrNull { d2(it, mean, 0) } ?: 0
        val far = FloatArray(n) { Float.MAX_VALUE }
        for (k in 0 until N) {
            for (j in 0..2) c[k * 3 + j] = p[pick * 3 + j]
            for (i in 0 until n) far[i] = min(far[i], d2(i, c, k * 3))
            pick = far.indices.maxByOrNull { far[it] } ?: 0
        }
        val of = IntArray(n)
        val count = IntArray(N)
        val sum = FloatArray(N * 3)
        for (round in 0..8) {
            count.fill(0); sum.fill(0f)
            for (i in 0 until n) {
                var best = 0
                var bd = Float.MAX_VALUE
                for (k in 0 until N) { val d = d2(i, c, k * 3); if (d < bd) { bd = d; best = k } }
                of[i] = best
                count[best]++
                for (j in 0..2) sum[best * 3 + j] += p[i * 3 + j]
            }
            if (round < 8) for (k in 0 until N) if (count[k] > 0) for (j in 0..2) c[k * 3 + j] = sum[k * 3 + j] / count[k]
        }
        // where each is in the cover: what is on top there stays on top here
        val at = FloatArray(N * 2) { .5f }
        for (k in 0 until N) if (count[k] > 0) {
            var x = 0f
            var y = 0f
            for (i in 0 until n) if (of[i] == k) { x += (i % SIDE + .5f) / SIDE; y += (i / SIDE + .5f) / SIDE }
            at[k * 2] = x / count[k]
            at[k * 2 + 1] = y / count[k]
        }
        val share = FloatArray(N) { sqrt(count[it] / n.toFloat()) }
        return Look(tone(c, if (night) NIGHT else DAY, night), FloatArray(N) { .35f + share[it] }, FloatArray(N) { (.20f + .16f * share[it]) * 1.25f }, homes(at, share), night)
    }

    private fun tone(c: FloatArray, t: Tone, night: Boolean): FloatArray {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (k in 0 until N) { lo = min(lo, c[k * 3]); hi = max(hi, c[k * 3]) }
        val span = max(hi - lo, .12f)
        val mid = (lo + hi) / 2
        val out = FloatArray(N * 3)
        for (k in 0 until N) {
            val had = hypot(c[k * 3 + 1], c[k * 3 + 2])
            var h = atan2(c[k * 3 + 2], c[k * 3 + 1])
            // (a dark yellow is mud: by night it goes on as amber)
            if (night) h -= .42f * exp(-((h - 1.75f) / .42f).let { it * it })
            var chroma = min(had * t.chroma, t.chromaMax)
            if (had > .035f) chroma = max(chroma, t.chromaMin)
            // a lively colour gets the light, a grey one stays back
            var l = t.low + (t.high - t.low) * (.50f * ((c[k * 3] - mid) / span + .5f).coerceIn(0f, 1f) + .55f * min(had / .16f, 1f)).coerceIn(0f, 1f)
            // as much colour as a screen can show at that lightness
            var a = chroma * cos(h)
            var b = chroma * sin(h)
            for (i in 0 until 24) {
                val ok = linear(l, a, b) { r, g, bl -> min(r, min(g, bl)) >= -1e-4f && max(r, max(g, bl)) <= 1.0001f }
                if (ok) break
                a *= .94f; b *= .94f
            }
            if (night) while (linear(l, a, b) { r, g, bl -> .2126f * r + .7152f * g + .0722f * bl } > NIGHT_MOST) { l *= .985f; a *= .985f; b *= .985f }
            out[k * 3] = l; out[k * 3 + 1] = a; out[k * 3 + 2] = b
        }
        return out
    }

    /** Each light its home: of the 120 ways, the one that moves the cover's colours least. */
    private fun homes(at: FloatArray, share: FloatArray): FloatArray {
        val order = IntArray(N) { it }
        var best = order.clone()
        var least = Float.MAX_VALUE
        fun cost(): Float {
            var s = 0f
            for (k in 0 until N) {
                val x = (at[k * 2] - .5f) * 1.6f + .5f - HOMES[order[k] * 2]
                val y = (at[k * 2 + 1] - .5f) * 1.8f + .5f - HOMES[order[k] * 2 + 1]
                s += (x * x + y * y) * share[k]
            }
            return s
        }
        fun walk(i: Int) {
            if (i == N) { val c = cost(); if (c < least) { least = c; best = order.clone() }; return }
            for (j in i until N) {
                val a = order[i]; order[i] = order[j]; order[j] = a
                walk(i + 1)
                order[j] = order[i]; order[i] = a
            }
        }
        walk(0)
        return FloatArray(N * 2) { HOMES[best[it / 2] * 2 + it % 2] }
    }

    /** The look [k] of the way from [a] to [b]: each light becomes the one that is nearest to its place, so nothing crosses the screen. */
    fun between(a: Look, b: Look, k: Float): Look {
        if (k <= 0f) return a
        if (k >= 1f) return b
        val lab = FloatArray(N * 3)
        val power = FloatArray(N)
        val wide = FloatArray(N)
        val at = FloatArray(N * 2)
        for (i in 0 until N) {
            // (the homes are five and the same for every song)
            var j = i
            for (q in 0 until N) if (abs(b.at[q * 2] - a.at[i * 2]) + abs(b.at[q * 2 + 1] - a.at[i * 2 + 1]) < 1e-3f) j = q
            fun m(x: Float, y: Float) = x + (y - x) * k
            for (c in 0..2) lab[i * 3 + c] = m(a.lab[i * 3 + c], b.lab[j * 3 + c])
            power[i] = m(a.power[i], b.power[j])
            wide[i] = m(a.wide[i], b.wide[j])
            at[i * 2] = m(a.at[i * 2], b.at[j * 2])
            at[i * 2 + 1] = m(a.at[i * 2 + 1], b.at[j * 2 + 1])
        }
        return Look(lab, power, wide, at, b.night)
    }

    // ---- the picture
    private val ex = FloatArray(N * W)
    private val ey = FloatArray(N * H)

    /** [l] at [t] seconds of drifting, into [out] ([W] x [H], opaque). About a thousand small sums; one caller at a time. */
    @Synchronized
    fun draw(l: Look, t: Float, out: IntArray) {
        val tone = if (l.night) NIGHT else DAY
        for (k in 0 until N) {
            // (by its home, not by its number: the same place moves the same way in every song, and a song's change is no jump)
            val hx = l.at[k * 2]
            val hy = l.at[k * 2 + 1]
            val seed = hx * 7f + hy * 11f
            val cx = hx + .12f * sin(2 * PI.toFloat() * t / (46f + 22f * hx) + seed)
            val cy = hy + .15f * sin(2 * PI.toFloat() * t / (61f - 17f * hy) + seed * 1.7f)
            val s = 1 / (2 * l.wide[k] * l.wide[k])
            for (x in 0 until W) { val d = ((x + .5f) / W - cx) * ASPECT; ex[k * W + x] = l.power[k] * exp(-d * d * s) }
            for (y in 0 until H) { val d = (y + .5f) / H - cy; ey[k * H + y] = exp(-d * d * s) }
        }
        for (y in 0 until H) {
            val vy = (y + .5f) / H - .45f
            for (x in 0 until W) {
                var w = .015f
                var L = tone.base[0] * w
                var a = tone.base[1] * w
                var b = tone.base[2] * w
                for (k in 0 until N) {
                    val g = ex[k * W + x] * ey[k * H + y]
                    w += g
                    L += g * l.lab[k * 3]; a += g * l.lab[k * 3 + 1]; b += g * l.lab[k * 3 + 2]
                }
                val i = 1 / w
                val vx = (x + .5f) / W - .5f
                // (by night the corners fall away a little)
                val v = if (l.night) 1f - .20f * min(1f, vx * vx * 1.6f + vy * vy * 2.2f) else 1f
                out[y * W + x] = rgb(L * i * v, a * i * v, b * i * v)
            }
        }
    }

    /** A song with no cover: the sea at the theme's own blue. */
    val NO_COVER: IntArray = IntArray(SIDE * SIDE) { i ->
        val k = ((i % SIDE) + (i / SIDE) * 1.4f) / (SIDE * 2.4f)
        val r = (14 + 34 * k).toInt()
        val g = (44 + 92 * k).toInt()
        val b = (84 + 104 * k).toInt()
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/**
 * [FieldMath] on the music screen, 1024 x 600: one opaque fill a frame, of a picture [FieldMath.W] texels wide. While a song plays its lights drift, [STEP_MS] apart, which is slow enough for a screen that
 * runs hot and too soft to be seen as steps; paused they come to rest, and a hidden or resting field asks for nothing at all. A new song's colours come out of the ones before, in [MORPH_MS].
 */
internal class SongField(ctx: Context) : View(ctx) {
    private val px = IntArray(FieldMath.W * FieldMath.H)
    // (two in turn: the one the render thread may still be reading is never the one written)
    private val maps = Array(2) { Bitmap.createBitmap(FieldMath.W, FieldMath.H, Bitmap.Config.ARGB_8888) }
    private var turn = 0
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val scale = Matrix()

    private var from: FieldMath.Look? = null
    private var look: FieldMath.Look? = null
    private var morphAt = 0L
    /** Seconds of drifting there have been, and how fast it goes now: 0 at rest, 1 while a song plays. */
    private var drift = 0f
    private var pace = 0f
    private var lastAt = 0L
    private var ticking = false

    /** A song is playing. */
    var playing = false
        set(v) { if (field != v) { field = v; wake() } }
    /** The panel is in sight. */
    var awake = false
        set(v) { if (field != v) { field = v; if (v) { lastAt = 0L; wake() } else rest() } }

    private val tick = object : Runnable {
        override fun run() {
            ticking = false
            if (!awake) return
            step()
            wake()
        }
    }

    override fun hasOverlappingRendering() = false

    /** [l] from now on: out of the colours there are ([animate]) or at once. */
    fun show(l: FieldMath.Look, animate: Boolean) {
        val now = shown()
        from = if (animate && now != null && now.night == l.night && isShown) now else null
        look = l
        morphAt = SystemClock.uptimeMillis()
        paintNow()
        wake()
    }

    private fun morph(): Float = if (from == null) 1f else ((SystemClock.uptimeMillis() - morphAt) / MORPH_MS.toFloat()).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

    /** What is on the screen now, half way between two songs or not. */
    private fun shown(): FieldMath.Look? {
        val to = look ?: return null
        return from?.let { FieldMath.between(it, to, morph()) } ?: to
    }

    private fun rest() {
        removeCallbacks(tick)
        ticking = false
        from = null
    }

    private fun wake() {
        if (!awake || ticking || look == null) return
        if (from == null && !playing && pace <= 0f) { lastAt = 0L; return }
        ticking = true
        // (a song's change is quick and is drawn at every frame; the drift is not)
        if (from != null) postOnAnimation(tick) else postDelayed(tick, STEP_MS)
    }

    private fun step() {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastAt == 0L) STEP_MS / 1000f else ((now - lastAt) / 1000f).coerceAtMost(.25f)
        lastAt = now
        pace = (pace + (if (playing) dt else -dt) / PACE_S).coerceIn(0f, 1f)
        drift += dt * pace
        paintNow()
        if (from != null && now - morphAt >= MORPH_MS) from = null
    }

    private fun paintNow() {
        val l = shown() ?: return
        FieldMath.draw(l, drift, px)
        turn = 1 - turn
        val b = maps[turn]
        b.setPixels(px, 0, FieldMath.W, 0, 0, FieldMath.W, FieldMath.H)
        // (a new shader each time: one made before keeps the picture it was made with)
        paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(scale) }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        scale.setScale(w / FieldMath.W.toFloat(), h / FieldMath.H.toFloat())
        paintNow()
    }

    override fun onDraw(canvas: Canvas) {
        // (the bottom of the room until the first song's colours land: the window has no background)
        if (look == null) canvas.drawColor(Palette.bg) else canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }

    companion object {
        private const val STEP_MS = 100L
        private const val MORPH_MS = 900L
        /** How long the drift takes to set off and to come to rest. */
        private const val PACE_S = 1.6f
    }
}
