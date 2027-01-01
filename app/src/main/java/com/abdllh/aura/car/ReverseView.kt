package com.abdllh.aura.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow

/**
 * The way the car takes back, over the reversing camera's picture ([ReversePath] has the sums): its two edges, as far apart as the car needs, one line right across where it gets close and two short
 * marks farther out. It bends with the steering wheel. As if painted on the ground: it begins where the bumper lets the ground be seen, everything gets thinner with the distance, and fades before it
 * ends. The edges give some of their light to the ground between them; its middle stays clear, since that is where he looks. Built again only while something moves, and without a new object.
 *
 * Triangles with a colour at each corner, not paths: so the colours go along the way however it bends, and an edge can run out softly.
 */
internal class ReverseView(ctx: Context, eye: ReversePath.Eye) : View(ctx) {
    private val way = ReversePath(eye)
    private val ground = Mesh(2 * (ROWS + 2) * (COLS + 1), 2 * (ROWS + 1) * COLS * 6)
    private val shade = Mesh(SHAPES * 4, SHAPES * 18)
    private val lines = Mesh(SHAPES * 4, SHAPES * 18)
    private val paint = Paint().apply { color = Color.WHITE }

    /** The steering wheel as the car says it, as the lines have it just now, and as they were built for. */
    private var wanted = 0f
    private var shown = 0f
    private var built = Float.NaN
    private var frameAt = 0L
    private var enterAt = 0L
    private var grown = 1f

    init {
        // (before Android 10 the GPU has no such triangles)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    /** The steering wheel, in degrees to the right. */
    fun turn(steer: Float, glide: Boolean) {
        if (steer == wanted && (glide || shown == wanted)) return
        wanted = steer
        if (!glide) shown = steer
        frameAt = 0L
        invalidate()
    }

    /** From the bumper outwards, once. */
    fun enter() {
        enterAt = SystemClock.uptimeMillis()
        grown = 0f
        built = Float.NaN
        invalidate()
    }

    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        var more = false
        if (shown != wanted) {
            val dt = if (frameAt == 0L) FRAME_MS else min(now - frameAt, 100L).toFloat()
            shown += (wanted - shown) * (1f - exp(-dt / FOLLOW_MS))
            if (abs(wanted - shown) < .05f) shown = wanted else more = true
            frameAt = now
        } else frameAt = 0L
        if (grown < 1f) {
            val t = ((now - enterAt) / ENTER_MS.toFloat()).coerceIn(0f, 1f)
            grown = if (t < 1f) 1f - (1f - t).pow(3) else 1f
            built = Float.NaN
            if (t < 1f) more = true
        }
        if (built != shown) build()
        ground.draw(c, paint)
        shade.draw(c, paint)
        lines.draw(c, paint)
        if (more) postInvalidateOnAnimation()
    }

    private fun build() {
        built = shown
        val bend = ReversePath.curve(shown)
        val end = START + (LENGTH - START) * grown
        ground.clear()
        carpet(START, min(CLOSE, end), bend, NEAR_ROWS)
        if (end > CLOSE) carpet(CLOSE, end, bend, ROWS - NEAR_ROWS)
        shade.clear()
        lines.clear()
        for (side in SIDES) rail(side, end, bend)
        if (end > CLOSE) across(-INNER, INNER, CLOSE, LINE, COLS, bend)
        for (m in MARKS) if (end > m) for (side in SIDES) across(side * INNER, side * (INNER - MARK), m, MARK_LINE, 3, bend)
    }

    /** The ground the car goes over, [from] so far [to] so far, in the edges' light. */
    private fun carpet(from: Float, to: Float, bend: Float, rows: Int) {
        val near = from < CLOSE
        for (r in 0..rows) {
            val along = from + (to - from) * r / rows
            val ink = edgeInk(along)
            for (k in 0..COLS) {
                val t = abs(2f * k / COLS - 1f)
                val off = t * (2f - t) // (closer together at the edges, where the light falls off)
                way.at(if (2 * k < COLS) -ReversePath.SIDE * off else ReversePath.SIDE * off, along, bend)
                val light = off * off * off * off * off
                val i = ground.point(way.u, way.v, faded(ink, if (near) NEAR_MIDDLE + (NEAR_LIGHT - NEAR_MIDDLE) * light else MIDDLE + (LIGHT - MIDDLE) * light))
                if (r > 0 && k > 0) ground.quad(i - COLS - 2, i - COLS - 1, i - 1, i)
            }
        }
    }

    /** One edge of the way. */
    private fun rail(side: Float, end: Float, bend: Float) {
        for (r in 0..ROWS) {
            val t = r / ROWS.toFloat()
            val along = START + (end - START) * (.35f * t + .65f * t * t) // (closer together near the car, where the picture is largest)
            way.at(side * (ReversePath.SIDE - EDGE / 2), along, bend)
            val u = way.u
            val v = way.v
            way.at(side * (ReversePath.SIDE + EDGE / 2), along, bend)
            row(u, v, way.u, way.v, edgeInk(along), r == 0)
        }
    }

    /** A line across the way, [wide] on the ground. */
    private fun across(from: Float, to: Float, along: Float, wide: Float, cols: Int, bend: Float) {
        val ink = edgeInk(along)
        for (k in 0..cols) {
            val a = from + (to - from) * k / cols
            way.at(a, along - wide / 2, bend)
            val u = way.u
            val v = way.v
            way.at(a, along + wide / 2, bend)
            row(u, v, way.u, way.v, ink, k == 0)
        }
    }

