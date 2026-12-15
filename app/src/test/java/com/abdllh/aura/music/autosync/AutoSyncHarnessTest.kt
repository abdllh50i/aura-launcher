package com.abdllh.aura.music.autosync

import com.abdllh.aura.music.LyricsAutoSyncMath
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The harness on the JVM: beta.10's detector (as it shipped, and on every case), beta.12's rule
 * ([LyricsAutoSyncMath.Params.beta12]) and beta.13's (the app's own) through [NewSession], the app's
 * [LyricsAutoSyncMath.Listener] driven as OnDeviceAudioSync drives it, over every cabin rendering of
 * tools/autosync/corpus.py; the tables of docs/DEV.md (accuracy, and how long each took to decide) are printed and kept
 * beside the cases with the per-case results. Skipped unless the cases are given:
 *   gradlew testDebugUnitTest --tests '*AutoSyncHarnessTest*' -PautosyncCases=D:\...\cases_b
 */
class AutoSyncHarnessTest {
    @Test
    fun harness() {
        val dir = HarnessCase.dir() ?: return
        val files = HarnessCase.list(dir)
        val limit = System.getProperty("autosync.limit")?.toIntOrNull() ?: Int.MAX_VALUE
        val old = ArrayList<HarnessResult>()
        val oldAll = ArrayList<HarnessResult>()
        val b12 = ArrayList<HarnessResult>()
        val new = ArrayList<HarnessResult>()
        val t0 = System.nanoTime()
        var newNanos = 0L
        var b12Nanos = 0L
        var heardSec = 0.0
        var b12Heard = 0.0
        for (f in files.take(limit)) {
            val c = HarnessCase.read(f)
            old.add(Beta10Session.run(c, gated = true))
            oldAll.add(Beta10Session.run(c, gated = false))
            var t = System.nanoTime()
            val r12 = NewSession.run(c, LyricsAutoSyncMath.Params.beta12())
            b12Nanos += System.nanoTime() - t
            b12Heard += r12.atSec
            b12.add(r12)
            t = System.nanoTime()
            val r = NewSession.run(c)
            newNanos += System.nanoTime() - t
            heardSec += r.atSec
            new.add(r)
        }
        val out = StringBuilder()
        out.append(HarnessTable.render("beta.10 as shipped (skips songs that have an offset)", old)).append('\n')
        out.append(HarnessTable.render("beta.10's detector on every case", oldAll)).append('\n')
        out.append(HarnessTable.render("beta.12 (beta.11's rule)", b12)).append('\n')
        out.append(HarnessTable.render("beta.13", new)).append('\n')
        out.append(HarnessTable.times("beta.12, seconds heard to a decision", b12)).append('\n')
        out.append(HarnessTable.times("beta.13, seconds heard to a decision", new)).append('\n')
        out.append(HarnessTable.timesByKind("beta.12 by the lyrics and how far the offset was", b12)).append('\n')
        out.append(HarnessTable.timesByKind("beta.13 by the lyrics and how far the offset was", new)).append('\n')
        for ((name, rs, nanos, heard) in listOf(Quad("beta.12", b12, b12Nanos, b12Heard), Quad("beta.13", new, newNanos, heardSec))) {
            out.append("$name stopped early on ${rs.count { it.confirmed }} confirmations of the current offset " +
                "(${rs.count { it.confirmed && it.case.category == "right" }} of the ${rs.count { it.case.category == "right" }} already-right songs); " +
                "JVM time ${"%.1f".format(Locale.ROOT, nanos / 1e9)} s for ${"%.0f".format(Locale.ROOT, heard)} s heard " +
                "(${"%.2f".format(Locale.ROOT, 100.0 * nanos / 1e9 / heard)} % of one desktop core)\n")
        }
        out.append("total ${(System.nanoTime() - t0) / 1_000_000_000} s\n")
        println(out)
        File(dir.parentFile, "kotlin-harness-${dir.name}.md").writeText(out.toString())
        fun col(n: HarnessResult) = "${n.locked}:${n.offsetMs ?: ""}:${n.confirmed}:${n.why}:${"%.0f".format(Locale.ROOT, n.atSec)}"
        File(dir.parentFile, "kotlin-${dir.name}.tsv").writeText(oldAll.indices.joinToString("\n") { i ->
            val o = oldAll[i]
            val n = new[i]
            "${n.case.id}\t${n.case.category}\t${n.case.lyricsKind}\t${n.case.snrDb}\t${n.case.trueOffsetMs}\t${n.case.curOffsetMs}\t" +
                "b10:${o.locked}:${o.offsetMs ?: ""}\tb12:${col(b12[i])}\tb13:${col(n)}"
        })
    }

    private data class Quad(val name: String, val rs: List<HarnessResult>, val nanos: Long, val heard: Double)
}

/**
 * A case as the app hears it: the microphone's 40 ms buffers from the first poll on, a poll each second (the heard
 * position at that sample), the worker after each poll, at most [LyricsAutoSyncMath.Params.maxListenS] heard.
 */
object NewSession {
    fun run(c: HarnessCase, p: LyricsAutoSyncMath.Params = LyricsAutoSyncMath.Params()): HarnessResult {
        if (c.polls.isEmpty()) return HarnessResult(c, false, null, 0.0, "no clock")
        val l = LyricsAutoSyncMath.Listener(c.lines, c.curOffsetMs, p)
        val s0 = c.polls[0].first.toInt()
        var fed = 0
        var pi = 0
        val chunk = 640
        val buf = ShortArray(chunk)
        while (s0 + fed < c.pcm.size) {
            val n = minOf(chunk, c.pcm.size - s0 - fed)
            System.arraycopy(c.pcm, s0 + fed, buf, 0, n)
            l.feed(buf, n)
            fed += n
            while (pi < c.polls.size && c.polls[pi].first - s0 <= fed) {
                l.clock(c.polls[pi].first - s0, c.polls[pi].second)
                pi++
                val d = l.work()
                val at = fed / 16000.0
                if (d != null) when (d.kind) {
                    LyricsAutoSyncMath.Kind.LOCK -> return HarnessResult(c, true, d.offsetMs, at, d.why)
                    LyricsAutoSyncMath.Kind.RIGHT -> return HarnessResult(c, false, null, at, d.why, confirmed = true)
                    else -> {}
                }
                if (l.heardSec >= p.maxListenS) return HarnessResult(c, false, null, at, "listened out")
            }
        }
        return HarnessResult(c, false, null, fed / 16000.0, "song over")
    }
}
