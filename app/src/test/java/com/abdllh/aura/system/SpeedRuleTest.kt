package com.abdllh.aura.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whose word on the speed counts: [SpeedRule], fed as the box and the unit's receiver feed it. */
class SpeedRuleTest {
    private var at = 100_000L

    /** [seconds] at a steady speed: the box says it four times a second with its small steps, the receiver every two seconds. */
    private fun SpeedRule.drive(kmh: Float, seconds: Int, factor: Float = 1f) {
        for (i in 0 until seconds * 4) {
            at += 250
            car(kmh + if (i % 2 == 0) .06f else 0f, at)
            if (i % 8 == 7) gps(kmh * factor, at)
        }
    }

    private fun proved(factor: Float = 1f) = SpeedRule().apply { drive(60f, 20, factor) }

    @Test fun theReceiverUntilTheCarHasProvedItself() {
        val r = SpeedRule()
        r.car(60f, at)
        assertNull("only the car has spoken", r.now(at))
        r.gps(58f, at)
        assertEquals(58f, r.now(at)!!, 0f)
        assertFalse(r.own(at))
    }

    @Test fun aSteadyDriveProvesIt() {
        val r = proved(1.03f)
        assertEquals(1.03f, r.scale, .005f)
        assertTrue(r.own(at))
        r.car(50f, at + 200)
        assertEquals("at once, and as the receiver would say it", 51.5f, r.now(at + 200)!!, .3f)
    }

    @Test fun anotherNumberIsNeverTakenForTheSpeed() {
        assertEquals("miles", 0f, proved(1.609f).scale, 0f)
        assertEquals(0f, proved(.5f).scale, 0f)
    }

    @Test fun noProofInTownTrafficOrWhileItGathersSpeed() {
        val r = SpeedRule()
        r.drive(18f, 60)
        assertEquals("too slow to say", 0f, r.scale, 0f)
        for (i in 0 until 120) { at += 250; r.car(30f + i * .7f, at); if (i % 8 == 7) r.gps(30f + (i - 4) * .7f, at) }
        assertEquals("the two are of two moments", 0f, r.scale, 0f)
    }

    @Test fun itStandsAsLongAsItStands() {
        val r = proved()
        at += 250
        r.car(0f, at)
        assertEquals(0f, r.now(at)!!, 0f)
        for (i in 1..150) { at += 2000; r.gps(if (i % 9 == 0) 7f else 1f, at); assertEquals("the box says nothing more, the receiver jumps", 0f, r.now(at)!!, 0f) }
    }

    @Test fun aLostWordAtTheStart() {
        val r = proved()
        r.car(0f, at)
        at += 60_000
        r.gps(24f, at)
        assertEquals("it drives, whatever the car said last", 24f, r.now(at)!!, 0f)
        at += 300
        r.car(26f, at)
        assertEquals(26f, r.now(at)!!, .1f)
    }

    @Test fun silenceAtSpeed() {
        val r = proved()
        r.car(60f, at)
        r.gps(60f, at + 1000)
        assertTrue(r.own(at + 2000))
        assertFalse("the receiver has it now", r.own(at + 2600))
        assertEquals(60f, r.now(at + 2600)!!, 0f)
        assertNull("and then nobody", r.now(at + 11_000))
    }

    @Test fun inATunnel() {
        val r = proved()
        r.gps(null, at)
        for (v in listOf(55f, 48f, 40f)) { at += 3000; r.car(v, at); assertEquals(v, r.now(at + 2900)!!, .1f) }
        assertNull(r.now(at + 10_100))
    }

    @Test fun itsWordNoLongerFits() {
        val r = proved()
        r.drive(60f, 20, 1.4f)
        assertEquals("not believed any more", 0f, r.scale, 0f)
        assertEquals(84f, r.now(at)!!, .1f)
        r.drive(60f, 20)
        assertEquals("until it has proved itself again", 1f, r.scale, .02f)
    }

    @Test fun oneBadFixIsNothing() {
        val r = proved()
        at += 250
        r.car(60f, at)
        r.gps(80f, at)
        assertEquals(1f, r.scale, .02f)
        assertEquals(60f, r.now(at)!!, .1f)
    }

    @Test fun aKeptScale() {
        val r = SpeedRule(1.02f)
        r.car(50f, at)
        assertEquals("from the first word on", 51f, r.now(at)!!, .01f)
        assertEquals("nonsense in the settings", 0f, SpeedRule(9f).scale, 0f)
        assertEquals(0f, SpeedRule(Float.NaN).scale, 0f)
    }

    @Test fun theBoxHasGone() {
        val r = proved()
        r.car(0f, at)
        r.silent()
        assertFalse(r.own(at))
    }

    @Test fun aParkedReceiverCreeps() {
        val r = SpeedRule()
        r.gps(2.4f, at)
        assertEquals(0f, r.now(at)!!, 0f)
        r.gps(3.6f, at)
        assertEquals(3.6f, r.now(at)!!, 0f)
        assertNull("too old", r.now(at + 5000))
    }

    @Test fun whenToLookAgain() {
        val r = SpeedRule(1f)
        assertNull(r.wakeAt(at))
        r.car(40f, at)
        r.gps(40f, at)
        assertEquals(at + SpeedRule.HOLDS_MS, r.wakeAt(at))
        assertEquals(at + SpeedRule.FIX_MS, r.wakeAt(at + SpeedRule.HOLDS_MS))
        r.car(0f, at + 100)
        assertEquals("standing needs no looking after", at + SpeedRule.FIX_MS, r.wakeAt(at + 100))
    }

    @Test fun theNumberOnTheScreen() {
        assertNull(SpeedRule.shown(50, null))
        assertEquals(50, SpeedRule.shown(null, 50.4f))
        assertEquals("it does not flicker between two", 50, SpeedRule.shown(50, 50.7f))
        assertEquals(51, SpeedRule.shown(50, 50.8f))
        assertEquals(50, SpeedRule.shown(50, 49.3f))
        assertEquals(0, SpeedRule.shown(1, 0f))
        assertEquals(0, SpeedRule.shown(1, .4f))
    }
}