    /** One more cross-section of a line, from one edge to the other: sharp to the eye but not jagged, and with a soft shade under it that keeps it readable on a white ground. */
    private fun row(u0: Float, v0: Float, u1: Float, v1: Float, ink: Int, first: Boolean) {
        val wide = hypot(u1 - u0, v1 - v0)
        val x = if (wide > .01f) (u1 - u0) / wide else 1f
        val y = if (wide > .01f) (v1 - v0) / wide else 0f
        // (thinner than a dot: a dot, and paler)
        val half = maxOf(wide, 1f) / 2
        val pale = if (wide < 1f) faded(ink, wide) else ink
        val mu = (u0 + u1) / 2
        val mv = (v0 + v1) / 2
        band(lines, mu, mv, x, y, half - .5f, half + .7f, pale, first)
        band(shade, mu, mv, x, y, half, half + SHADE_PX, faded(SHADE, (ink ushr 24) / 255f), first)
    }

    private fun band(m: Mesh, u: Float, v: Float, x: Float, y: Float, full: Float, none: Float, ink: Int, first: Boolean) {
        val gone = ink and 0xFFFFFF
        val i = m.point(u - x * none, v - y * none, gone)
        m.point(u - x * full, v - y * full, ink)
        m.point(u + x * full, v + y * full, ink)
        m.point(u + x * none, v + y * none, gone)
        if (!first) for (k in 0..2) m.quad(i - 4 + k, i - 3 + k, i + k, i + k + 1)
    }

    /** The colour of a line so far along the way. */
    private fun edgeInk(along: Float): Int = when {
        along < START + SOFT -> faded(RED, (along - START) / SOFT)
        along <= CLOSE + LINE / 2 -> RED
        along < CLOSE + BLEND -> mix(RED, AMBER, (along - CLOSE) / BLEND)
        along <= MARKS[0] + MARK_LINE / 2 -> AMBER
        along < MARKS[0] + 2 * BLEND -> mix(AMBER, WHITE, (along - MARKS[0]) / (2 * BLEND))
        along <= FADES -> WHITE
        else -> faded(WHITE, 1f - (along - FADES) / (LENGTH - FADES))
    }

    private fun faded(c: Int, by: Float) = (((c ushr 24) * by.coerceIn(0f, 1f)).toInt() shl 24) or (c and 0xFFFFFF)

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun of(shift: Int): Int { val p = a ushr shift and 0xFF; return (p + ((b ushr shift and 0xFF) - p) * t).toInt() shl shift }
        return (0xFF shl 24) or of(16) or of(8) or of(0)
    }

    /** Triangles, filled anew for every picture. */
    private class Mesh(points: Int, corners: Int) {
        private val xy = FloatArray(points * 2)
        private val ink = IntArray(points)
        private val index = ShortArray(corners)
        private var points = 0
        private var corners = 0

        fun clear() { points = 0; corners = 0 }

        fun point(x: Float, y: Float, c: Int): Int {
            xy[2 * points] = x
            xy[2 * points + 1] = y
            ink[points] = c
            return points++
        }

        /** Two rows of two: [a] [b] and [c] [d]. */
        fun quad(a: Int, b: Int, c: Int, d: Int) {
            index[corners++] = a.toShort(); index[corners++] = b.toShort(); index[corners++] = c.toShort()
            index[corners++] = b.toShort(); index[corners++] = d.toShort(); index[corners++] = c.toShort()
        }

        fun draw(c: Canvas, p: Paint) {
            if (corners > 0) c.drawVertices(Canvas.VertexMode.TRIANGLES, points * 2, xy, 0, null, 0, ink, 0, index, 0, corners, p)
        }
    }

    companion object {
        // on the ground, in metres from the bumper
        /** The first of it that the bumper does not hide, and how soon the lines are all there. */
        private const val START = .16f
        private const val SOFT = .07f
        private const val LENGTH = 3.6f
        private const val FADES = 2.2f
        /** From here on it is close: the line right across. */
        private const val CLOSE = .5f
        private val MARKS = floatArrayOf(1f, 2f)
        private const val MARK = .3f
        private const val EDGE = .032f
        private const val LINE = .03f
        private const val MARK_LINE = .045f
        private const val INNER = ReversePath.SIDE - EDGE / 2
        /** Red goes over into amber on so much of the way. */
        private const val BLEND = .14f

        private val SIDES = floatArrayOf(-1f, 1f)
        private const val ROWS = 30
        private const val NEAR_ROWS = 6
        private const val COLS = 14
        /** Cross-sections of all lines together: two edges, the line across, four marks. */
        private const val SHAPES = 2 * (ROWS + 1) + COLS + 1 + 4 * 4

        private const val RED = 0xFFFF453A.toInt()
        private const val AMBER = 0xFFFFC44D.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        /** What of an edge's colour lies on the ground right beside it, and what in the middle: before the line across, and after it. */
        private const val LIGHT = .34f
        private const val MIDDLE = .03f
        private const val NEAR_LIGHT = .46f
        private const val NEAR_MIDDLE = .13f
        private const val SHADE = 0x66000000
        private const val SHADE_PX = 5f

        private const val FRAME_MS = 16f
        /** How fast the lines go after the steering wheel, which speaks in steps. */
        private const val FOLLOW_MS = 70f
        private const val ENTER_MS = 420L
    }
}
