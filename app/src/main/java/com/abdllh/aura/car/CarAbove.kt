package com.abdllh.aura.car

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import android.view.View
import com.abdllh.aura.system.CarLamps
import com.abdllh.aura.ui.Motion
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Recolours
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * The owner's car from above, with what stands open on it (`assets/car/car-above-*`, tools/car3d/above): the shut car, and for each part that opens what of it goes and what comes in its place. A
 * picture for what is open now is put together off the main thread and faded into the last one. As large as [WIDTH] x [HEIGHT] times the view's own scale.
 */
internal class CarAbove(ctx: Context) : View(ctx), Recolours {
    private var bits = 0
    private var lit = CarLamps.lit
    private var dark = Palette.dark
    private var now: Bitmap? = null
    private var was: Bitmap? = null
    private var k = 1f
    private var fade: ValueAnimator? = null
    private var asked = 0
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val to = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val dst = RectF()

    init { want(false) }

    /** What stands open; and its lamps are as the car's are now. */
    fun setOpen(b: Int, animate: Boolean) {
        val l = CarLamps.lit
        if (b == bits && l == lit) return
        bits = b
        lit = l
        want(animate)
    }

    override fun onLook() {
        if (dark == Palette.dark) return
        dark = Palette.dark
        want(false) // (the last one stays until this one is there: the theme's own fade lies over both)
    }

    private fun want(animate: Boolean) {
        val turn = ++asked
        val app = context.applicationContext
        val b = bits
        val night = dark
        val lamps = lit
        worker.execute {
            val picture = make(app, night, lamps, b)
            post {
                if (turn != asked || picture == null) return@post
                fade?.cancel()
                was = now
                now = picture
                if (animate && was != null && isShown) fadeIn() else { was = null; k = 1f; invalidate() }
            }
        }
    }

    private fun fadeIn() {
        k = 0f
        fade = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FADE_MS
            interpolator = Motion.MOVE
            addUpdateListener { k = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    if (fade !== a) return
                    fade = null
                    was = null
                    k = 1f
                    invalidate()
                }
            })
            start()
        }
    }

    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        val n = now ?: return
        dst.set(0f, 0f, width.toFloat(), height.toFloat())
        val w = was
        if (w == null || k >= 1f) {
            c.drawBitmap(n, null, dst, null.takeIf { width == n.width } ?: paint.apply { alpha = 255 })
            return
        }
        // (the sum of the two, so that what both have, the body, stays as solid as it is)
        val layer = c.saveLayer(dst, null)
        paint.alpha = ((1f - k) * 255 + .5f).toInt()
        c.drawBitmap(w, null, dst, paint)
        to.alpha = 255 - paint.alpha
        c.drawBitmap(n, null, dst, to)
        c.restoreToCount(layer)
    }

    companion object {
        const val WIDTH = 364
        const val HEIGHT = 372
        /** Where the axles are in the picture: the car's nose is up. */
        const val FRONT_AXLE = 95
        const val REAR_AXLE = 277
        private const val FADE_MS = 240L
        private const val TAG = "AuraCarAbove"

        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "car-above").apply { priority = Thread.NORM_PRIORITY - 1 } }

        /** The order of [com.abdllh.aura.system.CarLink]'s bits. */
        private val NAMES = arrayOf("fl", "fr", "bl", "br", "lid", "bonnet")
        private var sheet: Bitmap? = null
        private var sheetName = ""
        private var places: JSONObject? = null

        /** Only [worker]. Null: the picture is not there, and the card does without. */
        private fun make(c: Context, dark: Boolean, lit: Boolean, bits: Int): Bitmap? = try {
            val at = places ?: JSONObject(c.assets.open("car/car-above.json").use { it.readBytes().toString(Charsets.UTF_8) }).getJSONObject("at").also { places = it }
            val name = "car/car-above-${if (dark) "night" else "day"}${if (lit) "" else "-off"}.webp"
            val s = sheet?.takeIf { sheetName == name } ?: c.assets.open(name).use { BitmapFactory.decodeStream(it) }.also { sheet = it; sheetName = name }
            val out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val cut = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
            fun lay(name: String, p: Paint?) {
                val r = at.getJSONArray(name)
                val x = r.getInt(0); val y = r.getInt(1); val w = r.getInt(2); val h = r.getInt(3); val dx = r.getInt(4); val dy = r.getInt(5)
                canvas.drawBitmap(s, Rect(x, y, x + w, y + h), Rect(dx, dy, dx + w, dy + h), p)
            }
            lay("shut", null)
            for (i in NAMES.indices) if (bits shr i and 1 == 1) { lay(NAMES[i] + "-cut", cut); lay(NAMES[i] + "-add", null) }
            out
        } catch (t: Throwable) {
            Log.w(TAG, "picture: $t")
            null
        }
    }
}
