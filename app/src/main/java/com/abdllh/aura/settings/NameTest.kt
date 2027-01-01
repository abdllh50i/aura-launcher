package com.abdllh.aura.settings

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.abdllh.aura.R
import com.abdllh.aura.ui.Motion
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Space
import com.abdllh.aura.ui.Tones
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.WRAP
import com.abdllh.aura.ui.label
import com.abdllh.aura.ui.look
import com.abdllh.aura.ui.lp
import com.abdllh.aura.voice.Amri

/**
 * At the end of the voice page's row: does it hear its name from where he sits? A tap, and for half a minute each time he says it one of five dots lights instead of the assistant waking. What is missing of the
 * five says which of the two names, and which sensitivity, suits him.
 */
internal class NameTest(ctx: Context) : LinearLayout(ctx) {
    private val word = ctx.label(Type.rowValue, { Palette.ink2 }).apply { setText(R.string.voice_test_start) }
    private val dots = List(FIVE) { View(ctx).apply { visibility = GONE } }
    private val main = Handler(Looper.getMainLooper())
    private var heard = 0
    private var running = false
    private val over = Runnable { end() }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(word, lp(WRAP, Type.rowValue.viewH))
        for ((i, d) in dots.withIndex()) {
            d.look { paint(i) }
            addView(d, lp(DOT, DOT).apply { marginStart = if (i == 0) Space.M else Space.S })
        }
    }

    fun begin() {
        if (!Amri.tryName { onName() }) { word.setText(R.string.voice_test_off); return }
        running = true
        heard = 0
        word.text = context.getString(R.string.voice_test_now, context.getString(Amri.call.label))
        for (i in dots.indices) { dots[i].visibility = VISIBLE; paint(i) }
        main.removeCallbacks(over)
        main.postDelayed(over, FOR_MS)
    }

    private fun onName() {
        if (!running || heard >= FIVE) return
        Tones.tick(context)
        val d = dots[heard++]
        paint(heard - 1)
        d.scaleX = 1.7f
        d.scaleY = 1.7f
        d.animate().scaleX(1f).scaleY(1f).setDuration(260L).setInterpolator(Motion.MOVE).start()
        if (heard == FIVE) end()
    }

    /** The name wakes the assistant again; how many of the five it heard stays to be read. */
    fun end() {
        main.removeCallbacks(over)
        if (!running) return
        running = false
        Amri.tryName(null)
        word.text = if (heard == FIVE) context.getString(R.string.voice_test_good) else context.getString(R.string.voice_test_some, heard, FIVE)
    }

    /** As if nobody had tried: it has another name now. */
    fun fresh() {
        end()
        heard = 0
        word.setText(R.string.voice_test_start)
        for (d in dots) d.visibility = GONE
    }

    override fun onDetachedFromWindow() {
        end()
        super.onDetachedFromWindow()
    }

    private fun paint(i: Int) { dots[i].background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(if (i < heard) Palette.green else Palette.fill) } }

    private companion object {
        const val FIVE = 5
        const val DOT = 14
        const val FOR_MS = 30_000L
    }
}
