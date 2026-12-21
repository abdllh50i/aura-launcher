package com.abdllh.aura.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The on-device timing by listening (beta 11, [LyricsAutoSyncMath]): the voice feature on made-up signals, the
 * templates, the matcher on known offsets end to end, the two halves' agreement, and that an offset that is already
 * right is left alone. (The harness's cabin renderings: tools/autosync and AutoSyncHarnessTest.)
 */
class OnDeviceAudioSyncTest {
    private val rate = LyricsAutoSyncMath.RATE

    // ------------------------------------------------------------------------------------------ the front end
    @Test
    fun fftMatchesAPlainDft() {
        val n = 64
        val fft = LyricsAutoSyncMath.Fft(n)
        val x = DoubleArray(n) { sin(0.37 * it) + 0.5 * cos(1.9 * it + 0.2) }
        val re = x.copyOf()
        val im = DoubleArray(n)
        fft.run(re, im)
        for (k in 0 until n) {
            var r = 0.0
            var i = 0.0
            for (t in 0 until n) { r += x[t] * cos(-2 * PI * k * t / n); i += x[t] * sin(-2 * PI * k * t / n) }
            assertEquals(r, re[k], 1e-9)
            assertEquals(i, im[k], 1e-9)
        }
    }

    private fun voxMean(pcm: ShortArray): Double {
        val front = LyricsAutoSyncMath.Front()
        val out = ArrayList<Double>()
        front.feed(pcm, 0, pcm.size) { out.add(it) }
        val mid = out.subList(15, out.size - 15)
        return mid.average()
    }

    private fun shorts(seconds: Double, f: (Double) -> Double): ShortArray {
        var seed = 99L
        return ShortArray((seconds * rate).toInt()) { i ->
            seed = (seed * 1103515245L + 12345L) and 0x7FFFFFFFL
            val noise = 0.003 * ((seed.toDouble() / 0x7FFFFFFF) * 2 - 1)
            (Math.rint((f(i.toDouble() / rate) + noise) * 32767.0)).coerceIn(-32768.0, 32767.0).toInt().toShort()
        }
    }

    @Test
    fun voiceFeatureFollowsAMovingPitchNotAHeldChordOrDrums() {
        val steady = shorts(3.0) { t -> 0.05 * (sin(2 * PI * 220 * t) + sin(2 * PI * 277 * t) + sin(2 * PI * 330 * t)) }
        val pitches = doubleArrayOf(180.0, 220.0, 200.0, 240.0, 190.0, 230.0, 210.0, 250.0, 185.0, 225.0)
        var ph = 0.0
        val sung = shorts(3.0) { t ->
            val f = pitches[(t / 0.3).toInt() % pitches.size] * (1 + 0.01 * sin(2 * PI * 5.5 * t))
            ph += 2 * PI * f / rate
            val env = min(1.0, (t % 0.3) / 0.03) * min(1.0, (0.3 - t % 0.3) / 0.05)
            var v = 0.0
            for (h in 1..8) v += 0.06 / h * sin(h * ph)
            v * env
        }
        val clicks = shorts(3.0) { t -> val k = (t * rate).toInt() % 4000; if (k < 40) 0.3 * (1 - k / 40.0) else 0.0 }
        val vs = voxMean(steady)
        val vg = voxMean(sung)
        val vc = voxMean(clicks)
        assertTrue("singing $vg vs held chord $vs", vg > 1.6 * vs)
        assertTrue("singing $vg vs clicks $vc", vg > 1.6 * vc)
    }

    // ------------------------------------------------------------------------------------------ the templates
    @Test
    fun anLrcLineIsSungAtItsStartAndUnknownAfter() {
        val lines = listOf(Lyrics.Line(10_000L, "first"), Lyrics.Line(16_000L, "second"), Lyrics.Line(25_000L, ""),
            Lyrics.Line(30_000L, "third"))
        val t = LyricsAutoSyncMath.templates(lines, 0.0, 2000)
        fun at(ms: Int) = ms / 20
        // before the first line: known, not sung
        assertEquals(1.0, t.known[at(5_000)], 0.0); assertEquals(0.0, t.mask[at(5_000)], 0.0)
        // its first 1.2 s: sung
        assertEquals(1.0, t.mask[at(10_500)], 0.0); assertEquals(1.0, t.known[at(10_500)], 0.0)
        // later in the line: the LRC does not say
        assertEquals(0.0, t.known[at(13_000)], 0.0)
        // just before the second line (6 s after the first): not sung
        assertEquals(1.0, t.known[at(15_700)], 0.0); assertEquals(0.0, t.mask[at(15_700)], 0.0)
        // after the blank stamp until the third line: not sung
        assertEquals(1.0, t.known[at(27_000)], 0.0); assertEquals(0.0, t.mask[at(27_000)], 0.0)
        // a bump at each sung start, none at the blank one
        assertTrue(t.onsets[at(16_000)] > 0.9)
        assertTrue(t.onsets[at(25_000)] < 0.01)
    }

    @Test
    fun wordTimedLinesAreKnownEverywhere() {
        val lines = listOf(
            Lyrics.Line(10_000L, "a b", longArrayOf(10_000L, 10_600L), longArrayOf(10_400L, 11_300L)),
            Lyrics.Line(14_000L, "c d", longArrayOf(14_000L, 14_500L), longArrayOf(14_400L, 15_000L)))
        val t = LyricsAutoSyncMath.templates(lines, 0.0, 1000)
        assertTrue(t.known.all { it == 1.0 })
        assertEquals(1.0, t.mask[10_200 / 20], 0.0)
        assertEquals(0.0, t.mask[10_500 / 20], 0.0)   // between the two words
        assertEquals(1.0, t.mask[11_000 / 20], 0.0)
        assertEquals(0.0, t.mask[12_500 / 20], 0.0)   // between the lines
    }

    // ------------------------------------------------------------------------------------------ end to end
    /** Sung stretches of a made-up song (ms on the song's clock): irregular lines and gaps. */
    private val sungAt: List<Pair<Long, Long>> = run {
        val out = ArrayList<Pair<Long, Long>>()
        var t = 6_000L
        val lens = longArrayOf(2600, 3100, 2200, 3400, 2800, 1900, 3000, 2500, 3300, 2100, 2700, 3200)
        val gaps = longArrayOf(900, 1500, 700, 1200, 2600, 800, 1100, 1900, 600, 1400, 1000, 4200)
        var k = 0
        while (t < 115_000L) {
            out.add(t to t + lens[k % lens.size])
            t += lens[k % lens.size] + gaps[k % gaps.size]
            k++
        }
        out
    }

    /** What the cabin's microphone hears of it: held chords, the engine, noise, and a voice moving from note to note. */
    private fun cabinSong(seconds: Int, singing: Boolean): ShortArray {
        var seed = 7L
        var ph = 0.0
        val notes = doubleArrayOf(196.0, 220.0, 247.0, 208.0, 233.0, 185.0, 262.0, 214.0)
        val chords = arrayOf(doubleArrayOf(131.0, 165.0, 196.0), doubleArrayOf(147.0, 175.0, 220.0), doubleArrayOf(123.0, 156.0, 185.0))
        return ShortArray(seconds * rate) { i ->
            val t = i.toDouble() / rate
            val ms = (t * 1000).toLong()
            val ch = chords[(t / 4).toInt() % chords.size]
            var v = 0.0
            for (f in ch) { v += 0.03 * sin(2 * PI * f * t); v += 0.012 * sin(2 * PI * 2 * f * t) }
            v += 0.08 * sin(2 * PI * 90 * t)
            seed = (seed * 1103515245L + 12345L) and 0x7FFFFFFFL
            v += 0.01 * ((seed.toDouble() / 0x7FFFFFFF) * 2 - 1)
            if (singing) {
                val line = sungAt.firstOrNull { ms >= it.first && ms < it.second }
                if (line != null) {
                    val u = (ms - line.first) / 1000.0
                    val f = notes[((ms - line.first) / 280 + line.first / 1000).toInt() % notes.size] * (1 + 0.012 * sin(2 * PI * 5.5 * u))
                    ph += 2 * PI * f / rate
                    val syl = (ms - line.first) % 280 / 1000.0
                    val env = min(1.0, syl / 0.03) * min(1.0, (0.28 - syl) / 0.05)
                    for (h in 1..8) v += 0.035 / h * sin(h * ph) * env
                }
            }
            Math.rint(v * 32767.0).coerceIn(-32768.0, 32767.0).toInt().toShort()
        }
    }

    /** The lyrics of the made-up song as a source gives them: each line's start, [offsetMs] off the song's clock. */
    private fun lrc(offsetMs: Long) = sungAt.mapIndexed { i, (a, _) -> Lyrics.Line(a + offsetMs, "line $i") }

    /** A listening as the app runs it: 40 ms buffers, a poll each second, the worker after each poll. */
    private fun listen(pcm: ShortArray, lines: List<Lyrics.Line>, cur: Long): LyricsAutoSyncMath.Decision? {
        val l = LyricsAutoSyncMath.Listener(lines, cur)
        var fed = 0
        var nextPoll = 0
        val chunk = 640
        while (fed < pcm.size) {
            val n = min(chunk, pcm.size - fed)
            l.feed(pcm.copyOfRange(fed, fed + n), n)
            fed += n
            if (fed >= nextPoll) {
                l.clock(fed.toLong(), fed * 1000L / rate)
                nextPoll += rate
                val d = l.work()
                // (beta 15: a quiet move is not the end of it)
                if (d != null && d.kind != LyricsAutoSyncMath.Kind.NONE && d.kind != LyricsAutoSyncMath.Kind.SHOW) return d
            }
        }
        return null
    }

    @Test
    fun locksAKnownOffsetFromTheCabin() {
        val pcm = cabinSong(110, singing = true)
        for (offset in longArrayOf(1_800L, -2_600L)) {
            val d = listen(pcm, lrc(offset), cur = 0L)
            assertNotNull("offset $offset: no decision", d)
            assertEquals(LyricsAutoSyncMath.Kind.LOCK, d!!.kind)
            assertTrue("offset $offset: locked ${d.offsetMs}", abs(d.offsetMs - offset) <= 100L)
        }
    }

    @Test
    fun anOffsetThatIsAlreadyRightIsLeftAlone() {
        val pcm = cabinSong(110, singing = true)
        for (offset in longArrayOf(0L, 1_300L)) {
            val d = listen(pcm, lrc(offset), cur = offset)
            if (d != null) assertNotEquals("offset $offset moved to ${d.offsetMs}", LyricsAutoSyncMath.Kind.LOCK, d.kind)
        }
    }

    @Test
    fun noSingingNoChange() {
        val pcm = cabinSong(110, singing = false)
        val d = listen(pcm, lrc(1_500L), cur = 0L)
        assertTrue("locked on chords and noise: ${d?.offsetMs}", d == null || d.kind != LyricsAutoSyncMath.Kind.LOCK)
    }

    // ------------------------------------------------------------------------------------------ the agreement rule
    /**
     * Blocks whose feature follows the word-timed template moved by [lagEven] (even blocks) and [lagOdd] (odd), [amp]
     * strong over the noise, heard with the song's offset at [cur].
     */
    private fun crafted(lagEven: Double, lagOdd: Double, blocks: Int = 14, amp: Double = 0.6, cur: Long = 0L,
                        p: LyricsAutoSyncMath.Params = LyricsAutoSyncMath.Params()): LyricsAutoSyncMath.Detector {
        val lines = sungAt.mapIndexed { i, (a, b) ->
            val words = LongArray(4) { a + it * (b - a) / 4 }
            val ends = LongArray(4) { a + (it + 1) * (b - a) / 4 - 60 }
            Lyrics.Line(a, "w $i", words, ends)
        }
        val det = LyricsAutoSyncMath.Detector(lines, cur, p)
        val tpl = LyricsAutoSyncMath.templates(lines, -20_000.0, 10_000)
        var seed = 3L
        for (k in 0 until blocks) {
            val lag = if (k % 2 == 0) lagEven else lagOdd
            val song = DoubleArray(LyricsAutoSyncMath.BLOCK) { 4_000.0 + k * 5_000.0 + it * 20.0 }
            val f = DoubleArray(song.size) { i ->
                seed = (seed * 1103515245L + 12345L) and 0x7FFFFFFFL
                val g = tpl.mask[((song[i] + lag + 20_000.0) / 20.0).toInt()]
                amp * g + 0.8 * (seed.toDouble() / 0x7FFFFFFF)
            }
            val r = DoubleArray(song.size) { i -> if (i >= 3) maxOf(0.0, f[i] - f[i - 3]) else 0.0 }
            det.addBlock(f, r, song)
        }
        return det
    }

    @Test
    fun halvesThatDisagreeDoNotLock() {
        val det = crafted(1_200.0, -2_400.0)
        val d = det.decide()
        assertNotEquals(LyricsAutoSyncMath.Kind.LOCK, d.kind)
        assertTrue("even ${d.even?.bestMs}", abs(d.even!!.bestMs - 1_200.0) <= 60.0)
        assertTrue("odd ${d.odd?.bestMs}", abs(d.odd!!.bestMs + 2_400.0) <= 60.0)
    }

    @Test
    fun halvesThatAgreeLock() {
        val det = crafted(1_200.0, 1_200.0)
        val d = det.decide()
        assertEquals(LyricsAutoSyncMath.Kind.LOCK, d.kind)
        assertTrue("locked ${d.offsetMs}", abs(d.offsetMs - 1_200L) <= 40L)
    }

    // ------------------------------------------------------------------ beta 13: faster, with the same care

    /** A near move (the lyrics' own error) locks on evidence that a far move, or beta 12's rule, still waits on. */
    @Test
    fun aNearMoveNeedsLessThanAFarOne() {
        val near = crafted(1_200.0, 1_200.0, blocks = 4, amp = 0.05).decide()
        assertEquals("near: ${near.why} at z ${near.ev?.zBest}", LyricsAutoSyncMath.Kind.LOCK, near.kind)
        assertTrue("locked ${near.offsetMs}", abs(near.offsetMs - 1_200L) <= 40L)
        // the same sound with the song's offset 4.2 s away from it: a far move keeps beta 12's terms
        val far = crafted(1_200.0, 1_200.0, blocks = 4, amp = 0.05, cur = -3_000L).decide()
        assertEquals("far: ${far.why} at z ${far.ev?.zBest}", LyricsAutoSyncMath.Kind.NONE, far.kind)
        val old = crafted(1_200.0, 1_200.0, blocks = 4, amp = 0.05, p = LyricsAutoSyncMath.Params.beta12()).decide()
        assertEquals("beta 12: ${old.why}", LyricsAutoSyncMath.Kind.NONE, old.kind)
    }

    /** The listening as the app runs it: the decisions (heard s, closed blocks, the decision) of every worker step. */
    private fun steps(pcm: ShortArray, lines: List<Lyrics.Line>, cur: Long, p: LyricsAutoSyncMath.Params): List<Triple<Double, Int, LyricsAutoSyncMath.Decision>> {
        val l = LyricsAutoSyncMath.Listener(lines, cur, p)
        val out = ArrayList<Triple<Double, Int, LyricsAutoSyncMath.Decision>>()
        var fed = 0
        var nextPoll = 0
        while (fed < pcm.size) {
            val n = min(640, pcm.size - fed)
            l.feed(pcm.copyOfRange(fed, fed + n), n)
            fed += n
            if (fed >= nextPoll) {
                l.clock(fed.toLong(), fed * 1000L / rate)
                nextPoll += rate
                l.work()?.let { out.add(Triple(fed.toDouble() / rate, l.detector.blocks.size, it)) }
            }
        }
        return out
    }

    /** The made-up song's lyrics with word times (four words a line), [offsetMs] off the song's clock. */
    private fun worded(offsetMs: Long) = sungAt.mapIndexed { i, (a, b) ->
        Lyrics.Line(a + offsetMs, "line $i", LongArray(4) { a + offsetMs + it * (b - a) / 4 },
            LongArray(4) { a + offsetMs + (it + 1) * (b - a) / 4 - 60 })
    }

    /**
     * Beta 13 decides at every step on all that was heard (not only when a 5 s block closes), and a lock stands only once
     * the same one came at two steps in a row: on evidence this strong it comes when beta 12's did (both wait for 20 s
     * heard), at most a step later.
     */
    @Test
    fun decidesAtEveryStepAndHoldsTheLock() {
        val pcm = cabinSong(110, singing = true)
        val new = steps(pcm, worded(1_800L), 0L, LyricsAutoSyncMath.Params.beta14())
        val old = steps(pcm, worded(1_800L), 0L, LyricsAutoSyncMath.Params.beta12())
        // beta 12: one decision per closed block; beta 13: one per step (each second) once frames come
        assertTrue(old.zipWithNext().all { (a, b) -> b.second > a.second })
        assertTrue(new.zipWithNext().count { (a, b) -> b.second == a.second } > new.size / 2)
        val newLock = new.indexOfFirst { it.third.kind == LyricsAutoSyncMath.Kind.LOCK }
        val oldLock = old.first { it.third.kind == LyricsAutoSyncMath.Kind.LOCK }
        assertTrue("beta 13 at ${new[newLock].first} s, beta 12 at ${oldLock.first} s", new[newLock].first <= oldLock.first + 1.0)
        assertTrue("locked ${new[newLock].third.offsetMs}", abs(new[newLock].third.offsetMs - 1_800L) <= 100L)
        // the step before: the same lock, not yet held for two steps
        assertEquals("steady 1/2", new[newLock - 1].third.why)
        // nothing before 15 s heard (750 frames: the front end's 0.3 s behind the samples), however it looks
        assertTrue(new.filter { it.first <= 15.0 }.all { it.third.why == "short" && it.third.ev == null })
        assertTrue(new.any { it.first <= 17.0 && it.third.ev != null })
    }

    /**
     * beta 15: the offset is shown quietly first, and kept only later, on more; the lines stand still in between, and a
     * song that is right already is never moved.
     */
    @Test
    fun showsQuietlyFirstAndKeepsLater() {
        val pcm = cabinSong(110, singing = true)
        val all = steps(pcm, worded(1_800L), 0L, LyricsAutoSyncMath.Params())
        val end = all.indexOfFirst { it.third.kind == LyricsAutoSyncMath.Kind.LOCK }
        val shows = all.take(end).filter { it.third.kind == LyricsAutoSyncMath.Kind.SHOW }
        assertEquals(1, shows.size)
        assertTrue("shown ${shows[0].third.offsetMs}", abs(shows[0].third.offsetMs - 1_800L) <= 150L)
        assertTrue("shown at ${shows[0].first} s, kept at ${all[end].first} s", shows[0].first >= 10.0 && shows[0].first < all[end].first)
        assertTrue("kept ${all[end].third.offsetMs}", abs(all[end].third.offsetMs - 1_800L) <= 100L)
        assertTrue(all[end].third.chance >= 0.985)
        val right = steps(pcm, worded(0L), 0L, LyricsAutoSyncMath.Params())
        assertTrue(right.none { it.third.kind == LyricsAutoSyncMath.Kind.SHOW || it.third.kind == LyricsAutoSyncMath.Kind.LOCK })
        assertTrue(right.any { it.third.kind == LyricsAutoSyncMath.Kind.RIGHT })
    }

    /** An LRC's move keeps beta 12's terms (its lines are good to about a quarter of a second), every second. */
    @Test
    fun anLrcMoveStillLocks() {
        val pcm = cabinSong(110, singing = true)
        val new = steps(pcm, lrc(-2_600L), 0L, LyricsAutoSyncMath.Params())
        val lock = new.first { it.third.kind == LyricsAutoSyncMath.Kind.LOCK }
        assertTrue("locked ${lock.third.offsetMs}", abs(lock.third.offsetMs + 2_600L) <= 100L)
        assertTrue(lock.first >= 20.0)
    }

    @Test
    fun skipsLyricsAlreadyTimedOnTheRecording() {
        assertTrue(LyricsAutoSyncMath.isAlreadyAudioAligned("naghm-cloud"))
        assertTrue(LyricsAutoSyncMath.isAlreadyAudioAligned("aligned"))
        assertTrue(!LyricsAutoSyncMath.isAlreadyAudioAligned("lrclib"))
    }

    // ------------------------------------------------------------------ beta 12: the stretch's clock kept with its samples

    @Test
    fun theStretchClockFollowsTheLastBufferAndStartsAfreshAtAGap() {
        val l = LyricsAutoSyncMath.Listener(lrc(0L), 0L)
        assertEquals(-1L, l.sampleAt(1_000_000_000L))
        val buf = ShortArray(640)
        l.feedAt(buf, 640, 2_000_000_000L)
        assertEquals(640L, l.sampleAt(2_000_000_000L))
        // 40 ms after the last sample was taken: another 640 samples on
        assertEquals(1_280L, l.sampleAt(2_040_000_000L))
        l.gap()
        assertEquals(-1L, l.sampleAt(2_040_000_000L))
        l.feedAt(buf, 640, 3_000_000_000L)
        assertEquals(640L, l.sampleAt(3_000_000_000L))
        l.restart()
        assertEquals(-1L, l.sampleAt(3_000_000_000L))
    }

    /**
     * The app's way: each buffer with the time its last sample was taken on the boot clock (here hours after boot, as
     * on a unit that slept), each poll at that clock's "now", a little after the buffer came.
     */
    @Test
    fun locksThroughTheBootClockAsTheAppFeedsIt() {
        val pcm = cabinSong(110, singing = true)
        val offset = -1_900L
        val l = LyricsAutoSyncMath.Listener(lrc(offset), 0L)
        var t = 9L * 3_600_000_000_000L
        var fed = 0
        var nextPoll = 0
        var d: LyricsAutoSyncMath.Decision? = null
        while (fed < pcm.size && (d == null || d.kind == LyricsAutoSyncMath.Kind.NONE || d.kind == LyricsAutoSyncMath.Kind.SHOW)) {
            val n = min(640, pcm.size - fed)
            t += n * LyricsAutoSyncMath.NS_PER_SAMPLE
            l.feedAt(pcm.copyOfRange(fed, fed + n), n, t)
            fed += n
            if (fed >= nextPoll) {
                val now = t + 17_000_000L
                l.clock(l.sampleAt(now), (fed * 1000L / rate) + 17L)
                nextPoll += rate
                d = l.work()
            }
        }
        assertNotNull("no decision", d)
        assertEquals(LyricsAutoSyncMath.Kind.LOCK, d!!.kind)
        assertTrue("locked ${d.offsetMs}", abs(d.offsetMs - offset) <= 100L)
    }

    /**
     * beta 13: a pause in the middle (the stretch ends at once, nothing is fed while it lasts, the boot clock goes on)
     * keeps what was heard before it: the stretch after it continues the detector, which still finds the offset.
     */
    @Test
    fun aPauseKeepsWhatWasHeardBeforeIt() {
        val pcm = cabinSong(110, singing = true)
        val offset = 1_700L
        val l = LyricsAutoSyncMath.Listener(lrc(offset), 0L)
        var t = 5_000_000_000L
        var fed = 0
        var nextPoll = rate
        var d: LyricsAutoSyncMath.Decision? = null
        var paused = false
        while (fed < pcm.size && (d == null || d.kind == LyricsAutoSyncMath.Kind.NONE || d.kind == LyricsAutoSyncMath.Kind.SHOW)) {
            if (!paused && fed >= rate * 18) {
                l.gap()
                t += 9_000_000_000L
                paused = true
                l.gap()
            }
            val n = min(640, pcm.size - fed)
            t += n * LyricsAutoSyncMath.NS_PER_SAMPLE
            l.feedAt(pcm.copyOfRange(fed, fed + n), n, t)
            fed += n
            if (fed >= nextPoll) {
                l.clock(l.sampleAt(t), fed * 1000L / rate)
                nextPoll += rate
                d = l.work()
            }
        }
        assertEquals("the pause started the detector over", 0, l.restarts)
        assertNotNull("no decision", d)
        assertEquals(LyricsAutoSyncMath.Kind.LOCK, d!!.kind)
        assertTrue("locked ${d.offsetMs}", abs(d.offsetMs - offset) <= 100L)
    }

    /** A seek (the song's clock moved, the sound did not follow it at once) still starts the detector over. */
    @Test
    fun aJumpOfTheSongsClockStartsOver() {
        val pcm = cabinSong(60, singing = true)
        val l = LyricsAutoSyncMath.Listener(lrc(0L), 0L)
        var t = 5_000_000_000L
        var fed = 0
        var nextPoll = rate
        var jump = 0L
        while (fed < pcm.size) {
            if (jump == 0L && fed >= rate * 25) { l.gap(); jump = 7_000L }
            val n = min(640, pcm.size - fed)
            t += n * LyricsAutoSyncMath.NS_PER_SAMPLE
            l.feedAt(pcm.copyOfRange(fed, fed + n), n, t)
            fed += n
            if (fed >= nextPoll) {
                l.clock(l.sampleAt(t), fed * 1000L / rate + jump)
                nextPoll += rate
                l.work()
            }
        }
        assertEquals(1, l.restarts)
    }
}
