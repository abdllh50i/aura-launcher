package com.abdllh.aura.music.autosync

import com.abdllh.aura.music.BtCalibration
import com.abdllh.aura.music.Lyrics
import com.abdllh.aura.music.LyricsAutoSyncMath
import com.abdllh.aura.music.LyricsTimingEvidence
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * What he sees, counted (beta 15): the seconds of a song's first minute with the shown lyrics more than 0.3 s off, and of
 * the minute from its first line on (5 s before it; beta 16: in a long intro nothing shows yet), over the worlds of
 * tools/autosync/worlds.py, by the rule as beta 15 shipped it and as it is now. Each song goes through the app's own
 * [LyricsAutoSyncMath.Listener] as [NewSession] drives it; the drives also through what each learns of the Bluetooth delay
 * from one song to the next. Skipped unless a file is given:
 *   gradlew testDebugUnitTest --tests '*AutoSyncWorldsTest*' -PautosyncWorlds=D:\...\worlds_f.json
 */
class AutoSyncWorldsTest {
    private class Song(val id: String, val words: Boolean, val exact: Boolean, val polls: List<Pair<Long, Long>>, val lines: List<Lyrics.Line>, val pcm: ShortArray)

    /**
     * A song as it was shown: the offset at each second, how the listening ended, on what and when, the moves. [first]: the
     * second its first line is 5 s away.
     */
    private class Shown(val at: LongArray, val end: LyricsAutoSyncMath.Kind, val found: Long, val endSec: Double, val moves: Int, val wrongMoves: Int, val first: Int, val steps: String) {
        fun wrongSec(m: Long) = (0 until 60).count { abs(at[it] - m) > TOL }
        /** The same of the 60 s from its first line on. */
        fun wrongSung(m: Long) = (first until minOf(first + 60, at.size)).count { abs(at[it] - m) > TOL }
        /** From when on it was right for good (60: never). */
        fun rightFrom(m: Long) = (59 downTo 0).firstOrNull { abs(at[it] - m) > TOL }?.let { it + 1 } ?: 0
    }

    private fun moved(l: Lyrics.Line, m: Long) = Lyrics.Line(l.ms + m, l.text, l.words?.let { w -> LongArray(w.size) { w[it] + m } },
        l.ends?.let { e -> LongArray(e.size) { if (e[it] < 0) -1L else e[it] + m } }, if (l.endMs < 0) -1L else l.endMs + m)

    private val nanos = AtomicLong()
    private val heardMs = AtomicLong()

    /** [s] heard with its lyrics off by [m] ms, no offset of its own: what is shown over time. */
    private fun listen(s: Song, m: Long, p: LyricsAutoSyncMath.Params, before: LyricsTimingEvidence.Before): Shown {
        val l = LyricsAutoSyncMath.Listener(s.lines.map { moved(it, m) }, 0L, p, before)
        val at = LongArray(SEC)
        val s0 = s.polls[0].first.toInt()
        val first = ((s.lines[0].ms - s.polls[0].second) / 1000 - 5).toInt().coerceIn(0, SEC - 1)
        var fed = 0
        var pi = 0
        var shown = 0L
        var sec = 0
        var moves = 0
        var wrong = 0
        val buf = ShortArray(640)
        val t0 = System.nanoTime()
        fun done(k: LyricsAutoSyncMath.Kind, found: Long): Shown {
            while (sec < SEC) at[sec++] = shown
            nanos.addAndGet(System.nanoTime() - t0)
            heardMs.addAndGet(fed / 16L)
            return Shown(at, k, found, fed / 16000.0, moves, wrong, first, l.chooser.moves.joinToString(";") { "${f1(it.heardS)}:${it.ms.toInt()}" })
        }
        while (s0 + fed < s.pcm.size) {
            val n = minOf(640, s.pcm.size - s0 - fed)
            System.arraycopy(s.pcm, s0 + fed, buf, 0, n)
            l.feed(buf, n)
            fed += n
            while (pi < s.polls.size && s.polls[pi].first - s0 <= fed) {
                l.clock(s.polls[pi].first - s0, s.polls[pi].second)
                pi++
                val d = l.work() ?: continue
                while (sec < SEC && sec < fed / 16000.0) at[sec++] = shown
                if (d.kind == LyricsAutoSyncMath.Kind.NONE) continue
                val to = if (d.kind == LyricsAutoSyncMath.Kind.RIGHT) 0L else d.offsetMs
                if (abs(to - shown) >= 100) { moves++; if (abs(to - m) > TOL) wrong++ }
                shown = to
                if (d.kind != LyricsAutoSyncMath.Kind.SHOW) return done(d.kind, Math.round(d.ev!!.bestMs))
                if (l.heardSec >= p.maxListenS) return done(LyricsAutoSyncMath.Kind.NONE, 0L)
            }
        }
        return done(LyricsAutoSyncMath.Kind.NONE, 0L)
    }

