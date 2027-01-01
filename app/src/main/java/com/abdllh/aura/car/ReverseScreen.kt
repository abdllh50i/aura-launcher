package com.abdllh.aura.car

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.system.CarAir
import com.abdllh.aura.system.CarLink
import com.abdllh.aura.system.CarSpeed
import com.abdllh.aura.system.Gear
import com.abdllh.aura.system.SystemProps
import com.abdllh.aura.ui.AText
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Surface
import com.abdllh.aura.ui.SurfaceCard
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.at
import com.abdllh.aura.ui.box
import com.abdllh.aura.ui.enter
import com.abdllh.aura.ui.exit
import com.abdllh.aura.ui.label
import com.abdllh.aura.util.LocaleHelper
import com.abdllh.aura.util.Prefs
import java.io.File

/**
 * What lies over the reversing camera: the way back ([ReverseView]) and, if something stands open, a word of that. The picture itself stays the firmware's own: it is there without AMRI, and at once.
 *
 * The firmware shows it in a window of a kind of its own, over everything ([FIRST_WINDOW]); AMRI's lies one above, takes no touch (a long press on the picture still opens the firmware's sliders) and goes
 * the moment the car is out of reverse. Only one of the two draws lines. Theirs are switched off ([CarPopup.linesAway]) while the unit is awake and AMRI knows how the steering wheel stands ([WheelLeft]);
 * who it is is settled as the camera comes up, and stays so until it goes.
 */
internal object ReverseScreen {
    private const val TAG = "AuraReverse"
    /** The first of the numbers the firmware gives windows that lie over everything; its camera's is the third. Nobody can lie over it where there are none. */
    private const val FIRST_WINDOW = "ro.nwd.first.window"
    private const val OVER_CAMERA = 3
    /** The camera needs about this long to its first picture. */
    private const val PICTURE_MS = 450L
    /** Another eye than the usual one ([ReversePath.Eye.of]), set over the unit's own shell: to fit the lines to a camera while looking at them. */
    private const val EYE = "persist.aura.eye"
    /** Emulator: this picture of [Context.getFilesDir] in the camera's place. */
    private const val PLAYED = "reverse.png"
    /** How the steering wheel was left. */
    private const val LEFT = "carWheelLeft"

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var stage: Stage? = null
    private var asleep = false
    private val left by lazy {
        WheelLeft(if (Prefs.raw.contains(LEFT)) Prefs.raw.getFloat(LEFT, 0f) else null) { v -> Prefs.raw.edit().apply { if (v == null) remove(LEFT) else putFloat(LEFT, v) }.apply() }
    }
    /** The last time nothing could be laid over the camera: the lines stay the firmware's until it can. */
    private var refused = false
    /** For the Screen check: what came of the last time. */
    @Volatile var last = "not yet"
        private set

