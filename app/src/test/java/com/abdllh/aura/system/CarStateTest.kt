package com.abdllh.aura.system

import com.abdllh.aura.system.CarLink.BACK_LEFT
import com.abdllh.aura.system.CarLink.BACK_RIGHT
import com.abdllh.aura.system.CarLink.FRONT_LEFT
import com.abdllh.aura.system.CarLink.FRONT_RIGHT
import com.abdllh.aura.system.CarLink.TRUNK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whom [CarState] believes, what a sleep and a lost CAN app leave of it, and what is told. */
class CarStateTest {
    private val s = CarState()
    private val told get() = s.now

    private fun doorsFrame(open: Int, at: Long = 0) = s.framed(CarWire.frame(CarWire.makeDoorsFrame(open))!!, at)
    private fun rawDoors(open: Int, at: Long = 0) = s.raw(CarWire.raw(CarWire.makeRawDoors(open, 0))!!, at)
    private fun steerFrame(d: Int, at: Long) = s.framed(CarWire.Said(steer = d.toFloat()), at)
    private fun rawSteer(d: Float, at: Long) = s.raw(CarWire.raw(CarWire.makeRawSteer(d))!!, at)
    private fun rawTyres(vararg d: Int) = s.raw(CarWire.raw(CarWire.makeRaw(CarWire.RAW_TYRES, *d))!!, 0)
    private fun rawWarnings(vararg d: Int) = s.raw(CarWire.raw(CarWire.makeRaw(CarWire.RAW_TYRE_WARNINGS, *d))!!, 0)

    @Test fun nothingIsKnownBeforeTheCarSpeaks() {
        assertEquals(CarNow(), told)
    }

    // --- the doors ---

    @Test fun rawDoorsUntilTheFirstFrame() {
        rawDoors(FRONT_RIGHT)
        assertEquals(FRONT_RIGHT, told.open)
        assertFalse(s.doorsFramed)
        doorsFrame(FRONT_LEFT)
        assertEquals(FRONT_LEFT, told.open)
        rawDoors(FRONT_RIGHT) // (the firmware swapped the sides on purpose)
        assertEquals(FRONT_LEFT, told.open)
        doorsFrame(0)
        rawDoors(TRUNK)
        assertEquals(0, told.open)
    }

    @Test fun rawDoorsAgainAfterTheCanAppCameBack() {
        doorsFrame(FRONT_LEFT)
        s.gone()
        assertNull(told.open)
        rawDoors(0)
        assertEquals(0, told.open)
    }

    @Test fun theFirmwaresSwapsHoldForRawDoorsToo() {
        s.swapFront = true
        rawDoors(FRONT_LEFT or BACK_LEFT or TRUNK)
        assertEquals(FRONT_RIGHT or BACK_LEFT or TRUNK, told.open)
        s.swapFront = false
        s.swapBack = true
        rawDoors(FRONT_LEFT or BACK_RIGHT)
        assertEquals(FRONT_LEFT or BACK_LEFT, told.open)
        s.swapFront = true
        rawDoors(FRONT_LEFT or FRONT_RIGHT or BACK_LEFT or BACK_RIGHT)
        assertEquals(15, told.open)
        doorsFrame(FRONT_LEFT) // (a frame has them in it already)
        assertEquals(FRONT_LEFT, told.open)
    }

    @Test fun whatWasEverOpenIsKeptForTheReport() {
        rawDoors(FRONT_LEFT)
        rawDoors(0)
        doorsFrame(FRONT_RIGHT)
        doorsFrame(TRUNK)
        rawDoors(BACK_LEFT)
        assertEquals(FRONT_LEFT or BACK_LEFT, s.everRaw)
        assertEquals(FRONT_RIGHT or TRUNK, s.everFramed)
    }

    // --- the steering wheel ---

