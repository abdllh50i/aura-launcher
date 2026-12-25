package com.abdllh.aura.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

/** What the lyrics' movement promises: the light never stands or jumps, a word has no corner at either end, and a last word is lit to its end. */
class LyricMotionTest {
    private val frame = 1000.0 / 60

    /** The shown time over [sec] seconds of frames; [say] is asked every 250 ms, as the panel's tick does. */
    private fun run(sec: Int, say: (SongClock, Long) -> Unit): List<Double> {
        val c = SongClock()
        c.say(10_000, true, 0)
        var told = 0L
        return (1..sec * 60).map { k ->
            val now = Math.round(k * frame)
            if (now - told >= 250) { told = now; say(c, now) }
            c.at(now)
        }
    }

    private fun steps(l: List<Double>) = l.zipWithNext { a, b -> b - a }

    // --- the clock ---

    @Test fun aLateReadingSlowsTheLightAndNeverStopsIt() {
        for (off in listOf(-190L, -100L, 100L, 190L)) {
            // the player was right until 2 s, and is [off] from there on
            val t = run(8) { c, now -> c.say(10_000 + now + if (now > 2000) off else 0, true, now) }
            for (s in steps(t)) assertTrue("$off: a step of $s ms", s > .75 * 16 && s < 1.25 * 17)
            // and three seconds later it is there
            assertEquals(10_000.0 + 5000 + off, t[5 * 60 - 1], 12.0)
        }
    }

    @Test fun readingsThatWaverAreNotSeen() {
        val r = Random(7)
        val t = run(30) { c, now -> c.say(10_000 + now + r.nextInt(81) - 40, true, now) }
        for (s in steps(t)) assertTrue("a step of $s ms", s > 15.0 && s < 18.5)
        // (nearer than the readings themselves, which are up to 40 ms wrong)
        for ((k, x) in t.withIndex()) assertEquals(10_000 + (k + 1) * frame, x, 30.0)
    }

    @Test fun aSeekIsTakenAtOnce() {
        for (to in listOf(60_000L, 1_000L)) {
            val c = SongClock()
            c.say(10_000, true, 0)
            assertTrue(c.say(to, true, 500))
            assertEquals(to.toDouble(), c.at(500), .001)
            assertEquals(to + 100.0, c.at(600), .001)
        }
    }

    /** Moved by the owner's own hand it is there at once, however little it was; what a player says so little off is not. */
    @Test fun whatIsSetByHandIsTakenAtOnce() {
        val c = SongClock()
        c.say(10_000, true, 0)
        assertFalse(c.say(10_150, true, 100))
        assertEquals(10_100.0, c.at(100), .001)
        assertTrue(c.say(10_150, true, 100, exact = true))
        assertEquals(10_150.0, c.at(100), .001)
    }

    @Test fun pausedItStandsWhereThePlayerIs() {
        val c = SongClock()
        c.say(10_000, true, 0)
        assertTrue(c.say(10_520, false, 500))
        assertEquals(10_520.0, c.at(500), .001)
        assertEquals(10_520.0, c.at(9000), .001)
        assertFalse(c.say(10_520, false, 9000))
        assertTrue(c.say(10_520, true, 9500))
        assertEquals(10_620.0, c.at(9600), .001)
    }

    // --- a word ---

    /** The largest step from one millisecond to the next of [f], over the line and a second round it. */
    private fun corner(w: WordLight, f: (Double) -> Float): Float {
        var worst = 0f
        var was = f(w.from(0) - 1000.0)
        var ms = w.from(0) - 1000.0
        while (ms < w.end + 1500) { ms += 1.0; val x = f(ms); worst = maxOf(worst, abs(x - was)); was = x }
        return worst
    }

    @Test fun noJumpAtAWordsBeginningOrEnd() {
        // short, middling, held (1.05 s and more), a very long note, and a last word
        val w = WordLight(longArrayOf(1000, 1180, 1700, 2900, 9000, 9400), null, null)
        for (j in 0 until w.size) {
            // (a lift of 3 px: a hundredth of its way in a ms is nothing the eye sees; a jump was more than half of it)
            assertTrue("lift of $j", corner(w) { w.lift(j, it) } < .012f)
            assertTrue("swell of $j", corner(w) { w.swell(j, it) } < .006f)
            assertEquals(0f, w.lift(j, w.from(j).toDouble()), 0f)
            assertEquals(1f, w.lift(j, w.from(j) + 12_000.0), 0f)
            assertEquals(0f, w.swell(j, w.from(j).toDouble()), 0f)
            assertEquals(0f, w.swell(j, w.to(j).toDouble()), .0001f)
        }
    }

