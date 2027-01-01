package com.abdllh.aura.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WheelLeftTest {
    private var kept: Float? = null
    private var writes = 0
    private fun wheel(left: Float? = null) = WheelLeft(left.also { kept = it }) { kept = it; writes++ }

    /** Parked with the wheel turned, started again, and back out at once: nothing has been said yet, and the lines bend as the wheel stands. */
    @Test fun standsAsItWasLeft() {
        val w = wheel()
        w.heard(-310f, 4f)
        assertNull("driving along nothing is written", kept)
        w.asleep(true, -310f)
        assertEquals(-310f, kept!!, 0f)
        w.asleep(false, null)
        w.heard(null, null)
        w.heard(null, 2f)
        assertEquals(-310f, w.now(null, true)!!, 0f)
        assertEquals(-310f, w.now(null, false)!!, 0f)
        assertEquals("what the car says comes first", -290f, w.now(-290f, true)!!, 0f)
    }

    @Test fun andOverAColdStart() {
        val w = wheel(-310f)
        assertEquals(-310f, w.now(null, false)!!, 0f)
        w.heard(-308f, null)
        assertNull("it moved", kept)
        assertEquals("and if the box goes now, nobody knows", 0f, w.now(null, true)!!, 0f)
        assertNull(w.now(null, false))
    }

    /** The screen goes dark before he has let go of the wheel. */
    @Test fun turnedOnceMoreAfterwards() {
        val w = wheel()
        w.asleep(true, 40f)
        w.heard(70f, 0f)
        w.heard(70f, 0f)
        w.heard(null, null)
        assertEquals(70f, kept!!, 0f)
        assertEquals(2, writes)
        w.asleep(false, 70f)
        w.heard(70f, 0f)
        assertEquals("awake, and the same word still stands", 70f, kept!!, 0f)
    }

    /** The box is not heard at all: whoever has driven has turned the wheel. */
    @Test fun notAfterADriveWithoutAWord() {
        val w = wheel(200f)
        w.heard(null, 9f)
        assertEquals(200f, w.now(null, false)!!, 0f)
        w.heard(null, 16f)
        assertNull(w.now(null, false))
        assertNull(kept)
    }

    /** The screen was switched off by hand, and the drive goes on: nothing to write down at every turn. */
    @Test fun darkOnTheRoad() {
        val w = wheel()
        w.asleep(true, 0f)
        for (i in 1..50) w.heard(i * 2f, 60f)
        assertNull(kept)
        assertEquals(2, writes)
        w.heard(-90f, 3f)
        assertEquals("and where it is parked counts again", -90f, kept!!, 0f)
    }

    @Test fun neverSaid() {
        val w = wheel()
        w.asleep(true, null)
        w.asleep(false, null)
        assertNull("a car that does not tell", w.now(null, false))
        assertEquals("one that will, at the first movement", 0f, w.now(null, true)!!, 0f)
        assertEquals(0, writes)
    }
}