    @Test fun rawSteeringWhileNoFrameComes() {
        rawSteer(12.3f, 0)
        assertEquals(12.3f, told.steer!!, 0.001f)
        rawSteer(-200f, 20)
        assertEquals(-200f, told.steer!!, 0.001f)
    }

    @Test fun theFramesWordOnTheSteeringWinsWhileItTalks() {
        steerFrame(110, 1000)
        rawSteer(-110f, 1050)                     // the other way round: not believed
        assertEquals(110f, told.steer!!, 0f)
        rawSteer(118.4f, 1100)                    // the same, finer (the frames go in steps of 12)
        assertEquals(118.4f, told.steer!!, 0.001f)
        rawSteer(90f, 2499)
        assertEquals(118.4f, told.steer!!, 0.001f)
        rawSteer(90f, 2500)                       // no frame for a while: out of reverse, they do not come any more
        assertEquals(90f, told.steer!!, 0.001f)
    }

    @Test fun outOfReverseTheCanAppSaysNothingMore() {
        steerFrame(300, 1000)
        s.reverseOver()
        assertNull(told.steer) // (or the wheels would stand turned for the whole drive)
        rawSteer(250f, 1100)   // (and its last word is no measure for the box any more)
        assertEquals(250f, told.steer!!, 0f)
        steerFrame(305, 5000)
        rawSteer(301.5f, 5010)
        s.reverseOver()
        assertEquals(301.5f, told.steer!!, 0.001f) // the box said it last, and goes on
        s.reverseOver() // (any other change of the gear)
        assertEquals(301.5f, told.steer!!, 0.001f)
    }

    @Test fun howFarTheWheelWasTurnedIsKeptForTheReport() {
        assertEquals(0f, s.farLeft, 0f)
        rawSteer(-480.5f, 0)
        rawSteer(520f, 20)
        steerFrame(537, 5000)
        rawSteer(-540f, 5010) // (not believed)
        s.gone()
        assertEquals(-480.5f, s.farLeft, 0.001f)
        assertEquals(537f, s.farRight, 0f)
    }

    @Test fun aMirroredSteering() {
        s.mirrorSteer = true
        rawSteer(50f, 0)
        assertEquals(-50f, told.steer!!, 0.001f)
        steerFrame(-60, 10)
        assertEquals(-60f, told.steer!!, 0f)
        rawSteer(62f, 20)
        assertEquals(-62f, told.steer!!, 0.001f)
    }

    // --- the sensors ---

    @Test fun sensorsFromTheBoxUntilAFrameHasThem() {
        s.raw(CarWire.Said(radarBack = listOf(10, 5, 2, 0)), 0)
        assertEquals(listOf(10, 5, 2, 0, 0, 0, 0, 0), told.radar)
        s.raw(CarWire.Said(radarFront = listOf(0, 0, 5, 5)), 0)
        assertEquals(listOf(10, 5, 2, 0, 0, 0, 5, 5), told.radar)
        s.framed(CarWire.Said(radarBack = listOf(1, 1, 1, 1), radarFront = listOf(0, 0, 0, 0)), 0)
        assertEquals(listOf(1, 1, 1, 1, 0, 0, 0, 0), told.radar)
        s.raw(CarWire.Said(radarBack = listOf(10, 5, 2, 0)), 0)
        assertEquals(listOf(1, 1, 1, 1, 0, 0, 0, 0), told.radar)
    }

    // --- the tyres ---

    @Test fun valuesAndWarningsComeInTwoMessages() {
        rawTyres(71, 71, 73, 74, 168, 168, 161, 133)
        assertEquals(CarLink.Tyre(2.3f, 31, false), told.tyres!![0])
        assertEquals(CarLink.Tyre(1.8f, 34, false), told.tyres!![3])
        rawWarnings(0, 0, 0, 2)
        assertEquals(CarLink.Tyre(2.3f, 31, false), told.tyres!![0])
        assertEquals(CarLink.Tyre(1.8f, 34, true), told.tyres!![3])
        rawTyres(71, 71, 73, 74, 168, 168, 161, 140)
        assertTrue(told.tyres!![3].warn)
        rawWarnings(0, 0, 0, 0)
        assertFalse(told.tyres!![3].warn)
    }

