package com.abdllh.aura.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClimateRuleTest {
    private val still = AirNow(temp = 11, fan = 0, way = 0, bits = ClimateRule.INSIDE)

    @Test fun nothingIsSaidOfAPartThatNeverMoved() {
        val r = ClimateRule()
        for (s in 0..60) assertEquals(0, r.hear(still, s * 1000L))
        assertNull(r.temp)
        assertNull(r.fan)
        assertNull(r.running)
        assertNull(r.on(ClimateRule.INSIDE))
        assertEquals(0, r.proved)
    }

    @Test fun eachPartProvesItselfByMoving() {
        val r = ClimateRule()
        r.hear(still, 0)
        assertEquals(ClimateRule.TEMP, r.hear(still.copy(temp = 12), 20_000))
        assertEquals(12, r.temp)
        assertNull("the fan has not moved yet", r.fan)
        assertEquals(ClimateRule.FAN or ClimateRule.COOL, r.hear(still.copy(temp = 12, fan = 2, bits = ClimateRule.INSIDE or ClimateRule.COOL), 21_000))
        assertEquals(2, r.fan)
        assertEquals(true, r.running)
        assertEquals(true, r.on(ClimateRule.COOL))
        assertNull(r.on(ClimateRule.INSIDE))
        assertNull(r.way)
        assertEquals(ClimateRule.FAN, r.hear(still.copy(temp = 12, fan = 0, bits = ClimateRule.INSIDE or ClimateRule.COOL), 22_000))
        assertEquals(false, r.running)
    }

    /** What the box fills in right after the start, and its blank words, are no change of the car's. */
    @Test fun theStartProvesNothing() {
        val r = ClimateRule()
        r.hear(AirNow(0, 0, 0, 0), 0)
        r.hear(still.copy(temp = 1), 1_000)
        r.hear(still, 2_000)
        assertEquals(0, r.proved)
        r.hear(AirNow(0, 0, 0, 0), 60_000)
        r.hear(still, 61_000)
        assertEquals(0, r.proved)
        r.hear(still.copy(fan = 1), 62_000)
        assertEquals(ClimateRule.FAN, r.proved)
    }

    @Test fun whatWasProvedStaysSo() {
        val r = ClimateRule(ClimateRule.TEMP or ClimateRule.FAN)
        assertNull("nothing heard yet", r.temp)
        assertEquals("the first answer is no news", 0, r.hear(still, 0))
        assertEquals(11, r.temp)
        assertEquals(false, r.running)
        r.gone()
        assertNull(r.temp)
        assertEquals(0, r.hear(still.copy(temp = 15), 1_000))
        assertEquals(15, r.temp)
        assertNull("no such temperature", r.also { it.hear(still.copy(temp = 200), 2_000) }.temp)
    }

    @Test fun theNumbers() {
        assertEquals(listOf("LO", "18", "18.5", "22.5", "23", "31.5", "32", "HI"), listOf(0, 1, 2, 10, 11, 28, 29, 30).map { ClimateRule.words(it) })
        assertEquals(listOf(0, 0, 1, 2, 9, 11, 29, 30, 30), listOf(5f, 17.5f, 18f, 18.5f, 22f, 23f, 32f, 32.5f, 60f).map { ClimateRule.step(it) })
        for (t in 1..29) assertEquals(t, ClimateRule.step(ClimateRule.words(t).toFloat()))
    }

    /** A car that goes [by] steps at a press (from its ends to 18 and 32 degrees first, as they do), and the presses it takes from [from] to [to]. */
    private fun reach(from: Int, to: Int, by: Int, known: Int = 0, hears: Boolean = true): Pair<Int?, Int> {
        val stops = listOf(0) + (1..29 step by) + 30
        var at = from
        var presses = 0
        val r = AirReach(to, known)
        repeat(12) {
            val n = r.next(at) ?: return null to presses
            if (n == 0) return at to presses
            presses += kotlin.math.abs(n)
            if (hears) at = stops[(stops.indexOf(at) + n).coerceIn(0, stops.size - 1)]
        }
        error("it never ends")
    }

    @Test fun theWayToATemperature() {
        assertEquals("half degrees", 5 to 6, reach(11, 5, 1))
        assertEquals("whole degrees", 5 to 3, reach(11, 5, 2))
        assertEquals("it knows the step from the last time", 5 to 3, reach(11, 5, 2, known = 2))
        assertEquals("the last time was another car: over, and back", 5, reach(11, 5, 1, known = 2).first)
        assertEquals(5, reach(11, 5, 2, known = 1).first)
        assertEquals("already there", 11 to 0, reach(11, 11, 1))
        assertEquals("the ends", 0, reach(11, 0, 1).first)
        assertEquals(30, reach(11, 30, 2).first)
        assertTrue("half a degree is not to be had: as near as it goes", reach(11, 6, 2).first in listOf(5, 7))
    }

    @Test fun aCarThatDoesNotFollow() {
        assertEquals("two presses, and no more", null to 2, reach(11, 5, 1, hears = false))
        assertEquals(null, reach(11, 5, 1, known = 1, hears = false).first)
    }
}
