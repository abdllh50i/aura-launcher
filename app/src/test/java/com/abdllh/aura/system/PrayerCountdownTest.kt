package com.abdllh.aura.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrayerCountdownTest {
    @Test
    fun arabicCountdownUsesWesternDigitsAndNaturalUnits() {
        assertEquals("بعد دقيقة", Prayer.formatCountdown(1, arabic = true))
        assertEquals("بعد 12 د", Prayer.formatCountdown(12, arabic = true))
        assertEquals("بعد 1 س", Prayer.formatCountdown(60, arabic = true))
        assertEquals("بعد 1 س 24 د", Prayer.formatCountdown(84, arabic = true))
        assertEquals("بعد 3 س 5 د", Prayer.formatCountdown(185, arabic = true))
    }

    @Test
    fun englishCountdownFormatsCleanly() {
        assertEquals("in 1m", Prayer.formatCountdown(1, arabic = false))
        assertEquals("in 42m", Prayer.formatCountdown(42, arabic = false))
        assertEquals("in 2h", Prayer.formatCountdown(120, arabic = false))
        assertEquals("in 1h 24m", Prayer.formatCountdown(84, arabic = false))
    }

    @Test
    fun soonHighlightsWithinFifteenMinutes() {
        assertTrue(Prayer.soon(1))
        assertTrue(Prayer.soon(15))
        assertFalse(Prayer.soon(16))
        assertFalse(Prayer.soon(80))
    }
}
