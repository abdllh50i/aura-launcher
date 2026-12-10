package com.abdllh.aura.music.autosync

import org.junit.Test
import java.io.File

/**
 * The harness on the JVM: beta.10's detector and the new one over every cabin rendering of tools/autosync/corpus.py,
 * the table of docs/DEV.md printed and the per-case results written beside the cases. Skipped unless the cases are
 * given: `gradlew testDebugUnitTest --tests '*AutoSyncHarnessTest*' -PautosyncCases=D:\...\cases`.
 */
class AutoSyncHarnessTest {
    @Test
    fun harness() {
        val dir = HarnessCase.dir() ?: return
        val files = HarnessCase.list(dir)
        val limit = System.getProperty("autosync.limit")?.toIntOrNull() ?: Int.MAX_VALUE
        val old = ArrayList<HarnessResult>()
        val oldAll = ArrayList<HarnessResult>()
        val out = StringBuilder()
        for (f in files.take(limit)) {
            val c = HarnessCase.read(f)
            old.add(Beta10Session.run(c, gated = true))
            oldAll.add(Beta10Session.run(c, gated = false))
        }
        out.append(HarnessTable.render("beta.10 as shipped (skips songs that have an offset)", old)).append('\n')
        out.append(HarnessTable.render("beta.10's detector on every case", oldAll)).append('\n')
        println(out)
        File(dir.parentFile, "kotlin-harness.md").writeText(out.toString())
        File(dir.parentFile, "kotlin-old.tsv").writeText(oldAll.joinToString("\n") {
            "${it.case.id}\t${it.locked}\t${it.offsetMs ?: ""}\t${"%.2f".format(java.util.Locale.ROOT, it.atSec)}\t${it.why}"
        })
    }
}
