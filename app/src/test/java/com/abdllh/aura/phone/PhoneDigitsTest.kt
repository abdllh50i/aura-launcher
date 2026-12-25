package com.abdllh.aura.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Numbers here are made up. */
class PhoneDigitsTest {
    @Test fun whatCanBeDialled() {
        assertEquals("0550001234", PhoneDigits.clean("055 000-1234"))
        assertEquals("0550001234", PhoneDigits.clean("٠٥٥٠٠٠١٢٣٤"))
        assertEquals("+966550001234", PhoneDigits.clean(" +966 (55) 000 1234"))
        assertEquals("*100#", PhoneDigits.clean("*100#"))
        assertEquals("", PhoneDigits.clean("رقم خاص"))
        assertEquals("a plus is one only in front", "12", PhoneDigits.clean("1+2"))
    }

    @Test fun oneNumberHoweverItIsWritten() {
        val ways = listOf("0550001234", "+966550001234", "00966550001234", "966550001234", "055 000 1234")
        assertEquals(setOf("550001234"), ways.map { PhoneDigits.tail(it) }.toSet())
        assertEquals(setOf("0550001234"), ways.map { PhoneDigits.home(PhoneDigits.clean(it)) }.toSet())
        assertEquals("a short one is all of itself", "937", PhoneDigits.tail("937"))
        assertEquals("0110001234", PhoneDigits.home("+966110001234"))
        assertEquals("920000123", PhoneDigits.home("+966920000123"))
        assertEquals("another country's stays", "+971500001234", PhoneDigits.home("+971500001234"))
        assertEquals("saved with the 0 left in", "0550001234", PhoneDigits.home("+9660550001234"))
    }

    @Test fun shownInGroups() {
        assertEquals("055 000 1234", PhoneDigits.show("+966550001234"))
        assertEquals("011 000 1234", PhoneDigits.show("0110001234"))
        assertEquals("9200 00123", PhoneDigits.show("920000123"))
        assertEquals("800 000 1234", PhoneDigits.show("8000001234"))
        assertEquals("937", PhoneDigits.show("937"))
        assertEquals("*100#", PhoneDigits.show("*100#"))
        assertEquals("+971500001234", PhoneDigits.show("+971500001234"))
        assertEquals("+971 50 000 1234", PhoneDigits.show("+971500001234") { "+971 50 000 1234" })
        assertEquals("what comes back must be the same number", "+971500001234", PhoneDigits.show("+971500001234") { "050 000 1234" })
        assertEquals("too long for the groups it begins like", "05500012345", PhoneDigits.show("05500012345"))
    }

    @Test fun shownWhileItIsTyped() {
        assertEquals("0", PhoneDigits.typed("0"))
        assertEquals("055", PhoneDigits.typed("055"))
        assertEquals("055 0", PhoneDigits.typed("0550"))
        assertEquals("055 000 1", PhoneDigits.typed("0550001"))
        assertEquals("+966", PhoneDigits.typed("+966"))
        assertEquals("+966 55 000 1234", PhoneDigits.typed("+966550001234"))
        assertEquals("00966 5", PhoneDigits.typed("009665"))
        assertEquals("8001", PhoneDigits.typed("8001"))
    }

    @Test fun foundByWhatIsTyped() {
        val home = PhoneDigits.home("+966550001234")
        for (t in listOf("0", "055", "0001", "1234", "+966", "+96655", "0096655", "96655", "+", "00")) assertTrue(t, PhoneDigits.has(home, t))
        for (t in listOf("056", "999", "+971", "+96656")) assertFalse(t, PhoneDigits.has(home, t))
        assertTrue(PhoneDigits.starts(home, "055"))
        assertTrue(PhoneDigits.starts(home, "+96655"))
        assertTrue(PhoneDigits.starts(home, "96655"))
        assertFalse(PhoneDigits.starts(home, "1234"))
        assertTrue(PhoneDigits.has("+971500001234", "+9715"))
        assertTrue(PhoneDigits.has("+971500001234", "009715"))
        assertFalse(PhoneDigits.has("+971500001234", "+966"))
        assertFalse(PhoneDigits.has("937", "+9"))
    }

    @Test fun theTypedDigitsAreMarkedWhereTheyShow() {
        assertEquals(0..4, PhoneDigits.mark("055 000 1234", "0550"))
        assertEquals(8..11, PhoneDigits.mark("055 000 1234", "1234"))
        assertEquals("typed with the country in front", 0..2, PhoneDigits.mark("055 000 1234", "+96655"))
        assertNull("only in the long form", PhoneDigits.mark("055 000 1234", "96655"))
        assertNull(PhoneDigits.mark("055 000 1234", ""))
    }
}
