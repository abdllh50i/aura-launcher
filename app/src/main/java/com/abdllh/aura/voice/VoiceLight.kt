package com.abdllh.aura.voice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.view.Choreographer
import android.view.View
import com.abdllh.aura.R
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Recolours
import com.abdllh.aura.ui.Tokens2
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The living part of the voice card ([AmriOverlay]). While it listens a light runs round the card ([rim]) and shines from behind it ([glow]), brighter with the voice, and at the reading edge stands the voice
 * itself ([mark]): five bars that rise with it. When he has finished they settle to three dots until the answer is there, and a tile with what was done takes their place. One clock drives all three, 30 times
 * a second, and only while something moves.
 */
internal class VoiceLight(ctx: Context, private val w: Int, private val h: Int) : Choreographer.FrameCallback {
    /** The colour of a tile, as on the row's: upper, lower. */
    enum class Hue(val hi: Int, val lo: Int) {
        BLUE(0xFF6C9CFF.toInt(), 0xFF2A5CF4.toInt()),
        ICE(0xFF62DCE8.toInt(), 0xFF1C8DB6.toInt()),
        RED(0xFFFF8093.toInt(), 0xFFEE3150.toInt()),
        GREEN(0xFF6BE07F.toInt(), 0xFF1FA546.toInt()),
        VIOLET(0xFFA792FA.toInt(), 0xFF6A57E0.toInt()),
        GREY(0xFFA3A9B6.toInt(), 0xFF666C7B.toInt()),
        /** What could not be done: a quiet plate. A fault of the unit's own has its sign in the warning colour. */
        QUIET(0, 0),
        FAULT(0, 0);

        val plain: Boolean get() = this == QUIET || this == FAULT
    }

    /** What was done: its sign on its colour. */
    class Tile(val icon: Int, val hue: Hue)

    private enum class State { OFF, LISTEN, WAIT, SHOW }

    private var state = State.OFF
    private var last = 0L
    private var running = false
    private var t = 0f
    /** Round the card, in degrees. */
    private var angle = 0f
    /** The light, the dots and the tile, each 0..1. */
    private var light = 0f
    private var dots = 0f
    private var tile = 0f
    private var tileV = 0f
    private var loud = 0f
    private var heard = 0f
    private val bars = FloatArray(BARS) { REST }

    val glow = Glow(ctx)
    val rim = Rim(ctx)
    val mark = Mark(ctx)

    fun listen() { go(State.LISTEN) }

    /** He has finished: the answer is on its way. */
    fun think() { heard = 0f; go(State.WAIT) }

    fun show(what: Tile) { mark.put(what); go(State.SHOW) }

    /** The voice, 0..1. */
    fun level(l: Float) { heard = l.coerceIn(0f, 1f) }

