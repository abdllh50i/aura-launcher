package com.abdllh.aura.chrome

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.abdllh.aura.R
import com.abdllh.aura.system.CarAir
import com.abdllh.aura.system.CarClimate
import com.abdllh.aura.system.ClimateRule
import com.abdllh.aura.ui.EdgeLight
import com.abdllh.aura.ui.Fonts
import com.abdllh.aura.ui.Motion
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Plates
import com.abdllh.aura.ui.PressGesture
import com.abdllh.aura.ui.Recolours
import com.abdllh.aura.ui.Sheet
import com.abdllh.aura.ui.Tint
import com.abdllh.aura.ui.Tokens2
import com.abdllh.aura.ui.Tones
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.at
import com.abdllh.aura.ui.lp
import com.abdllh.aura.ui.plateView
import com.abdllh.aura.voice.ClimateTalk

/**
 * The car's air conditioning, a low bar of glass right over the bottom row, from the driver's side on: power, warmer and colder, more and less fan, then the four buttons used in between. The buttons
 * of the car's own panel and no more ([CarAir]). What the car says it stands at ([CarClimate]) is in them: the degrees and the fan's level in place of their glyphs, a button that is on in the accent, where
 * the air goes in its word; of what is not known nothing is claimed, and the glyph stays. A press answers with its tick and a light in the button. The same pixels in both languages. It goes at a touch
 * outside, at a second tap on its tile, with the screen, or [IDLE_MS] after the last touch.
 */
internal class ClimateBar(ctx: Context) : Sheet(ctx, low = Rect(X, Y, X + W, Y + H)) {
    private val idle = Runnable { close() }
    private val power: Key
    private val temp = middle(R.drawable.ic_therm, R.string.climate_temp)
    private val fan = middle(R.drawable.ic_fan, R.string.climate_fan)
    private val cool = switch(R.drawable.ic_snow, R.string.climate_cool, CarAir.Key.COOL)
    private val inside = switch(R.drawable.ic_inside_air, R.string.climate_inside, CarAir.Key.INSIDE)
    private val front = switch(R.drawable.ic_defrost, R.string.climate_front, CarAir.Key.FRONT)
    private val way = switch(R.drawable.ic_airway, R.string.climate_way, CarAir.Key.WAY)
    private val onClimate: (Int) -> Unit = { sync() }

    init {
        val row = FrameLayout(ctx)
        var x = PAD
        fun put(v: View, w: Int) {
            row.addView(v, at(x, PAD, w, KEY_H))
            x += w + GAP
        }
        power = Key(ctx, R.drawable.ic_power, 0, R.string.climate_power, POWER_W, 32) { turn() }
        put(power, POWER_W)
        put(rocker(temp, CarAir.Key.COLDER, R.string.climate_colder, { Palette.accentInk }, CarAir.Key.WARMER, R.string.climate_warmer, { warm() }), ROCKER_W)
        put(rocker(fan, CarAir.Key.FAN_DOWN, R.string.climate_fan_down, { Palette.ink }, CarAir.Key.FAN_UP, R.string.climate_fan_up, { Palette.ink }), ROCKER_W)
        for (k in listOf(cool, inside, front, way)) put(k, KEY_W)
        panel.addView(row, lp(W, H))
    }

    private fun middle(icon: Int, word: Int) = Key(context, icon, word, 0, ROCKER_W - 2 * STEP_W, 26, bare = true)

    private fun switch(icon: Int, word: Int, key: CarAir.Key) = Key(context, icon, word, word, KEY_W, 30) { go(key) }

    /** What the car says now; what it does not, as if there were nothing to say. */
    private fun sync() {
        val c = CarClimate
        power.on = c.running == true
        temp.number = c.temp?.let { ClimateRule.label(it) }
        fan.number = c.fan?.takeIf { it > 0 }?.toString()
        fan.dim = c.running == false
        cool.on = c.on(ClimateRule.COOL) == true
        inside.on = c.on(ClimateRule.INSIDE) == true
        front.on = c.on(ClimateRule.FRONT) == true
        way.word = context.getString(c.way?.let { ClimateTalk.WAYS[it] } ?: R.string.climate_way)
    }

