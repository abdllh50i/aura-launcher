package com.abdllh.aura.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.abdllh.aura.R
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Plates
import com.abdllh.aura.ui.Surfaces
import com.abdllh.aura.ui.Tokens2
import java.util.concurrent.Executors

/**
 * What a cover gives the design: its colour, the lights the music screen stands in ([SongField]), Home's card in the same colours, and its rounded copies, once per song on one worker, nothing per
 * frame (SPEC.md section 4, "Song colour, on the unit").
 */
internal object Backdrop {
    /** The theme as it was when the look was asked for (read on the main thread; the work runs on another). */
    class Theme(val dark: Boolean, val bg: Int, val card: Int, val accent: Int, val accentFg: Int)

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** The whole cover at 12 × 12, for its colours: halved step by step, as one bilinear step from 600 px samples a few scattered pixels and drops the rest. */
    private fun swatch(cover: Bitmap): IntArray {
        val n = FieldMath.SIDE
        var b = cover
        while (minOf(b.width, b.height) >= n * 2) {
            val next = Bitmap.createScaledBitmap(b, (b.width / 2).coerceAtLeast(n), (b.height / 2).coerceAtLeast(n), true)
            if (b !== cover) b.recycle()
            b = next
        }
        val s = Bitmap.createScaledBitmap(b, n, n, true)
        if (b !== cover && b !== s) b.recycle()
        val p = IntArray(n * n)
        s.getPixels(p, 0, n, 0, 0, n, n)
        if (s !== cover) s.recycle()
        return p
    }

