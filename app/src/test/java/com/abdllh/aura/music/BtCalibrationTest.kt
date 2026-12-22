package com.abdllh.aura.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** beta 13, 15: the Bluetooth delay told apart from each song's own lyrics (the owner's two causes), as a chance. */
class BtCalibrationTest {
    private val now = 1_800_000_000_000L
    private fun m(song: String, dTrue: Long, kind: String, agoMs: Long = 60_000L) =
        BtCalibration.Measure(now - agoMs, song, dTrue, BtCalibration.weightOf(kind), kind)
    private fun belief(vararg ms: BtCalibration.Measure, set: Long = 350L, source: String = "") = BtCalibration.belief(ms.toList(), now, set, source)

    @Test
    fun theDelayASongImplies() {
        // heard with 850 ms set, the song was right 300 ms early: the true delay is 1150 when its lyrics are right...
        assertEquals(1_150L, BtCalibration.implied(850L, -300L, 0L))
        // ...and 850 when its lyrics are themselves 300 ms early (Naghm's own offset says so): the delay was right
        assertEquals(850L, BtCalibration.implied(850L, -300L, -300L))
    }

    @Test
    fun oneSongTimedOnItsWordsIsEnough() {
        val b = belief(m("a", 1_050L, "words"))
        assertTrue("chance ${b.sure}", b.sure >= BtCalibration.SURE)
        assertTrue("${b.bestMs}", abs(b.bestMs - 1_050L) <= 50L)   // (a little towards what cars usually have)
        assertEquals(b.bestMs, BtCalibration.change(b, 350L, ""))
        // (nothing heard yet: nothing set, and no delay counts as known)
        assertNull(BtCalibration.change(belief(), 350L, ""))
        assertFalse(BtCalibration.agrees(belief(set = 600L), 600L))
    }

    @Test
    fun aPlainLrcAloneIsNotButTwoThatAgreeAre() {
        assertNull(BtCalibration.change(belief(m("a", 1_050L, "lrc")), 350L, ""))
        val b = belief(m("a", 1_100L, "lrc"), m("b", 1_020L, "lrc"), m("c", 1_060L, "lrc"))
        assertTrue("chance ${b.sure}", b.sure >= BtCalibration.SURE)
        assertTrue("${b.bestMs}", abs(b.bestMs - 1_060L) <= 30L)
    }

    @Test
    fun aSongWhoseOwnLyricsAreOffMovesNothing() {
        // four songs say 1.05 s; one, whose lyrics are 2 s off by themselves, implies 3 s less or more
        val right = listOf(m("a", 1_050L, "words"), m("b", 1_070L, "words"), m("c", 1_030L, "lrc"), m("d", 1_060L, "words"))
        val with = BtCalibration.belief(right + m("e", 100L, "words"), now, 1_050L, BtMusic.SRC_EAR)
        assertTrue(BtCalibration.agrees(with, 1_050L))
        assertNull(BtCalibration.change(with, 1_050L, BtMusic.SRC_EAR))
    }

    @Test
    fun aFirstSongThatWasOffByItselfIsPutRightByTheNext() {
        // the first song's own lyrics were 0.6 s off and taken for the delay; the next two say what it is
        val one = belief(m("a", 1_400L, "words"))
        assertTrue("${one.bestMs}", abs(one.bestMs - 1_400L) <= 80L)
        val two = belief(m("a", 1_400L, "words"), m("b", 800L, "words"), set = 1_400L, source = BtMusic.SRC_EAR)
        assertFalse(BtCalibration.agrees(two, 1_400L))   // (the two disagree: nothing is taken as known)
        val three = belief(m("a", 1_400L, "words"), m("b", 800L, "words"), m("c", 830L, "words"), set = 1_400L, source = BtMusic.SRC_EAR)
        val to = BtCalibration.change(three, 1_400L, BtMusic.SRC_EAR)!!
        assertTrue("$to", abs(to - 815L) <= 30L)
    }

