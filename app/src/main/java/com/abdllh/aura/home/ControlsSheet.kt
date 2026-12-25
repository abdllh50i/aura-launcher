package com.abdllh.aura.home

import android.content.Context
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import com.abdllh.aura.R
import com.abdllh.aura.music.BtMusic
import com.abdllh.aura.settings.sliderControl
import com.abdllh.aura.system.Controls
import com.abdllh.aura.ui.AuraSlider
import com.abdllh.aura.ui.Fonts
import com.abdllh.aura.ui.Look
import com.abdllh.aura.ui.Motion
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.PressGesture
import com.abdllh.aura.ui.Recolours
import com.abdllh.aura.ui.Segmented
import com.abdllh.aura.ui.Sheet
import com.abdllh.aura.ui.Theme
import com.abdllh.aura.ui.ThemeSwap
import com.abdllh.aura.ui.Tint
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.at
import com.abdllh.aura.ui.glyph
import com.abdllh.aura.ui.label
import com.abdllh.aura.ui.lp
import com.abdllh.aura.util.Prefs

/**
 * Controls, the side sheet from the strip's left end (SPEC.md section 5, `controls`): brightness, the theme, and four tiles: Wi-Fi, Bluetooth, the hotspot, screen off. Volume and mute are in the row now, the camera and the car's settings in Apps, the update note in Settings. A tile that opens another app leaves the sheet
 * open under it: it goes when the window stops ([HomeActivity]), so its closing does not compete with the app's opening. A panel closes it at once ([PanelStack.show]).
 */
class ControlsSheet(ctx: Context, private val host: HomeHost) : Sheet(ctx, false, side = true) {
    private val brightness = AuraSlider(ctx).apply { max = 100 }
    private val theme = Segmented(ctx, listOf(ctx.getString(R.string.theme_auto), ctx.getString(R.string.controls_day), ctx.getString(R.string.controls_night)), equal = true) { i -> themeChosen(i) }
    private val wifi = Tile(ctx, R.drawable.ic_wifi, R.string.ctl_wifi) { Actions.wifi(context) }
    private val bluetooth = Tile(ctx, R.drawable.ic_bluetooth, R.string.ctl_bluetooth) { Actions.bluetooth(context) }
    private val hotspot = Tile(ctx, R.drawable.ic_hotspot, R.string.controls_hotspot) { Actions.hotspot(context) }
    private val screenOff = Tile(ctx, R.drawable.ic_power, R.string.ctl_screen_off) { screenOffTapped() }

    // Brightness is a system setting (a provider write per value): a drag writes at most every BRIGHT_GAP_MS and its
    // last value when the finger lifts, instead of on every 1 % step.
    private var brightSent = -1
    private var brightSentAt = 0L
    private var askedWrite = false
    private val brightLater = Runnable { writeBrightness(brightness.progress) }
    private val themeLater = Runnable { applyTheme() }

    init {
        sideHead(ctx.getString(R.string.ctl_title))
        val body = FrameLayout(ctx)
        val dim = ImageView(ctx).apply { setImageResource(R.drawable.ic_sun_dim) }.glyph { Palette.ink }.apply { layoutParams = lp(24, 24) }
        val full = ImageView(ctx).apply { setImageResource(R.drawable.ic_sun) }.glyph { Palette.ink }.apply { layoutParams = lp(28, 28) }
        body.addView(ctx.sliderControl(brightness, dim, full, gap = 18), at(22, 12, 396, AuraSlider.HEIGHT))
        body.addView(theme, at(14, 92, 412, 60))
        for ((i, t) in listOf(wifi, bluetooth, hotspot, screenOff).withIndex()) {
            // (two by two, the first at the reading edge)
            val far = (i % 2 == 0) == Fonts.arabicUi
            body.addView(t, at(if (far) 14 + Tile.W + Tile.GAP else 14, 172 + i / 2 * (Tile.H + Tile.GAP), Tile.W, Tile.H))
        }
        panel.addView(body, lp(SIDE_W, BODY_H))

        brightness.onChange = { v, user ->
            if (user) {
                removeCallbacks(brightLater)
                val wait = BRIGHT_GAP_MS - (SystemClock.uptimeMillis() - brightSentAt)
                if (wait <= 0) writeBrightness(v) else postDelayed(brightLater, wait)
            }
        }
        brightness.onStop = { v ->
            removeCallbacks(brightLater)
            writeBrightness(v)
        }
    }

