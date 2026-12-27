package com.abdllh.aura.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Names and numbers here are made up. */
class PhonePeopleTest {
    private fun of(vararg names: String, arabic: Boolean = true) = People.of(names.mapIndexed { i, n -> n to "055000%04d".format(i) }, arabic)

    private fun People.names() = all.map { it.name }

    @Test fun anArabicPhonesOrder() {
        val p = of("Zed", "محمد", "Adam", "فهد", "أحمد", "باسم", "911 help", "إبراهيم")
        assertEquals(listOf("إبراهيم", "أحمد", "باسم", "فهد", "محمد", "Adam", "Zed", "911 help"), p.names())
        assertEquals("ابفمAZ#", p.letters)
        assertEquals(listOf(0, 2, 3, 4, 5, 6, 7), p.starts.toList())
    }

    @Test fun anEnglishPhonesOrder() {
        val p = of("محمد", "Zed", "أحمد", "adam", "Élan", "7up", arabic = false)
        assertEquals(listOf("adam", "Élan", "Zed", "أحمد", "محمد", "7up"), p.names())
        assertEquals("AEZام#", p.letters)
    }

    @Test fun theLetterANameIsUnder() {
        for (n in listOf("أحمد", "إيمان", "آمال", "احمد", "❤️ أمي", ". ابو سعد", "\u200Fأحمد")) assertEquals(n, 'ا', Names.letter(Names.tidy(n)))
        assertEquals('ي', Names.letter("ياسر"))
        assertEquals('ه', Names.letter("هند"))
        assertEquals('ك', Names.letter("کریم"))
        assertEquals('O', Names.letter("Øyvind"))
        assertEquals('B', Names.letter("bandar"))
        assertEquals('#', Names.letter("4G"))
        assertEquals('#', Names.letter("❤️"))
        assertEquals('#', Names.letter("Иван"))
    }

    @Test fun twoFormsOfOneLetterStandTogether() {
        assertEquals(listOf("احمد ا", "أحمد ب", "احمد ج"), of("احمد ج", "أحمد ب", "احمد ا").names())
        assertEquals(listOf("سارة ا", "ساره ب"), of("ساره ب", "سارة ا").names())
        assertEquals("a stretched name is the same name", listOf("مـحـمـد ا", "محمد ب"), of("محمد ب", "مـحـمـد ا").names())
    }

    @Test fun oneRowANumber() {
        val p = People.of(listOf("سعد" to "0550001111", "سعد" to "+966550001111", "سعد" to "0110002222", "" to "0550003333", "منى" to ""), true)
        assertEquals(listOf("سعد" to "0110002222", "سعد" to "0550001111", "" to "0550003333"), p.all.map { it.name to it.number })
        assertEquals("سعد", p.who("00966550001111")?.name)
        assertNull(p.who("0550009999"))
    }

    @Test fun digitsNarrowTheNames() {
        val p = People.of(listOf("ا" to "0551230000", "ب" to "0500551111", "ج" to "+966551239999", "د" to "0110000000"), true)
        assertEquals("those that begin with it first", listOf("ا", "ج", "ب"), p.narrow("055").map { it.name })
        assertEquals(listOf("ج"), p.narrow("0551239").map { it.name })
        assertEquals(4, p.narrow("").size)
        assertTrue(p.narrow("777").isEmpty())
    }

    @Test fun whoIsOnThePhone() {
        val p = People.of(listOf("أبو فهد" to "0550001111", "" to "0550002222"), true)
        assertEquals("ours, whatever the service calls them", "أبو فهد", p.nameOf("old name", "+966550001111"))
        assertEquals("مطعم", p.nameOf(" مطعم ", "0550002222"))
        assertEquals("the number in the name's place is no name", "", p.nameOf("0550003333", "0550003333"))
    }

    @Test fun whatStandsInTheCircle() {
        assertEquals("أ", Names.initial("أحمد"))
        assertEquals("S", Names.initial("sara"))
        assertEquals("the name in it, not the word before it", "ف", Names.initial("أبو فهد"))
        assertEquals("س", Names.initial("د. سامي عيادة الأسنان"))
        assertEquals("ب", Names.initial("🌙 البيت"))
        assertEquals("a name that only begins like the article", "إ", Names.initial("إلهام"))
        assertEquals("H", Names.initial("Al Harbi"))
        assertEquals("nothing but such a word", "أ", Names.initial("أبو"))
        assertEquals("", Names.initial("911"))
        assertEquals("", Names.initial(""))
    }

    @Test fun aNameKeepsItsColour() {
        assertEquals(Names.colour("أحمد علي", 6), Names.colour("احمد علي", 6))
        val used = (0 until 200).map { Names.colour("اسم $it", 6) }
        assertTrue(used.all { it in 0..5 })
        for (c in 0..5) assertTrue("colour $c", used.count { it == c } > 12)
    }

    @Test fun aThousandNames() {
        val rows = (0 until 1000).map { "اسم ${(it * 7919) % 1000}" to "055%07d".format(it) }
        val p = People.of(rows, true)
        assertEquals(1000, p.all.size)
        assertEquals("ا", p.letters)
    }
}