    @Test
    fun hisCarsTwoSongsSetTheDelay() {
        // his Screen check of 2026-12-15: two word-timed songs, heard with 0.15 s set, implied 0.81 s and 0.71 s
        val b = belief(m("a", 809L, "words"), m("b", 706L, "words"), set = 150L)
        assertTrue("${b.bestMs}", abs(b.bestMs - 760L) <= 30L)
        // set (at the next song's start too), unless the owner moved the slider himself since beta 13
        assertEquals(b.bestMs, BtCalibration.change(b, 150L, ""))
        assertNull(BtCalibration.change(b, 150L, BtMusic.SRC_OWNER))
        // less than 80 ms off: left as it is
        assertNull(BtCalibration.change(b, 700L, ""))
        // the first of them alone would have done (beta 14 waited for the second)
        assertTrue(BtCalibration.change(belief(m("a", 809L, "words"), set = 150L), 150L, "") != null)
    }

    @Test
    fun aSongCountsOnceAndOldOnesGo() {
        // the same LRC heard five times is one song
        val same = (1..5).map { m("a", 1_300L, "lrc", agoMs = it * 1000L) }.toTypedArray()
        assertEquals(1, belief(*same).songs)
        assertNull(BtCalibration.change(belief(*same), 350L, ""))
        // a month old: gone
        assertEquals(0, belief(m("a", 1_300L, "words", agoMs = BtCalibration.MAX_AGE_MS + 1)).songs)
    }

    @Test
    fun beforeASongIsHeardItsPlaceIsWhereTheDelayMayBe() {
        // the delay known: the song is where it should be; not known: anywhere the delay's error may put it
        val known = belief(m("a", 1_050L, "words"), m("b", 1_040L, "words"), m("c", 1_060L, "words"), set = 1_050L, source = BtMusic.SRC_EAR).errors(1_050L)
        assertTrue(known.filter { abs(it.ms) <= 150.0 }.sumOf { it.weight } > 0.85)
        val open = belief(set = 350L).errors(350L)
        assertTrue(open.filter { abs(it.ms) <= 150.0 }.sumOf { it.weight } < 0.4)
        assertEquals(1.0, open.sumOf { it.weight }, 0.02)
    }

    @Test
    fun whyASongWasOff() {
        fun v(cause: BtCalibration.Cause, own: Long, moved: Boolean, found: Long, dStart: Long, dNow: Long, lock: Boolean = true,
              known: Boolean = true, bt: Boolean = true, words: Boolean = true, before: Long = 0L) {
            val x = BtCalibration.verdict(found, lock, dStart, dNow, dNow != dStart, known, bt, words, before)
            assertEquals(cause, x.cause)
            assertEquals(own, x.offsetMs)
            assertEquals(moved, x.moved)
        }
        // heard with 350 set and found right 700 ms early: the delay became 1050, nothing is left for the song
        v(BtCalibration.Cause.DELAY, 0L, false, -700L, 350L, 1_050L)
        v(BtCalibration.Cause.DELAY, 0L, false, -620L, 350L, 1_050L)
        // (found right where it stood, and the delay changed by a little: the song goes with it)
        v(BtCalibration.Cause.DELAY, 0L, false, -120L, 350L, 470L, lock = false)
        // the delay became 1050 and the song is still 900 ms off by itself
        v(BtCalibration.Cause.BOTH, 900L, true, 200L, 350L, 1_050L)
        // the delay known and unchanged: the song's own; and with no Bluetooth in it at once
        v(BtCalibration.Cause.LYRICS, 600L, true, 600L, 1_050L, 1_050L)
        v(BtCalibration.Cause.LYRICS, 600L, true, 600L, 350L, 350L, known = false, bt = false)
        // not known (or the clock is the module's): set, but not said whose fault it was
        v(BtCalibration.Cause.UNSURE, 600L, true, 600L, 350L, 350L, known = false)
        // what is within a word's (a line's) own looseness is nothing
        v(BtCalibration.Cause.NONE, 0L, false, 120L, 1_050L, 1_050L)
        v(BtCalibration.Cause.NONE, 0L, false, 210L, 1_050L, 1_050L, words = false)
        // an offset kept before is wrong now: taken away, and there is nothing to tell
        v(BtCalibration.Cause.NONE, 0L, true, 60L, 1_050L, 1_050L, before = 400L)
        // (to 10 ms, as Naghm keeps it)
        v(BtCalibration.Cause.LYRICS, 420L, true, 417L, 1_050L, 1_050L)
        // found right where it stood: as it was
        v(BtCalibration.Cause.NONE, 400L, false, 330L, 1_050L, 1_050L, lock = false, before = 400L)
    }
}
