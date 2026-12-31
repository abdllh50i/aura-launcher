package com.abdllh.aura.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import com.abdllh.aura.R
import com.abdllh.aura.chrome.Tweens
import com.abdllh.aura.system.CarLink
import com.abdllh.aura.system.DriveState
import com.abdllh.aura.ui.Fonts
import com.abdllh.aura.ui.Motion
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Plates
import com.abdllh.aura.ui.PressGesture
import com.abdllh.aura.ui.Recolours
import com.abdllh.aura.ui.Surface
import com.abdllh.aura.ui.SurfaceBackground
import com.abdllh.aura.ui.Tint
import com.abdllh.aura.ui.Tokens2
import com.abdllh.aura.ui.Type
import com.abdllh.aura.util.Prefs

/**
 * The one word by the car on Home, under the date: what stands open, which tyre wants a look, or that the fuel is low. Nothing when there is nothing to say; only while he does not know it yet, that the
 * car can be tapped. Glass, as the prayer beside the clock; red while the car drives with a door open. A tap opens the car's card, and with low fuel the stations ([fuel]). Its view is [W] wide with
 * [ROOM] round the pill for its shadow, the pill at its right edge.
 */
internal class CarChip(ctx: Context) : View(ctx), Recolours {
    private val glass = SurfaceBackground(ctx, Surface.PILL)
    private val red = Tint(ctx, Plates.res(Tokens2.R_inner)) { Palette.declineLo }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        Fonts.tune(this)
        typeface = Fonts.of(ROLE)
        textSize = ROLE.sp
    }
    private val door: Drawable = ctx.getDrawable(R.drawable.ic_car)!!.mutate()
    private val tyre: Drawable = ctx.getDrawable(R.drawable.ic_tyre)!!.mutate()
    private val pump: Drawable = ctx.getDrawable(R.drawable.ic_fuel)!!.mutate()
    private var words = ""
    private var icon = door
    private var urgent = false
    private var left = 0f
    private val shown = Tweens(onRest = { if (alpha == 0f) visibility = INVISIBLE })
    private val k = shown.part(0f) { v -> alpha = v; translationY = -RISE * (1f - v) }
    private var up = false
    private var soft = false
    /** It is of the fuel. */
    var fuel = false; private set
    private var mayHint = Prefs.carHints < HINTS
    private var hinted = false
    private val press = PressGesture(this, PressGesture.CONTROL)

    init {
        visibility = INVISIBLE
        isClickable = true
    }

    /** What the car says now. [quiet]: its card is open and says it. [covered]: something else has its place for a moment. */
    fun sync(animate: Boolean, quiet: Boolean, covered: Boolean) {
        val open = CarNews.open(context, CarLink.open ?: 0)
        val wheels = CarNews.wheels(CarLink.tyres)
        val worst = CarNews.worst(wheels)
        val low = if (open == null && worst == null) CarNews.lowFuel(CarLink.fuel, Prefs.carFuelSeen, fuel) else null
        fuel = low != null
        // (the hint: only of a car that has something to show, and not again after the first drive)
        if (quiet && mayHint) { mayHint = false; Prefs.carHints = Prefs.CAR_KNOWN }
        if (hinted && DriveState.moving) mayHint = false
        val esc = if (open == null && worst == null && low == null && CarLink.esc == false) context.getString(R.string.car_esc_off) else null
        val hint = open == null && worst == null && low == null && esc == null && mayHint && DriveState.parked && (CarLink.open != null || CarLink.tyres != null)
        val say = open ?: worst?.let { CarNews.wheel(context, it, wheels[it]) } ?: low?.let { context.getString(R.string.car_fuel_low, "$it") } ?: esc ?: if (hint) context.getString(R.string.car_hint) else null
        if (hint && !hinted) { hinted = true; Prefs.carHints++ }
        if (say != null) {
            val hot = if (open != null) DriveState.moving else worst != null && wheels[worst] == CarNews.Wheel.EMPTY
            val i = if (worst != null && open == null) tyre else if (fuel) pump else door
            if (say != words || hot != urgent || i !== icon || hint != soft) {
                words = say
                urgent = hot
                icon = i
                soft = hint
                contentDescription = say
                left = width - ROOM - pillWidth()
                invalidate()
            }
        }
        val want = say != null && !quiet && !covered
        if (want == up) return
        up = want
        if (want) visibility = VISIBLE
        if (animate) k.to(if (want) 1f else 0f, 0L, if (want) IN_MS else OUT_MS, if (want) Motion.ENTER else Motion.EXIT)
        else {
            k.snap(if (want) 1f else 0f)
            visibility = if (want) VISIBLE else INVISIBLE
        }
    }

    private fun pillWidth() = PAD * 2 + ICON + GAP + text.measureText(words)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        left = w - ROOM - pillWidth()
        pivotX = w - ROOM - pillWidth() / 2f
    }

    override fun onLook() {
        glass.recolour()
        red.recolour()
        invalidate()
    }

    override fun hasOverlappingRendering() = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && (!up || e.x < left - 8 || e.x > width - ROOM + 8)) return false
        press.onTouch(e)
        return super.onTouchEvent(e)
    }

    override fun onDraw(c: Canvas) {
        if (words.isEmpty()) return
        val w = pillWidth()
        val r = width - ROOM
        val l = kotlin.math.round(r - w).toInt()
        val b: Drawable = if (urgent) red.drawable else glass
        if (urgent) b.setBounds(l, ROOM, r, ROOM + H) else b.setBounds(l - ROOM, 0, r + ROOM, H + 2 * ROOM)
        b.draw(c)
        val ink = if (urgent) Palette.onAccent else Palette.ink
        icon.colorFilter = PorterDuffColorFilter(if (urgent) ink else if (soft) Palette.ink2 else CarPicture.amberInk(), PorterDuff.Mode.SRC_IN)
        val top = ROOM + (H - ICON) / 2
        val ar = Fonts.arabicUi
        val ix = if (ar) r - PAD.toInt() - ICON else l + PAD.toInt()
        icon.setBounds(ix, top, ix + ICON, top + ICON)
        icon.draw(c)
        text.color = ink
        text.textAlign = if (ar) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(words, if (ar) ix - GAP else ix + ICON + GAP, ROOM + H / 2f + ROLE.sp * .335f, text)
    }

    companion object {
        const val ROOM = 16
        const val H = 44
        const val W = 520
        private const val PAD = 15f
        private const val ICON = 24
        private const val GAP = 9f
        private const val RISE = 6f
        private const val IN_MS = 200L
        private const val OUT_MS = 140L
        /** So many starts of AMRI say that the car can be tapped. */
        private const val HINTS = 3
        private val ROLE = Type.Role("carChip", 22, 500, 32, 21)
    }
}