    private class Row(val m: Long, val s: Shown)

    private fun f1(v: Double) = "%.1f".format(Locale.ROOT, v)
    private fun mean(xs: List<Double>) = if (xs.isEmpty()) Double.NaN else xs.average()

    private fun line(name: String, rs: List<Row>): String {
        val need = rs.filter { abs(it.m) > TOL }
        val kept = rs.filter { it.s.end != LyricsAutoSyncMath.Kind.NONE }
        fun offKept(r: Row, tol: Long) = abs(r.s.at.last().let { if (r.s.end == LyricsAutoSyncMath.Kind.RIGHT) 0L else r.s.found } - r.m) > tol
        val right = need.map { it.s.rightFrom(it.m).toDouble() }.sorted()
        fun q(p: Double) = if (right.isEmpty()) "-" else right[((right.size - 1) * p).toInt()].let { if (it >= 60) "over 60" else "%.0f".format(Locale.ROOT, it) }
        val ends = kept.map { it.s.endSec }.sorted()
        return "| $name | ${rs.size} | ${f1(mean(rs.map { it.s.wrongSec(it.m).toDouble() }))} | ${f1(mean(rs.map { it.s.wrongSung(it.m).toDouble() }))} | ${need.size} | ${f1(mean(need.map { it.s.wrongSec(it.m).toDouble() }))} | " +
            "${q(0.5)} / ${q(0.75)} | ${f1(mean(rs.map { it.s.moves.toDouble() }))} | ${f1(100.0 * rs.count { it.s.wrongMoves > 0 } / rs.size)} % | " +
            "${f1(100.0 * kept.size / rs.size)} % | ${if (ends.isEmpty()) "-" else "%.0f".format(Locale.ROOT, ends[ends.size / 2])} | " +
            "${f1(100.0 * kept.count { offKept(it, TOL) } / rs.size)} % | ${f1(100.0 * kept.count { offKept(it, 600L) } / rs.size)} % |\n"
    }

