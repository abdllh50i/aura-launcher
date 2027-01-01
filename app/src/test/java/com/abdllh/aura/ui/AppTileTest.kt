package com.abdllh.aura.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What becomes of an older app's icon, one picture with its own outline, as a tile. */
class AppTileTest {
    private val n = 104
    private val blue = 0xFF2A6BF0.toInt()
    private val white = 0xFFFFFFFF.toInt()

    private fun picture(f: (Int, Int) -> Int) = IntArray(n * n) { f(it % n, it / n) }
    private fun inDisc(x: Int, y: Int, r: Double) = Math.hypot(x - 51.5, y - 51.5) <= r

    /** A disc in one colour: the colour goes on to the tile's edge, and the disc is as wide as the tile. */
    @Test fun aDisc() {
        val s = AppTile.measure(picture { x, y -> if (inDisc(x, y, 20.0)) white else if (inDisc(x, y, 46.0)) blue else 0 }, n)
        assertTrue(s.fills)
        assertEquals(blue, s.ground)
        assertEquals(92, s.side)
        assertEquals(6, s.x)
    }

    /** A picture that fills its square, whatever its colours: that is the tile. */
    @Test fun aSquarePicture() {
        val s = AppTile.measure(picture { x, y -> if (x < 2 || y < 2 || x > 101 || y > 101) 0 else (0xFF shl 24) or (x * 2 shl 16) or (y * 2 shl 8) }, n)
        assertTrue(s.fills)
        assertEquals(100, s.side)
    }

    /** A disc of many colours at its edge cannot go on: it stands on a plate. */
    @Test fun aColourfulDisc() {
        val s = AppTile.measure(picture { x, y -> if (!inDisc(x, y, 46.0)) 0 else if (x < 52) blue else 0xFFE02030.toInt() }, n)
        assertFalse(s.fills)
        assertEquals(AppTile.PAPER, s.ground)
    }

    /** An outline of its own: on white, and a white one on ink. */
    @Test fun anOutline() {
        val bar = { c: Int -> AppTile.measure(picture { x, y -> if (y in 40..60 && x in 10..90 || x in 45..55 && y in 10..90) c else 0 }, n) }
        assertFalse(bar(blue).fills)
        assertEquals(AppTile.PAPER, bar(blue).ground)
        assertEquals(AppTile.INK, bar(white).ground)
    }

    @Test fun nothingInIt() = assertFalse(AppTile.measure(IntArray(n * n), n).fills)
}
