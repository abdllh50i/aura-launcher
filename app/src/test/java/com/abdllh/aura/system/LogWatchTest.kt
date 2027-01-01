package com.abdllh.aura.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Is the CAN app's log still being handed out, or only quiet? */
class LogWatchTest {
    private val w = LogWatch()

    /** Frames every [every] ms from [from] on, until the watch wants to ask: when that is; -1: not within [for_]. */
    private fun asksAt(from: Long, every: Long, for_: Long): Long {
        var t = from
        while (t <= from + for_) { if (w.frame(t)) return t; t += every }
        return -1
    }

    @Test fun anAnswerIsEnough() {
        w.asked(1000)
        assertTrue(w.due)
        w.line(1040, false)
        assertFalse(w.due)
    }

    /** What happened in the car: the log opened, the app spoke twice a second over its binder, and not a line came. */
    @Test fun silentFromTheStart() {
        w.asked(0)
        assertEquals(-1, asksAt(0, 500, 60_000)) // (it is being asked already)
        assertTrue(w.due)
    }

    /** It went silent later: asked once the app has gone on talking for a while, and not every half second after that. */
    @Test fun silentLater() {
        w.asked(0)
        w.line(30, false)
        for (t in 100L..60_000L step 400) { w.line(t, true); assertFalse(w.frame(t + 10)) }
        val t = asksAt(60_400, 500, 60_000)
        assertTrue("$t", t in 60_000 + LogWatch.PATIENCE_MS - 500..60_000 + LogWatch.PATIENCE_MS + 1000)
        assertFalse(w.frame(t + 1))
        w.asked(t + 2)
        assertTrue(w.due)
    }

    /** A parked car: hardly a word over the binder, and none in the log. Nothing to ask for. */
    @Test fun quietIsNotSilent() {
        w.asked(0)
        w.line(30, false)
        for (k in 1L until LogWatch.FRAMES) assertFalse(w.frame(k * 100_000))
    }

    /** An app whose frames come without messages of a box: it is asked, answers each time, and is asked less and less often; until a box speaks. */
    @Test fun asksLessOften() {
        w.line(0, true)
        var at = 0L
        var last = 0L
        for (i in 0..8) {
            val t = asksAt(at + 200, 200, 400_000)
            assertTrue(t > 0)
            assertTrue("${t - at} after $last", t - at >= last)
            last = t - at
            w.asked(t)
            w.line(t + 20, false)
            at = t + 20
        }
        assertTrue("$last", last in LogWatch.MOST_MS..LogWatch.MOST_MS + 1000)
        w.line(at, true)
        assertTrue(asksAt(at + 200, 200, 400_000) - at < LogWatch.PATIENCE_MS + 1000)
    }
}