    private fun go(s: State) {
        if (s == State.LISTEN && state != State.LISTEN) { heard = 0f; if (state == State.OFF) { light = 0f; dots = 0f; tile = 0f } }
        // (a tile that gives way to another one: the new one comes in again)
        if (s == State.SHOW && state == State.SHOW) tile = min(tile, 0.7f)
        state = s
        if (!running) {
            running = true
            last = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun stop() {
        state = State.OFF
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(now: Long) {
        if (!running) return
        Choreographer.getInstance().postFrameCallback(this)
        if (last != 0L && now - last < FRAME_NS) return
        val dt = if (last == 0L) 0.016f else min((now - last) / 1e9f, 0.1f)
        last = now
        t += dt
        loud = ease(loud, heard, dt, if (heard > loud) 0.05f else 0.16f)
        light = ease(light, when (state) { State.LISTEN -> 1f; State.WAIT -> 0.75f; else -> 0f }, dt, if (state == State.SHOW) 0.14f else 0.18f)
        dots = ease(dots, if (state == State.WAIT) 1f else 0f, dt, 0.07f)
        angle = (angle + dt * if (state == State.WAIT) 250f else 95f + 120f * loud) % 360f
        for (i in 0 until BARS) {
            val idle = REST + 3.5f * (0.5f + 0.5f * sin(t * 3.2f - i * 0.95f))
            val talk = SPAN * loud * SHAPE[i] * (0.72f + 0.28f * sin(t * (9f + i) + i * 2.1f))
            val to = if (state == State.LISTEN) idle + talk else REST
            bars[i] = ease(bars[i], to, dt, if (to > bars[i]) 0.035f else 0.09f)
        }
        // (the tile lands on a spring, and leaves without one)
        if (state == State.SHOW) {
            var left = dt
            while (left > 0f) {
                val s = min(left, 0.008f)
                tileV += (-STIFF * (tile - 1f) - DAMP * tileV) * s
                tile += tileV * s
                left -= s
            }
        } else { tileV = 0f; tile = ease(tile, 0f, dt, 0.05f) }
        glow.invalidate()
        rim.invalidate()
        mark.invalidate()
        if (state == State.SHOW && light < 0.01f && abs(tile - 1f) < 0.004f && abs(tileV) < 0.04f) {
            light = 0f
            tile = 1f
            running = false
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    private fun ease(a: Float, b: Float, dt: Float, tau: Float) = b + (a - b) * exp(-dt / tau)

    private val turn = Matrix()

    /** The three colours of the light, going round an ellipse as wide as the card. */
    private inner class Ring {
        private var dark = !Palette.dark
        private var shader: Shader? = null

        fun at(cx: Float, cy: Float): Shader {
            if (dark != Palette.dark || shader == null) {
                dark = Palette.dark
                shader = SweepGradient(0f, 0f, if (dark) NIGHT else DAY, null)
            }
            turn.setRotate(angle)
            turn.postScale(1f, h.toFloat() / w * 1.6f)
            turn.postTranslate(cx, cy)
            return shader!!.also { it.setLocalMatrix(turn) }
        }
    }

    /** Behind the plate: [OUT] px wider than the card on every side. */
    inner class Glow(ctx: Context) : View(ctx) {
        private val ring = Ring()
        private val p = Paint(Paint.FILTER_BITMAP_FLAG)

        override fun hasOverlappingRendering() = false

        override fun onDraw(c: Canvas) {
            if (light < 0.01f) return
            p.shader = ring.at(width / 2f, height / 2f)
            p.alpha = (255 * light * (if (Palette.dark) 0.5f + 0.5f * loud else 0.34f + 0.4f * loud)).toInt()
            c.drawBitmap(halo(w, h), 0f, 0f, p)
        }
    }

    /** On the plate's edge. */
    inner class Rim(ctx: Context) : View(ctx) {
        private val ring = Ring()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = LINE }
        private val r = RectF()

        override fun hasOverlappingRendering() = false

        override fun onDraw(c: Canvas) {
            if (light < 0.01f) return
            p.shader = ring.at(width / 2f, height / 2f)
            p.alpha = (255 * light * (0.78f + 0.22f * loud)).toInt()
            r.set(LINE / 2, LINE / 2, width - LINE / 2, height - LINE / 2)
            c.drawRoundRect(r, Tokens2.R_card - LINE / 2, Tokens2.R_card - LINE / 2, p)
        }
    }

    /** The voice, the dots, the tile, in a square of [MARK]. */
    inner class Mark(private val ctx: Context) : View(ctx), Recolours {
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val face = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f }
        private val r = RectF()
        private var what: Tile? = null
        private var sign: Drawable? = null
        private var dark = !Palette.dark

        fun put(x: Tile) {
            what = x
            sign = ctx.getDrawable(x.icon)?.mutate()
            dress()
            invalidate()
        }

        private fun dress() {
            val x = what ?: return
            val a = (MARK - TILE) / 2f
            if (x.hue.plain) { face.shader = null; face.color = Palette.fill2 }
            else face.shader = LinearGradient(0f, a, 0f, a + TILE, x.hue.hi, x.hue.lo, Shader.TileMode.CLAMP)
            edge.shader = LinearGradient(0f, a, 0f, a + TILE, if (x.hue.plain) Palette.line else 0x8CFFFFFF.toInt(), if (x.hue.plain) Palette.line else 0x24FFFFFF, Shader.TileMode.CLAMP)
            sign?.setTint(if (!x.hue.plain) 0xFFFFFFFF.toInt() else if (x.hue == Hue.QUIET) Palette.ink2 else if (Palette.dark) Palette.warn else Palette.red)
        }

        override fun onLook() { dress(); invalidate() }

        override fun hasOverlappingRendering() = false

        override fun onDraw(c: Canvas) {
            val mid = MARK / 2f
            val voice = 1f - min(1f, tile)
            if (voice > 0.01f) {
                if (dark != Palette.dark) {
                    dark = Palette.dark
                    val x = mid - WIDE / 2f
                    bar.shader = LinearGradient(x, 0f, x + WIDE, 0f, if (dark) NIGHT_BARS else DAY_BARS, null, Shader.TileMode.CLAMP)
                }
                for (i in 0 until BARS) {
                    // (three of them stay as dots and hop in turn; the outer two go)
                    val outer = i == 0 || i == BARS - 1
                    val hop = if (outer) 0f else 6f * dots * max(0f, sin(t * 7f - i * 0.85f))
                    val k = voice * if (outer) 1f - dots else 1f
                    val half = (bars[i] + (DOT - bars[i]) * dots) / 2f * (0.6f + 0.4f * voice)
                    val wide = BAR + (DOT - BAR) * dots
                    val x = mid + (i - (BARS - 1) / 2f) * (BAR + GAP + 2.5f * dots)
                    bar.alpha = (255 * k).toInt()
                    r.set(x - wide / 2f, mid - hop - half, x + wide / 2f, mid - hop + half)
                    c.drawRoundRect(r, wide / 2f, wide / 2f, bar)
                }
            }
            val s = sign ?: return
            if (tile < 0.01f) return
            val a = ((min(1f, tile) - 0.25f) / 0.6f).coerceIn(0f, 1f)
            if (a == 0f) return
            c.save()
            val z = 0.72f + 0.28f * tile
            c.scale(z, z, mid, mid)
            val from = (MARK - TILE) / 2f
            r.set(from, from, from + TILE, from + TILE)
            face.alpha = if (face.shader == null) (android.graphics.Color.alpha(Palette.fill2) * a).toInt() else (255 * a).toInt()
            c.drawRoundRect(r, ROUND, ROUND, face)
            r.inset(0.75f, 0.75f)
            edge.alpha = (255 * a).toInt()
            c.drawRoundRect(r, ROUND - 0.75f, ROUND - 0.75f, edge)
            val g = ((MARK - SIGN) / 2f).toInt()
            s.setBounds(g, g, g + SIGN, g + SIGN)
            s.alpha = (255 * a).toInt()
            s.draw(c)
            c.restore()
        }
    }

    companion object {
        /** How far the light reaches past the card. */
        const val OUT = 40
        /** The square at the reading edge. */
        const val MARK = 56
        private const val TILE = 48f
        private const val ROUND = 15f
        private const val SIGN = 28
        private const val LINE = 2f

        private const val BARS = 5
        private const val BAR = 5.5f
        private const val GAP = 4.5f
        private const val DOT = 8f
        private const val WIDE = BARS * BAR + (BARS - 1) * GAP
        private const val REST = 9f
        private const val SPAN = 35f
        private val SHAPE = floatArrayOf(0.55f, 0.86f, 1f, 0.78f, 0.5f)

        private const val STIFF = 420f
        private const val DAMP = 27f
        /** 30 frames a second (a little under two of the display's). */
        private const val FRAME_NS = 30_000_000L

        private val NIGHT = intArrayOf(0xFF4D7DFF.toInt(), 0xFF3FD2FF.toInt(), 0xFF4D7DFF.toInt(), 0xFFA070FF.toInt(), 0xFF4D7DFF.toInt())
        private val DAY = intArrayOf(0xFF2E63F9.toInt(), 0xFF16B4EE.toInt(), 0xFF2E63F9.toInt(), 0xFF8B54F2.toInt(), 0xFF2E63F9.toInt())
        private val NIGHT_BARS = intArrayOf(0xFF57DBFF.toInt(), 0xFF6A97FF.toInt(), 0xFFA98AFF.toInt())
        private val DAY_BARS = intArrayOf(0xFF12A7E4.toInt(), 0xFF2E63F9.toInt(), 0xFF7E4CF0.toInt())

        private var made: Bitmap? = null

        /** The card's shape as a soft light, once for the life of the app: alpha only, it takes the ring's colours. */
        @Synchronized
        fun halo(w: Int, h: Int): Bitmap = made ?: Bitmap.createBitmap(w + 2 * OUT, h + 2 * OUT, Bitmap.Config.ALPHA_8).also { b ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val r = RectF(OUT.toFloat(), OUT.toFloat(), (OUT + w).toFloat(), (OUT + h).toFloat())
            val c = Canvas(b)
            p.maskFilter = BlurMaskFilter(OUT * 0.55f, BlurMaskFilter.Blur.NORMAL)
            c.drawRoundRect(r, Tokens2.R_card.toFloat(), Tokens2.R_card.toFloat(), p)
            made = b
        }
    }
}
