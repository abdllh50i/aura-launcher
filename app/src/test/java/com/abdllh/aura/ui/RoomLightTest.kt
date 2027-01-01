package com.abdllh.aura.ui

import com.abdllh.aura.ui.RoomLight.Hour
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** Which light the car's room has, by the sun over Dammam. */
class RoomLightTest {
    private val lat = 26.43
    private val lon = 50.10

    private fun at(night: Boolean, h: Int, m: Int, month: Int = Calendar.JANUARY): Hour {
        val t = Calendar.getInstance(TimeZone.getTimeZone("Asia/Riyadh")).apply { clear(); set(2027, month, 1, h, m) }.timeInMillis
        val a = Daylight.altitude(lat, lon, t)
        return RoomLight.at(night, a, Daylight.altitude(lat, lon, t + 60_000L) > a)
    }

    // 1 January: sunrise 6:27, Maghrib 16:57
    @Test fun aWinterDay() {
        assertEquals(Hour.NIGHT, at(true, 2, 0))
        assertEquals(Hour.DAWN, at(true, 5, 50))
        assertEquals(Hour.MORNING, at(false, 6, 40))
        assertEquals(Hour.DAY, at(false, 8, 30))
        assertEquals(Hour.DAY, at(false, 12, 0))
        assertEquals(Hour.EVENING, at(false, 16, 20))
        assertEquals(Hour.DUSK, at(true, 17, 10))
        assertEquals(Hour.NIGHT, at(true, 18, 30))
    }

    // 1 July: sunrise 4:49, Maghrib 18:36
    @Test fun aSummerDay() {
        assertEquals(Hour.DAWN, at(true, 4, 20, Calendar.JULY))
        assertEquals(Hour.MORNING, at(false, 5, 10, Calendar.JULY))
        assertEquals(Hour.DAY, at(false, 15, 0, Calendar.JULY))
        assertEquals(Hour.EVENING, at(false, 18, 0, Calendar.JULY))
        assertEquals(Hour.DUSK, at(true, 18, 50, Calendar.JULY))
        assertEquals(Hour.NIGHT, at(true, 20, 30, Calendar.JULY))
    }

    /** A look chosen by hand for the whole day keeps its plain light when the sun says the other. */
    @Test fun aLookChosenByHand() {
        assertEquals(Hour.NIGHT, at(true, 12, 0))
        assertEquals(Hour.DAY, at(false, 23, 0))
    }
}
