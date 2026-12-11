package com.abdllh.aura.music.autosync

import com.abdllh.aura.music.LyricsAutoSyncMath
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The harness on the JVM: beta.10's detector (as it shipped, and on every case) and the new one ([NewSession], the
 * app's own [LyricsAutoSyncMath.Listener] driven as OnDeviceAudioSync drives it) over every cabin rendering of
 * tools/autosync/corpus.py; the tables of docs/DEV.md are printed and kept beside the cases with the per-case results.
 * Skipped unless the cases are given:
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
        val new = ArrayList<HarnessResult>()
        val t0 = System.nanoTime()
        var newNanos = 0L
        var heardSec = 0.0
        for (f in files.take(limit)) {
            val c = HarnessCase.read(f)
            old.add(Beta10Session.run(c, gated = true))
            oldAll.add(Beta10Session.run(c, gated = false))
            val t = System.nanoTime()
            val r = NewSession.run(c)
            newNanos += System.nanoTime() - t
            heardSec += r.atSec
            new.add(r)
        }
        val out = StringBuilder()
        out.append(HarnessTable.render("beta.10 as shipped (skips songs that have an offset)", old)).append('\n')
        out.append(HarnessTable.render("beta.10's detector on every case", oldAll)).append('\n')
        out.append(HarnessTable.render("beta.11", new)).append('\n')
        out.append("beta.11 stopped early on ${new.count { it.confirmed }} confirmations of the current offset " +
            "(${new.count { it.confirmed && it.case.category == "right" }} of the ${new.count { it.case.category == "right" }} already-right songs); " +
            "JVM time ${"%.1f".format(Locale.ROOT, newNanos / 1e9)} s for ${"%.0f".format(Locale.ROOT, heardSec)} s heard " +
            "(${"%.2f".format(Locale.ROOT, 100.0 * newNanos / 1e9 / heardSec)} % of one desktop core); total ${(System.nanoTime() - t0) / 1_000_000_000} s\n")
        println(out)
        File(dir.parentFile, "kotlin-harness-${dir.name}.md").writeText(out.toString())
        File(dir.parentFile, "kotlin-${dir.name}.tsv").writeText((oldAll.zip(new)).joinToString("\n") { (o, n) ->
            "${n.case.id}\t${n.case.category}\t${n.case.lyricsKind}\t${n.case.snrDb}\t${n.case.trueOffsetMs}\t${n.case.curOffsetMs}\t" +
                "old:${o.locked}:${o.offsetMs ?: ""}\tnew:${n.locked}:${n.offsetMs ?: ""}:${n.confirmed}:${n.why}:${"%.0f".format(Locale.ROOT, n.atSec)}"
        })
    }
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