    private val FILTER = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * The cover's most striking colour (pixels grouped by hue, each weighted by how saturated and bright it is; the
     * strongest group wins: an average of a blue-and-orange cover is a muddy grey-pink), made lively, then brought
     * just far enough from the background to be seen: as a fill 3:1 on the screen's background (a dark blue was 1.8:1
     * on the dark theme, a yellow 1.3:1 on the light one), as text 4.5:1 on the playing row's tint. Grey covers keep
     * the owner's accent.
     */
    private fun colours(p: IntArray, t: Theme): Pair<Int, Int> {
        val weight = FloatArray(12)
        val sumR = FloatArray(12); val sumG = FloatArray(12); val sumB = FloatArray(12)
        val hsv = FloatArray(3)
        for (c in p) {
            Color.colorToHSV(c, hsv)
            val w = hsv[1] * hsv[2] * hsv[2]
            if (w < 0.02f) continue
            val bin = (hsv[0] / 30f).toInt().coerceIn(0, 11)
            weight[bin] += w
            sumR[bin] += ((c shr 16) and 0xFF) * w; sumG[bin] += ((c shr 8) and 0xFF) * w; sumB[bin] += (c and 0xFF) * w
        }
        val best = weight.indices.maxByOrNull { weight[it] } ?: return t.accent to t.accentFg
        val w = weight[best]
        if (w <= 0f) return t.accent to t.accentFg
        val dominant = Color.rgb((sumR[best] / w).toInt(), (sumG[best] / w).toInt(), (sumB[best] / w).toInt())
        Color.colorToHSV(dominant, hsv)
        if (hsv[1] < 0.12f) return t.accent to t.accentFg
        hsv[1] = hsv[1].coerceAtLeast(0.55f)
        hsv[2] = if (t.dark) hsv[2].coerceIn(0.75f, 0.95f) else hsv[2].coerceIn(0.55f, 0.85f)
        val fill = reach(Color.HSVToColor(hsv), t.bg, 3.0, t.dark)
        val text = reach(fill, Palette.mix(t.card, fill, 0.16f), 4.5, t.dark)
        return fill to text
    }

    /** [c] mixed toward white (dark theme) or black (light) only as far as it takes to reach [ratio] on [on]. */
    private fun reach(c: Int, on: Int, ratio: Double, dark: Boolean): Int = Palette.reach(c, on, ratio, dark)

    // ------------------------------------------------------------------------------------------ the song's colour in 2.0
    /**
     * What a song gives the design (SPEC.md section 4, "Song colour, on the unit"), once per song on the single worker, nothing per
     * frame. [look]: the lights the Music panel stands in ([SongField]). [widget]: Home's widget, card, edge and shadow in one bitmap,
     * to show in a plain ImageView at the card's rect grown by [CARD_MARGIN]; no clip. [fill]: the song's colour as a fill. [wordPill]
     * and [wordPillInk]: the current word's pill.
     */
    class Wash(val night: Boolean, val fill: Int, val wordPill: Int, val wordPillInk: Int, val look: FieldMath.Look, val widget: Bitmap?)

    /** The margin of [Wash.widget] round the card: `wash-*` of the design. */
    const val CARD_MARGIN = 30
    private const val WASH_W = 364
    private const val WIDGET_H = 184

    /** [wash] off the main thread, then [done] on it. */
    fun washAsync(ctx: Context, cover: Bitmap?, night: Boolean, done: (Wash) -> Unit) {
        val app = ctx.applicationContext
        worker.execute {
            val w = cached(cover, night) ?: wash(app, cover, night).also { keep(cover, it) }
            main.post { done(w) }
        }
    }

    // The song's two washes, one per theme, by the cover they came from: the panel, Home's widget and the theme's ready step all ask for the same song.
    private var washOf: java.lang.ref.WeakReference<Bitmap>? = null
    private var washNoCover = false
    private val washes = arrayOfNulls<Wash>(2)

    @Synchronized private fun cached(cover: Bitmap?, night: Boolean): Wash? {
        val same = if (cover == null) washNoCover else washOf?.get() === cover
        return if (same) washes[if (night) 1 else 0] else null
    }

    @Synchronized private fun keep(cover: Bitmap?, w: Wash) {
        val same = if (cover == null) washNoCover else washOf?.get() === cover
        if (!same) {
            washOf = cover?.let { java.lang.ref.WeakReference(it) }
            washNoCover = cover == null
            washes[0] = null
            washes[1] = null
        }
        washes[if (w.night) 1 else 0] = w
    }

    /** On the worker. Never throws for a bad cover: a song with no readable cover has the no-cover wash. */
    fun wash(ctx: Context, cover: Bitmap?, night: Boolean): Wash {
        val c = if (night) Tokens2.NIGHT else Tokens2.DAY
        val t = Theme(night, c.bg, c.cardFlat, c.accent, c.accentInk)
        val readable = try {
            cover?.let { if (Build.VERSION.SDK_INT >= 26 && it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
        } catch (_: Throwable) { null }
        val px = try { readable?.let { swatch(it) } } catch (_: Throwable) { null }
        val fill = try { px?.let { colours(it, t).first } } catch (_: Throwable) { null } ?: c.accent
        val look = FieldMath.look(px ?: FieldMath.NO_COVER, night)
        // Home's card: the same lights, still, and nearly bare: they were toned to be read on
        val still = IntArray(FieldMath.W * FieldMath.H)
        FieldMath.draw(look, 0f, still)
        val widget = try {
            card(ctx, "widget", WIDGET_H, Bitmap.createBitmap(still, FieldMath.W, FieldMath.H, Bitmap.Config.ARGB_8888), if (night) Color.BLACK else Color.WHITE, 0f, if (night) .22f else .30f, night)
        } catch (_: Throwable) { null }
        val hsv = FloatArray(3)
        Color.colorToHSV(fill, hsv)
        val hue = hsv[0]
        // (the song's hue at the saturation and value of what the sea cover gives, wordPill: from the fill itself the pill was duller than
        // the design's, because the fill's value is held down so that it can be a fill. Then as far as it takes to read.)
        hsv[0] = hue
        hsv[1] = if (night) .55f else .89f
        hsv[2] = if (night) .96f else .525f
        val pill = Palette.reach(Color.HSVToColor(hsv), c.wordPillInk, 4.5, night)
        return Wash(night, fill, if (px == null) c.wordPill else pill, c.wordPillInk, look, widget)
    }

    /**
     * One song's card, in a software canvas: [base] scaled to cover the card at [CARD_MARGIN], the veil over it, `DST_IN` with
     * `wash-mask-<size>`, then `wash-frame-<size>-<theme>` for edge and shadow. A little noise, as a stretched wash would band.
     */
    private fun card(ctx: Context, size: String, h: Int, base: Bitmap, veil: Int, top: Float, bottom: Float, night: Boolean): Bitmap? {
        val mask = Surfaces.software(ctx, "wash-mask-$size") ?: return null
        val frame = Surfaces.software(ctx, "wash-frame-$size-${if (night) "night" else "day"}") ?: return null
        val out = Bitmap.createBitmap(mask.width, mask.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val m = CARD_MARGIN
        // to cover: the middle of the bitmap, in the card's shape
        val k = maxOf(WASH_W / base.width.toFloat(), h / base.height.toFloat())
        val sw = (WASH_W / k).toInt()
        val sh = (h / k).toInt()
        val sx = (base.width - sw) / 2
        val sy = (base.height - sh) / 2
        val dst = Rect(m, m, m + WASH_W, m + h)
        c.drawBitmap(base, Rect(sx, sy, sx + sw, sy + sh), dst, FILTER)
        val px = IntArray(WASH_W * h)
        out.getPixels(px, 0, WASH_W, m, m, WASH_W, h)
        dither(px)
        out.setPixels(px, 0, WASH_W, m, m, WASH_W, h)
        val v = Paint().apply {
            shader = LinearGradient(0f, m.toFloat(), 0f, (m + h).toFloat(), Palette.withAlpha(veil, top), Palette.withAlpha(veil, bottom), Shader.TileMode.CLAMP)
        }
        c.drawRect(dst, v)
        c.drawBitmap(mask, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
        c.drawBitmap(frame, 0f, 0f, null)
        mask.recycle()
        frame.recycle()
        return out
    }

    /** Triangular noise of about one level, from a small generator: a stretched wash bands on an 8 bit panel without it. */
    private fun dither(p: IntArray) {
        var s = 0x2545F491
        for (i in p.indices) {
            s = s xor (s shl 13); s = s xor (s ushr 17); s = s xor (s shl 5)
            val n = ((s and 3) + ((s ushr 2) and 3) - 3) / 2
            val c = p[i]
            val r = (((c shr 16) and 0xFF) + n).coerceIn(0, 255)
            val g = (((c shr 8) and 0xFF) + n).coerceIn(0, 255)
            val b = ((c and 0xFF) + n).coerceIn(0, 255)
            p[i] = (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
    }

    /** [round] off the main thread, then [done] on it. */
    fun roundAsync(ctx: Context, cover: Bitmap, size: Int, radius: Int, done: (Bitmap) -> Unit) {
        val app = ctx.applicationContext
        worker.execute {
            val b = round(app, cover, size, radius)
            main.post { done(b) }
        }
    }

    /**
     * A cover rounded once, at its displayed size, so no cover uses clipToOutline: `DST_IN` with the plate drawn at that size. Music 232 r
     * 23 and 400 r 26, widget 84 r 16, moving widget 72 r 14, mini 52 r 12, glance 44 r 12, row 56 r 12, album 120 r 16. Only on a worker.
     */
    fun round(ctx: Context, cover: Bitmap, size: Int, radius: Int): Bitmap {
        var b = if (Build.VERSION.SDK_INT >= 26 && cover.config == Bitmap.Config.HARDWARE) cover.copy(Bitmap.Config.ARGB_8888, false) else cover
        // the middle square, halved step by step: one bilinear step from 640 to 52 samples a few pixels and drops the rest
        val side = minOf(b.width, b.height)
        val src = Rect((b.width - side) / 2, (b.height - side) / 2, (b.width + side) / 2, (b.height + side) / 2)
        var w = side
        while (w / 2 >= size) {
            val next = Bitmap.createBitmap(w / 2, w / 2, Bitmap.Config.ARGB_8888)
            Canvas(next).drawBitmap(b, src, Rect(0, 0, next.width, next.height), FILTER)
            if (b !== cover) b.recycle()
            b = next
            src.set(0, 0, next.width, next.height)
            w = next.width
        }
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(b, src, Rect(0, 0, size, size), FILTER)
        if (b !== cover) b.recycle()
        val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val mc = Canvas(mask)
        // (the nearest baked plate at or over the radius, scaled to it: the same curve)
        val baked = when { radius <= 12 -> 12; radius <= 16 -> 16; radius <= 18 -> 18; radius <= 20 -> 20; radius <= 23 -> 23; else -> 26 }
        val k = radius / baked.toFloat()
        mc.scale(k, k)
        val plate = ctx.getDrawable(Plates.res(baked))!!.mutate()
        plate.setBounds(0, 0, (size / k + .5f).toInt(), (size / k + .5f).toInt())
        plate.draw(mc)
        c.drawBitmap(mask, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
        mask.recycle()
        return out
    }

    /** A song with no cover, at any size: a plate of glass at the cover's rect with the `music` glyph in it, at 42 % of its size unless told [glyphPx] (at 400, 150). Of the theme it is made in. */
    fun noArt(ctx: Context, size: Int, radius: Int, glyphPx: Int = size * 42 / 100): Drawable = NoArt(ctx, size, radius.toFloat(), glyphPx)

    /** Its light comes from the top left, as on the icons of the bottom row; a little colour gathers at the foot, and the rim catches the light on top. */
    private class NoArt(ctx: Context, private val size: Int, private val r: Float, glyphPx: Int) : Drawable() {
        private val s = size.toFloat()
        private val note = glyph(ctx, glyphPx, 0, if (Palette.dark) 0xFFD3DBEA.toInt() else 0xFF66738C.toInt())
        private val under = if (Palette.dark) glyph(ctx, glyphPx, (size * .012f + .5f).toInt(), 0x38000000) else null
        private val layers: Array<Shader>
        private val rim: Shader
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            val c = if (Palette.dark) intArrayOf(0xFF4C566C.toInt(), 0xFF2E3647.toInt(), 0xFF1A1F2B.toInt()) else intArrayOf(0xFFFFFFFF.toInt(), 0xFFEDF1F7.toInt(), 0xFFCDD6E4.toInt())
            val foot = if (Palette.dark) 0xFF6E86C8.toInt() else 0xFF9DB4E8.toInt()
            layers = arrayOf(
                LinearGradient(s * .3f, 0f, s * .7f, s, c, floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP),
                RadialGradient(s * .72f, s * 1.2f, s * .85f, Palette.withAlpha(foot, .34f), Palette.withAlpha(foot, 0f), Shader.TileMode.CLAMP),
                RadialGradient(s * .26f, -s * .1f, s * .95f, Palette.withAlpha(-1, if (Palette.dark) .18f else .5f), Palette.withAlpha(-1, 0f), Shader.TileMode.CLAMP),
            )
            val edge = if (Palette.dark) intArrayOf(Palette.withAlpha(-1, .38f), Palette.withAlpha(-1, .08f), Palette.withAlpha(-1, .16f)) else intArrayOf(0x141E2A42, 0x1A1E2A42, 0x2E1E2A42)
            rim = LinearGradient(0f, 0f, 0f, s, edge, floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        }

        override fun draw(c: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            c.save()
            c.translate(b.left.toFloat(), b.top.toFloat())
            c.scale(b.width() / s, b.height() / s)
            p.style = Paint.Style.FILL
            for (l in layers) { p.shader = l; c.drawRoundRect(0f, 0f, s, s, r, r, p) }
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.2f
            p.shader = rim
            c.drawRoundRect(.6f, .6f, s - .6f, s - .6f, r - .6f, r - .6f, p)
            under?.draw(c)
            note.draw(c)
            c.restore()
        }

        private fun glyph(ctx: Context, px: Int, dy: Int, ink: Int): Drawable = ctx.getDrawable(R.drawable.ic_music)!!.mutate().apply {
            val i = (size - px) / 2
            setBounds(i, i + dy, i + px, i + dy + px)
            setTint(ink)
        }

        override fun getIntrinsicWidth() = size
        override fun getIntrinsicHeight() = size
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
