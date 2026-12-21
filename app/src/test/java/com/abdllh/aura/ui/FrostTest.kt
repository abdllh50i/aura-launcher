package com.abdllh.aura.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The picture a sheet stands on ([FrostMath.blurred]). */
class FrostTest {
    private val plain = floatArrayOf(1f, 1f, 0f)
    private fun ch(c: Int, k: Int) = c shr (16 - 8 * k) and 255

    @Test
    fun oneColorStaysItself() {
        val c = 0xFF3A6EA5.toInt()
        val out = FrostMath.blurred(IntArray(40 * 30) { c }, null, 40, 30, plain, 0)
        assertEquals(20 * 15, out.size)
        for (v in out) for (k in 0..2) assertTrue(abs(ch(v, k) - ch(c, k)) <= 1)
    }

    @Test
    fun whereTheWindowHasNothingTheMapShows() {
        val map = 0xFF204060.toInt()
        // (the left half is the window's own card, the right half a hole over the map)
        val win = IntArray(80 * 40) { if (it % 80 < 40) 0xFFC08040.toInt() else 0 }
        val out = FrostMath.blurred(win, IntArray(80 * 40) { map }, 80, 40, plain, 0)
        val left = out[20 * 10]
        val right = out[20 * 10 + 39 - 20 * 10 % 40]
        for (k in 0..2) {
            assertTrue(abs(ch(left, k) - ch(0xC08040, k)) <= 2)
            assertTrue(abs(ch(right, k) - ch(map, k)) <= 2)
        }
        for (v in out) assertEquals(255, v ushr 24)
    }

    @Test
    fun wordsAreGone() {
        // (letters: white strokes 2 px wide at a quarter of the size, every 6 px, on black)
        val out = FrostMath.blurred(IntArray(96 * 96) { if (it % 96 % 6 < 2) -1 else 0xFF000000.toInt() }, null, 96, 96, plain, 0)
        val mid = (10 until 38).flatMap { y -> (10 until 38).map { x -> ch(out[y * 48 + x], 0) } }
        assertTrue("${mid.minOrNull()}..${mid.maxOrNull()}", mid.maxOrNull()!! - mid.minOrNull()!! < 6)
    }

    @Test
    fun theVeilOfADialogLiesOverIt() {
        val out = FrostMath.blurred(IntArray(16 * 16) { -1 }, null, 16, 16, plain, 0x80000000.toInt())
        for (v in out) assertTrue(abs(ch(v, 1) - 127) <= 1)
    }
}
