package com.abdllh.aura.music.autosync

import com.abdllh.aura.music.Lyrics
import com.abdllh.aura.music.LyricsAutoSyncMath
import com.abdllh.aura.music.LyricsTimingEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * The Kotlin against tools/autosync/algo_new.py (fixtures.py made src/test/resources/autosync): the front end on a
 * made-up signal both build the same way, and the detector's decision after each block (and with the next one
 * unfinished; and under beta 12's rule) on the feature arrays of three cabin renderings (a word-timed lock, an LRC
 * lock, an offset confirmed). Numbers only: no sound, no lyrics.
 */
class AutoSyncParityTest {
    @Suppress("UNCHECKED_CAST")
    private fun fixture(name: String): Map<String, Any?> {
        val text = javaClass.classLoader!!.getResourceAsStream("autosync/$name")!!.readBytes().toString(Charsets.UTF_8)
        return MiniJson.parse(text) as Map<String, Any?>
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun frontEndMatchesThePrototype() {
        val fx = fixture("front.json")
        val want = (fx["vox"] as List<Number>).map { it.toDouble() }
        val wantS = (fx["smoothed"] as List<Number>).map { it.toDouble() }
        val wantR = (fx["rise"] as List<Number>).map { it.toDouble() }
        val pcm = synth()
        val front = LyricsAutoSyncMath.Front()
        val post = LyricsAutoSyncMath.Post()
        val got = ArrayList<Double>()
        val gotS = ArrayList<Double>()
        val gotR = ArrayList<Double>()
        // (in buffers of 640, as the assistant's microphone gives them)
        var i = 0
        while (i < pcm.size) {
            val n = minOf(640, pcm.size - i)
            front.feed(pcm, i, n) { v -> got.add(v); post.push(v) { s, r -> gotS.add(s); gotR.add(r) } }
            i += n
        }
        assertEquals(want.size, got.size)
        var worst = 0.0
        for (k in want.indices) worst = max(worst, abs(want[k] - got[k]))
        assertTrue("vox differs by $worst", worst < 1e-3)
        assertTrue(gotS.size >= wantS.size)
        for (k in wantS.indices) {
            assertEquals("smoothed $k", wantS[k], gotS[k], 1e-5)
            assertEquals("rise $k", wantR[k], gotR[k], 1e-5)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun lines(fx: Map<String, Any?>): List<Lyrics.Line> = (fx["lines"] as List<Map<String, Any?>>).map { l ->
        Lyrics.Line((l["ms"] as Number).toLong(), "x", (l["words"] as List<Number>?)?.map { it.toLong() }?.toLongArray(),
            (l["ends"] as List<Number>?)?.map { it.toLong() }?.toLongArray(), (l["endMs"] as Number?)?.toLong() ?: -1L)
    }

    private fun check(label: String, e: Map<String, Any?>, d: LyricsAutoSyncMath.Decision) {
        val kind = when (e["kind"]) { "lock" -> LyricsAutoSyncMath.Kind.LOCK; "right" -> LyricsAutoSyncMath.Kind.RIGHT; else -> LyricsAutoSyncMath.Kind.NONE }
        assertEquals("$label (${e["why"]} / ${d.why})", kind, d.kind)
        assertEquals("$label why", e["why"], d.why)
        val best = e["best"] as Number?
        if (best != null) {
            val ev = d.ev!!
            assertEquals("$label best", best.toDouble(), ev.bestMs, 0.5)
            assertEquals("$label z", (e["z"] as Number).toDouble(), ev.zBest, 1e-6 * max(1.0, abs(ev.zBest)))
            assertEquals("$label z2", (e["z2"] as Number).toDouble(), ev.zSecond, 1e-6 * max(1.0, abs(ev.zSecond)))
            assertEquals("$label zc", (e["zc"] as Number).toDouble(), ev.zCur, 1e-6 * max(1.0, abs(ev.zCur)))
        }
    }

    /**
     * Block by block: beta 13's decision after each closed block and, from the 4th on, with the next one unfinished
     * (its first 100 and 175 frames, [LyricsAutoSyncMath.Detector.partial]); and beta 12's rule after each block
     * ([LyricsAutoSyncMath.Params.beta12]).
     */
    @Suppress("UNCHECKED_CAST")
    private fun detectorMatches(name: String) {
        val fx = fixture(name)
        val cur = (fx["cur"] as Number).toLong()
        val det = LyricsAutoSyncMath.Detector(lines(fx), cur, LyricsAutoSyncMath.Params.beta14())
        val old = LyricsAutoSyncMath.Detector(lines(fx), cur, LyricsAutoSyncMath.Params.beta12())
        val blocks = fx["blocks"] as List<Map<String, Any?>>
        val expect = fx["expect"] as List<Map<String, Any?>>
        val expectOld = fx["expect_b12"] as List<Map<String, Any?>>
        val partials = fx["partials"] as List<Map<String, Any?>>
        var checkedPartials = 0
        for ((k, b) in blocks.withIndex()) {
            val f = (b["f"] as List<Number>).map { it.toDouble() }.toDoubleArray()
            val r = (b["r"] as List<Number>).map { it.toDouble() }.toDoubleArray()
            val song0 = (b["song0"] as Number).toDouble()
            val song = DoubleArray(f.size) { song0 + it * LyricsAutoSyncMath.STEP_MS }
            for (e in partials.filter { (it["after"] as Number).toInt() == k }) {
                val m = (e["m"] as Number).toInt()
                val open = det.partial(f.copyOf(m), r.copyOf(m), song.copyOf(m), m)
                check("$name block $k open $m", e, det.decide(open))
                checkedPartials++
            }
            det.addBlock(f, r, song)
            check("$name block $k", expect[k], det.decide())
            old.addBlock(f, r, song)
            check("$name block $k beta 12", expectOld[k], old.decide())
        }
        assertEquals(partials.size, checkedPartials)
    }

    companion object {
        /** fixtures.py's synth(): the same samples, the same LCG. */
        fun synth(seconds: Double = 4.0): ShortArray {
            val n = (seconds * 16000).toInt()
            var seed = 12345L
            return ShortArray(n) { i ->
                val t = i / 16000.0
                var v = 0.04 * sin(2 * PI * 220.0 * t) + 0.03 * sin(2 * PI * 330.0 * t) + 0.02 * sin(2 * PI * 440.0 * t)
                if (t >= 1.0 && t < 2.6) {
                    val u = t - 1.0
                    val ph = 2 * PI * (180.0 * u + 25.0 * u * u - 6.0 / (2 * PI * 5.5) * cos(2 * PI * 5.5 * u))
                    for (h in 1..8) v += 0.05 / h * sin(h * ph)
                }
                if (i % 8000 < 40) v += 0.3 * (1.0 - (i % 8000) / 40.0) * (if ((i / 8000) % 2 == 0) 1 else -1)
                seed = (seed * 1103515245L + 12345L) and 0x7FFFFFFFL
                v += 0.004 * ((seed.toDouble() / 0x7FFFFFFF) * 2.0 - 1.0)
                Math.rint(v * 32767.0).coerceIn(-32768.0, 32767.0).toInt().toShort()
            }
        }
    }

    @Test fun wordTimedLockMatches() = detectorMatches("detector-1.json")
    @Test fun lrcLockMatches() = detectorMatches("detector-2.json")
    @Test fun confirmedOffsetMatches() = detectorMatches("detector-3.json")
}

/**
 * beta 15's rule against its numpy twin (tools/autosync/evidence.py): the four numbers of each frame on the same made-up
 * signal, and on two renderings (a word-timed song, an LRC) the evidence of every lag, the chance and what is shown or
 * kept after each 5 s. Numbers and masked words only.
 */
class EvidenceParityTest {
    @Suppress("UNCHECKED_CAST")
    private fun fixture(name: String) =
        MiniJson.parse(javaClass.classLoader!!.getResourceAsStream("autosync/$name")!!.readBytes().toString(Charsets.UTF_8)) as Map<String, Any?>

    @Test
    @Suppress("UNCHECKED_CAST")
    fun earsHearTheSame() {
        val want = (fixture("ears.json")["rows"] as List<List<Number>>)
        val pcm = AutoSyncParityTest.synth()
        val got = ArrayList<DoubleArray>()
        val ears = LyricsTimingEvidence.Ears()
        var i = 0
        while (i < pcm.size) { val n = minOf(640, pcm.size - i); ears.feed(pcm, i, n) { got.add(it.copyOf()) }; i += n }
        assertEquals(want.size, got.size)
        for (t in want.indices) for (c in 0 until LyricsTimingEvidence.PAIRS)
            assertEquals("frame $t channel $c", want[t][c].toDouble(), got[t][c], 1e-3)
    }

    @Suppress("UNCHECKED_CAST")
    private fun songMatches(name: String, kinds: Set<String>) {
        val fx = fixture(name)
        fun longs(v: Any?) = (v as List<Number>?)?.let { a -> LongArray(a.size) { a[it].toLong() } }
        val lines = (fx["lines"] as List<Map<String, Any?>>).map { l ->
            Lyrics.Line((l["ms"] as Number).toLong(), l["text"] as String, longs(l["words"]), longs(l["ends"]), (l["endMs"] as Number?)?.toLong() ?: -1L)
        }
        val ev = LyricsTimingEvidence.Evidence(lines, LyricsAutoSyncMath.Params())
        assertEquals(fx["kind"] == "words", ev.wordTimed)
        val terms = if (ev.wordTimed) LyricsTimingEvidence.TERMS_WORDS else LyricsTimingEvidence.TERMS_LINES
        val delay = (fx["delay"] as List<List<Number>>).map { LyricsTimingEvidence.Likely(it[0].toDouble(), it[1].toDouble(), it[2].toDouble()) }
        val lp = LyricsTimingEvidence.Before(delay).logPrior(ev.half, ev.wordTimed, 0.0)
        val chooser = LyricsTimingEvidence.Chooser(0.0, terms, LyricsTimingEvidence.posterior(DoubleArray(lp.size), lp, terms.window))
        val seen = HashSet<String>()
        val blocks = fx["blocks"] as List<Map<String, Any?>>
        for ((k, e) in (fx["expect"] as List<Map<String, Any?>>).withIndex()) {
            val f = (blocks[k]["f"] as List<List<Number>>).map { c -> DoubleArray(c.size) { c[it].toDouble() } }.toTypedArray()
            ev.add(f, (blocks[k]["song0"] as Number).toDouble(), f[0].size, chooser.shown)
            val score = ev.score()!!
            for ((j, v) in (e["score"] as List<Number>).withIndex()) assertEquals("$name block $k lag ${j * 20}", v.toDouble(), score[j * 20], 1e-6 * max(1.0, abs(v.toDouble())))
            val post = LyricsTimingEvidence.posterior(score, lp, terms.window)
            assertEquals("$name block $k best", (e["best"] as Number).toDouble(), post.bestMs, 1e-3)
            assertEquals("$name block $k chance", (e["chance"] as Number).toDouble(), post.best, 1e-6)
            val (kind, why) = chooser.step(post, (k + 1) * 5.0, ev.linesHeard(post.bestMs))
            assertEquals("$name block $k ($why)", e["kind"], kind.name.lowercase())
            assertEquals("$name block $k shown", (e["shown"] as Number).toDouble(), chooser.shown, 1e-3)
            seen.add(kind.name.lowercase())
        }
        assertTrue("$name: $seen", seen.containsAll(kinds))
    }

    @Test fun aWordTimedSongIsHeardTheSame() = songMatches("evidence-1.json", setOf("show", "lock"))
    @Test fun anLrcIsHeardTheSame() = songMatches("evidence-2.json", setOf("show", "lock"))
}
