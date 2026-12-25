package com.abdllh.aura.car

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import com.abdllh.aura.R
import com.abdllh.aura.home.HomePanel
import com.abdllh.aura.home.Screens
import com.abdllh.aura.phone.Calls
import com.abdllh.aura.phone.MessageBanner
import com.abdllh.aura.system.CarLink
import com.abdllh.aura.system.DriveState
import com.abdllh.aura.system.Front
import com.abdllh.aura.system.Gear
import com.abdllh.aura.ui.AText
import com.abdllh.aura.ui.OverlayWindow
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Surface
import com.abdllh.aura.ui.SurfaceCard
import com.abdllh.aura.ui.Tokens2
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.at
import com.abdllh.aura.ui.box
import com.abdllh.aura.ui.enter
import com.abdllh.aura.ui.exit
import com.abdllh.aura.ui.label
import com.abdllh.aura.ui.look
import com.abdllh.aura.ui.overlayMs
import com.abdllh.aura.util.LocaleHelper
import com.abdllh.aura.util.Prefs
import com.abdllh.aura.voice.Amri
import kotlin.math.abs

/**
 * A door that opens while he looks at something else than Home (there the car itself opens it): his car from above with that door open, in the corner over any app, for a few seconds. Also when he drives
 * off with something open, and once for a tyre that went wrong. A tap opens the car's card on Home; pulled aside or up it goes at once. It takes the place of the firmware's own door window
 * ([CarPopup]). Nothing lies over the reversing camera.
 */
internal object CarBanner {
    private const val TAG = "AuraCarBanner"
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var card: Card? = null
    private var open = 0
    private var moving = false
    /** What was said of each wheel, and when (elapsed realtime): not again within [WHEEL_AGAIN_MS]. */
    private val said = HashMap<Pair<Int, CarNews.Wheel>, Long>()

    fun init(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        moving = DriveState.moving
        CarLink.addListener {
            if (!Prefs.carFuelSeen && (CarNews.fuel(CarLink.fuel) ?: 0) >= CarNews.FUEL_SEEN) Prefs.carFuelSeen = true
            heard()
        }
        DriveState.addListener {
            val off = DriveState.moving && !moving
            moving = DriveState.moving
            if (off && open != 0) show() else card?.sync(true)
        }
        // (not from the listener itself: a window is not taken down in the middle of a screen change)
        Front.addPanelListener { main.post { if (seenOnHome()) hide() } }
        Front.addOwnListener { main.post { if (seenOnHome()) hide() } }
        Gear.addListener { main.post { if (Amri.reversing) hide() } }
    }

    private fun seenOnHome() = Front.ownResumed && Front.panel == Screens.HOME

    private fun heard() {
        val now = CarLink.open ?: 0
        val opened = now and open.inv()
        open = now
        val wheels = CarNews.wheels(CarLink.tyres)
        val worst = CarNews.worst(wheels)
        val flat = worst != null && news(worst, wheels[worst])
        if (opened != 0 || flat) show() else card?.sync(true)
    }

    private fun news(wheel: Int, state: CarNews.Wheel): Boolean {
        val at = SystemClock.elapsedRealtime()
        val last = said[wheel to state]
        if (last != null && at - last < WHEEL_AGAIN_MS) return false
        said[wheel to state] = at
        return true
    }

    private fun show() {
        val c = app ?: return
        if (seenOnHome() || Amri.reversing) return
        if (!Settings.canDrawOverlays(c)) { Log.w(TAG, "no overlay permission"); return }
        card?.let { if (it.lang == Prefs.lang && !it.leaving) { it.sync(true); return } }
        remove()
        // (a call or a message has the corner: under it)
        val v = Card(LocaleHelper.wrap(c), if (Calls.state != Calls.State.IDLE || MessageBanner.showing) LOW_Y else Y)
        v.sync(false)
        if (v.window.add()) { card = v; v.enter() }
    }

    fun hide() {
        val v = card ?: return
        v.leave { if (card === v) remove() }
    }

    private fun remove() {
        val v = card ?: return
        card = null
        v.stop()
        v.window.remove()
    }

