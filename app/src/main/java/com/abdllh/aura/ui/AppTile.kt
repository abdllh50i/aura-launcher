package com.abdllh.aura.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import com.abdllh.aura.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Another app's icon as one of AMRI's tiles (the Apps grid): its picture fills the shape the glyph tiles have and takes their light, in place of a small round one on a plate. Android's own icons come in two
 * layers made for that, a launcher cuts them to its shape. Of an older one that is a disc or a plate in one colour, that colour goes on to the tile's edge; one with an outline of its own stands on a plate.
 */
class AppTile private constructor(private val picture: Bitmap, private val light: Boolean) {
    /** The same picture in both themes: a white one is a little quieter by night, and by day has a hairline against the wall. */
    fun draw(ctx: Context, c: Canvas, to: Rect, p: Paint) {
        p.colorFilter = if (light && Palette.dark) QUIET else null
        c.drawBitmap(picture, null, to, p)
        p.colorFilter = null
        val over = if (!light) R.drawable.apptile_rim else if (Palette.dark) return else R.drawable.apptile_line
        Surfaces.res(ctx, over)?.let { c.drawBitmap(it, null, to, p) }
    }

    companion object {
        private val QUIET = LightingColorFilter(0xFFE0E3E8.toInt(), 0)

        /** [size] as the tiles are drawn. Off the main thread. */
        fun of(ctx: Context, d: Drawable, size: Int): AppTile {
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            if (d is AdaptiveIconDrawable) {
                // (each layer is 108 for the 72 that show)
                val o = size / 4
                c.drawColor(Color.WHITE)
                for (l in arrayOf(d.background, d.foreground)) l?.run { setBounds(-o, -o, size + o, size + o); draw(c) }
            } else {
                whole(d, size, c)
            }
            val light = edgeLight(b)
            Surfaces.res(ctx, R.drawable.apptile_white)?.let { c.drawBitmap(it, null, Rect(0, 0, size, size), Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }) }
            return AppTile(b, light)
        }

        /** One picture with its own outline, brought to the whole square. */
        private fun whole(d: Drawable, size: Int, c: Canvas) {
            val own = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, size, size)
            d.draw(Canvas(own))
            val px = IntArray(size * size)
            own.getPixels(px, 0, size, 0, 0, size, size)
            val t = measure(px, size)
            c.drawColor(t.ground)
            val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            c.drawBitmap(own, Rect(t.x, t.y, t.x + t.side, t.y + t.side), if (t.fills) Rect(0, 0, size, size) else Rect(size / 8, size / 8, size - size / 8, size - size / 8), p)
            own.recycle()
        }

        /** What an old icon is: the square its opaque part lies in, the colour under it, and whether that part goes to the tile's edge. */
        internal class Shape(val x: Int, val y: Int, val side: Int, val ground: Int, val fills: Boolean)

        internal fun measure(px: IntArray, size: Int): Shape {
            var l = size; var t = size; var r = -1; var b = -1
            var n = 0
            for (y in 0 until size) for (x in 0 until size) if (px[y * size + x] ushr 24 >= SOLID) {
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
                n++
            }
            if (r < l) return Shape(0, 0, size, PAPER, false)
            val side = maxOf(r - l, b - t) + 1
            val x0 = ((l + r + 1 - side) / 2).coerceIn(0, size - side)
            val y0 = ((t + b + 1 - side) / 2).coerceIn(0, size - side)
            // what it is at its edge, a little way in, from forty-eight sides
            val cx = (l + r) / 2f
            val cy = (t + b) / 2f
            val cols = ArrayList<Int>(SIDES)
            for (i in 0 until SIDES) {
                val a = 2 * Math.PI * i / SIDES
                val dx = cos(a).toFloat()
                val dy = sin(a).toFloat()
                var d = size * .75f
                while (d > 0f) {
                    val x = Math.round(cx + dx * d)
                    val y = Math.round(cy + dy * d)
                    if (x in 0 until size && y in 0 until size && px[y * size + x] ushr 24 >= SOLID) break
                    d -= .5f
                }
                d -= size * IN
                if (d <= 0f) continue
                cols.add(px[Math.round(cy + dy * d) * size + Math.round(cx + dx * d)])
            }
            val solid = n >= (r - l + 1) * (b - t + 1) * DISC && minOf(r - l, b - t) >= side * .9f
            if (solid && cols.size >= SIDES * 3 / 4) {
                val m = (0xFF shl 24) or (mid(cols, 16) shl 16) or (mid(cols, 8) shl 8) or mid(cols, 0)
                if (n >= side * side * SQUARE || cols.count { near(it, m) } >= cols.size * 9 / 10) return Shape(x0, y0, side, m, true)
            }
            // (its own outline: on white, or on ink when it is white itself)
            var lum = 0L
            for (v in px) if (v ushr 24 >= SOLID) lum += luma(v)
            return Shape(x0, y0, side, if (lum / n > BRIGHT) INK else PAPER, false)
        }

        private fun mid(cols: List<Int>, shift: Int): Int = cols.map { it shr shift and 255 }.sorted()[cols.size / 2]

        private fun near(a: Int, b: Int) = abs((a shr 16 and 255) - (b shr 16 and 255)) < 26 && abs((a shr 8 and 255) - (b shr 8 and 255)) < 26 && abs((a and 255) - (b and 255)) < 26

        private fun luma(v: Int) = ((v shr 16 and 255) * 54 + (v shr 8 and 255) * 183 + (v and 255) * 19) shr 8

        /** Is the picture light where the tile ends? */
        private fun edgeLight(b: Bitmap): Boolean {
            val s = b.width
            var n = 0
            for (i in 0 until SIDES) {
                val a = 2 * Math.PI * i / SIDES
                val x = (s / 2 + cos(a) * s * .46).toInt().coerceIn(0, s - 1)
                val y = (s / 2 + sin(a) * s * .46).toInt().coerceIn(0, s - 1)
                if (luma(b.getPixel(x, y)) > BRIGHT) n++
            }
            return n > SIDES / 2
        }

        private const val SOLID = 245
        private const val SIDES = 48
        /** How far in from its edge an icon's own colour is read, past its outline. */
        private const val IN = .04f
        /** How much of its box a disc fills (pi / 4, less its soft edge), and a square. */
        private const val DISC = .74f
        private const val SQUARE = .97f
        private const val BRIGHT = 205
        internal const val PAPER = 0xFFF6F8FB.toInt()
        internal const val INK = 0xFF343B4B.toInt()
    }
}