    @Test fun onlyAHeldNoteSwells() {
        val w = WordLight(longArrayOf(0, 1049, 2099, 4099, 4500), null, null)
        assertEquals(listOf(false, true, true, false), (0 until 4).map { w.held(it) })
        assertEquals(0f, (0..1049).maxOf { w.swell(0, it.toDouble()) }, 0f)
        // at its largest a little after its middle
        val top = (2099..4099).maxByOrNull { w.swell(2, it.toDouble()) }!!
        assertEquals(2099 + .55 * 2000, top.toDouble(), 15.0)
        assertEquals(1f, w.swell(2, top.toDouble()), .001f)
    }

    @Test fun aWordWithNoSyllablesIsLitAtAnEvenSpeed() {
        val w = WordLight(longArrayOf(1000, 1500, 2000), null, null)
        assertEquals(.25f, w.lit(0, 1125.0), .0001f)
        assertEquals(.5f, w.lit(0, 1250.0), .0001f)
        assertEquals(.9f, w.lit(1, 1950.0), .0001f)
    }

    @Test fun throughItsSyllablesTheLightNeitherStopsNorTurnsBack() {
        fun syl(a: Long, b: Long, s: String) = Lyrics.Syllable(a, b, s)
        // "la" quick, a pause, "la" long, "la" quick
        val w = WordLight(longArrayOf(1000, 3000), null, arrayOf(arrayOf(syl(1000, 1150, "la"), syl(1500, 2700, "la"), syl(2700, 3000, "la"))))
        assertEquals(1 / 3f, w.lit(0, 1500.0), .002f)
        assertEquals(2 / 3f, w.lit(0, 2700.0), .002f)
        val s = (1000..3000 step 10).map { w.lit(0, it.toDouble()) }.zipWithNext { a, b -> b - a }
        assertTrue("it stands or turns back: ${s.minOrNull()}", s.all { it > .0008f })
        // no corners: from one hundredth of a second to the next its speed changes little
        assertTrue(s.zipWithNext { a, b -> abs(b - a) }.all { it < .002f })
    }

    @Test fun aSyllableOutOfPlaceDoesNoHarm() {
        fun syl(a: Long, b: Long) = Lyrics.Syllable(a, b, "la")
        for (s in listOf(arrayOf(syl(1000, 1400), syl(900, 1000)), arrayOf(syl(1000, 1400), syl(2500, 2600)), arrayOf(syl(1000, 1200), syl(1200, 1201), syl(1201, 2000)))) {
            val w = WordLight(longArrayOf(1000, 2000), null, arrayOf(s))
            val l = (1000..2000 step 5).map { w.lit(0, it.toDouble()) }
            assertEquals(0f, l.first(), 0f)
            assertEquals(1f, l.last(), 0f)
            assertTrue(l.zipWithNext().all { (a, b) -> b >= a })
        }
    }

    /** The 83 songs timed before 25 December 2026 have words that run some 40 ms into the next one. */
    @Test fun aWordEndsWhenTheNextBegins() {
        val w = WordLight(longArrayOf(1000, 1500, 1520, 1520, 2400), longArrayOf(1540, -1, -1, -1), null)
        assertEquals(1500L, w.to(0))
        assertEquals(1520L, w.to(1))
        assertEquals(1560L, w.to(2)) // (both begin at once: a moment of its own)
        // a real pause is kept
        assertEquals(1300L, WordLight(longArrayOf(1000, 1500, 2000), longArrayOf(1300, -1), null).to(0))
        // a word nobody gave an end before a long gap is not lit through all of it
        assertEquals(4500L, WordLight(longArrayOf(1000, 9000, 9500), null, null).to(0))
    }

    // --- the lines ---

    private fun row(start: Long, end: Long, note: Boolean = false) = LyricsEngine.DisplayRow(if (note) -1 else 0, start, end, Lyrics.Line(start, if (note) "" else "x", endMs = end), note)

