package com.abdllh.aura.voice

import com.abdllh.aura.voice.EarRules.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the ear's rows of numbers are taken for, row by row (80 ms each). */
class EarRulesTest {
    private var limit = 2.9f
    private val rules = EarRules { limit }
    private val heard = ArrayList<Pair<Int, Event>>()
    private var step = 0

    /** [n] rows: the name's number, which of the requests (-1: none) with what lead, whether somebody speaks ([voice]: that number itself). */
    private fun rows(n: Int, name: Float = -8f, ask: Int = -1, lead: Float = 6f, speech: Boolean = false, voice: Float = if (speech) 4f else -4f) {
        repeat(n) {
            val r = FloatArray(EarRules.OUTS) { -4f }
            r[0] = name
            r[2] = if (ask < 0) 3f else 0f
            if (ask >= 0) r[3 + ask] = lead
            r[EarRules.OUTS - 1] = voice
            rules.row(r)?.let { heard.add(step to it) }
            step++
        }
    }

    private fun events() = heard.map { it.second }

    @Test fun thirtyNumbers() = assertEquals(30, EarRules.OUTS)

    @Test fun onlyTheName() {
        rows(50, speech = true)
        rows(20, name = 2.8f, speech = true)
        assertTrue(heard.isEmpty())
        rows(1, name = 3f)
        assertEquals(listOf<Event>(Event.Name), events())
    }

    @Test fun theNameAndNothingMore() {
        // (its own end still sounds a little)
        rows(1, name = 5f, speech = true)
        rows(1, name = 5f, voice = 1.5f)
        rows(1, voice = -.5f)
        rows(6, voice = -2f)
        assertEquals(listOf(Event.Name, Event.Silence), events())
        // ...less than half a second after it
        assertTrue(heard[1].first - heard[0].first <= 6)
    }

    /** "Turn it on" and "turn it off" are one sound apart: what would change nothing is left to the recogniser. */
    @Test fun whatIsSoAlready() {
        val off = EarRules.LOCAL.indexOf(Command.Air(Command.AirAsk.OFF))
        val r = EarRules({ it == Command.Air(Command.AirAsk.OFF) }) { 2.9f }
        fun row(name: Float = -8f, ask: Int = -1, voice: Float = -4f) = FloatArray(EarRules.OUTS) { -4f }.let { q ->
            q[0] = name; q[2] = if (ask < 0) 3f else 0f; if (ask >= 0) q[3 + ask] = 6f; q[EarRules.OUTS - 1] = voice
            r.row(q)
        }
        assertEquals(Event.Name, row(name = 5f, voice = 4f))
        assertEquals(Event.GoesOn, row(voice = 4f))
        repeat(8) { assertNull(row(voice = 4f)) }
        repeat(3) { assertNull(row(ask = off)) }
        assertEquals(Command.Air(Command.AirAsk.OFF), r.doubted)
        assertEquals(Event.Ended, (1..12).firstNotNullOf { row() })
        r.name()
        repeat(20) { row() }
        assertEquals(Event.Name, row(name = 5f, voice = 4f))
        assertNull(r.doubted)
        repeat(4) { row() }
        assertEquals(Event.Ask(off - 1), row(ask = off - 1))
    }

    @Test fun howSureOfTheName() {
        limit = 1.5f
        rows(1, name = 2.45f, speech = true)
        rows(1, name = 2.2f, speech = true)
        assertEquals(listOf(Event.Name, Event.GoesOn), events())
        assertFalse(rules.sure)
        // (it rises for a step or two more, whatever follows; what comes later is another word)
        rows(1, name = 6f, speech = true)
        assertTrue(rules.sure)
        rules.name()
        rows(30)
        rows(1, name = 2.45f)
        rows(5)
        rules.request(0)
        rows(1, name = 9f)
        assertFalse(rules.sure)
    }

    @Test fun aRequestInOneBreath() {
        rows(3, name = 5f, speech = true)
        rows(8, speech = true)
        rows(3)
        rows(2, ask = 2)
        rows(20)
        assertEquals(listOf(Event.Name, Event.GoesOn, Event.Ask(2)), events())
        assertEquals(Command.Air(Command.AirAsk.COLDER, 2), EarRules.LOCAL[2])
    }

    @Test fun aShortWordStraightAfterIt() {
        // "غرندايزر وقف": it is over when the name is told, and not one the ear is sure of: the recogniser's, not silence
        rows(1, name = 7.3f, speech = true)
        rows(1, voice = 3.3f)
        rows(1, voice = -.8f)
        rows(20, voice = -2f)
        assertEquals(listOf(Event.Name, Event.GoesOn, Event.Ended), events())
    }

    @Test fun aQuietWordAfterIt() {
        rows(1, name = 7.3f, speech = true)
        rows(2, voice = -1.5f)
        rows(1, voice = -.5f)
        rows(1, voice = -2f)
        assertEquals(listOf<Event>(Event.Name, Event.GoesOn), events())
    }

