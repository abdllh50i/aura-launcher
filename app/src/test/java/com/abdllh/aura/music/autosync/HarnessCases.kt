package com.abdllh.aura.music.autosync

import com.abdllh.aura.music.Lyrics
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The cabin renderings of tools/autosync/corpus.py, read for the JVM: case_NNN.wav (16 kHz mono 16-bit, what the
 * microphone hears from the moment listening starts) and case_NNN.json (the lyrics as a source gives them, the
 * position the app reads every second, the true offset, the offset the app holds). They live outside the
 * repository; the tests that read them are skipped without `-PautosyncCases=<folder>`.
 */
class HarnessCase(
    val id: String,
    val category: String,
    val snrDb: Double,
    val trueOffsetMs: Long,
    val curOffsetMs: Long,
    val lyricsKind: String,
    val clock: String,
    val song: String,
    /** (mic sample, heard position ms) at each poll. */
    val polls: List<Pair<Long, Long>>,
    val lines: List<Lyrics.Line>,
    val pcm: ShortArray
) {
    companion object {
        fun dir(): File? = System.getProperty("autosync.cases")?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isDirectory }

        fun list(dir: File): List<File> =
            (dir.listFiles { f -> f.name.matches(Regex("case_\\d+\\.json")) } ?: emptyArray()).sortedBy { it.name }

        @Suppress("UNCHECKED_CAST")
        fun read(json: File): HarnessCase {
            val m = MiniJson.parse(json.readText(Charsets.UTF_8)) as Map<String, Any?>
            fun num(k: String) = (m[k] as Number).toDouble()
            val polls = (m["polls"] as List<List<Number>>).map { it[0].toLong() to it[1].toLong() }
            val lines = (m["lines"] as List<Map<String, Any?>>).map { l ->
                val words = (l["words"] as List<Number>?)?.map { it.toLong() }?.toLongArray()
                val ends = (l["ends"] as List<Number>?)?.map { it.toLong() }?.toLongArray()
                Lyrics.Line((l["ms"] as Number).toLong(), (l["text"] as String?) ?: "x", words, ends,
                    (l["endMs"] as Number?)?.toLong() ?: -1L)
            }
            val wav = File(json.path.removeSuffix(".json") + ".wav")
            return HarnessCase(m["id"] as String, m["category"] as String, num("snr_db"), num("true_offset_ms").toLong(),
                num("cur_offset_ms").toLong(), m["lyrics_kind"] as String, m["clock"] as String, m["song"] as String,
                polls, lines, readWav(wav))
        }

        /** The samples of a 16-bit mono PCM WAV (its "data" chunk). */
        fun readWav(f: File): ShortArray {
            RandomAccessFile(f, "r").use { r ->
                val b = ByteArray(r.length().toInt())
                r.readFully(b)
                var i = 12
                while (i + 8 <= b.size) {
                    val id = String(b, i, 4, Charsets.US_ASCII)
                    val n = ByteBuffer.wrap(b, i + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    if (id == "data") {
                        val size = minOf(n, b.size - i - 8)
                        val sb = ByteBuffer.wrap(b, i + 8, size).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        return ShortArray(sb.remaining()).also { sb.get(it) }
                    }
                    i += 8 + n
                }
                throw IllegalArgumentException("${f.name}: no data chunk")
            }
        }
    }
}

/** What a detector did with one case. */
class HarnessResult(val case: HarnessCase, val locked: Boolean, val offsetMs: Long?, val atSec: Double, val why: String,
                    val confirmed: Boolean = false)

/** The report's table, by SNR band (markdown). */
object HarnessTable {
    private val bands = listOf(Triple("< 0 dB", -99.0, 0.0), Triple("0-4 dB", 0.0, 4.0), Triple("4-8 dB", 4.0, 8.0),
        Triple("8-12 dB", 8.0, 12.0), Triple("> 12 dB", 12.0, 99.0), Triple("all 0-12 dB", 0.0, 12.0), Triple("all", -99.0, 99.0))

    fun render(title: String, rs: List<HarnessResult>): String {
        val sb = StringBuilder("### $title\n\n")
        sb.append("| SNR band | cases | need a change | locked | lock rate | median err | p90 err | within 150 ms | wrong locks | already right | right changed |\n")
        sb.append("|---|---|---|---|---|---|---|---|---|---|---|\n")
        for ((name, lo, hi) in bands) {
            val b = rs.filter { it.case.snrDb >= lo && it.case.snrDb < hi }
            if (b.isEmpty()) continue
            val need = b.filter { kotlin.math.abs(it.case.trueOffsetMs - it.case.curOffsetMs) >= 300 }
            val locked = b.filter { it.locked }
            val errs = locked.map { kotlin.math.abs(it.offsetMs!! - it.case.trueOffsetMs) }.sorted()
            val wrong = errs.count { it > 300 }
            val right = b.filter { it.case.category == "right" }
            val rightChanged = right.count { it.locked }
            val needLocked = need.count { it.locked }
            fun pct(q: Double) = if (errs.isEmpty()) "-" else "${errs[((errs.size - 1) * q).toInt()]} ms"
            val median = if (errs.isEmpty()) "-" else "${if (errs.size % 2 == 1) errs[errs.size / 2] else (errs[errs.size / 2 - 1] + errs[errs.size / 2]) / 2} ms"
            sb.append("| $name | ${b.size} | ${need.size} | ${locked.size} | ${if (need.isEmpty()) "-" else "${Math.round(100.0 * needLocked / need.size)} %"} | " +
                "$median | ${pct(0.9)} | ${errs.count { it <= 150 }} | $wrong (${"%.1f".format(java.util.Locale.ROOT, 100.0 * wrong / b.size)} %) | ${right.size} | $rightChanged |\n")
        }
        return sb.toString()
    }
}