    /** (several files with ; between them) */
    @Test
    fun worlds() {
        System.getProperty("autosync.worlds")?.split(';')?.filter { it.isNotBlank() }?.forEach { worlds(File(it)) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun worlds(file: File) {
        val limit = System.getProperty("autosync.limit")?.toIntOrNull() ?: Int.MAX_VALUE
        val w = MiniJson.parse(file.readText(Charsets.UTF_8)) as Map<String, Any?>
        val raw = w["songs"] as List<Map<String, Any?>>
        fun longs(v: Any?) = (v as List<Number>?)?.let { a -> LongArray(a.size) { a[it].toLong() } }
        fun song(i: Int): Song {
            val m = raw[i]
            return Song(m["id"] as String, m["kind"] == "words", m["clock"] != "module", (m["polls"] as List<List<Number>>).map { it[0].toLong() to it[1].toLong() },
                (m["lines"] as List<Map<String, Any?>>).map { l ->
                    Lyrics.Line((l["ms"] as Number).toLong(), l["text"] as String, longs(l["words"]), longs(l["ends"]), (l["endMs"] as Number?)?.toLong() ?: -1L)
                }, HarnessCase.readWav(File(m["wav"] as String)))
        }
        val pool = Executors.newFixedThreadPool(6)
        fun <T, R> all(xs: List<T>, f: (T) -> R): List<R> = pool.invokeAll(xs.map { x -> Callable { f(x) } }).map { it.get() }
        val rules = listOf("beta 15" to LyricsAutoSyncMath.Params.beta15(), "beta 16" to LyricsAutoSyncMath.Params())
        val out = StringBuilder("# ${file.name}\n\n")
        val head = "| | songs | s wrong of the first 60 | of the 60 from its first line | off by more than 0.3 s | s wrong of those | right for good after s (median / p75) | moves a song | songs with a wrong move | decided | after s | decided wrong (> 0.3 s) | (> 0.6 s) |\n" +
            "|---|---|---|---|---|---|---|---|---|---|---|---|---|\n"

        // ---- one song each
        val singles = (w["singles"] as List<Map<String, Any?>>).take(limit)
        val nothingKnown = LyricsTimingEvidence.Before(BtCalibration.belief(emptyList(), 0L, 350L, "").errors(350L))
        out.append(head)
        val costs = StringBuilder()
        for ((name, p) in rules) {
            nanos.set(0); heardMs.set(0)
            val rows = all(singles) { x ->
                val s = song((x["song"] as Number).toInt())
                val m = (x["off"] as Number).toLong()
                Triple(s.words, x["world"] as String, Row(m, listen(s, m, p, if (x["world"] == "known") LyricsTimingEvidence.Before() else nothingKnown)))
            }
            costs.append("$name: ${f1(nanos.get() / 1e9)} s of one core for ${heardMs.get() / 1000} s heard (${"%.2f".format(Locale.ROOT, nanos.get() / 1e4 / heardMs.get())} %)\n")
            for (words in listOf(true, false)) for (world in listOf("known", "unknown"))
                out.append(line("$name, ${if (words) "word-timed" else "LRC"}, delay $world", rows.filter { it.first == words && it.second == world }.map { it.third }))
            File(file.parentFile, "${file.nameWithoutExtension}-${name.replace(" ", "")}.tsv").writeText(singles.indices.joinToString("\n") { i ->
                val r = rows[i].third
                "${raw[(singles[i]["song"] as Number).toInt()]["id"]}\t${if (rows[i].first) "words" else "lines"}\t${rows[i].second}\t${r.m}\t${r.s.wrongSec(r.m)}\t${r.s.end}\t${r.s.found}\t${f1(r.s.endSec)}\t${r.s.moves}\t${r.s.wrongMoves}\t${r.s.wrongSung(r.m)}\t${r.s.steps}"
            })
        }

        // ---- drives: six songs, one delay
        val drives = (w["drives"] as List<Map<String, Any?>>).take(limit)
        class Step(val wrong: Int, val delayOff: Long)
        val perSong = StringBuilder("\n| six songs in one car, the delay wrong at first | 1st | 2nd | 3rd | 4th | 5th | 6th | all |\n|---|---|---|---|---|---|---|---|\n")
        for ((name, p) in rules) {
            val steps = all(drives) { d ->
                val trueD = (d["true"] as Number).toLong()
                var set = (d["set"] as Number).toLong()
                var source = ""
                val measures = ArrayList<BtCalibration.Measure>()
                val now = 1_800_000_000_000L
                (d["songs"] as List<Map<String, Any?>>).mapIndexed { k, x ->
                    val s = song((x["song"] as Number).toInt())
                    val m = (x["own"] as Number).toLong() + set - (trueD + (x["link"] as Number).toLong())
                    val before = LyricsTimingEvidence.Before(BtCalibration.belief(measures, now, set, source).errors(set))
                    val r = listen(s, m, p, before)
                    if (r.end != LyricsAutoSyncMath.Kind.NONE) {
                        val kind = if (s.words) "words" else "lrc"
                        val dTrue = BtCalibration.implied(set, r.found, 0L)
                        measures.add(BtCalibration.Measure(now, "song$k", dTrue, BtCalibration.weightOf(kind), kind))
                        val to = BtCalibration.change(BtCalibration.belief(measures, now, set, source), set, source)
                        if (to != null) { set = to; source = "ear" }
                    }
                    Step(r.wrongSung(m), abs(set - trueD))
                }
            }
            perSong.append("| $name: s wrong of the 60 from its first line | ${(0 until 6).joinToString(" | ") { k -> f1(steps.map { it[k].wrong.toDouble() }.average()) }} | ${f1(steps.flatten().map { it.wrong.toDouble() }.average())} |\n")
            perSong.append("| $name: the delay set within 0.15 s of the true one after it | ${(0 until 6).joinToString(" | ") { k -> "%.0f %%".format(Locale.ROOT, 100.0 * steps.count { it[k].delayOff <= 150 } / steps.size) }} | |\n")
        }
        pool.shutdown()
        out.append(perSong).append('\n').append(costs)
        println(out)
        File(file.parentFile, "${file.nameWithoutExtension}.md").writeText(out.toString())
    }

    private companion object {
        const val TOL = 300L
        /** The seconds of a song looked at. */
        const val SEC = 120
    }
}