    @Test fun aCarWithoutTyreSensorsHasSaidNothing() {
        rawTyres(0, 0, 0, 0, 0, 0, 0, 0)
        rawWarnings(0, 0, 0, 0)
        rawTyres(255, 255, 255, 255, 255, 255, 255, 255)
        assertNull(told.tyres)
        rawTyres(71, 0, 0, 0, 168, 0, 0, 0)
        assertEquals(listOf(CarLink.Tyre(2.3f, 31, false), NO_VALUE, NO_VALUE, NO_VALUE), told.tyres)
        rawTyres(0, 0, 0, 0, 0, 0, 0, 0) // (but a value that went away is a wheel without one)
        assertEquals(List(4) { NO_VALUE }, told.tyres)
    }

    @Test fun aWarningBeforeAnyValue() {
        rawWarnings(0, 1, 0, 0)
        assertEquals(listOf(NO_VALUE, CarLink.Tyre(null, null, true), NO_VALUE, NO_VALUE), told.tyres)
    }

    @Test fun aNumberThatIsMissingOnceStays() {
        s.raw(CarWire.Said(volts = 12.6f, fuel = 55, serviceKm = 5000), 0)
        s.raw(CarWire.Said(volts = 14.1f), 0)
        assertEquals(CarNow(volts = 14.1f, fuel = 55, serviceKm = 5000), told)
    }

    // --- the CAN app goes, the unit sleeps ---

    private fun all() {
        doorsFrame(FRONT_LEFT)
        steerFrame(30, 0)
        s.framed(CarWire.Said(radarBack = List(4) { 1 }, radarFront = List(4) { 0 }), 0)
        rawTyres(71, 71, 73, 74, 168, 168, 161, 133)
        s.raw(CarWire.Said(volts = 12.6f, fuel = 55, serviceKm = 5000), 0)
    }

    @Test fun theCanAppWentAway() {
        all()
        s.gone()
        assertNull(told.open)
        assertNull(told.steer)
        assertNull(told.radar)
        assertEquals(2.3f, told.tyres!![0].bar!!, 0f) // (they change slowly)
        assertEquals(55, told.fuel)
        rawSteer(-200f, 10) // (and what its last frame said holds nobody back)
        assertEquals(-200f, told.steer!!, 0.001f)
        s.raw(CarWire.Said(radarBack = listOf(10, 10, 10, 10)), 10)
        assertEquals(listOf(10, 10, 10, 10, 0, 0, 0, 0), told.radar)
    }

    @Test fun afterASleepTheDoorsAreNotKnown() {
        assertFalse(s.slept(500_000, 400_000)) // the first look: whatever the unit slept before is not ours
        all()
        assertFalse(s.slept(900_000, 800_000))
        assertFalse(s.slept(901_000, 800_990)) // (the clocks are read one after the other)
        assertEquals(FRONT_LEFT, told.open)
        assertTrue(s.slept(1_502_000, 801_990)) // ten minutes
        assertNull(told.open)
        assertNull(told.steer)
        assertNull(told.radar)
        assertNull(told.volts)
        assertEquals(1.8f, told.tyres!![3].bar!!, 0f)
        assertEquals(5000, told.serviceKm)
        assertEquals(1, s.sleeps)
        assertEquals(600_000L, s.lastSleepMs)
        assertFalse(s.slept(1_503_000, 802_990)) // once
        // the CAN app says the doors only when they change, so after a sleep the box is heard again
        rawDoors(TRUNK)
        assertEquals(TRUNK, told.open)
        doorsFrame(0)
        rawDoors(TRUNK)
        assertEquals(0, told.open)
    }