    private fun go(key: CarAir.Key) = CarAir.press(context, key)

    /** What the power button asked for last, where the car does not say how it stands. */
    private var asked = true

    /** On or off, the other of the two; not known: off first. */
    private fun turn() {
        asked = CarClimate.running?.not() ?: !asked
        CarClimate.power(context, asked) {}
    }

    /** Minus and plus on one plate, what they are of between them. */
    private fun rocker(middle: Key, less: CarAir.Key, lessWord: Int, lessInk: () -> Int, more: CarAir.Key, moreWord: Int, moreInk: () -> Int): View = FrameLayout(context).apply {
        addView(context.plateView(RADIUS, lit = true) { Palette.fill }, at(0, 0, ROCKER_W, KEY_H))
        addView(middle, at(STEP_W, 0, ROCKER_W - 2 * STEP_W, KEY_H))
        addView(Key(context, R.drawable.ic_minus, 0, lessWord, STEP_W, 32, lessInk, bare = true, holds = true) { go(less) }, at(0, 0, STEP_W, KEY_H))
        addView(Key(context, R.drawable.ic_plus, 0, moreWord, STEP_W, 32, moreInk, bare = true, holds = true) { go(more) }, at(ROCKER_W - STEP_W, 0, STEP_W, KEY_H))
    }

    /** Amber as a glyph on glass: by day the token is too light for it. */
    private fun warm(): Int = if (Palette.dark) Palette.warn else 0xFFB26A00.toInt()

    override fun onOpen() {
        CarClimate.addListener(onClimate)
        CarClimate.watched = true
        sync()
        stay()
    }

    override fun onClose() {
        removeCallbacks(idle)
        CarClimate.removeListener(onClimate)
        CarClimate.watched = false
    }

    private fun stay() {
        removeCallbacks(idle)
        postDelayed(idle, IDLE_MS)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val took = super.dispatchTouchEvent(e)
        if (isOpen) stay()
        return took
    }

    override fun onDetachedFromWindow() {
        onClose()
        super.onDetachedFromWindow()
    }

    // (nothing of it scrolls or is dragged: a press shows at once)
    override fun shouldDelayChildPressedState() = false

    /**
     * One button, or with no [go] only the picture and the word of a rocker: its glyph over its word, in one view that is drawn in one go. [bare]: it has no plate of its own. [holds]: it answers when the
     * finger comes down and goes on while it stays, as the volume does; the others when it is let go, so a slip can still be taken back. [number] stands in the glyph's place.
     */
    private class Key(
        ctx: Context, icon: Int, word: Int, says: Int, private val w: Int, private val glyphPx: Int, private val ink: () -> Int = { Palette.ink },
        private val bare: Boolean = false, private val holds: Boolean = false, private val go: (() -> Unit)? = null
    ) : View(ctx), Recolours {
        private val glyph: Drawable = ctx.getDrawable(icon)!!.mutate()
        private val plate = if (bare) null else Tint(ctx, Plates.res(RADIUS)) { if (on) Palette.selectedSoft else Palette.fill }
        private val edge = if (bare) null else EdgeLight(ctx, RADIUS)
        private val light = if (go == null) null else Tint(ctx, Plates.res(RADIUS)) { Palette.accent }
        private val text = written(ROLE)
        private val figures = if (go == null) written(NUMBER) else null

        var word: String = if (word == 0) "" else ctx.getString(word)
            set(v) {
                if (v == field) return
                field = v
                fit(text, ROLE, v)
                invalidate()
            }
        var number: String? = null
            set(v) {
                if (v == field) return
                field = v
                if (v != null) figures?.let { fit(it, NUMBER, v) }
                invalidate()
            }
        /** It is switched on. */
        var on = false
            set(v) { if (v != field) { field = v; onLook() } }
        /** What it shows is off. */
        var dim = false
            set(v) { if (v != field) { field = v; onLook() } }

        private fun written(role: Type.Role) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            Fonts.tune(this)
            typeface = Fonts.of(role)
        }

