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
        for (k in listOf(SyncOrigin.Kind.AUTO, SyncOrigin.Kind.MANUAL, SyncOrigin.Kind.PHONE, SyncOrigin.Kind.CHECKED, SyncOrigin.Kind.GUESS)) {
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
        // a record for another offset (new lyrics, another timing) says nothing of this one: listened to once more
        assertEquals(SyncOrigin.Kind.NONE, SyncOrigin.resolve(o(SyncOrigin.Kind.MANUAL, 700L), 0L).kind)
        assertEquals(SyncOrigin.Kind.LEGACY_AUTO, SyncOrigin.resolve(o(SyncOrigin.Kind.MANUAL, 700L), 1_500L).kind)
        assertEquals("recheck", SyncOrigin.listenKind(SyncOrigin.resolve(o(SyncOrigin.Kind.PHONE, 0L), 417L), true))
        // (kept to 10 ms, as Naghm keeps it: the same one)
        assertEquals(SyncOrigin.Kind.AUTO, SyncOrigin.resolve(o(SyncOrigin.Kind.AUTO, 417L), 420L).kind)
    }

    // ------------------------------------------------------------------------------------- beta 16: what Naghm says
    private val FOLLOW = SyncOrigin.BTD_FOLLOW
    private fun own(k: SyncOrigin.Kind, v: Long, btD: Long = FOLLOW) = SyncOrigin.Origin(k, v, 0, 1L, btD)
    private val none = own(SyncOrigin.Kind.NONE, 0L)

    @Test
    fun asTheSongsChangeNaghmSpeaksOfTheNextOne() {
        // his car, 2026-12-22: song A shows and Naghm has gone on to B, whose offset was then written to A
        assertTrue(SyncOrigin.isNaghms("", "First song", "idA", "First song"))
        assertFalse(SyncOrigin.isNaghms("idA", "First song", "idB", "Second song"))
        // another recording under the very same title is another song too
        assertFalse(SyncOrigin.isNaghms("idA", "First song", "idB", "First song"))
        assertTrue(SyncOrigin.isNaghms("idA", "First song", "idA", "First song (live)"))
        // the module cuts a long title; a short one that only begins the same is not the same
        assertTrue(SyncOrigin.isNaghms("", "A very long tit", "idA", "A very long title of a song"))
        assertFalse(SyncOrigin.isNaghms("", "Love", "idA", "Lovers"))
        assertFalse(SyncOrigin.isNaghms("", "First song", "idA", ""))
    }

    @Test
    fun whatNaghmSaysAsASongStarts() {
        fun first(p: Long, own: SyncOrigin.Origin) = SyncOrigin.phoneWord(p, null, own)
        // it has none: nothing said against what the unit has...
        for (k in listOf(SyncOrigin.Kind.AUTO, SyncOrigin.Kind.MANUAL, SyncOrigin.Kind.CHECKED, SyncOrigin.Kind.LEGACY_AUTO))
            assertEquals(SyncOrigin.Word.NOTHING, first(0L, own(k, 420L)))
        assertEquals(SyncOrigin.Word.NOTHING, first(0L, none))
        // ...but one that was Naghm's is gone (and so is a 0 kept as the owner's own, which was only "none")
        assertEquals(SyncOrigin.Word.GONE, first(0L, own(SyncOrigin.Kind.PHONE, 750L)))
        assertEquals(SyncOrigin.Word.GONE, first(0L, own(SyncOrigin.Kind.PHONE, 0L)))
        assertEquals(SyncOrigin.Word.GONE, first(0L, own(SyncOrigin.Kind.GUESS, 450L)))
        // the unit's own, back from the phone rounded
        assertEquals(SyncOrigin.Word.NOTHING, first(420L, own(SyncOrigin.Kind.AUTO, 417L)))
        assertEquals(SyncOrigin.Word.NOTHING, first(-250L, own(SyncOrigin.Kind.MANUAL, -250L)))
        // what Naghm never finds by itself is the owner's: a tap or two, and an odd number
        for (p in listOf(250L, -250L, 420L, 1_330L)) {
            assertEquals(SyncOrigin.Word.HIS, first(p, none))
            assertEquals(SyncOrigin.Word.HIS, first(p, own(SyncOrigin.Kind.AUTO, 0L)))
        }
        // what it may have found is a guess, and nothing against the unit's own ear or his hand
        for (p in listOf(450L, -600L, 1_000L)) {
            assertEquals(SyncOrigin.Word.GUESS, first(p, none))
            assertEquals(SyncOrigin.Word.GUESS, first(p, own(SyncOrigin.Kind.PHONE, 0L)))
            for (k in listOf(SyncOrigin.Kind.AUTO, SyncOrigin.Kind.CHECKED)) assertEquals(SyncOrigin.Word.NOTHING, first(p, own(k, 0L)))
            for (k in listOf(SyncOrigin.Kind.AUTO, SyncOrigin.Kind.MANUAL, SyncOrigin.Kind.CHECKED)) assertEquals(SyncOrigin.Word.NOTHING, first(p, own(k, 220L)))
        }
        // (set on the phone before: his, whatever it is now)
        assertEquals(SyncOrigin.Word.HIS, first(500L, own(SyncOrigin.Kind.PHONE, 250L)))
        // (whole taps away from what his hand set here: he went on with it on the phone)
        assertEquals(SyncOrigin.Word.HIS, first(500L, own(SyncOrigin.Kind.MANUAL, 0L)))
        assertEquals(SyncOrigin.Word.HIS, first(950L, own(SyncOrigin.Kind.MANUAL, 450L)))
        assertEquals(SyncOrigin.Word.NOTHING, first(500L, own(SyncOrigin.Kind.AUTO, 0L)))
        // (the same number, but set against an older delay: not the same timing)
        assertEquals(SyncOrigin.Word.HIS, first(420L, own(SyncOrigin.Kind.MANUAL, 420L, btD = 150L)))
    }

    /** Up to beta 15 every number of Naghm's was kept as the owner's own ("p|450|0|at|-1"), and never listened to again. */
    @Test
    fun whatBeta15KeptAsThePhonesIsNotAllHis() {
        fun kept(ms: Long) = SyncOrigin.resolve(SyncOrigin.decode("p|$ms|0|1700000000000|-1"), ms, 150L, 760L)
        assertEquals("first", SyncOrigin.listenKind(kept(0L), true))
        for (ms in listOf(450L, -600L, 1_000L)) {
            assertEquals(SyncOrigin.Kind.GUESS, kept(ms).kind)
            assertEquals("recheck", SyncOrigin.listenKind(kept(ms), true))
            assertEquals(760L, SyncOrigin.delayRef(kept(ms), 150L, 760L))
        }
        // (one Naghm never finds by itself: his)
        for (ms in listOf(250L, -250L, 1_210L)) assertNull(SyncOrigin.listenKind(kept(ms), true))
        // what beta 16 keeps as his on the phone is his
        val now = SyncOrigin.decode(SyncOrigin.encode(own(SyncOrigin.Kind.PHONE, 500L)))
        assertNull(SyncOrigin.listenKind(SyncOrigin.resolve(now, 500L, 150L, 760L), true))
    }

    @Test
    fun whatNaghmSaysWhileASongPlays() {
        fun then(p: Long, seen: Long, own: SyncOrigin.Origin) = SyncOrigin.phoneWord(p, seen, own)
        // the same again, or the unit's own coming back
        assertEquals(SyncOrigin.Word.NOTHING, then(450L, 450L, own(SyncOrigin.Kind.AUTO, 0L)))
        assertEquals(SyncOrigin.Word.NOTHING, then(420L, 0L, own(SyncOrigin.Kind.AUTO, 417L)))
        // his taps, and his reset
        assertEquals(SyncOrigin.Word.HIS, then(250L, 0L, none))
        assertEquals(SyncOrigin.Word.HIS, then(500L, 250L, own(SyncOrigin.Kind.PHONE, 250L)))
        assertEquals(SyncOrigin.Word.HIS, then(170L, 420L, own(SyncOrigin.Kind.AUTO, 420L)))
        assertEquals(SyncOrigin.Word.HIS, then(0L, 420L, own(SyncOrigin.Kind.AUTO, 420L)))
        // Naghm's own estimate, 12 s into the song: the unit is listening itself
        assertEquals(SyncOrigin.Word.NOTHING, then(450L, 0L, none))
        assertEquals(SyncOrigin.Word.NOTHING, then(-1_050L, 0L, own(SyncOrigin.Kind.AUTO, 0L)))
    }

    @Test
    fun aGuessIsHeardOnceMoreAndGoesWithTheDelay() {
        val g = SyncOrigin.resolve(own(SyncOrigin.Kind.GUESS, 450L), 450L, 150L, 760L)
        assertEquals(SyncOrigin.Kind.GUESS, g.kind)
        assertEquals("recheck", SyncOrigin.listenKind(g, exactClock = true))
        assertEquals(760L, SyncOrigin.delayRef(g, 150L, 760L))
        // (not vouched for: nothing is learned of the delay from it)
        assertFalse(SyncOrigin.lyricsOnly(g))
        assertNull(SyncOrigin.split(g, 150L, 760L, 130L))
        // how much it says: less than half for lyrics timed on their words, more for an LRC and for whole taps
        val words = SyncOrigin.chanceOf(g, true, wordTimed = true)
        assertTrue(words > 0.0 && words < SyncOrigin.chanceOf(g, true, wordTimed = false))
        assertTrue(SyncOrigin.chanceOf(own(SyncOrigin.Kind.GUESS, 500L), true, true) > words)
        // one found by listening: most of it, unless what it was found with is gone
        assertEquals(0.7, SyncOrigin.chanceOf(own(SyncOrigin.Kind.AUTO, 420L), true, true), 0.0)
        assertEquals(0.0, SyncOrigin.chanceOf(own(SyncOrigin.Kind.AUTO, 420L), false, true), 0.0)
        assertEquals(0.0, SyncOrigin.chanceOf(none, true, true), 0.0)
    }

    @Test
    fun anOffsetWhoseRecordWasLostIsReadTheWayThatLeavesTheSongNearer() {
        // his car: 450 of Naghm's kept for the song, its record the next song's 0; 150 ms was the delay before, 760 now.
        // Read against the old delay the lines came 1.06 s early
        val a = SyncOrigin.resolve(o(SyncOrigin.Kind.PHONE, 0L), 450L, 150L, 760L)
        assertEquals(SyncOrigin.Kind.LEGACY_AUTO, a.kind)
        assertEquals(760L, SyncOrigin.delayRef(a, 150L, 760L))
        // one that held the old delay's error, kept since then
        val b = SyncOrigin.resolve(o(SyncOrigin.Kind.PHONE, 0L), -610L, 150L, 760L)
        assertEquals(150L, SyncOrigin.delayRef(b, 150L, 760L))
        // (without a record: as before)
        assertEquals(150L, SyncOrigin.delayRef(SyncOrigin.resolve(null, 450L, 150L, 760L), 150L, 760L))
    }

    @Test
    fun offsetsAreKeptAsNaghmKeepsThem() {
        assertEquals(420L, SyncOrigin.grid(417L))
        assertEquals(-420L, SyncOrigin.grid(-417L))
        assertEquals(0L, SyncOrigin.grid(-4L))
        assertEquals(250L, SyncOrigin.grid(250L))
        assertEquals(420L, own(SyncOrigin.Kind.AUTO, 417L).at(420L).offsetMs)
        assertEquals(SyncOrigin.Kind.AUTO, own(SyncOrigin.Kind.AUTO, 417L).at(420L).kind)
    }

    /** An offset on its way to the phone: what Naghm says before it got it is not news. */
    @Test
    fun whatNaghmSaysBeforeItGotOurs() {
        val s = PhoneLink.Sent()
        assertTrue(s.news(250L)) // (nothing on its way)
        s.sent(420L, before = 0L)
        assertFalse(s.news(0L))
        assertFalse(s.news(0L))
        assertTrue(s.news(420L))
        // it has it now: a 0 after that is his reset
        assertTrue(s.news(0L))
        // two taps on the unit one after the other
        s.sent(250L, before = 0L)
        s.sent(500L, before = 250L)
        assertFalse(s.news(0L))
        assertFalse(s.news(250L))
        assertTrue(s.news(500L))
        assertTrue(s.news(250L))
        // his own on the phone meanwhile is news at once
        s.sent(420L, before = 0L)
        assertTrue(s.news(1_000L))
        assertTrue(s.news(0L))
        s.sent(420L, before = 0L)
        s.clear()
        assertTrue(s.news(0L))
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
        assertEquals(860L, SyncOrigin.split(auto(253L, 150L), 850L, 760L, 130L)!!.offsetMs) // (to 10 ms)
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