    fun init(ctx: Context) {
        if (app != null) return
        val c = ctx.applicationContext
        app = c
        Gear.addListener { main.post { sync() } }
        CarLink.addListener { heard() }
        CarSpeed.addListener { if (CarLink.steer == null) left.heard(null, CarSpeed.kmh) }
        // (asleep the unit may be let go cold, and a cold start has the camera long before AMRI)
        c.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(r: Context, i: Intent) {
                asleep = i.action == Intent.ACTION_SCREEN_OFF
                left.asleep(asleep, CarLink.steer)
                if (asleep && !backing) CarPopup.linesBack(c) else heard()
            }
        }, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) })
        sync()
    }

    private val backing get() = Gear.current == Gear.Pos.R && Gear.source == Gear.Source.REVERSE

    private val kind: Int? get() = SystemProps.get(FIRST_WINDOW).toIntOrNull()?.takeIf { it > WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW }?.plus(OVER_CAMERA)
        ?: if (BuildConfig.DEBUG) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else null

    /** How the steering wheel stands; null: nobody knows. (It is told at its every movement where AMRI knows the car's box, and hears it.) */
    private val wheel: Float? get() = app?.let { left.now(CarLink.steer, CarLink.hears && CarAir.here(it)) }

    /** The car said something: the lines are AMRI's while that is known. */
    private fun heard() {
        val c = app ?: return
        left.heard(CarLink.steer, CarSpeed.kmh)
        stage?.sync(true)
        if (backing || asleep || kind == null) return
        if (wheel != null && !refused) CarPopup.linesAway(c) else CarPopup.linesBack(c)
    }

    private fun sync() {
        val c = app ?: return
        if (!backing) { hide(); heard(); return }
        if (stage != null) return
        refused = !show(c)
        Log.i(TAG, last)
    }

    private fun show(c: Context): Boolean {
        val k = kind ?: run { last = "no window over the camera"; return false }
        if (!Settings.canDrawOverlays(c)) { last = "may not draw over others"; return false }
        val s = Stage(LocaleHelper.wrap(c), CarPopup.linesOff(c))
        try {
            windows(c).addView(s.root, params(k))
        } catch (t: Throwable) {
            last = "refused: $t".take(120)
            return false
        }
        stage = s
        last = when {
            !s.ours -> "shown, with the firmware's lines"
            CarLink.steer != null -> "shown"
            else -> "shown, not turned yet: $wheel"
        }
        s.sync(false)
        s.root.postDelayed(s.enter, PICTURE_MS)
        return true
    }

    private fun hide() {
        val s = stage ?: return
        stage = null
        s.root.removeCallbacks(s.enter)
        try { windows(s.root.context.applicationContext).removeViewImmediate(s.root) } catch (t: Throwable) { Log.w(TAG, "remove: $t") }
    }

    private fun windows(c: Context) = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private fun params(kind: Int) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, kind,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.LEFT or Gravity.TOP; title = "AuraReverse"; windowAnimations = 0 }

    /** [ours]: the lines are AMRI's this time. */
    private class Stage(c: Context, val ours: Boolean) {
        val root = FrameLayout(c).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        private val lines = ReverseView(c, ReversePath.Eye.of(SystemProps.get(EYE)) ?: ReversePath.Eye()).apply { visibility = View.INVISIBLE }
        private val card = FrameLayout(c).apply { visibility = View.INVISIBLE }
        private val words: AText = c.label(ROLE, { Palette.redInk }, gravity = Gravity.CENTER)
        private var entered = false
        private var said: String? = null

        init {
            if (BuildConfig.DEBUG) File(c.filesDir, PLAYED).takeIf { it.exists() }?.let { f ->
                root.addView(View(c).apply { background = BitmapDrawable(c.resources, BitmapFactory.decodeFile(f.path)) }, FrameLayout.LayoutParams(1024, 600))
            }
            root.addView(lines, FrameLayout.LayoutParams(1024, 600))
            card.addView(SurfaceCard(c, Surface.PILL).apply { solid = true }, Surface.PILL.at(ROOM, ROOM, W, H))
            card.addView(words, ROLE.box(ROOM + PAD, ROOM + (H - ROLE.line) / 2, W - 2 * PAD))
            root.addView(card, at((1024 - W) / 2 - ROOM, Y - ROOM, W + 2 * ROOM, H + 2 * ROOM))
        }

        val enter = Runnable {
            entered = true
            sync(false)
        }

        /** As the car says it now. */
        fun sync(glide: Boolean) {
            val seen = lines.visibility == View.VISIBLE
            val steer = wheel
            if (steer != null) lines.turn(steer, glide && seen)
            val show = entered && ours && steer != null
            if (show != seen) {
                lines.visibility = if (show) View.VISIBLE else View.INVISIBLE
                if (show) lines.enter()
            }
            if (!entered) return
            val c = root.context
            val open = CarNews.open(c, CarLink.open ?: 0)
            if (open == said) return
            val first = said == null
            said = open
            if (open == null) { card.exit(dy = -ENTER_DY) { card.visibility = View.INVISIBLE }; return }
            words.fit(open, ROLE, W - 2 * PAD, 17f)
            card.visibility = View.VISIBLE
            if (first) card.enter(dy = -ENTER_DY)
        }
    }

    private const val W = 360
    private const val H = 64
    private const val PAD = 20
    private const val Y = 24
    private const val ROOM = 32
    private const val ENTER_DY = 20f
    private val ROLE = Type.Role("reverseOpen", 22, 600, 32, 20)
}