    @Test fun overANightTheTyresAreForgottenToo() {
        s.slept(0, 0)
        all()
        rawWarnings(1, 0, 0, 0)
        assertTrue(s.slept(8 * HOUR, 0))
        assertNull(told.tyres)
        rawWarnings(0, 0, 0, 0) // (the values of last night do not come back with it)
        assertNull(told.tyres)
        rawTyres(60, 60, 60, 60, 160, 160, 160, 160)
        assertEquals(CarLink.Tyre(2.19f, 20, false), told.tyres!![0])
    }

    @Test fun manyNapsAreANight() {
        s.slept(0, 0)
        all()
        var slept = 0L
        repeat(3) { slept += 18 * 60_000L; s.slept(slept, 0) }
        assertEquals(2.3f, told.tyres!![0].bar!!, 0f)
        rawTyres(71, 71, 73, 74, 168, 168, 161, 133) // (heard again: the count starts anew)
        repeat(3) { slept += 18 * 60_000L; s.slept(slept, 0) }
        assertEquals(2.3f, told.tyres!![0].bar!!, 0f)
        slept += 18 * 60_000L
        s.slept(slept, 0)
        assertNull(told.tyres)
    }

    // --- what is told ---

    @Test fun equalRepeatsAreNoNews() {
        all()
        val before = told
        doorsFrame(FRONT_LEFT)
        rawTyres(71, 71, 73, 74, 168, 168, 161, 133)
        s.framed(CarWire.Said(radarBack = List(4) { 1 }, radarFront = List(4) { 0 }), 0)
        s.raw(CarWire.Said(volts = 12.6f, fuel = 55, serviceKm = 5000), 0)
        assertFalse(CarWire.news(before, told))
    }

    @Test fun everyThingIsNewsWhenItChanges() {
        all()
        val n = told
        assertTrue(CarWire.news(n, n.copy(open = 0)))
        assertTrue(CarWire.news(n, n.copy(open = null)))
        assertTrue(CarWire.news(n, n.copy(radar = List(8) { 0 })))
        assertTrue(CarWire.news(n, n.copy(tyres = n.tyres!!.dropLast(1) + CarLink.Tyre(1.8f, 34, true))))
        assertTrue(CarWire.news(n, n.copy(volts = 12.7f)))
        assertTrue(CarWire.news(n, n.copy(fuel = 54)))
        assertTrue(CarWire.news(n, n.copy(serviceKm = null)))
        assertTrue(CarWire.news(n, n.copy(steer = null)))
        assertTrue(CarWire.news(n.copy(steer = null), n))
        assertFalse(CarWire.news(n, n.copy()))
    }

    @Test fun theSteeringIsToldInStepsOfTwoDegrees() {
        // a slow turn, a third of a degree at a time: told against what was told last, so it cannot creep away
        var last = CarNow()
        var calls = 0
        var at = 0L
        for (i in 0..300) {
            rawSteer(i / 3f, at)
            at += 20
            if (CarWire.news(last, told)) { last = told; calls++ }
            assertTrue(kotlin.math.abs(last.steer!! - told.steer!!) < 2f)
        }
        assertTrue("$calls", calls in 40..51)
    }

    // --- the counts for the report ---

    @Test fun theTallyIsBounded() {
        val t = CarTally()
        for (i in 0 until 40) t.note(i, byteArrayOf(i.toByte()), i.toLong())
        t.note(3, byteArrayOf(1, 2), 99)
        assertEquals(CarTally.MAX_KINDS, t.kinds.size)
        assertEquals(16, t.others)
        assertEquals(2, t.kinds[3]!!.count)
        assertEquals("0102", CarWire.hex(t.kinds[3]!!.last))
        assertEquals(99L, t.kinds[3]!!.at)
    }

    private companion object {
        const val HOUR = 3_600_000L
        val NO_VALUE = CarLink.Tyre(null, null, false)
    }
}
