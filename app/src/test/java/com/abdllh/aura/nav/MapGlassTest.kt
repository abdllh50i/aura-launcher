package com.abdllh.aura.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the map's glass copies and blurs for the surfaces over it ([MapGlass.copies]): enough for every one of them, and little more. */
class MapGlassTest {
    private val w = 1024
    private val h = 600

    private fun pane(x: Int, y: Int, w: Int, h: Int, k: Float = 1f) = MapGlass.Pane(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), 26f, k)

    /** The rects as the window counts them: left, top, right, bottom. */
    private fun rects(vararg p: MapGlass.Pane): List<IntArray> {
        val c = MapGlass.copies(p.toList(), w, h)
        return (c.indices step 4).map { intArrayOf(c[it], h - c[it + 1] - c[it + 3], c[it] + c[it + 2], h - c[it + 1]) }
    }

    private fun covers(r: IntArray, p: MapGlass.Pane, reach: Int) =
        r[0] <= maxOf(0f, p.x - reach) && r[1] <= maxOf(0f, p.y - reach) && r[2] >= minOf(w.toFloat(), p.x + p.w + reach) && r[3] >= minOf(h.toFloat(), p.y + p.h + reach)

    @Test
    fun everyPaneHasItsMapWithRoomForTheBlur() {
        val panes = arrayOf(pane(16, 48, 364, 52), pane(772, 48, 236, 60), pane(16, 392, 364, 112), pane(16, 520, 264, 72), pane(292, 520, 716, 72))
        val out = rects(*panes)
        for (p in panes) assertTrue("${p.x},${p.y}", out.any { covers(it, p, 16) })
        val copied = out.sumOf { (it[2] - it[0]) * (it[3] - it[1]) }
        assertTrue("$copied px", copied < w * h * 6 / 10)
    }

    @Test
    fun onlyWholeTexelsOfTheSmallestStep() {
        for (p in listOf(pane(17, 51, 363, 57), pane(3, 401, 100, 99), pane(700, 300, 40, 33))) {
            val c = MapGlass.copies(listOf(p), w, h)
            assertEquals(4, c.size)
            for (v in c) assertEquals(0, v % 8)
        }
    }

    @Test
    fun neverOutsideTheMap() {
        val c = MapGlass.copies(listOf(pane(-40, -30, 200, 100), pane(960, 560, 200, 100)), w, h)
        for (i in c.indices step 4) {
            assertTrue(c[i] >= 0 && c[i + 1] >= 0)
            assertTrue(c[i] + c[i + 2] <= w && c[i + 1] + c[i + 3] <= h)
        }
        assertEquals(0, MapGlass.copies(listOf(pane(1200, 10, 50, 50)), w, h).size)
    }

    @Test
    fun paneThatIsNotThereAsksForNothing() = assertEquals(0, MapGlass.copies(listOf(pane(16, 48, 364, 52, 0f)), w, h).size)

    @Test
    fun theRowsTwoCapsulesAreOneCopy() = assertEquals(1, rects(pane(16, 520, 264, 72), pane(292, 520, 716, 72)).size)
}
