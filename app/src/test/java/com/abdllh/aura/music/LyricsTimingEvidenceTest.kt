package com.abdllh.aura.music

import com.abdllh.aura.music.LyricsAutoSyncMath.Kind
import com.abdllh.aura.music.LyricsTimingEvidence.Before
import com.abdllh.aura.music.LyricsTimingEvidence.Chooser
import com.abdllh.aura.music.LyricsTimingEvidence.Likely
import com.abdllh.aura.music.LyricsTimingEvidence.Posterior
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp

/** beta 15: the timing's evidence as a chance, what is shown for now and what is kept. (Whole songs: AutoSyncWorldsTest.) */
class LyricsTimingEvidenceTest {
    private val half = 200

    // ------------------------------------------------------------------------------------------ the end of a line
    /**
     * A line's word times hold one more than its words: where the last one ends (-1 when the source does not say). Up to
     * beta 14 that one was heard as a word: 400 ms of singing and a start after every line that nobody sang.
     */
    @Test
    fun whereTheLastWordEndsIsNotAWord() {
        val lines = listOf(
            Lyrics.Line(10_000L, "a b", longArrayOf(10_000L, 10_600L, 11_300L)),
            Lyrics.Line(20_000L, "c d", longArrayOf(20_000L, 20_500L, -1L)))
        assertEquals(2, LyricsAutoSyncMath.wordsOf(lines[0]))
        val t = LyricsAutoSyncMath.templates(lines, 0.0, 1200)
        fun at(ms: Int) = ms / 20
        // the last word is sung to its own end, and nothing after it
        assertEquals(1.0, t.mask[at(11_200)], 0.0)
        assertEquals(0.0, t.mask[at(11_500)], 0.0)
        assertTrue("a start where the line ends: ${t.onsets[at(11_300)]}", t.onsets[at(11_300)] < 0.01)
        // one that does not say where it ends: no word at the song's very start
        assertEquals(0.0, t.mask[at(100)], 0.0)
        assertTrue(t.onsets[0] < 0.01)
        // (as it was, for the harness to compare with)
        val was = LyricsAutoSyncMath.templates(lines, 0.0, 1200, LyricsAutoSyncMath.Params.beta14())
        assertEquals(1.0, was.mask[at(11_500)], 0.0)
        assertTrue(was.onsets[at(11_300)] > 0.4)
        // a source that gives as many times as words (no end): all of them are words
        assertEquals(2, LyricsAutoSyncMath.wordsOf(Lyrics.Line(0L, "a b", longArrayOf(0L, 500L))))
    }

    // ------------------------------------------------------------------------------------------ the evidence
    @Test
    fun theRunningMedianIsTheMedian() {
        val m = LyricsTimingEvidence.RunningMedian(7)
        val all = ArrayList<Double>()
        var seed = 5L
        for (i in 0 until 300) {
            seed = (seed * 1103515245L + 12345L) and 0x7FFFFFFFL
            val v = (seed % 11).toDouble()   // (many equal ones)
            all.add(v)
            val w = all.takeLast(7).sorted()
            assertEquals("at $i", if (w.size % 2 == 1) w[w.size / 2] else (w[w.size / 2 - 1] + w[w.size / 2]) / 2, m.push(v), 0.0)
        }
    }

    @Test
    fun wordsHissWhereTheirLettersDo() {
        assertArrayEquals(doubleArrayOf(0.125), LyricsTimingEvidence.hissAt("salt"), 1e-9)
        assertArrayEquals(doubleArrayOf(0.5), LyricsTimingEvidence.hissAt("قصر"), 1e-9)
        assertEquals(0, LyricsTimingEvidence.hissAt("moon").size)
        // a soft c only before e, i, y (and h); a stretched letter is not one
        assertEquals(1, LyricsTimingEvidence.hissAt("city").size)
        assertEquals(0, LyricsTimingEvidence.hissAt("cat").size)
        assertArrayEquals(LyricsTimingEvidence.hissAt("شمس"), LyricsTimingEvidence.hissAt("شمـــس"), 1e-9)
    }

