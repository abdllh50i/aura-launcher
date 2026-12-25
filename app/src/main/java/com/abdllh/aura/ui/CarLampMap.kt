package com.abdllh.aura.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the lit lamps add to the car's pictures (tools/car3d/lampmap.py). The turntable's frames and the crisp copy are the car with its lamps off; its lamps follow the real car's
 * ([com.abdllh.aura.system.CarLamps]), so what they add is a layer of its own, in at most [MOST] small boxes a frame: [frames] for the turning ones, [rest] for the crisp copy, six numbers a box: x, y, w, h
 * in px of its picture, from that picture's corner, and u, v in the sheet (`assets/car/car-lampmap-*.webp`).
 */
internal class CarLampMap(j: JSONObject) {
    val sheetW = j.getJSONArray("size").getInt(0)
    val sheetH = j.getJSONArray("size").getInt(1)
    val restW = j.getJSONArray("rest").getInt(0)
    val restH = j.getJSONArray("rest").getInt(1)
    val frames: Array<IntArray> = j.getJSONArray("frames").let { a -> Array(a.length()) { ints(a.getJSONArray(it)) } }
    val rest: IntArray = ints(j.getJSONArray("restBoxes"))

    private fun ints(a: JSONArray) = IntArray(a.length().coerceAtMost(MOST * STEP)) { a.getInt(it) }

    companion object {
        const val MOST = 5
        const val STEP = 6
        private var one: CarLampMap? = null
        private var tried = false

        /** Null: it is not there, and the car's lamps stay off. */
        @Synchronized
        fun of(ctx: Context): CarLampMap? {
            if (!tried) {
                tried = true
                one = try {
                    CarLampMap(JSONObject(ctx.assets.open("car/car-lampmap.json").use { it.readBytes().toString(Charsets.UTF_8) }))
                } catch (t: Throwable) {
                    Log.w("AuraCar", "no lamps: $t")
                    null
                }
            }
            return one
        }

        /** A sheet of [w] x [h] as RGB888. Off the GL thread, but for the small one. */
        fun read(ctx: Context, dark: Boolean, rest: Boolean, w: Int, h: Int): ByteArray {
            val name = "car/car-lampmap-${if (rest) "rest-" else ""}${if (dark) "night" else "day"}.webp"
            val bmp = ctx.assets.open(name).use { BitmapFactory.decodeStream(it) } ?: throw IllegalStateException(name)
            if (bmp.width != w || bmp.height != h) throw IllegalStateException("$name: ${bmp.width} x ${bmp.height}")
            val out = ByteArray(w * h * 3)
            val rows = 64
            val px = IntArray(w * rows)
            var o = 0
            var y = 0
            while (y < h) {
                val n = minOf(rows, h - y)
                bmp.getPixels(px, 0, w, 0, y, w, n)
                for (i in 0 until w * n) { val p = px[i]; out[o] = (p shr 16).toByte(); out[o + 1] = (p shr 8).toByte(); out[o + 2] = p.toByte(); o += 3 }
                y += n
            }
            bmp.recycle()
            return out
        }
    }
}

/**
 * Where on the screen the lamps' light can be, for a drawing of the car: the boxes themselves and what the floor mirrors of them. Only there the stage is drawn a second time, by the program that knows the
 * lamps, so a car with its lamps on costs a tenth of its rect more. Rects are x0, y0, x1, y1 in [at], [count] of them.
 */
internal class LampRects(private val room: Int = 24) {
    val at = FloatArray(room * 4)
    var count = 0
        private set

    fun clear() { count = 0 }

    /** A rect, cut to the stage's own ([x0].. of the view); one that is nearly inside another becomes one with it. */
    fun add(ax0: Float, ay0: Float, ax1: Float, ay1: Float) {
        var x0 = maxOf(ax0, CarGlView.RECT_X)
        var y0 = maxOf(ay0, CarGlView.RECT_Y)
        var x1 = minOf(ax1, CarGlView.RECT_X + CarGlView.RECT_W)
        var y1 = minOf(ay1, CarGlView.RECT_Y + CarGlView.RECT_H)
        if (x1 <= x0 || y1 <= y0) return
        var i = 0
        while (i < count) {
            val k = i * 4
            val ux0 = minOf(x0, at[k]); val uy0 = minOf(y0, at[k + 1]); val ux1 = maxOf(x1, at[k + 2]); val uy1 = maxOf(y1, at[k + 3])
            // (one for two where that is no more to draw)
            if ((ux1 - ux0) * (uy1 - uy0) <= (x1 - x0) * (y1 - y0) + (at[k + 2] - at[k]) * (at[k + 3] - at[k + 1])) {
                x0 = ux0; y0 = uy0; x1 = ux1; y1 = uy1
                count--
                for (n in 0..3) at[k + n] = at[count * 4 + n]
                i = 0
            } else i++
        }
        if (count == room) return
        at[count * 4] = x0; at[count * 4 + 1] = y0; at[count * 4 + 2] = x1; at[count * 4 + 3] = y1
        count++
    }

    /**
     * A lamp's box [x], [y], [w], [h] in a frame's px, on the screen at [scale] and ([dx], [dy]).
     */
    fun box(x: Float, y: Float, w: Float, h: Float, scale: Float, dx: Float, dy: Float) =
        add(x * scale + dx - 1f, y * scale + dy - 1f, (x + w) * scale + dx + 1f, (y + h) * scale + dy + 1f)

    /**
     * The same box as the floor shows it: mirrored about the line the car stands on ([hx], [hy], four points), and as wide as the shader's reach has become at that depth ([r0] + [r1] a px).
     */
    fun mirrored(x: Float, y: Float, w: Float, h: Float, hx: FloatArray, hy: FloatArray, r0: Float, r1: Float, scale: Float, dx: Float, dy: Float) {
        val a = ground(hx, hy, x - REACH)
        val b = ground(hx, hy, x + w + REACH)
        var low = minOf(a, b)
        var high = maxOf(a, b)
        for (i in 0..3) if (hx[i] > x - REACH && hx[i] < x + w + REACH) { low = minOf(low, hy[i]); high = maxOf(high, hy[i]) }
        val r = .75f * (r0 + r1 * (high - y).coerceAtLeast(0f))
        val y0 = maxOf(2 * low - (y + h) - r, low)
        val y1 = 2 * high - y + r
        if (y0 - high > DEEP) return
        box(x - r, y0, w + 2 * r, y1 - y0, scale, dx, dy)
    }

    companion object {
        private const val REACH = 20f
        /** So far under the line nothing is seen in the floor any more (the shader stops there as well). */
        private const val DEEP = 170f

        fun ground(hx: FloatArray, hy: FloatArray, x: Float): Float = when {
            x < hx[1] -> hy[0] + (hy[1] - hy[0]) * ((x - hx[0]) / (hx[1] - hx[0])).coerceIn(0f, 1f)
            x < hx[2] -> hy[1] + (hy[2] - hy[1]) * (x - hx[1]) / (hx[2] - hx[1])
            else -> hy[2] + (hy[3] - hy[2]) * ((x - hx[2]) / (hx[3] - hx[2])).coerceIn(0f, 1f)
        }
    }
}