    private fun writeBrightness(v: Int) {
        if (v == brightSent) return
        brightSentAt = SystemClock.uptimeMillis()
        if (Controls.setBrightnessPercent(context, v)) { brightSent = v; return }
        if (askedWrite) return // (once per open, not at every step of the drag)
        askedWrite = true
        host.toast(context.getString(R.string.err_write_settings), outlives = true)
        Controls.requestWriteSettings(context)
    }

    /** The same order as the segments: automatic, day, night. */
    private fun themeChosen(i: Int) {
        Prefs.theme = MODES[i]
        // (the thumb is seen landing first; a newer choice replaces this)
        removeCallbacks(themeLater)
        postDelayed(themeLater, Motion.MEDIUM)
    }

    /** The one path when what is on top takes it in place; until every panel does, what is on top restyles itself as it always did. */
    private fun applyTheme() {
        val shell = HomeActivity.current ?: return
        val top = shell.panels.top
        when {
            top.recolours -> ThemeSwap.run(shell)
            top === host -> host.restyle()
            // (an old panel's own restyle does not reach this sheet over it)
            else -> { top.onLook(); Look.apply(this) }
        }
    }

    /** The backlight off, as the stock launcher's icon does it, until a touch wakes it. A firmware with no way to do that: the Night Panel. */
    private fun screenOffTapped() {
        close()
        if (!Actions.hasScreenOff(context)) HomeActivity.current?.root?.night?.show()
        else Actions.screenOff(context)
    }

    /** Volume is the row's now: this stays for whoever still tells it. */
    fun syncVolume() = Unit

    fun refresh() {
        val b = Controls.brightnessPercent(context)
        brightness.setProgress(b, false)
        brightSent = b
        askedWrite = false
        theme.select(MODES.indexOf(Prefs.theme).coerceAtLeast(0), false)
        wifi.on = Actions.wifiConnected(context)
        bluetooth.on = BtMusic.available && BtMusic.connected
        hotspot.on = Actions.hotspotOn(context)
    }

    override fun onOpen() = refresh()

    /** 201 x 100: the glyph on a 52 plate, `accent` when on, and its word beside it. */
    private class Tile(ctx: Context, icon: Int, word: Int, private val tap: () -> Unit) : FrameLayout(ctx), Recolours {
        private val plate = Tint(ctx, R.drawable.plate_18) { Palette.fill }
        private val iconPlate = Tint(ctx, R.drawable.plate_16) { if (on) Palette.accent else Palette.fill2 }
        private val glyphView = ImageView(ctx).apply { setImageResource(icon) }
        private val gesture = PressGesture(this, PressGesture.CONTROL)

        var on = false
            set(v) {
                if (v == field) return
                field = v
                onLook()
            }

        init {
            isClickable = true
            contentDescription = ctx.getString(word)
            addView(View(ctx).apply { background = plate.drawable }, at(0, 0, W, H))
            val ar = Fonts.arabicUi
            addView(View(ctx).apply { background = iconPlate.drawable }, at(if (ar) W - 14 - PLATE else 14, (H - PLATE) / 2, PLATE, PLATE))
            addView(glyphView, at(if (ar) W - 14 - PLATE + 12 else 26, (H - 28) / 2, 28, 28))
            addView(ctx.label(Type.controlLabel, { Palette.ink }, gravity = (if (ar) Gravity.RIGHT else Gravity.LEFT) or Gravity.CENTER_VERTICAL).apply { setText(word) },
                at(if (ar) 6 else 14 + PLATE + 12, 0, W - 14 - PLATE - 12 - 6, H))
            setOnClickListener { tap() }
            onLook()
        }

        override fun onLook() {
            plate.recolour()
            iconPlate.recolour()
            glyphView.setColorFilter(if (on) Palette.onAccent else Palette.ink)
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            gesture.onTouch(e)
            return super.dispatchTouchEvent(e)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean = gesture.tolerant(e) { super.onTouchEvent(it) }

        companion object {
            const val W = 201
            const val H = 100
            const val GAP = 10
            const val PLATE = 52
        }
    }

    private companion object {
        val MODES = listOf(Theme.AUTO, Theme.LIGHT, Theme.DARK)
        const val SIDE_W = 440
        /** Under the head's 64: the sheet's full height. */
        const val BODY_H = 396
        const val BRIGHT_GAP_MS = 50L
    }
}