    // ------------------------------------------------------------------------------------------ the chance
    /** What was heard points at [ms], [nats] above everywhere else. */
    private fun heard(ms: Double, nats: Double) = DoubleArray(2 * half + 1) { k ->
        val x = ((k - half) * LyricsTimingEvidence.LAG_MS - ms) / 90.0
        nats * exp(-0.5 * x * x)
    }
    private fun prior(before: Before, words: Boolean = true, cur: Double = 0.0) = before.logPrior(half, words, cur)
    private fun home(lp: DoubleArray, window: Int) = LyricsTimingEvidence.posterior(DoubleArray(lp.size), lp, window)
    private fun open() = Before(delay = (0..20).map { Likely(-1_000.0 + 100.0 * it, 1.0, 60.0) })

    @Test
    fun aKnownDelayMakesTheLyricsLikelyRight() {
        val known = home(prior(Before()), 5)
        assertTrue("known: ${known.at(0.0)}", known.at(0.0) > 0.7 && abs(known.bestMs) < 40.0)
        val open = home(prior(open()), 5)
        assertTrue("open: ${open.at(0.0)}", open.at(0.0) < 0.25)
        // a song put right before: there, wherever that is
        val kept = home(prior(Before(kept = 0.7), cur = 900.0), 5)
        assertTrue("kept: ${kept.at(920.0)}", kept.at(920.0) > 0.6)
        // the same evidence for an offset says far more when it was likely before
        val lp = prior(Before())
        assertTrue(LyricsTimingEvidence.posterior(heard(0.0, 4.0), lp, 5).best > 0.95)
        assertTrue(LyricsTimingEvidence.posterior(heard(2_000.0, 4.0), lp, 5).at(2_000.0) < 0.5)
    }

    /** beta 16: an offset nobody vouches for is not shown before the song is heard when the lyrics as they are are likelier. */
    @Test
    fun aSongStartsFromTheLikeliestPlace() {
        val known = listOf(Likely(0.0, 1.0, 45.0))
        fun start(cur: Double, kept: Double, words: Boolean = true, delay: List<Likely> = known) =
            LyricsTimingEvidence.startOf(Before(delay = delay, kept = kept), words, cur)
        // his song of 2026-12-22: 1.06 s early by an old offset, the delay known
        assertEquals(0.0, start(1_060.0, 0.35), 0.0)
        assertEquals(0.0, start(450.0, 0.3), 0.0)
        // a guess as likely as not stays, and so does one found by listening
        assertEquals(500.0, start(500.0, 0.65, words = false), 0.0)
        assertEquals(900.0, start(900.0, 0.7), 0.0)
        // near enough already: no move for that
        assertEquals(150.0, start(150.0, 0.3), 0.0)
        // the delay not known: nowhere is likely, so it stays
        assertEquals(450.0, start(450.0, 0.3, delay = open().delay), 0.0)
    }

    // ------------------------------------------------------------------------------------------ shown and kept
    private fun chooser(lp: DoubleArray, t: LyricsTimingEvidence.Terms, cur: Double = 0.0) = Chooser(cur, t, home(lp, t.window))
    /** The kinds given at steps [from]..[to] (a second each) while what was heard is [score]. */
    private fun Chooser.run(lp: DoubleArray, t: LyricsTimingEvidence.Terms, score: DoubleArray, from: Int, to: Int): List<Pair<Int, Kind>> {
        val out = ArrayList<Pair<Int, Kind>>()
        for (s in from..to) {
            val k = step(LyricsTimingEvidence.posterior(score, lp, t.window), s.toDouble()).first
            if (k != Kind.NONE) out.add(s to k)
            if (k == Kind.LOCK || k == Kind.RIGHT) break
        }
        return out
    }

