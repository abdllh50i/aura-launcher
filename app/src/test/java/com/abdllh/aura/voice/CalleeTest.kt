package com.abdllh.aura.voice

import com.abdllh.aura.phone.People
import org.junit.Assert.assertEquals
import org.junit.Test

/** Made-up names and numbers. */
class CalleeTest {
    private val people = People.of(listOf(
        "الوالد" to "0500000001", "أمي" to "0500000002", "أحمد" to "0500000003", "أحمد الورشة" to "0500000004", "فهد سالم" to "0500000005", "فهد خالد" to "0500000006", "Majed Work" to "0500000007",
        "سعد" to "0500000008", "سعد" to "0500000018", "محمد علي" to "0500000009", "ورشة الخليج" to "0500000010", "" to "0500000011"), arabic = true)

    private fun names(said: String) = Callee.find(said, people).map { it.name }

    @Test fun oneOfThem() {
        assertEquals(listOf("أحمد"), names("احمد"))
        assertEquals(listOf("سعد"), names("سعد"))
        assertEquals(listOf("فهد سالم"), names("فهد سالم"))
        assertEquals(listOf("محمد علي"), names("بمحمد علي"))
        assertEquals(listOf("أحمد الورشة"), names("احمد الورشه"))
        assertEquals(listOf("ورشة الخليج"), names("الورشة الخليج"))
    }

    /** "أبوي" is filed as "الوالد". */
    @Test fun whatEverybodyCallsThem() {
        assertEquals(listOf("الوالد"), names("أبوي"))
        assertEquals(listOf("أمي"), names("الوالدة"))
    }

    @Test fun aFewToChooseFrom() = assertEquals(setOf("فهد سالم", "فهد خالد"), names("فهد").toSet())

    @Test fun theOtherAlphabet() = assertEquals(listOf("Majed Work"), names("ماجد"))

    @Test fun nobody() {
        assertEquals(emptyList<String>(), names("عبدالرحمن"))
        assertEquals(emptyList<String>(), names("السباك"))
    }

    @Test fun aNumberSaid() {
        val p = Callee.find("0500000099", people)
        assertEquals(listOf("0500000099"), p.map { it.number })
        assertEquals(listOf("0555"), Callee.find("٠٥ ٥٥", people).map { it.number })
    }
}
