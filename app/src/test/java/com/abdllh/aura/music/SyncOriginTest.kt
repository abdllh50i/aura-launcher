package com.abdllh.aura.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whose a song's timing is (beta 11): the owner's own always wins; beta 10's automatic ones are listened to once. */
class SyncOriginTest {
    private fun o(k: SyncOrigin.Kind, v: Long, c: Int = 0) = SyncOrigin.Origin(k, v, c, 1_700_000_000_000L)

    @Test
    fun keptAndReadBack() {
        for (k in listOf(SyncOrigin.Kind.AUTO, SyncOrigin.Kind.MANUAL, SyncOrigin.Kind.PHONE, SyncOrigin.Kind.CHECKED)) {
            val back = SyncOrigin.decode(SyncOrigin.encode(o(k, -1_250L, 2)))!!
            assertEquals(k, back.kind)
            assertEquals(-1_250L, back.offsetMs)
            assertEquals(2, back.confirms)
        }
        assertNull(SyncOrigin.decode("x|1"))
        assertNull(SyncOrigin.decode(""))
        assertEquals("", SyncOrigin.encode(o(SyncOrigin.Kind.NONE, 0L)))
    }

    @Test
    fun theOwnersOwnAlwaysWins() {
        val manual = SyncOrigin.resolve(o(SyncOrigin.Kind.MANUAL, 1_200L), 1_200L)
        assertEquals(SyncOrigin.Kind.MANUAL, manual.kind)
        assertNull(SyncOrigin.listenKind(manual, exactClock = true))
        assertNull(SyncOrigin.listenKind(manual, exactClock = false))
        // his reset to 0 (or his undo of an automatic one back to 0) is his too
        assertNull(SyncOrigin.listenKind(SyncOrigin.resolve(o(SyncOrigin.Kind.MANUAL, 0L), 0L), true))
        // and Naghm's
        assertNull(SyncOrigin.listenKind(SyncOrigin.resolve(o(SyncOrigin.Kind.PHONE, -400L), -400L), false))
    }

    @Test
    fun automaticOnesAreRefinedUntilConfirmedOnAnExactClock() {
        val a0 = SyncOrigin.resolve(o(SyncOrigin.Kind.AUTO, 900L, 0), 900L)
        assertEquals("refine", SyncOrigin.listenKind(a0, exactClock = true))
        val a2 = SyncOrigin.resolve(o(SyncOrigin.Kind.AUTO, 900L, SyncOrigin.CONFIRMS_ENOUGH), 900L)
        assertNull(SyncOrigin.listenKind(a2, exactClock = true))
        // the Bluetooth module's whole seconds: every play may differ, so it is listened to again
        assertEquals("refine", SyncOrigin.listenKind(a2, exactClock = false))
        assertEquals("first", SyncOrigin.listenKind(SyncOrigin.resolve(null, 0L), true))
    }

    @Test
    fun oldOffsetsWithoutARecord() {
        // beta 10 locked on a 50 ms grid within +-8 s and kept it as if the owner had set it: listened to once more
        assertEquals(SyncOrigin.Kind.LEGACY_AUTO, SyncOrigin.resolve(null, 1_350L).kind)
        assertEquals(SyncOrigin.Kind.LEGACY_AUTO, SyncOrigin.resolve(null, -8_000L).kind)
        assertEquals("recheck", SyncOrigin.listenKind(SyncOrigin.resolve(null, 1_350L), true))
        // a tap gives an offset to the millisecond: the owner's
        assertEquals(SyncOrigin.Kind.MANUAL, SyncOrigin.resolve(null, 1_337L).kind)
        assertEquals(SyncOrigin.Kind.MANUAL, SyncOrigin.resolve(null, 9_500L).kind)
        // once listened to without a decision it is left for good
        assertNull(SyncOrigin.listenKind(SyncOrigin.resolve(o(SyncOrigin.Kind.CHECKED, 1_350L), 1_350L), true))
        // a record for another offset (new lyrics, another timing) counts for nothing
        assertEquals(SyncOrigin.Kind.NONE, SyncOrigin.resolve(o(SyncOrigin.Kind.MANUAL, 700L), 0L).kind)
        assertEquals(SyncOrigin.Kind.LEGACY_AUTO, SyncOrigin.resolve(o(SyncOrigin.Kind.MANUAL, 700L), 1_500L).kind)
    }
}

