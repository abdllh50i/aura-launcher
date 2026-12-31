package com.abdllh.aura.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import com.abdllh.aura.system.CarLamps
import com.abdllh.aura.system.CarLink
import com.abdllh.aura.ui.AText
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Recolours
import com.abdllh.aura.ui.Type

/** The owner's car from above ([CarAbove]) with its wheels marked, and a lid that stands open: from above that is hardly seen. [CarAbove.WIDTH] x [CarAbove.HEIGHT]. */
internal class CarPicture(ctx: Context) : FrameLayout(ctx) {
    private val above = CarAbove(ctx)
    private val marks = Marks(ctx)
    private val turns = Turns(ctx)

    init {
        addView(marks, LayoutParams(CarAbove.WIDTH, CarAbove.HEIGHT))
        addView(above, LayoutParams(CarAbove.WIDTH, CarAbove.HEIGHT))
        addView(turns, LayoutParams(CarAbove.WIDTH, CarAbove.HEIGHT))
    }

    override fun hasOverlappingRendering() = false

    fun setOpen(bits: Int, animate: Boolean) {
        above.setOpen(bits, animate)
        marks.lids = bits and (CarLink.BONNET or CarLink.TRUNK)
    }
    fun setWheels(w: List<CarNews.Wheel>) = marks.show(w)

    /** The indicators' lamps that are on at this moment ([CarLamps.blink]). */
    fun setBlink(bits: Int) { turns.blink = bits }

    /** Its indicators' lamps, amber where they are on the picture, front and rear; on and off with the car's own, so nothing here has a clock. */
    private class Turns(ctx: Context) : View(ctx) {
        var blink = 0
            set(v) {
                if (v == field) return
                field = v
                invalidate()
            }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
        // (the lamps of the one side, from the car's middle line)
        private val front = Path().apply { moveTo(49f, 83f); lineTo(37f, 58f) }
        private val rear = Path().apply { moveTo(47f, 296f); quadTo(46f, 317f, 23f, 324f) }

        override fun hasOverlappingRendering() = false

        override fun onDraw(c: Canvas) {
            if (blink == 0) return
            for ((bit, side) in arrayOf(CarLamps.LEFT to -1f, CarLamps.RIGHT to 1f)) if (blink and bit != 0) {
                c.save()
                c.translate(CarAbove.WIDTH / 2f, 0f)
                c.scale(side, 1f)
                lamp(c, front, 46f, 68f)
                lamp(c, rear, 44f, 313f)
                c.restore()
            }
        }

        private fun lamp(c: Canvas, strip: Path, cx: Float, cy: Float) {
            halo.shader = RadialGradient(cx, cy, HALO, intArrayOf(Palette.withAlpha(AMBER, .62f), Palette.withAlpha(AMBER, .24f), Palette.withAlpha(AMBER, 0f)), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, HALO, halo)
            line.color = Palette.withAlpha(AMBER, .55f)
            line.strokeWidth = 9f
            c.drawPath(strip, line)
            line.color = HOT
            line.strokeWidth = 4.5f
            c.drawPath(strip, line)
        }

        private companion object {
            const val HALO = 40f
            const val AMBER = 0xFFFF8A0A.toInt()
            const val HOT = 0xFFFFB648.toInt()
        }
    }

    /** The four wheels beside the body, as a car shows them: quiet when they are fine, lit when one is not. Under the picture, so its glow lies under the car. */
    private class Marks(ctx: Context) : View(ctx), Recolours {
        private var wheels = List(4) { CarNews.Wheel.NONE }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        var lids = 0
            set(v) {
                if (v == field) return
                field = v
                invalidate()
            }

        fun show(w: List<CarNews.Wheel>) {
            if (w == wheels) return
            wheels = w
            invalidate()
        }

        override fun onLook() = invalidate()

        override fun hasOverlappingRendering() = false

        override fun onDraw(c: Canvas) {
            for (i in 0..3) {
                val cx = if (i % 2 == 0) MARK_X else CarAbove.WIDTH - MARK_X
                val cy = (if (i < 2) CarAbove.FRONT_AXLE else CarAbove.REAR_AXLE).toFloat()
                val w = wheels[i]
                if (w == CarNews.Wheel.NONE) continue
                val ink = if (w.wrong) glowOf(w) else 0
                if (w.wrong) glow(c, cx, cy, ink)
                p.color = when { w.wrong -> ink; else -> Palette.withAlpha(Palette.ink, .42f) }
                c.drawRoundRect(cx - 3.5f, cy - 22f, cx + 3.5f, cy + 22f, 3.5f, 3.5f, p)
            }
            if (lids and CarLink.BONNET != 0) lid(c, FRONT)
            if (lids and CarLink.TRUNK != 0) lid(c, REAR)
        }

        private fun lid(c: Canvas, cy: Float) {
            val cx = CarAbove.WIDTH / 2f
            c.save()
            c.scale(1f, .34f, cx, cy) // (flat: all of it is inside the picture)
            glow(c, cx, cy, Palette.warn)
            c.restore()
            p.color = Palette.warn
            c.drawRoundRect(cx - 24f, cy - 3.5f, cx + 24f, cy + 3.5f, 3.5f, 3.5f, p)
        }

        private fun glow(c: Canvas, cx: Float, cy: Float, ink: Int) {
            p.shader = RadialGradient(cx, cy, 62f, Palette.withAlpha(ink, if (Palette.dark) .42f else .34f), Palette.withAlpha(ink, 0f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, 62f, p)
            p.shader = null
        }
    }

    companion object {
        private const val MARK_X = 114f
        /** Before the bonnet, behind the boot. */
        private const val FRONT = 22f
        private const val REAR = 347f

        /** Amber as words are written in it: by day the token is too light to read on white. */
        fun amberInk(): Int = if (Palette.dark) Palette.warn else 0xFF8F5600.toInt()

        fun inkOf(w: CarNews.Wheel): Int = when {
            !w.wrong -> Palette.ink
            w == CarNews.Wheel.EMPTY -> Palette.redInk
            else -> amberInk()
        }

        private fun glowOf(w: CarNews.Wheel): Int = if (w == CarNews.Wheel.EMPTY) Palette.red else Palette.warn
    }
}

/** [s] in one line of [width] whatever its length: smaller when it has to be, never under [least] px. */
internal fun AText.fit(s: String, role: Type.Role, width: Int, least: Float) {
    setTextSize(TypedValue.COMPLEX_UNIT_PX, role.sp)
    val w = paint.measureText(s)
    if (w > width) setTextSize(TypedValue.COMPLEX_UNIT_PX, (role.sp * width / w * .99f).coerceAtLeast(least))
    if (text.toString() != s) text = s
}
