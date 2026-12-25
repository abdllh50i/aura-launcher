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

    private fun call(type: Int, number: String, name: String = "") = LogCall(type, name, number)

    @Test fun callsInARowAreOneLine() {
        val p = People.of(listOf("أبو فهد" to "0550001111"), true)
        val lines = p.lines(listOf(
            call(2, "+966550001111", "old name"), call(2, "0550001111"), call(2, "0550002222", "مطعم"), call(2, "0550001111"),
            call(2, "0550003333", "0550003333"), call(2, "")
        ))
        assertEquals(listOf("أبو فهد" to 2, "مطعم" to 1, "أبو فهد" to 1, "" to 1, "" to 1), lines.map { it.name to it.times })
        assertEquals("the newest call's number is the one called", "+966550001111", lines[0].number)
    }

    @Test fun whoIsCalledMost() {
        val p = People.of(listOf("أمي" to "0550000001", "أبو فهد" to "0550000002", "سعد" to "0550000003"), true)
        val missed = listOf(call(2, "0550000003"), call(2, "0550000009"), call(2, "0550000009"), call(2, "0550000009"))
        val received = listOf(call(0, "0550000002"), call(0, "0550000001"))
        val dialled = listOf(call(1, "+966550000001"), call(1, "0550000001"), call(1, "0550000002"), call(1, "0550000004", "الورشة"))
        val most = p.most(listOf(missed, received, dialled))
        assertEquals("one nobody is known by is not a person", listOf("أمي", "أبو فهد", "سعد", "الورشة"), most.map { it.name })
        assertEquals("the number is the book's", "0550000001", most[0].number)
        assertEquals(2, p.most(listOf(missed, received, dialled), 2).size)
        assertTrue(p.most(listOf(emptyList(), emptyList())).isEmpty())
    }

    @Test fun aNameInTheRoomOfACircle() {
        assertEquals("محمد", Names.short("محمد القحطاني"))
        assertEquals("أبو فهد", Names.short("أبو فهد الدوسري"))
        assertEquals("أم عبد الله", Names.short("أم عبد الله الشمري"))
        assertEquals("د. خالد", Names.short("د. خالد محمد"))
        assertEquals("عبد الرحمن", Names.short("عبد الرحمن"))
        assertEquals("أمي", Names.short("أمي"))
        assertEquals("Abu Saad", Names.short("Abu Saad Office"))
        assertEquals("John", Names.short("John Smith"))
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