/** Which sample the speakers play now (beta 11): the system's own copy is ahead of them by the output's latency. */
class SampleHeardAtTest {
    @Test
    fun theSystemCopyIsAheadOfTheSpeakers() {
        val now = 10_000_000_000L
        // the recording's timestamp: sample 32 000 taken 0.5 s ago -> 8 000 more by now
        assertEquals(40_000L, LyricsAutoSyncMath.sampleHeardAt(now, 32_000L, now - 500_000_000L, 0L, 0L))
        // the system's copy, 60 ms ahead of the speakers: what they play now was 960 samples earlier
        assertEquals(39_040L, LyricsAutoSyncMath.sampleHeardAt(now, 32_000L, now - 500_000_000L, 0L, 0L, aheadMs = 60))
        // no timestamp: from the last buffer's arrival
        assertEquals(16_640L, LyricsAutoSyncMath.sampleHeardAt(now, -1L, 0L, 16_000L, now - 40_000_000L))
        // nothing heard yet: before the stretch's first sample, not clamped (a clamp reads as the clock jumping)
        assertEquals(-960L, LyricsAutoSyncMath.sampleHeardAt(now, -1L, 0L, 0L, 0L, aheadMs = 60))
    }

    // ------------------------------------------------------------------ beta 13: the Bluetooth delay an offset is set against

    @Test
    fun theDelayAnOffsetIsSetAgainst() {
        val legacy = 850L
        val now = 1_160L
        // kept and read back with its delay; a record of before beta 13 says nothing of it
        val back = SyncOrigin.decode(SyncOrigin.encode(SyncOrigin.Origin(SyncOrigin.Kind.AUTO, -700L, 1, 5L, 850L)))!!
        assertEquals(850L, back.btD)
        assertEquals(SyncOrigin.BTD_UNKNOWN, SyncOrigin.decode("m|-700|0|5")!!.btD)
        // set on the unit with a delay of 850 (holding the delay's error): shows as it did, whatever the delay is now
        assertEquals(850L, SyncOrigin.delayRef(SyncOrigin.Origin(SyncOrigin.Kind.MANUAL, -700L, btD = 850L), legacy, now))
        // before beta 13: the delay of then
        assertEquals(legacy, SyncOrigin.delayRef(SyncOrigin.Origin(SyncOrigin.Kind.AUTO, -700L), legacy, now))
        assertEquals(legacy, SyncOrigin.delayRef(SyncOrigin.resolve(null, -1_337L), legacy, now))
        // the lyrics' own (Naghm's, or set while the delay was known), and no offset: the delay as it is now
        assertEquals(now, SyncOrigin.delayRef(SyncOrigin.Origin(SyncOrigin.Kind.PHONE, 400L), legacy, now))
        assertEquals(now, SyncOrigin.delayRef(SyncOrigin.Origin(SyncOrigin.Kind.AUTO, 400L, btD = SyncOrigin.BTD_FOLLOW), legacy, now))
        assertEquals(now, SyncOrigin.delayRef(SyncOrigin.resolve(null, 0L), legacy, now))
        assertTrue(SyncOrigin.lyricsOnly(SyncOrigin.Origin(SyncOrigin.Kind.PHONE, 400L)))
        assertTrue(SyncOrigin.lyricsOnly(SyncOrigin.Origin(SyncOrigin.Kind.MANUAL, 400L, btD = SyncOrigin.BTD_FOLLOW)))
        assertFalse(SyncOrigin.lyricsOnly(SyncOrigin.Origin(SyncOrigin.Kind.MANUAL, 400L, btD = 850L)))
        // the shown shift (offset minus its delay) of one set against 850 stays when the delay becomes 1160
        val o = SyncOrigin.Origin(SyncOrigin.Kind.AUTO, -310L, btD = 850L)
        assertEquals(-1_160L, o.offsetMs - SyncOrigin.delayRef(o, legacy, 850L))
        assertEquals(-1_160L, o.offsetMs - SyncOrigin.delayRef(o, legacy, now))
    }

    // ---- beta 15: an automatic offset taken apart once the delay is known (the owner's two causes)
    private fun auto(v: Long, btD: Long, foundD: Long = -1L, c: Int = 0) = SyncOrigin.Origin(SyncOrigin.Kind.AUTO, v, c, 1L, btD, foundD)
    private fun shift(o: SyncOrigin.Origin, dNow: Long) = o.offsetMs - SyncOrigin.delayRef(o, 0L, dNow)

