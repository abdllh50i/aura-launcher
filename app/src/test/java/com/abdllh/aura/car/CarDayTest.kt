package com.abdllh.aura.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class CarDayTest {
    /** A fix every two seconds, as the unit's receiver gives them. */
    private fun DayDrive.drive(day: Int, from: Long, seconds: Int, kmh: Float): Long {
        var t = from
        repeat(seconds / 2) { t += 2000; step(day, t, kmh) }
        return t
    }

    @Test fun anHourAtSixtyIsSixtyKilometres() {
        val d = DayDrive()
        d.step(7, 0L, 60f)
        d.drive(7, 0L, 3600, 60f)
        assertEquals(60.0, d.km, .05)
        assertEquals(60, d.minutes)
    }

    @Test fun aLightCountsAsDrivingAndAStopDoesNot() {
        val d = DayDrive()
        var t = d.drive(7, 0L, 600, 50f)
        t = d.drive(7, t, 90, 0f)
        t = d.drive(7, t, 600, 50f)
        assertEquals(21, d.minutes)
        t = d.drive(7, t, 1800, 0f)
        d.drive(7, t, 600, 50f)
        assertEquals(31, d.minutes)
        assertEquals(25.0, d.km, .1)
    }

    @Test fun aParkedCarGoesNowhere() {
        val d = DayDrive()
        d.drive(7, 0L, 7200, 1.4f)
        assertEquals(0.0, d.metres, 0.0)
        assertEquals(0, d.minutes)
    }

    @Test fun aTunnelIsBridgedAndAnUnknownWayIsNot() {
        val d = DayDrive()
        var t = d.drive(7, 0L, 600, 80f)
        val before = d.metres
        t += 120_000
        d.step(7, t, 80f)
        assertEquals(before + 80 / 3.6 * 120, d.metres, 1.0)
        val after = d.metres
        t += 120_000
        d.step(7, t, 5f) // (it may have stood there)
        assertEquals(after, d.metres, 0.0)
    }

    @Test fun aNewDayBeginsAtNought() {
        val d = DayDrive()
        val t = d.drive(7, 0L, 600, 60f)
        d.step(8, t + 2000, 60f)
        assertEquals(33.0, d.metres, 1.0)
        assertEquals(8, d.day)
    }

    @Test fun theDayTurnsAtFour() {
        val c = Calendar.getInstance(TimeZone.getTimeZone("Asia/Riyadh"))
        fun at(day: Int, hour: Int): Long { c.clear(); c.set(2026, Calendar.DECEMBER, day, hour, 30); return c.timeInMillis }
        val evening = at(25, 21); val night = at(26, 2); val morning = at(26, 5)
        assertEquals(DayDrive.dayOf(evening, c), DayDrive.dayOf(night, c))
        assertEquals(DayDrive.dayOf(evening, c) + 1, DayDrive.dayOf(morning, c))
        assertEquals("a clock that is not set", 0, DayDrive.dayOf(1_000_000L, c))
    }

    @Test fun itIsKeptOverARestart() {
        val d = DayDrive.of(DayDrive(2026359, 42_300.0, 4_260.0).toString())
        assertEquals(2026359, d.day)
        assertEquals(42.3, d.km, .001)
        assertEquals(71, d.minutes)
        assertEquals(0, DayDrive.of("").day)
        assertEquals(0.0, DayDrive.of("x|y").metres, 0.0)
    }

    @Test fun words() {
        assertEquals("4.2", DayDrive.km(4.23))
        assertEquals("10", DayDrive.km(9.97))
        assertEquals("1,204", DayDrive.km(1204.2))
        assertEquals("1:05", DayDrive.hours(65))
    }

    @Test fun lowFuelIsBelievedOnlyOfACarThatHasSaidMore() {
        assertNull(CarNews.lowFuel(9, believed = false, was = false))
        assertEquals(9, CarNews.lowFuel(9, believed = true, was = false))
        assertNull(CarNews.lowFuel(14, believed = true, was = false))
        assertEquals("what sloshes does not take it back", 14, CarNews.lowFuel(14, believed = true, was = true))
        assertNull(CarNews.lowFuel(16, believed = true, was = true))
        assertNull("a box that has none sends noughts", CarNews.lowFuel(0, believed = true, was = true))
    }
}
