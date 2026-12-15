package com.abdllh.aura.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** beta 13: the Bluetooth delay told apart from each song's own lyrics (the owner's two causes). */
class BtCalibrationTest {
    private val now = 1_800_000_000_000L
    private fun m(song: String, dTrue: Long, kind: String, agoMs: Long = 60_000L) =
        BtCalibration.Measure(now - agoMs, song, dTrue, BtCalibration.weightOf(kind), kind)

    @Test
    fun theDelayASongImplies() {
        // heard with 850 ms set, the song was right 300 ms early: the true delay is 1150 when its lyrics are right...
        assertEquals(1_150L, BtCalibration.implied(850L, -300L, 0L))
        // ...and 850 when its lyrics are themselves 300 ms early (Naghm's own offset says so): the delay was right
        assertEquals(850L, BtCalibration.implied(850L, -300L, -300L))
    }

    @Test
    fun twoSongsTimedOnTheirRecordingAreEnough() {
        val e = BtCalibration.estimate(listOf(m("a", 1_140L, "aligned"), m("b", 1_180L, "aligned")), now)!!
        assertTrue(e.ok)
        assertEquals(1_160L, e.dMs)
        assertTrue(BtCalibration.agrees(e, 1_100L))
        assertFalse(BtCalibration.agrees(e, 850L))
    }

    @Test
    fun plainLrcsNeedMoreAndTheirOwnErrorsDoNotCarryIt() {
        // two LRCs are not enough, nor one word-timed song and an LRC; three LRCs that agree are
        assertFalse(BtCalibration.estimate(listOf(m("a", 1_150L, "lrc"), m("b", 1_120L, "lrc")), now)!!.ok)
        assertFalse(BtCalibration.estimate(listOf(m("a", 1_150L, "words"), m("b", 1_120L, "lrc")), now)!!.ok)
        assertTrue(BtCalibration.estimate(listOf(m("a", 1_150L, "lrc"), m("b", 1_120L, "lrc"), m("d", 1_180L, "lrc")), now)!!.ok)
        // one whose lyrics are 2 s off (its own error) does not move the delay
        val e = BtCalibration.estimate(listOf(m("a", 1_150L, "lrc"), m("b", 1_120L, "lrc"), m("c", 3_200L, "lrc"),
            m("d", 1_180L, "lrc"), m("e", 1_130L, "lrc")), now)!!
        assertTrue(e.ok)
        assertEquals(1_150L, e.dMs)
    }

    @Test
    fun hisCarsTwoSongsSetTheDelay() {
        // his Screen check of 2026-12-15: two word-timed songs, heard with 0.15 s set, implied 0.81 s and 0.71 s
        val e = BtCalibration.estimate(listOf(m("a", 809L, "words"), m("b", 706L, "words")), now)!!
        assertTrue(e.ok)
        assertEquals(760L, e.dMs)
        // set (at the next song's start too), unless the owner moved the slider himself since beta 13
        assertEquals(760L, BtCalibration.change(e, 150L, ""))
        assertEquals(760L, BtCalibration.change(e, 150L, BtMusic.SRC_EAR))
        assertNull(BtCalibration.change(e, 150L, BtMusic.SRC_OWNER))
        // less than 80 ms off: left as it is
        assertNull(BtCalibration.change(e, 700L, ""))
        // one song is not enough
        assertFalse(BtCalibration.estimate(listOf(m("a", 809L, "words")), now)!!.ok)
        assertNull(BtCalibration.change(BtCalibration.estimate(listOf(m("a", 809L, "words")), now), 150L, ""))
    }

    @Test
    fun songsThatDisagreeAreNotTrusted() {
        val e = BtCalibration.estimate(listOf(m("a", 600L, "aligned"), m("b", 1_400L, "aligned"), m("c", 1_000L, "lrc"),
            m("d", 2_000L, "lrc")), now)!!
        assertFalse(e.ok)
    }

    @Test
    fun aSongCountsOnceAndOldOnesGo() {
        // the same song heard five times is one song
        val same = (1..5).map { m("a", 1_300L, "aligned", agoMs = it * 1000L) }
        assertFalse(BtCalibration.estimate(same, now)!!.ok)
        // a month old: gone
        assertNull(BtCalibration.estimate(listOf(m("a", 1_300L, "aligned", agoMs = BtCalibration.MAX_AGE_MS + 1)), now))
    }
}