    @Test
    fun theDelayItWasFoundWithIsKeptAndReadBack() {
        val back = SyncOrigin.decode(SyncOrigin.encode(auto(-300L, SyncOrigin.BTD_FOLLOW, 760L, 1)))!!
        assertEquals(760L, back.foundD)
        assertEquals(SyncOrigin.BTD_FOLLOW, back.btD)
        // (a record of before beta 15 does not say)
        assertEquals(-1L, SyncOrigin.decode("a|-300|1|5|-2")!!.foundD)
        assertEquals("a|-300|0|1|-2", SyncOrigin.encode(auto(-300L, SyncOrigin.BTD_FOLLOW)))
    }

    @Test
    fun anOffsetThatWasTheDelaysIsDroppedOnceTheDelayIsKnown() {
        // his car: 0.15 s set, a song found right 0.65 s early; the delay is 0.76 s: nothing of it is the song's
        val o = SyncOrigin.split(auto(-650L, 150L), 850L, 760L, 130L)!!
        assertEquals(0L, o.offsetMs)
        // (what shows moves by no more than the lyrics' own looseness)
        assertTrue(kotlin.math.abs(shift(o, 760L) - (-650L - 150L)) < 130L)
    }

    @Test
    fun whatIsLeftIsTheSongsOwnAndShowsAsItDid() {
        val was = auto(250L, 150L)
        val o = SyncOrigin.split(was, 850L, 760L, 130L)!!
        assertEquals(860L, o.offsetMs)
        assertEquals(SyncOrigin.BTD_FOLLOW, o.btD)
        assertEquals(shift(was, 760L), shift(o, 760L))
        // taken apart once: with the same delay there is nothing more to do
        assertNull(SyncOrigin.split(o, 850L, 760L, 130L))
        assertNull(SyncOrigin.split(o, 850L, 700L, 130L))
    }

    @Test
    fun aSongTheDelayWasOnceSetByIsPutRightWhenTheDelayTurnsOutToBeAnother() {
        // the first song's own lyrics were 0.6 s off and taken for the delay (1.36 s, nothing kept for the song); the next
        // songs say 0.76 s: the 0.6 s are the song's own after all, without hearing it again
        val o = SyncOrigin.split(auto(0L, SyncOrigin.BTD_FOLLOW, 1_360L, 1), 850L, 760L, 130L)!!
        assertEquals(-600L, o.offsetMs)
        assertEquals(0L - 1_360L, shift(o, 760L))
    }

    @Test
    fun whyATakenApartSongHadBeenOff() {
        fun why(o: SyncOrigin.Origin, dNow: Long) = SyncOrigin.whyApart(o, 850L, dNow, SyncOrigin.split(o, 850L, dNow, 130L)!!.offsetMs)
        // its offset held the delay's error and its lyrics' own
        assertEquals(BtCalibration.Cause.BOTH, why(auto(250L, 150L), 760L))
        // the delay's only: he was told when the delay was set
        assertEquals(BtCalibration.Cause.NONE, why(auto(-650L, 150L), 760L))
        // its lyrics' own error had passed for the delay's
        assertEquals(BtCalibration.Cause.LYRICS, why(auto(0L, SyncOrigin.BTD_FOLLOW, 1_360L, 1), 760L))
        // the delay is only a little other than it was: the song goes with it without a word
        assertEquals(BtCalibration.Cause.NONE, why(auto(400L, SyncOrigin.BTD_FOLLOW, 860L, 1), 760L))
    }

    @Test
    fun hisOwnAndNaghmsAreNeverTakenApart() {
        for (k in listOf(SyncOrigin.Kind.MANUAL, SyncOrigin.Kind.PHONE, SyncOrigin.Kind.CHECKED, SyncOrigin.Kind.LEGACY_AUTO, SyncOrigin.Kind.NONE))
            assertNull(SyncOrigin.split(SyncOrigin.Origin(k, -650L, 0, 1L, 150L, 150L), 850L, 760L, 130L))
        // nor a confirmed 0 that does not say what it was found with (beta 13, 14)
        assertNull(SyncOrigin.split(auto(0L, SyncOrigin.BTD_FOLLOW, -1L, 2), 850L, 760L, 130L))
    }
}
