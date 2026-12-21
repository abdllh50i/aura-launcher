package com.abdllh.aura.music

import com.abdllh.aura.ui.Tokens2
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.hypot
import kotlin.math.pow

/** The music screen's colours come from any cover there is: whatever it is, the words on it can be read, and it keeps its own colours. */
class FieldMathTest {
    private val n = FieldMath.SIDE
    private fun cover(f: (Int, Int) -> Int) = IntArray(n * n) { f(it % n, it / n) or (0xFF shl 24) }
    private fun rgb(r: Int, g: Int, b: Int) = (r shl 16) or (g shl 8) or b

    private val covers: Map<String, IntArray> = LinkedHashMap<String, IntArray>().apply {
        put("white", cover { _, _ -> 0xFFFFFF })
        put("black", cover { _, _ -> 0 })
        put("black and white", cover { x, y -> if ((x + y) % 2 == 0) 0xFFFFFF else 0 })
        for ((name, c) in listOf("red" to 0xFF0000, "green" to 0x00FF00, "blue" to 0x0000FF, "yellow" to 0xFFFF00, "cyan" to 0x00FFFF, "magenta" to 0xFF00FF)) {
            put(name, cover { _, _ -> c })
            put("$name on white", cover { x, y -> if (x in 4..7 && y in 4..7) c else 0xFFFFFF })
            put("$name on black", cover { x, y -> if (x in 4..7 && y in 4..7) c else 0 })
        }
        put("sunset", cover { _, y -> if (y < 4) rgb(44, 30, 90) else if (y < 8) rgb(240, 120, 70) else rgb(20, 14, 34) })
        put("grey", cover { x, y -> (40 + 14 * ((x + y) % 12)).let { rgb(it, it, it) } })
        put("no cover", FieldMath.NO_COVER)
        val r = Random(7)
        for (k in 0 until 24) put("noise $k", cover { _, _ -> r.nextInt(0x1000000) })
        for (k in 0 until 24) { val a = r.nextInt(0x1000000); val b = r.nextInt(0x1000000); put("two $k", cover { x, y -> if (x + y < n) a else b }) }
    }