    @SuppressLint("ClickableViewAccessibility")
    private class Card(c: Context, y: Int) {
        val lang = Prefs.lang
        val window = OverlayWindow(c, "AuraCar", 1024 - W - ROOM - SIDE, y - ROOM, W + ROOM + SIDE, H + 2 * ROOM)
        var leaving = false
            private set
        private val stage = FrameLayout(c)
        private val glass = SurfaceCard(c, Surface.OVERLAY)
        private val picture = CarPicture(c)
        private val words: AText = c.label(ROLE, { ink() }, gravity = Gravity.CENTER)
        private val timeout = Runnable { hide() }

        init {
            stage.addView(glass, Surface.OVERLAY.at(ROOM, ROOM, W, H))
            picture.pivotX = 0f
            picture.pivotY = 0f
            picture.scaleX = SCALE
            picture.scaleY = SCALE
            stage.addView(picture, at(ROOM + ((W - CarAbove.WIDTH * SCALE) / 2).toInt(), ROOM + PICTURE_Y, CarAbove.WIDTH, CarAbove.HEIGHT))
            stage.addView(words, ROLE.box(ROOM + 14, ROOM + WORDS_Y, W - 28))
            glass.setOnTouchListener(Drag())
            window.root.addView(stage, FrameLayout.LayoutParams(W + ROOM + SIDE, H + 2 * ROOM))
            window.visible(ROOM, ROOM, ROOM + W, ROOM + H)
            stage.look { words.setTextColor(ink()) }
        }

        private fun ink(): Int = if (open != 0 && DriveState.moving) Palette.redInk else Palette.ink

        /** As the car says it now, and on screen for a while from now. */
        fun sync(animate: Boolean) {
            window.syncLook()
            val wheels = CarNews.wheels(CarLink.tyres)
            val worst = CarNews.worst(wheels)
            picture.setOpen(open, animate)
            picture.setWheels(wheels)
            val c = words.context
            val s = CarNews.open(c, open) ?: worst?.let { CarNews.wheel(c, it, wheels[it]) } ?: c.getString(R.string.car_all_shut)
            words.fit(s, ROLE, W - 28, 17f)
            words.setTextColor(ink())
            stay(if (open == 0 && worst == null) SHUT_MS else if (DriveState.moving || open == 0) LONG_MS else SHOW_MS)
        }

        private fun stay(ms: Long) {
            stage.removeCallbacks(timeout)
            if (!leaving) stage.postDelayed(timeout, ms)
        }

        fun enter() = stage.enter(dx = ENTER_DX, dur = overlayMs(Tokens2.MS_banner))

        fun leave(done: () -> Unit) {
            if (leaving) return
            leaving = true
            stage.removeCallbacks(timeout)
            stage.exit(dx = ENTER_DX, dur = overlayMs(Tokens2.MS_bannerOut), end = done)
        }

        fun stop() {
            stage.removeCallbacks(timeout)
            stage.animate().cancel()
        }

        /** A tap: the car's card. A pull in any direction: away. */
        private inner class Drag : View.OnTouchListener {
            private val slop = ViewConfiguration.get(glass.context).scaledTouchSlop
            private var x = 0f
            private var y = 0f

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { x = e.rawX; y = e.rawY }
                    MotionEvent.ACTION_MOVE -> if (abs(e.rawX - x) > 2 * slop || abs(e.rawY - y) > 2 * slop) hide()
                    MotionEvent.ACTION_UP -> if (!leaving) {
                        hide()
                        HomePanel.carWanted = true
                        Screens.home(glass.context, "car banner")
                    }
                }
                return true
            }
        }
    }

    private const val W = 244
    private const val H = 268
    private const val Y = 48
    private const val LOW_Y = 160
    /** The window's room for the shadow; to the right the screen ends. */
    private const val ROOM = 44
    private const val SIDE = 16
    private const val SCALE = .6f
    private const val PICTURE_Y = 0
    private const val WORDS_Y = 218
    private const val ENTER_DX = 28f
    private const val SHOW_MS = 4500L
    private const val LONG_MS = 7000L
    private const val SHUT_MS = 1400L
    private const val WHEEL_AGAIN_MS = 60 * 60_000L
    private val ROLE = Type.Role("carBanner", 22, 600, 32, 20)
}
