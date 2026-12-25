package com.abdllh.aura.diag

import android.content.Context
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import com.abdllh.aura.R
import com.abdllh.aura.ui.ABtn
import com.abdllh.aura.ui.AText
import com.abdllh.aura.ui.Fonts
import com.abdllh.aura.ui.OverlayWindow
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Surface
import com.abdllh.aura.ui.SurfaceCard
import com.abdllh.aura.ui.Tokens2
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.at
import com.abdllh.aura.ui.enter
import com.abdllh.aura.ui.exit
import com.abdllh.aura.ui.label
import com.abdllh.aura.ui.overlayMs
import com.abdllh.aura.util.LocaleHelper
import com.abdllh.aura.voice.Amri

/** What the PC says to whoever sits in the car ([LiveLink]): "open the driver's door now". A card over everything with one button, there until that is tapped or nobody waits for it any more. */
internal object LiveCard {
    private var card: Card? = null

    fun show(ctx: Context, words: String, done: () -> Unit) {
        hide()
        if (!Settings.canDrawOverlays(ctx) || Amri.reversing) { Log.w("AuraLive", "no place for its words"); return }
        val v = Card(LocaleHelper.wrap(ctx), words) { hide(); done() }
        if (v.window.add()) { card = v; v.enter() }
    }

    fun hide() {
        val v = card ?: return
        card = null
        v.leave()
    }

    private class Card(c: Context, words: String, onDone: () -> Unit) {
        val window = OverlayWindow(c, "AuraLive", X - ROOM, Y - ROOM, W + 2 * ROOM, H + 2 * ROOM)
        private val stage = FrameLayout(c)

        init {
            stage.addView(SurfaceCard(c, Surface.OVERLAY), Surface.OVERLAY.at(ROOM, ROOM, W, H))
            val text: AText = c.label(ROLE, { Palette.ink }, lines = 3, gravity = (if (Fonts.arabicUi) Gravity.RIGHT else Gravity.LEFT) or Gravity.CENTER_VERTICAL)
            text.text = words
            stage.addView(text, at(ROOM + 160, ROOM + 8, W - 160 - 26, H - 16))
            val button = ABtn(c).apply {
                layoutDirection = if (Fonts.arabicUi) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                kind = ABtn.Kind.PRIMARY
                size = ABtn.Size.M
                setText(R.string.live_done)
                setOnClickListener { onDone() }
            }
            stage.addView(button, at(ROOM + 24, ROOM + (H - 60) / 2, 116, 60))
            window.root.addView(stage, FrameLayout.LayoutParams(W + 2 * ROOM, H + 2 * ROOM))
            window.visible(ROOM, ROOM, ROOM + W, ROOM + H)
        }

        fun enter() = stage.enter(dy = -16f, dur = overlayMs(Tokens2.MS_banner))

        fun leave() = stage.exit(dy = -16f, dur = overlayMs(Tokens2.MS_bannerOut), end = { stage.animate().cancel(); window.remove() })
    }

    private const val W = 616
    private const val H = 128
    private const val X = 392
    private const val Y = 56
    private const val ROOM = 16
    private val ROLE = Type.Role("liveWords", 24, 500, 34, 22)
}