    private fun lin(v: Int) = (v / 255.0).let { if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
    private fun lum(c: Int) = .2126 * lin((c shr 16) and 0xFF) + .7152 * lin((c shr 8) and 0xFF) + .0722 * lin(c and 0xFF)
    /** [ink], which may let some of [on] through, on [on]. */
    private fun contrast(ink: Int, on: Int): Double {
        val a = (ink ushr 24) / 255.0
        fun ch(s: Int) = (((ink shr s) and 0xFF) * a + ((on shr s) and 0xFF) * (1 - a)).toInt()
        val x = lum(rgb(ch(16), ch(8), ch(0)))
        val y = lum(on)
        return (maxOf(x, y) + .05) / (minOf(x, y) + .05)
    }

    @Test fun theWordsCanBeReadOnAnyCover() {
        val out = IntArray(FieldMath.W * FieldMath.H)
        for (night in listOf(true, false)) {
            val c = if (night) Tokens2.NIGHT else Tokens2.DAY
            for ((name, px) in covers) {
                val look = FieldMath.look(px, night)
                for (t in listOf(0f, 17f, 260f)) {
                    FieldMath.draw(look, t, out)
                    for (p in out) {
                        fun need(what: String, ink: Int, ratio: Double) { val got = contrast(ink, p); assertTrue("$name, ${if (night) "night" else "day"} at $t: $what is ${"%.2f".format(got)} on ${Integer.toHexString(p)}", got >= ratio) }
                        need("a title", c.ink, 7.0)
                        need("a line under it", c.ink2, 4.5)
                        need("the lyrics to come", c.lyricDim, 4.0)
                        need("the lyrics gone by", c.lyricPast, 3.0)
                    }
                }
            }
        }
    }

    private fun chroma(p: Int): Float { val l = FloatArray(3); FieldMath.lab(p, l, 0); return hypot(l[1], l[2]) }

    @Test fun aGreyCoverStaysGrey() {
        val out = IntArray(FieldMath.W * FieldMath.H)
        for (night in listOf(true, false)) {
            FieldMath.draw(FieldMath.look(covers.getValue("grey"), night), 5f, out)
            assertTrue("chroma ${out.maxOf { chroma(it) }}", out.all { chroma(it) < .016f })
        }
    }

    @Test fun aCoverOfSeveralColoursKeepsThem() {
        val out = IntArray(FieldMath.W * FieldMath.H)
        FieldMath.draw(FieldMath.look(covers.getValue("sunset"), true), 0f, out)
        fun hue(p: Int): Double { val l = FloatArray(3); FieldMath.lab(p, l, 0); return Math.toDegrees(kotlin.math.atan2(l[2], l[1]).toDouble()) }
        val hues = out.filter { chroma(it) > .03f }.map { hue(it) }
        assertTrue("violet: $hues", hues.any { it < -40 })
        assertTrue("orange: $hues", hues.any { it in 15.0..75.0 })
    }

    @Test fun theSameCoverGivesTheSamePicture() {
        val a = IntArray(FieldMath.W * FieldMath.H)
        val b = IntArray(FieldMath.W * FieldMath.H)
        val px = covers.getValue("noise 3")
        FieldMath.draw(FieldMath.look(px, true), 3f, a)
        FieldMath.draw(FieldMath.look(px.clone(), true), 3f, b)
        assertArrayEquals(a, b)
    }

    /** From song to song the picture sets off from the old one and ends on the new one, and no texel jumps on the way. */
    @Test fun aNewSongComesOutOfTheOneBefore() {
        val size = FieldMath.W * FieldMath.H
        val from = FieldMath.look(covers.getValue("sunset"), true)
        val to = FieldMath.look(covers.getValue("cyan on black"), true)
        val first = IntArray(size); val last = IntArray(size); val now = IntArray(size); var before = IntArray(size)
        FieldMath.draw(from, 9f, first)
        FieldMath.draw(to, 9f, last)
        FieldMath.draw(FieldMath.between(from, to, 0f), 9f, before)
        assertArrayEquals(first, before)
        for (k in 1..50) {
            FieldMath.draw(FieldMath.between(from, to, k / 50f), 9f, now)
            for (i in 0 until size) for (s in intArrayOf(16, 8, 0)) assertTrue("step $k", kotlin.math.abs(((now[i] shr s) and 0xFF) - ((before[i] shr s) and 0xFF)) <= 9)
            before = now.clone()
        }
        assertArrayEquals(last, before)
    }

    /** One step of the drift changes no texel by more than a hair: the steps cannot be seen. */
    @Test fun theDriftIsTooSlowToBeSeenInSteps() {
        val a = IntArray(FieldMath.W * FieldMath.H)
        val b = IntArray(FieldMath.W * FieldMath.H)
        for (name in listOf("black and white", "red on white", "sunset", "noise 1")) for (night in listOf(true, false)) {
            val look = FieldMath.look(covers.getValue(name), night)
            for (t in 0..40) {
                FieldMath.draw(look, t * 1.7f, a)
                FieldMath.draw(look, t * 1.7f + .1f, b)
                for (i in a.indices) for (s in intArrayOf(16, 8, 0)) assertTrue("$name at $t", kotlin.math.abs(((a[i] shr s) and 0xFF) - ((b[i] shr s) and 0xFF)) <= 2)
            }
        }
    }

    @Test fun colourSurvivesTheWayThereAndBack() {
        val l = FloatArray(3)
        for (c in listOf(0x000000, 0xFFFFFF, 0x2E63F9, 0xD92D20, 0x7F7F7F, 0x30D158)) {
            FieldMath.lab(c, l, 0)
            val p = FieldMath.rgb(l[0], l[1], l[2])
            for (s in intArrayOf(16, 8, 0)) assertEquals("${Integer.toHexString(c)} -> ${Integer.toHexString(p)}", ((c shr s) and 0xFF).toFloat(), ((p shr s) and 0xFF).toFloat(), 1f)
        }
    }
}