    @Test
    fun aBetterOffsetIsShownThenTakenBackWhenTheEvidenceTurns() {
        val t = LyricsTimingEvidence.TERMS_WORDS
        val lp = prior(open())
        val c = chooser(lp, t)
        // likely enough to show, not to keep: one quiet move, after ten seconds heard and three steps of it
        val some = heard(-700.0, 4.0)
        assertTrue(LyricsTimingEvidence.posterior(some, lp, t.window).best.let { it > t.show && it < t.keep })
        assertEquals(listOf(12 to Kind.SHOW), c.run(lp, t, some, 1, 30))
        assertEquals(-700.0, c.shown, 60.0)
        // the evidence turns to another place: moved there, the same way
        assertEquals(1, c.run(lp, t, heard(300.0, 5.0), 31, 40).count { it.second == Kind.SHOW })
        assertEquals(300.0, c.shown, 60.0)
        assertEquals(2, c.moves.size)
        // each move of a song asks for more than the one before, and there are never more than a few
        for (i in 0 until 40) c.run(lp, t, heard(if (i % 2 == 0) -700.0 else 700.0, 3.6), 41 + 10 * i, 50 + 10 * i)
        assertTrue("${c.moves.size} moves", c.moves.size <= t.moves)
    }

    @Test
    fun aPlaceThatWasLikelyIsHarderToLeaveThanToComeBackTo() {
        for ((words, t) in listOf(true to LyricsTimingEvidence.TERMS_WORDS, false to LyricsTimingEvidence.TERMS_LINES)) {
            // (the delay known: the lyrics are most likely right as they are)
            val lp = prior(Before(), words)
            fun chance(ms: Double, nats: Double) = LyricsTimingEvidence.posterior(heard(ms, nats), lp, t.window).best
            // evidence that makes another place as likely as is enough elsewhere, but not here
            val nats = (0..200).map { it * 0.05 }.first { chance(800.0, it) >= t.show + 0.02 && abs(LyricsTimingEvidence.posterior(heard(800.0, it), lp, t.window).bestMs - 800.0) < 80.0 }
            assertTrue(chance(800.0, nats) < t.leaveShow)
            assertTrue(chooser(lp, t).run(lp, t, heard(800.0, nats), 1, 60).isEmpty())
            // shown there already, far less evidence for the likely place brings it back
            val away = Chooser(0.0, t, home(lp, t.window), 800.0)
            val back = (0..200).map { it * 0.05 }.first { chance(0.0, it) >= t.show + 0.02 }
            assertTrue("back on $back, away on $nats", back < nats / 2)
            assertEquals(Kind.SHOW, away.run(lp, t, heard(0.0, back), 1, 60).first().second)
            assertEquals(0.0, away.shown, 60.0)
        }
    }

    @Test
    fun keptOnlyOnStrongEvidenceHeldForSomeSteps() {
        for ((words, t) in listOf(true to LyricsTimingEvidence.TERMS_WORDS, false to LyricsTimingEvidence.TERMS_LINES)) {
            val lp = prior(open(), words)
            val sure = heard(-700.0, 14.0)
            val got = chooser(lp, t).run(lp, t, sure, 1, 60)
            assertEquals(Kind.LOCK, got.last().second)
            assertEquals((t.keepAfterS + t.keepSteps - 1).toInt(), got.last().first)
            // where the song stands already: confirmed, and nothing moved
            val c = chooser(lp, t, cur = -640.0)
            assertEquals(listOf(Kind.RIGHT), c.run(lp, t, sure, 1, 60).map { it.second })
            assertEquals(-640.0, c.shown, 0.0)
            assertTrue(c.moves.isEmpty())
            // nothing heard that says anything: nothing shown, nothing kept
            assertTrue(chooser(lp, t).run(lp, t, heard(0.0, 0.0), 1, 150).isEmpty())
        }
    }

    @Test
    fun fromWhenOnItWasRight() {
        fun m(s: Double, ms: Double) = LyricsTimingEvidence.Move(s, ms, 0.9)
        assertEquals(0.0, LyricsTimingEvidence.rightFrom(-600.0, emptyList(), -700.0), 0.0)
        assertEquals(21.0, LyricsTimingEvidence.rightFrom(0.0, listOf(m(12.0, 900.0), m(21.0, -650.0), m(30.0, -700.0)), -700.0), 0.0)
        assertTrue(LyricsTimingEvidence.rightFrom(0.0, emptyList(), -700.0).isNaN())
    }
}