    @Test fun aLongSentence() {
        rows(2, name = 5f, speech = true)
        rows(30, speech = true)
        rows(5)
        rows(10, speech = true)
        rows(12)
        assertEquals(listOf(Event.Name, Event.GoesOn, Event.Ended), events())
    }

    @Test fun howLongHeSpoke() {
        rows(1, name = 5f, speech = true)
        assertEquals(0, rules.talked)
        rows(15, speech = true)
        assertEquals(1200, rules.talked)
        // ...and his silence is not part of it
        rows(5)
        assertEquals(1200, rules.talked)
        // after the chime, from his first word
        rules.request(0)
        rows(10)
        assertEquals(0, rules.talked)
        rows(5, speech = true)
        assertEquals(400, rules.talked)
    }

    @Test fun theRecogniserIsBehind() {
        // "برّد" and nothing more; and the first half second of "برّد وارفع الصوت"
        assertTrue(EarRules.enough("بر", 450))
        assertTrue(!EarRules.enough("بر", 1300))
        assertTrue(EarRules.enough("برد وارفع الصوت", 1400))
        assertTrue(EarRules.enough("نزل الحرارة", 1200))
        assertTrue(!EarRules.enough("نزل الحرارة", 2200))
        assertTrue(EarRules.enough("خل الصوت 20", 1500))
        // nobody counted (the recogniser has the microphone): as it stands
        assertTrue(EarRules.enough("برد", 0))
    }

    @Test fun notSureIsNoRequest() {
        rows(2, name = 5f, speech = true)
        rows(8, speech = true)
        rows(3, ask = 4, lead = .6f)
        rows(12)
        assertEquals(listOf(Event.Name, Event.GoesOn, Event.Ended), events())
    }

    @Test fun afterTheChime() {
        rules.request(300)
        rows(4, speech = true) // the chime itself
        rows(10)
        rows(9, speech = true)
        rows(3)
        rows(1, ask = 13)
        assertEquals(listOf<Event>(Event.Ask(13)), events())
        assertEquals(Command.VolumeStep(true), EarRules.LOCAL[13])
    }

    @Test fun nobodySpeaks() {
        rules.request(300)
        rows(60)
        assertTrue(heard.isEmpty())
        rows(10)
        assertEquals(listOf<Event>(Event.Nothing), events())
        rows(50, name = 9f) // (and it is the assistant's turn to say what it waits for now)
        assertEquals(1, heard.size)
    }

    @Test fun twoNamesAtOnceAreOne() {
        rows(1, name = 5f)
        rules.name()
        rows(10, name = 5f)
        assertEquals(1, heard.size)
        rows(12, name = 5f)
        assertEquals(2, heard.size)
    }

    @Test fun deafWhenTold() {
        rules.off()
        rows(40, name = 9f, ask = 3, speech = true)
        assertTrue(heard.isEmpty())
        rules.name()
        rows(1, name = 9f)
        assertEquals(1, heard.size)
    }

    @Test fun whatWasNotMeantMakesItHarder() {
        val g = WakeGuard()
        assertEquals(0f, g.more(0), 0f)
        g.unmeant(1_000)
        val once = g.more(1_000)
        assertTrue(once > .5f)
        g.unmeant(2_000)
        assertTrue(g.more(2_000) > once)
        // it wears off
        assertTrue(g.more(2_000 + 5 * 60_000) < g.more(2_000))
        assertEquals(0f, g.more(2_000 + 60 * 60_000), 0f)
        // never deaf altogether
        repeat(20) { g.unmeant(3_000) }
        assertTrue(g.more(3_000) < 3f)
        g.meant()
        assertEquals(0f, g.more(3_001), 0f)
    }

    @Test fun onlyTheChosenNameWakesIt() {
        fun both(s: Float, g: Float): Event? = rules.row(FloatArray(EarRules.OUTS) { -4f }.also { it[CallName.SINDIBAD.out] = s; it[CallName.GRENDIZER.out] = g })
        rules.said = CallName.SINDIBAD.out
        repeat(3) { assertNull(both(-5f, 8f)) }
        assertEquals(Event.Name, both(7f, 1f))
        assertEquals(7f, rules.score, 0f)
        rules.name()
        rules.said = CallName.GRENDIZER.out
        repeat(20) { assertNull(both(7f, -5f)) }
        assertEquals(Event.Name, both(-5f, 8f))
        assertEquals(8f, rules.score, 0f)
    }

    @Test fun everyNameHasItsNumberAndItsLimits() {
        assertEquals(listOf(0, 1), CallName.values().map { it.out }.sorted())
        for (n in CallName.values()) {
            assertEquals(3, n.limits.size)
            // strict asks for more than normal, and that for more than relaxed
            assertTrue(n.key, n.limits[0] > n.limits[1] && n.limits[1] > n.limits[2])
        }
    }

    @Test fun aRowWithoutEnoughHeard() {
        val r = FloatArray(EarRules.OUTS) { -30f }
        assertNull(rules.row(r))
    }
}