        private fun fit(p: Paint, role: Type.Role, s: String) {
            p.textSize = role.sp
            val wide = p.measureText(s)
            if (wide > w - 2 * SIDE) p.textSize = (role.sp * (w - 2 * SIDE) / wide).coerceAtLeast(LEAST)
        }
        private val gesture = PressGesture(this, PressGesture.CONTROL)
        private var glow = 0f
        private var fade: ValueAnimator? = null
        private val again = object : Runnable {
            override fun run() {
                fire()
                postDelayed(this, AGAIN_MS)
            }
        }

        init {
            fit(text, ROLE, this.word)
            if (go == null) importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            else {
                isClickable = true
                contentDescription = ctx.getString(says)
                if (!holds) setOnClickListener { Tones.tick(context); fire() }
            }
            onLook()
        }

        /** One press of it, and its light: there at once, gone in a moment. */
        private fun fire() {
            go?.invoke()
            fade?.cancel()
            fade = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = GLOW_MS
                interpolator = Motion.MOVE
                addUpdateListener { glow = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onLook() {
            plate?.recolour()
            edge?.recolour()
            light?.recolour()
            glyph.setTint(if (on) Palette.accentInk else if (dim) Palette.ink3 else ink())
            text.color = if (on) Palette.ink else Palette.ink2
            figures?.color = Palette.ink
            invalidate()
        }

        override fun hasOverlappingRendering() = false

        override fun onDraw(c: Canvas) {
            for (d in arrayOf(plate?.drawable, edge)) d?.run { setBounds(0, 0, width, height); draw(c) }
            if (glow > 0f) light?.drawable?.run {
                val in0 = if (bare) 6 else 0
                setBounds(in0, in0, width - in0, height - in0)
                alpha = (GLOW * glow * 255).toInt()
                draw(c)
            }
            val n = number
            if (n != null && figures != null) c.drawText(n, width / 2f, NUMBER_Y, figures)
            else {
                val top = if (word.isEmpty()) (height - glyphPx) / 2 else GLYPH_MID - glyphPx / 2
                glyph.setBounds((width - glyphPx) / 2, top, (width - glyphPx) / 2 + glyphPx, top + glyphPx)
                glyph.draw(c)
            }
            if (word.isNotEmpty()) c.drawText(word, width / 2f, WORD_Y, text)
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (go == null) return false
            gesture.onTouch(e)
            return super.dispatchTouchEvent(e)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!holds) return gesture.tolerant(e) { super.onTouchEvent(it) }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    Tones.tick(context)
                    fire()
                    postDelayed(again, Tokens2.MS_muteHold)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(again)
                MotionEvent.ACTION_MOVE -> {
                    val dx = width * .2f
                    val dy = height * .2f
                    if (e.x < -dx || e.x > width + dx || e.y < -dy || e.y > height + dy) removeCallbacks(again)
                }
            }
            return true
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(again)
            fade?.cancel()
            glow = 0f
            gesture.reset()
            super.onDetachedFromWindow()
        }
    }

    companion object {
        /** Over the row, as high as Home's cards end. */
        const val X = 16
        const val Y = 396
        const val W = 992
        const val H = 112
        private const val PAD = 14
        private const val GAP = 10
        private const val KEY_H = H - 2 * PAD
        private const val KEY_W = 107
        private const val POWER_W = 76
        private const val ROCKER_W = 200
        private const val STEP_W = 64
        private const val RADIUS = Tokens2.R_inner
        private const val GLYPH_MID = 30
        private const val WORD_Y = 69f
        private const val NUMBER_Y = 41f
        private const val SIDE = 6
        private const val LEAST = 16f
        private const val IDLE_MS = 10_000L
        /** A finger that stays: so often again. */
        private const val AGAIN_MS = 300L
        private const val GLOW_MS = 520L
        private const val GLOW = .34f
        private val ROLE = Type.Role("climateKey", 20, 500, 28, 19)
        private val NUMBER = Type.Role("climateNumber", 32, 600, 40, 32)
    }
}
