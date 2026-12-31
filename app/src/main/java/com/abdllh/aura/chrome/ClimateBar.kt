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

/**
 * The car's air conditioning, a low bar of glass right over the bottom row, from the driver's side on: power, warmer and colder, more and less fan, then the four buttons used in between. The buttons
 * of the car's own panel and no more ([CarAir]): the car does not say what it stands at, so there is no number here and nothing is shown as on. A press answers with its tick and a light in the button.
 * The same pixels in both languages. It goes at a touch outside, at a second tap on its tile, with the screen, or [IDLE_MS] after the last touch.
 */
internal class ClimateBar(ctx: Context) : Sheet(ctx, low = Rect(X, Y, X + W, Y + H)) {
    private val idle = Runnable { close() }

    init {
        val row = FrameLayout(ctx)
        var x = PAD
        fun put(v: View, w: Int) {
            row.addView(v, at(x, PAD, w, KEY_H))
            x += w + GAP
        }
        put(Key(ctx, R.drawable.ic_power, 0, R.string.climate_power, POWER_W, 32) { go(CarAir.Key.POWER) }, POWER_W)
        put(rocker(R.drawable.ic_therm, R.string.climate_temp, CarAir.Key.COLDER, R.string.climate_colder, { Palette.accentInk }, CarAir.Key.WARMER, R.string.climate_warmer, { warm() }), ROCKER_W)
        put(rocker(R.drawable.ic_fan, R.string.climate_fan, CarAir.Key.FAN_DOWN, R.string.climate_fan_down, { Palette.ink }, CarAir.Key.FAN_UP, R.string.climate_fan_up, { Palette.ink }), ROCKER_W)
        for ((icon, word, key) in listOf(
            Triple(R.drawable.ic_snow, R.string.climate_cool, CarAir.Key.COOL),
            Triple(R.drawable.ic_inside_air, R.string.climate_inside, CarAir.Key.INSIDE),
            Triple(R.drawable.ic_defrost, R.string.climate_front, CarAir.Key.FRONT),
            Triple(R.drawable.ic_airway, R.string.climate_way, CarAir.Key.WAY)
        )) put(Key(ctx, icon, word, word, KEY_W, 30) { go(key) }, KEY_W)
        panel.addView(row, lp(W, H))
    }

    private fun go(key: CarAir.Key) = CarAir.press(context, key)

    /** Minus and plus on one plate, what they are of between them. */
    private fun rocker(icon: Int, word: Int, less: CarAir.Key, lessWord: Int, lessInk: () -> Int, more: CarAir.Key, moreWord: Int, moreInk: () -> Int): View = FrameLayout(context).apply {
        addView(context.plateView(RADIUS, lit = true) { Palette.fill }, at(0, 0, ROCKER_W, KEY_H))
        addView(Key(context, icon, word, 0, ROCKER_W - 2 * STEP_W, 26, bare = true), at(STEP_W, 0, ROCKER_W - 2 * STEP_W, KEY_H))
        addView(Key(context, R.drawable.ic_minus, 0, lessWord, STEP_W, 32, lessInk, bare = true, holds = true) { go(less) }, at(0, 0, STEP_W, KEY_H))
        addView(Key(context, R.drawable.ic_plus, 0, moreWord, STEP_W, 32, moreInk, bare = true, holds = true) { go(more) }, at(ROCKER_W - STEP_W, 0, STEP_W, KEY_H))
    }

    /** Amber as a glyph on glass: by day the token is too light for it. */
    private fun warm(): Int = if (Palette.dark) Palette.warn else 0xFFB26A00.toInt()

    override fun onOpen() = stay()

    override fun onClose() { removeCallbacks(idle) }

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
        removeCallbacks(idle)
        super.onDetachedFromWindow()
    }

    // (nothing of it scrolls or is dragged: a press shows at once)
    override fun shouldDelayChildPressedState() = false

    /**
     * One button, or with no [go] only the picture and the word of a rocker: its glyph over its word, in one view that is drawn in one go. [bare]: it has no plate of its own. [holds]: it answers when the
     * finger comes down and goes on while it stays, as the volume does; the others when it is let go, so a slip can still be taken back.
     */
    private class Key(
        ctx: Context, icon: Int, word: Int, says: Int, private val w: Int, private val glyphPx: Int, private val ink: () -> Int = { Palette.ink },
        private val bare: Boolean = false, private val holds: Boolean = false, private val go: (() -> Unit)? = null
    ) : View(ctx), Recolours {
        private val glyph: Drawable = ctx.getDrawable(icon)!!.mutate()
        private val plate = if (bare) null else Tint(ctx, Plates.res(RADIUS)) { Palette.fill }
        private val edge = if (bare) null else EdgeLight(ctx, RADIUS)
        private val light = if (go == null) null else Tint(ctx, Plates.res(RADIUS)) { Palette.accent }
        private val words = if (word == 0) "" else ctx.getString(word)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            Fonts.tune(this)
            typeface = Fonts.of(ROLE)
            textSize = ROLE.sp
            val wide = measureText(words)
            if (wide > w - 2 * SIDE) textSize = (ROLE.sp * (w - 2 * SIDE) / wide).coerceAtLeast(LEAST)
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
            glyph.setTint(ink())
            text.color = Palette.ink2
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
            val top = if (words.isEmpty()) (height - glyphPx) / 2 else GLYPH_MID - glyphPx / 2
            glyph.setBounds((width - glyphPx) / 2, top, (width - glyphPx) / 2 + glyphPx, top + glyphPx)
            glyph.draw(c)
            if (words.isNotEmpty()) c.drawText(words, width / 2f, WORD_Y, text)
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
        private const val SIDE = 6
        private const val LEAST = 16f
        private const val IDLE_MS = 10_000L
        /** A finger that stays: so often again. */
        private const val AGAIN_MS = 300L
        private const val GLOW_MS = 520L
        private const val GLOW = .34f
        private val ROLE = Type.Role("climateKey", 20, 500, 28, 19)
    }
}