    @Test fun aLineWaitsForTheLastWordOfTheOneBefore() {
        val rows = listOf(row(5000, 8000), row(8000, 10_000), row(10_150, 12_000), row(14_000, 15_000), row(14_800, 17_000))
        val ends = longArrayOf(8000, 10_000, 12_000, 15_000, 17_000)
        val on = LineTurns.of(rows, ends)
        assertEquals(listOf(5000L - 320, 8000L - 100, 10_150L - 210, 14_000L - 320, 14_800L - 100), on.toList())
        for (k in 1 until rows.size) {
            // when the next one is in its place the light has begun its first word at the earliest then...
            assertTrue(on[k] <= rows[k].ms - LineTurns.WORD_LEAD_MS)
            // ...and the last word of this one is lit to its end, taken over or not
            assertTrue(LineTurns.litUntil(rows, ends, k - 1) + LineTurns.WORD_LEAD_MS > ends[k - 1])
        }
        // two voices: the first is lit until it is done
        assertEquals(14_990L, LineTurns.litUntil(rows, ends, 3))
        assertTrue(LineTurns.litUntil(rows, ends, 3) > on[4])
    }

    @Test fun linesWithNoWordsTimesTurnAsEver() {
        val rows = listOf(row(5000, -1), row(8000, -1), row(9000, -1))
        val none = longArrayOf(-1, -1, -1)
        assertEquals(listOf(4680L, 7850L, 8850L), LineTurns.of(rows, none).toList())
        assertEquals(-1L, LineTurns.litUntil(rows, none, 0))
        // but a second voice that comes in well before the first has ended leaves that lit
        assertEquals(9500L, LineTurns.litUntil(listOf(row(5000, 9500), row(8000, 10_000)), longArrayOf(-1, -1), 0))
        assertEquals(-1L, LineTurns.litUntil(listOf(row(5000, 8000), row(8000, 10_000)), longArrayOf(-1, -1), 0))
    }

    @Test fun afterTheDotsALineIsThereInGoodTime() {
        val on = LineTurns.of(listOf(row(0, 8000, note = true), row(8000, 11_000), row(11_500, 22_000, note = true), row(22_000, 25_000)), longArrayOf(-1, 11_000, -1, 25_000))
        assertEquals(listOf(-100L, 7680L, 11_400L, 21_680L), on.toList())
        assertEquals(-1, LineTurns.rowAt(on, -200.0))
        assertEquals(0, LineTurns.rowAt(on, 7679.0))
        assertEquals(1, LineTurns.rowAt(on, 7680.0))
        assertEquals(3, LineTurns.rowAt(on, 99_000.0))
    }

    /** Two that begin nearly together: never the later one first. */
    @Test fun theirTurnsKeepTheirOrder() {
        val rows = listOf(row(1000, 3000), row(1030, -1), row(1060, 2000), row(1060, 2000))
        val on = LineTurns.of(rows, longArrayOf(3000, -1, 2000, 2000))
        assertTrue(on.toList().zipWithNext().all { (a, b) -> b >= a })
    }

    // --- the way down ---

    @Test fun aGlideBeginsWhereTheLineWasAndEndsAtItsPlace() {
        val g = Glide()
        g.add(80f, 1000)
        assertEquals(80f, g.left(900), 0f) // (its turn to go has not come)
        assertEquals(80f, g.left(1000), 0f)
        val l = (1000L..1800L step 16).map { g.left(it) }
        assertTrue(l.zipWithNext().all { (a, b) -> b <= a })
        assertEquals(0f, g.left(1720), 0f)
        assertFalse(g.moving)
    }

    /** Lines sung faster than they glide: no step anywhere, however many come. */
    @Test fun turnsOnTopOfEachOtherDoNotJump() {
        val g = Glide()
        var was = 0f
        var place = 0f
        for (now in 0L..4000L) {
            if (now % 120L == 0L && now <= 2400L) { place -= 80f; g.add(80f, now) }
            val y = place + g.left(now)
            assertTrue("at $now: ${y - was}", abs(y - was) < 3.2f)
            was = y
        }
        assertEquals(place, was, 0f)
        assertFalse(g.moving)
    }
}
