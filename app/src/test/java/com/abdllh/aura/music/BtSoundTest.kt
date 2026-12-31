package com.abdllh.aura.music

import com.abdllh.aura.music.BtSound.Companion.NOTHING
import com.abdllh.aura.music.BtSound.Companion.OPEN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BtSoundTest {
    private val s = BtSound()

    private fun now(connected: Boolean = true, open: Boolean = false, chosen: Boolean = true, playing: Boolean = false, other: Boolean = false, held: Boolean = false, source: Int = 0, call: Boolean = false) =
        BtSound.Now(connected, open, chosen, playing, other, held, source, call)

    /** The car starts, the phone comes: its sound is open before anything is played, so a clip with no player is heard. */
    @Test fun openAheadAfterAColdStart() {
        assertEquals(NOTHING, s.look(now(connected = false), 1_000))
        assertEquals(OPEN, s.look(now(), 20_000))
        assertEquals("chosen", s.why)
        assertEquals(NOTHING, s.look(now(open = true), 22_000))
    }

    /** AMRI comes back in the middle of something (an update, a crash): who plays is not known in the first moments. */
    @Test fun notInAStartsFirstMoments() {
        assertEquals(BtSound.QUIET_MS, s.look(now(), 20_000))
        assertEquals(NOTHING, s.look(now(other = true), 21_000))
        assertEquals(BtSound.QUIET_MS, s.look(now(), 22_000))
        assertEquals(OPEN, s.look(now(), 25_000))
    }

    /** The unit's own music is his source: the phone's sound comes when the phone plays, and no sooner (the wheel's keys). */
    @Test fun anotherSourceWaitsForThePhoneToPlay() {
        assertEquals(NOTHING, s.look(now(chosen = false), 20_000))
        s.began(30_000)
        assertEquals(OPEN, s.look(now(chosen = false, playing = true), 30_300))
        assertEquals("played", s.why)
    }

    @Test fun neverOverWhatPlays() {
        s.began(10_000)
        assertEquals(NOTHING, s.look(now(playing = true, other = true), 10_300))
        assertEquals(NOTHING, s.look(now(playing = true, source = 1), 10_600)) // the radio
        assertEquals(NOTHING, s.look(now(playing = true, call = true), 10_900))
    }

    /** What played has stopped, minutes after it was last looked at: a pause between two songs is not its end. */
    @Test fun afterWhatPlayedAWhileOfQuiet() {
        s.look(now(other = true), 10_000)
        assertEquals(BtSound.QUIET_MS, s.look(now(), 200_000))
        assertEquals(NOTHING, s.look(now(other = true), 201_000))
        assertEquals(BtSound.QUIET_MS, s.look(now(), 400_000))
        assertEquals(BtSound.QUIET_MS - 1_000, s.look(now(), 401_000))
        assertEquals(OPEN, s.look(now(), 403_000))
    }

    /** A video of an app of the unit ends and he starts something on the phone: that needs no quiet. */
    @Test fun thePhoneAfterAVideo() {
        s.look(now(other = true), 10_000)
        s.began(100_000)
        assertEquals(NOTHING, s.look(now(other = true, playing = true), 100_300))
        assertEquals(OPEN, s.look(now(playing = true), 104_000))
    }

    /** The radio comes on: the firmware mutes the phone first, and says "radio" a moment later. That moment is not a chance to open it again. */
    @Test fun somebodyShutsIt() {
        s.began(10_000)
        assertEquals(NOTHING, s.look(now(open = true, playing = true), 30_000))
        assertEquals(BtSound.QUIET_MS, s.look(now(playing = true), 40_000))
        assertEquals(NOTHING, s.look(now(playing = true, source = 1), 40_500))
        assertEquals(NOTHING, s.look(now(chosen = false, playing = true), 60_000)) // (the phone says "plays" still, or did when it was shut: he has not asked again)
        s.began(61_000)
        assertEquals(OPEN, s.look(now(chosen = false, playing = true), 61_300))
    }

    /** The radio goes off: the firmware had shut the phone's sound for it, and never opened it again. */
    @Test fun afterTheRadio() {
        s.look(now(source = 1), 50_000)
        assertEquals(BtSound.QUIET_MS, s.look(now(), 50_000))
        assertEquals(OPEN, s.look(now(), 53_000))
    }

    /** AMRI hands a song to YouTube's app: it has the time to load, and the phone that still plays for a moment does not take the speakers back. */
    @Test fun whatAmriGaveTheSpeakersTo() {
        s.began(1_000)
        s.gave(60_000)
        assertEquals(BtSound.GAVE_QUIET_MS - 300, s.look(now(playing = true), 60_300))
        assertEquals(NOTHING, s.look(now(chosen = false, playing = true), 60_300))
        // he starts something on the phone meanwhile: that is his word
        s.began(61_000)
        assertEquals(1_000L, s.look(now(chosen = false, playing = true), 61_500))
        assertEquals(OPEN, s.look(now(chosen = false, playing = true), 62_500))
    }

    /** A song of the unit's own that is paused keeps the wheel's keys; the phone that begins to play takes them. */
    @Test fun aPausedSongOfItsOwn() {
        s.look(now(connected = false), 1_000)
        assertEquals(NOTHING, s.look(now(held = true), 100_000))
        s.began(101_000)
        assertEquals(OPEN, s.look(now(held = true, playing = true), 101_300))
    }

    /** Something shuts it each time: four times and no more, until he asks for it or a phone comes. */
    @Test fun noFightForEver() {
        s.look(now(connected = false), -10_000)
        val opened = (0 until 20).count { s.look(now(), 1_000L + it * 2_000) == OPEN }
        assertEquals(BtSound.TRIES, opened)
        s.fresh()
        assertEquals(OPEN, s.look(now(), 45_000))
        assertTrue(s.times == BtSound.TRIES + 1)
        // a minute later it is tried again
        assertEquals(OPEN, s.look(now(), 200_000))
    }
}
