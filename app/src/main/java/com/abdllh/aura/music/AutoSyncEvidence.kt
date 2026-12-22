package com.abdllh.aura.music

import com.abdllh.aura.music.LyricsAutoSyncMath.ACF_K
import com.abdllh.aura.music.LyricsAutoSyncMath.FRAME
import com.abdllh.aura.music.LyricsAutoSyncMath.HOP
import com.abdllh.aura.music.LyricsAutoSyncMath.RATE
import com.abdllh.aura.music.LyricsAutoSyncMath.STEP_MS
import java.util.Arrays
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The lyrics' timing by listening, beta 15: what is heard as *evidence*, weighed against what was likely to begin with
 * (pure Kotlin, JVM-tested; tools/autosync/evidence.py is the same in numpy).
 *
 * Up to beta 14 a new offset was shown only when its peak stood so many sigmas above the noise, and nothing was known
 * before the song: on his car lyrics half a second off stayed so for a minute. Two things changed.
 *
 * More is heard in a second ([Ears]: four numbers a frame instead of two): beside the singing voice against the lines'
 * sung parts ([VOX]) and its rises against the starts ([RISE]), new harmonics appearing, bin by bin ([ONSET], against
 * the starts: a new syllable changes every harmonic at once), and the hiss of س ص ش ز ج, s, sh, z against where those
 * letters stand in the lyrics' own words ([HISS], word-timed lyrics only). What beats with the song fits its lyrics
 * almost as well a beat away; where the letters hiss does not.
 *
 * And each lag's evidence is a likelihood: `score(o) = sum over the channels of a r n + b max(z, 0)^2 / 2`, r the
 * correlation at that lag, n the frames heard over Bartlett's q (how many of them are independent), z = r sqrt(n), a
 * and b fitted on the harness's songs so that `exp(score)` is what the sound says for each offset ([Weights]). Times
 * the prior ([prior]: the lyrics are right and only the delay's own uncertainty is between them and the sound, or they
 * are off by themselves) that is a posterior: the chance of every offset. [Chooser] shows and keeps offsets by it.
 */
object LyricsTimingEvidence {
    const val VOX = 0
    const val RISE = 1
    const val ONSET = 2
    const val HISS = 3
    const val PAIRS = 4
    /** The lags are looked at every 40 ms (the peak is refined between them). */
    const val LAG_STEP = 2
    const val LAG_MS = LAG_STEP * STEP_MS
    /** The template's own autocorrelation is taken every 2 s of the places a song may be found at ([LyricsAutoSyncMath.Params.around]). */
    private const val AROUND_STEP = 100

    // ------------------------------------------------------------------------------------------ what is heard
    /** Bands (Hz) whose level is kept beside the voice's bins: the voice's (1..6), and those a hiss fills (8..12). */
    private val EDGES = doubleArrayOf(100.0, 300.0, 450.0, 700.0, 1100.0, 1700.0, 2500.0, 3400.0, 4100.0, 4800.0, 5500.0, 6200.0, 6900.0, 7500.0)

    /** A growing series of numbers. */
    private class Buf {
        private var a = DoubleArray(1024)
        var n = 0
            private set
        fun add(v: Double) { if (n == a.size) a = a.copyOf(2 * n); a[n++] = v }
        operator fun get(i: Int) = a[i]
    }

    /** The median of the last [w] values pushed (as [LyricsAutoSyncMath.median] of them, without sorting them all each time). */
    class RunningMedian(private val w: Int) {
        private val ring = DoubleArray(w)
        private val s = DoubleArray(w)
        private var n = 0
        private var m = 0

        fun push(v: Double): Double {
            if (m == w) {
                val i = Arrays.binarySearch(s, 0, m, ring[n % w])
                System.arraycopy(s, i + 1, s, i, m - i - 1)
                m--
            }
            ring[n % w] = v
            n = if (n == 2 * w - 1) w else n + 1
            var i = Arrays.binarySearch(s, 0, m, v)
            if (i < 0) i = -i - 1
            System.arraycopy(s, i, s, i + 1, m - i)
            s[i] = v
            m++
            return if (m % 2 == 1) s[m / 2] else 0.5 * (s[m / 2 - 1] + s[m / 2])
        }
    }

    /** Raw values in; log(1 + v / their median over the last [w], at least 1) when [w] > 0, smoothed over [k] frames, in [out]. */
    private class Series(w: Int, private val k: Int) {
        private val med = if (w > 0) RunningMedian(w) else null
        private val norm = Buf()
        val out = Buf()
        fun push(v: Double) {
            norm.add(if (med == null) v else ln1p(v / max(1.0, med.push(v))))
            val t = norm.n - 1 - k / 2
            if (t < 0) return
            var s = 0.0
            for (j in max(0, t - k / 2)..t + k / 2) s += norm[j]
            out.add(s / k)
        }
    }

    /**
     * PCM in (any chunk sizes, one stretch of listening), the [PAIRS] numbers of each frame out, in order, [Params.ht] + 2
     * frames after the frame. Not thread-safe: one thread feeds it.
     */
    class Ears(private val p: LyricsAutoSyncMath.Params = LyricsAutoSyncMath.Params()) {
        private val nb = p.hiBin - p.loBin + 1
        private val win = DoubleArray(FRAME) { 0.5 - 0.5 * cos(2.0 * PI * it / FRAME) }
        private val fft = LyricsAutoSyncMath.Fft(FRAME)
        private val re = DoubleArray(FRAME)
        private val im = DoubleArray(FRAME)
        private val buf = ShortArray(FRAME)
        private var filled = 0
        private val w = 2 * p.ht + 1
        /** The last 2 ht + 1 frames' dB: the voice's bins and the bands, rings. */
        private val rows = Array(w) { DoubleArray(nb) }
        private val bands = Array(w) { DoubleArray(EDGES.size - 1) }
        private val bandOf = IntArray(FRAME / 2 + 1) { k ->
            val f = k * RATE.toDouble() / FRAME
            (0 until EDGES.size - 1).firstOrNull { f >= EDGES[it] && f < EDGES[it + 1] } ?: -1
        }
        private val bandN = IntArray(EDGES.size - 1).also { c -> for (b in bandOf) if (b >= 0) c[b]++ }
        private var frames = 0
        private var emitted = 0
        private val colT = DoubleArray(w)
        private val colF = DoubleArray(2 * p.hf + 1)
        /** How far each bin stands out (dB), the last 3 frames; and that averaged over 3 frames, the last 3 of those. */
        private val exc = Array(3) { DoubleArray(nb) }
        private val avg = Array(3) { DoubleArray(nb) }
        private val vox = Series(p.normFrames, p.smooth)
        private val onset = Series(p.normFrames, 3)
        private val hiss = Series(0, 5)
        private var given = 0
        private val row = DoubleArray(PAIRS)

        /** Samples in; the numbers of the frames that became final, in order, to [out] (one array, used again). */
        fun feed(pcm: ShortArray, off: Int, n: Int, out: (DoubleArray) -> Unit) {
            var i = off
            val end = off + n
            while (i < end) {
                val k = min(end - i, FRAME - filled)
                System.arraycopy(pcm, i, buf, filled, k)
                filled += k
                i += k
                if (filled < FRAME) continue
                frame()
                System.arraycopy(buf, HOP, buf, 0, FRAME - HOP)
                filled = FRAME - HOP
                while (emitted + p.ht < frames) stands(emitted++)
                while (given < min(min(vox.out.n, onset.out.n), hiss.out.n)) {
                    val t = given++
                    row[VOX] = vox.out[t]
                    row[RISE] = if (t >= 3) max(0.0, vox.out[t] - vox.out[t - 3]) else 0.0
                    row[ONSET] = onset.out[t]
                    row[HISS] = hiss.out[t]
                    out(row)
                }
            }
        }

        private fun frame() {
            for (j in 0 until FRAME) { re[j] = buf[j] / 32768.0 * win[j]; im[j] = 0.0 }
            fft.run(re, im)
            val r = rows[frames % w]
            val bd = bands[frames % w]
            Arrays.fill(bd, 0.0)
            for (k in 0..FRAME / 2) {
                val pow = re[k] * re[k] + im[k] * im[k]
                if (k >= p.loBin && k <= p.hiBin) r[k - p.loBin] = 10.0 * log10(pow + 1e-10)
                if (bandOf[k] >= 0) bd[bandOf[k]] += pow
            }
            for (b in bd.indices) bd[b] = 10.0 * log10(bd[b] / bandN[b] + 1e-10)
            frames++
        }

        private fun medianOver(ring: Array<DoubleArray>, t: Int, b: Int): Double {
            for (j in 0 until w) colT[j] = ring[(t - p.ht + j).coerceIn(0, frames - 1) % w][b]
            return LyricsAutoSyncMath.median(colT, w)
        }

        /** Frame [t] with its neighbours of [Params.ht] frames on both sides: what stands out of them, and what follows from it. */
        private fun stands(t: Int) {
            val r = rows[t % w]
            val e = exc[t % 3]
            var sum = 0.0
            val wf = 2 * p.hf + 1
            for (b in 0 until nb) {
                for (j in 0 until wf) colF[j] = r[(b - p.hf + j).coerceIn(0, nb - 1)]
                val around = LyricsAutoSyncMath.median(colF, wf)
                e[b] = if (r[b] - around <= p.thrDb) 0.0 else max(0.0, r[b] - max(medianOver(rows, t, b), around) - p.thrDb)
                sum += e[b]
            }
            vox.push(sum)
            // the hiss: the high bands above their own steady level, less what the voice's bands rise
            val bd = bands[t % w]
            var hi = 0.0
            var lo = 0.0
            for (b in 8..12) hi += bd[b] - medianOver(bands, t, b)
            for (b in 1..6) lo += bd[b] - medianOver(bands, t, b)
            hiss.push(ln1p(max(0.0, max(0.0, hi / 5.0) - max(0.0, lo / 6.0))))
            // new harmonics: bins that stand out now where neither they nor their neighbours did two frames ago (of the
            // frame before, whose own average is complete now)
            if (t == 0) return
            val s = t - 1
            val a = avg[s % 3]
            if (s == 0) System.arraycopy(exc[0], 0, a, 0, nb)
            else for (b in 0 until nb) a[b] = (exc[(s - 1) % 3][b] + exc[s % 3][b] + e[b]) / 3.0
            var up = 0.0
            if (s >= 2) {
                val was = avg[(s - 2) % 3]
                for (b in 0 until nb) {
                    var m = was[b]
                    if (b > 0 && was[b - 1] > m) m = was[b - 1]
                    if (b < nb - 1 && was[b + 1] > m) m = was[b + 1]
                    if (a[b] > m) up += a[b] - m
                }
            }
            onset.push(up)
        }
    }

    // ------------------------------------------------------------------------------------------ what the text says
    private const val HISSING_AR = "سصشزثج"
    private const val HISSING_LATIN = "szxj"

    /**
     * Where a word hisses (0..1 of its length), by its letters: س ص ش ز ث ج, s z x j sh ch, a soft c. Counted among its
     * letters only: no Arabic short vowels, no tatweel.
     */
    fun hissAt(word: String): DoubleArray {
        val l = word.filter { it.isLetter() && it != 'ـ' }
        if (l.isEmpty()) return DoubleArray(0)
        val out = ArrayList<Double>(2)
        for (i in l.indices) {
            val c = l[i].lowercaseChar()
            val soft = c == 'c' && i + 1 < l.length && l[i + 1].lowercaseChar() in "ehiy"
            if (c in HISSING_AR || c in HISSING_LATIN || soft) out.add((i + 0.5) / l.length)
        }
        return out.toDoubleArray()
    }

    /**
     * The hiss expected over the lyrics' clock ([n] steps of 20 ms from [t0Ms]): a bump at each hissing letter of the
     * word-timed lines, placed by its share of the word (of the syllable, when the lyrics time them), a little before it
     * (a consonant opens its syllable), wider for a longer word.
     */
    fun hissTemplate(lines: List<Lyrics.Line>, t0Ms: Double, n: Int): DoubleArray {
        val out = DoubleArray(n)
        fun bump(c: Double, sigma: Double) {
            val a = max(floor((c - 3 * sigma - t0Ms) / STEP_MS).toInt(), 0)
            val b = min(ceil((c + 3 * sigma - t0Ms) / STEP_MS).toInt(), n - 1)
            for (i in a..b) { val d = (t0Ms + i * STEP_MS - c) / sigma; out[i] += exp(-0.5 * d * d) }
        }
        fun part(text: String, from: Double, to: Double) {
            val d = max(80.0, to - from)
            for (at in hissAt(text)) bump(from + at * d - 50.0, 45.0 + 0.10 * d)
        }
        for (l in lines) {
            val w = l.words ?: continue
            val k = LyricsAutoSyncMath.wordsOf(l)
            if (k == 0) continue
            val tokens = l.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.size != k) continue
            for (j in 0 until k) {
                val syl = l.syllables?.getOrNull(j)
                if (syl != null && syl.size >= 2) { for (s in syl) part(s.text, s.startMs.toDouble(), s.endMs.toDouble()); continue }
                val end = l.ends?.getOrNull(j)?.takeIf { it > w[j] } ?: w.getOrNull(j + 1)?.takeIf { it > w[j] } ?: (w[j] + 400L)
                part(tokens[j], w[j].toDouble(), end.toDouble())
            }
        }
        return out
    }

    // ------------------------------------------------------------------------------------------ the evidence of every lag
    /**
     * What each channel's correlation is worth, by the lyrics' kind (fitted: tools/autosync, docs/DEV.md). [trust]: all of
     * it taken that much smaller than on the harness's songs, real ones being harder. [lateMs]: how much later than its
     * line's (word's) start a voice is heard to begin: the lag found is that much less than the offset.
     */
    class Weights(val lin: DoubleArray, val quad: DoubleArray, val trust: Double, val lateMs: Double) {
        fun uses(c: Int) = lin[c] != 0.0 || quad[c] != 0.0
    }

    val WORDS = Weights(doubleArrayOf(0.276, 0.0, 0.098, 0.141), doubleArrayOf(0.275, 0.0, 0.442, 0.249), 0.85, 20.0)
    val LINES = Weights(doubleArrayOf(0.221, 0.277, 0.524, 0.0), doubleArrayOf(0.052, 0.0, 0.0, 0.0), 0.8, 135.0)

    /** The sums of a stretch of frames for every lag and channel, and the autocorrelations Bartlett's formula takes. */
    class Sums(val lags: Int) {
        var n = 0
        val s = Array(PAIRS) { Array(6) { DoubleArray(lags) } }
        val acfF = Array(PAIRS) { DoubleArray(ACF_K + 1) }
        val acfG = Array(PAIRS) { DoubleArray(ACF_K + 1) }

        fun add(o: Sums) {
            n += o.n
            for (c in 0 until PAIRS) {
                for (q in 0 until 6) { val a = s[c][q]; val b = o.s[c][q]; for (k in a.indices) a[k] += b[k] }
                for (k in 0..ACF_K) { acfF[c][k] += o.acfF[c][k]; acfG[c][k] += o.acfG[c][k] }
            }
        }
    }

    /**
     * One song's evidence: blocks of frames in ([add] a closed one, [sums] an unfinished one), the score of every lag out
     * ([score]). Index k is the offset `(k - half) * LAG_MS`. Not thread-safe: one worker.
     */
    class Evidence(private val lines: List<Lyrics.Line>, private val p: LyricsAutoSyncMath.Params) {
        val half = p.maxLag / LAG_STEP
        val lags = 2 * half + 1
        val wordTimed: Boolean = LyricsAutoSyncMath.wordTimed(lines)
        private val weights = if (wordTimed) WORDS else LINES
        private var tpl: LyricsAutoSyncMath.Templates? = null
        private var hiss = DoubleArray(0)
        val closed = Sums(lags)
        /** Each closed block's own best offset (ms) and its score. */
        val peaks = ArrayList<DoubleArray>()

        private fun templatesFor(songMs: Double): LyricsAutoSyncMath.Templates {
            tpl?.let { return it }
            val last = max(lines.maxOfOrNull { it.ms.toDouble() } ?: songMs, songMs) + 30_000.0
            val t0 = floor((songMs - p.maxLagMs - 10_000.0) / STEP_MS) * STEP_MS
            val n = ceil((last + p.maxLagMs - t0) / STEP_MS).toInt() + 1
            hiss = if (wordTimed) hissTemplate(lines, t0, n) else DoubleArray(n)
            return LyricsAutoSyncMath.templates(lines, t0, n, p).also { tpl = it }
        }

        /** When each sung line begins (ms), and the stretches of the song heard so far (their start and end, ms). */
        private val starts = lines.filter { LyricsAutoSyncMath.sung(it) }.map { it.ms }
        private val stretches = ArrayList<DoubleArray>()

        /** How many lines began in what was heard, had the song the offset [ms] ([openMs]: the unfinished block's start; [openN] frames). */
        fun linesHeard(ms: Double, openMs: Double = 0.0, openN: Int = 0): Int = starts.count { l ->
            val at = l - ms
            stretches.any { at >= it[0] && at < it[1] } || (at >= openMs && at < openMs + openN * STEP_MS)
        }

        fun add(f: Array<DoubleArray>, songMs: Double, n: Int, near: Double) {
            val b = sums(f, songMs, n, near)
            stretches.add(doubleArrayOf(songMs, songMs + n * STEP_MS))
            closed.add(b)
            scoreOf(b, null)?.let { z -> val k = z.indices.maxByOrNull { z[it] }!!; peaks.add(doubleArrayOf((k - half) * LAG_MS, z[k])) }
        }

        /**
         * The sums of [n] frames 20 ms apart, the first heard at song time [songMs]: [f] their [PAIRS] series. [near]: the
         * offset shown, which the template's own autocorrelation was taken at up to beta 15 (beta 16: all around, [Params.around]).
         */
        fun sums(f: Array<DoubleArray>, songMs: Double, n: Int, near: Double): Sums {
            val t = templatesFor(songMs)
            val out = Sums(lags)
            out.n = n
            val ng = t.mask.size
            // (an offset's lag: that much less, [Weights.lateMs])
            val g0 = Math.rint((songMs - weights.lateMs - t.t0Ms) / STEP_MS).toInt()
            val gNear = Math.rint(near / STEP_MS).toInt()
            val af = DoubleArray(n)
            val ag = DoubleArray(n)
            for (c in 0 until PAIRS) {
                if (!weights.uses(c)) continue
                val x = f[c]
                val g = when (c) { VOX -> t.mask; HISS -> hiss; else -> t.onsets }
                val w = if (c == VOX) t.known else null
                val s = out.s[c]
                for (k in 0 until lags) {
                    val at = g0 + (k - half) * LAG_STEP
                    val from = max(0, -at)
                    val to = min(n, ng - at)
                    var a0 = 0.0; var a1 = 0.0; var a2 = 0.0; var a3 = 0.0; var a4 = 0.0; var a5 = 0.0
                    for (i in from until to) {
                        if (w != null && w[at + i] == 0.0) continue
                        val fv = x[i]
                        val gv = g[at + i]
                        a0 += 1.0; a1 += fv; a2 += fv * fv; a3 += gv; a4 += gv * gv; a5 += fv * gv
                    }
                    s[0][k] = a0; s[1][k] = a1; s[2][k] = a2; s[3][k] = a3; s[4][k] = a4; s[5][k] = a5
                }
                autocorrelation(af, n, out.acfF[c]) { x[it] }
                if (p.around) for (shift in -p.maxLag..p.maxLag step AROUND_STEP) autocorrelation(ag, n, out.acfG[c]) { g[(g0 + shift + it).coerceIn(0, ng - 1)] }
                else autocorrelation(ag, n, out.acfG[c]) { g[(g0 + gNear + it).coerceIn(0, ng - 1)] }
            }
            return out
        }

        /** Added to [into]: the autocorrelation of the [n] values of [at] less their mean ([a]: room for them). */
        private inline fun autocorrelation(a: DoubleArray, n: Int, into: DoubleArray, at: (Int) -> Double) {
            var m = 0.0
            for (i in 0 until n) { a[i] = at(i); m += a[i] }
            m /= n
            for (i in 0 until n) a[i] -= m
            for (k in 0..min(ACF_K, n - 1)) {
                var s = 0.0
                for (i in 0 until n - k) s += a[i] * a[i + k]
                into[k] += s
            }
        }

        /** What was heard says for each lag, in nats (its logarithm), the closed blocks and [open]; null while too little was. */
        fun score(open: Sums? = null): DoubleArray? = scoreOf(closed, open)

        private fun scoreOf(closed: Sums, open: Sums?): DoubleArray? {
            val n = closed.n + (open?.n ?: 0)
            if (n < 100) return null
            val out = DoubleArray(lags)
            for (c in 0 until PAIRS) {
                if (!weights.uses(c)) continue
                var q = 1.0
                val f0 = closed.acfF[c][0] + (open?.acfF?.get(c)?.get(0) ?: 0.0)
                val g0 = closed.acfG[c][0] + (open?.acfG?.get(c)?.get(0) ?: 0.0)
                if (f0 > 1e-12 && g0 > 1e-12) {
                    var s = 0.0
                    for (k in 1..ACF_K) s += (closed.acfF[c][k] + (open?.acfF?.get(c)?.get(k) ?: 0.0)) / f0 *
                        ((closed.acfG[c][k] + (open?.acfG?.get(c)?.get(k) ?: 0.0)) / g0)
                    q = max(1.0, 1.0 + 2.0 * s)
                }
                val ne = n / q
                val a = weights.trust * weights.lin[c] * ne / 10.0
                val b = weights.trust * weights.quad[c] * ne / 2.0
                val s = closed.s[c]
                val o = open?.s?.get(c)
                for (k in 0 until lags) {
                    val sw = s[0][k] + (o?.get(0)?.get(k) ?: 0.0)
                    if (sw <= 50.0) continue
                    val swf = s[1][k] + (o?.get(1)?.get(k) ?: 0.0)
                    val swg = s[3][k] + (o?.get(3)?.get(k) ?: 0.0)
                    val vf = s[2][k] + (o?.get(2)?.get(k) ?: 0.0) - swf * swf / sw
                    val vg = s[4][k] + (o?.get(4)?.get(k) ?: 0.0) - swg * swg / sw
                    if (vf <= 1e-9 || vg <= 1e-9) continue
                    val r = (s[5][k] + (o?.get(5)?.get(k) ?: 0.0) - swf * swg / sw) / sqrt(vf * vg)
                    out[k] += a * r + if (r > 0) b * r * r else 0.0
                }
            }
            return out
        }
    }

    // ------------------------------------------------------------------------------------------ what was likely before
    /**
     * How far lyrics are off by themselves, as a density over ms: near nothing ([near] of them, [nearMs] wide), off on
     * their own (another version of the song, a source's own habit: [off] of them, falling away over [offMs]), or anywhere.
     */
    class Own(val near: Double, val nearMs: Double, val off: Double, val offMs: Double) {
        /** The density at [x] ms from the expected place, the place itself known to [sdMs]. */
        fun at(x: Double, sdMs: Double): Double {
            val s = hypot(nearMs, sdMs)
            val b = hypot(offMs, sdMs)
            return near * exp(-0.5 * (x / s) * (x / s)) / (s * SQRT_2PI) + off * exp(-abs(x) / b) / (2.0 * b) + (1.0 - near - off) / 16_000.0
        }
    }

    private val SQRT_2PI = sqrt(2.0 * PI)
    /** Timed on their words (Apple Music's): mostly right to a tenth of a second. A plain LRC: good to a quarter, off more often. */
    val OWN_WORDS = Own(0.78, 70.0, 0.17, 1000.0)
    val OWN_LINES = Own(0.55, 160.0, 0.37, 1000.0)

    /** What the place of a song's sound is known to: a likely error ([ms]: the delay set minus the true one) and its weight. */
    class Likely(val ms: Double, val weight: Double, val sdMs: Double)

    /**
     * The chance of each offset before anything is heard (logarithms, by lag index of [half]): the lyrics' own error
     * ([own]) about what the delay's error makes of it ([delay]). A song with an offset of its own already ([cur], as
     * against the delay now): [kept] of the chance is there.
     */
    fun prior(half: Int, own: Own, delay: List<Likely>, cur: Double = 0.0, kept: Double = 0.0): DoubleArray {
        val total = delay.sumOf { it.weight }
        return DoubleArray(2 * half + 1) { k ->
            val o = (k - half) * LAG_MS
            var v = 0.0
            for (d in delay) v += d.weight / total * own.at(o - d.ms, d.sdMs)
            if (kept > 0.0) {
                val x = (o - cur) / KEPT_SD_MS
                v = (1.0 - kept) * v + kept * exp(-0.5 * x * x) / (KEPT_SD_MS * SQRT_2PI)
            }
            ln(v)
        }
    }

    /**
     * What was known before a song was heard. [delay]: how far its sound's place may be off ([Likely]; nothing said: an
     * output known to a few hundredths). [kept]: how much of the chance is at the offset it came with
     * ([SyncOrigin.chanceOf]). [exactClock]: its place is known to the millisecond on both sides of a seek (the unit's own
     * file, Naghm). [shown]: what the song shows, when that is not the offset it came with: an earlier listening of the same
     * play had moved it, or it started from somewhere likelier ([startOf]).
     */
    class Before(val delay: List<Likely> = listOf(Likely(0.0, 1.0, 60.0)), val kept: Double = 0.0, val exactClock: Boolean = false,
                 val own: Own? = null, val shown: Double? = null) {
        fun logPrior(half: Int, wordTimed: Boolean, cur: Double): DoubleArray =
            prior(half, own ?: if (wordTimed) OWN_WORDS else OWN_LINES, delay, cur, kept)
    }

    private const val KEPT_SD_MS = 110.0

    /**
     * Where a song that came with the offset [cur] starts from, before any of it is heard (beta 16): there, or at the
     * likeliest place when that is clearly likelier and a move worth making. For an offset nobody vouches for (Naghm's own
     * estimate, an old one): the lines need not show it until the listening has found it wrong.
     */
    fun startOf(before: Before, wordTimed: Boolean, cur: Double): Double {
        val t = if (wordTimed) TERMS_WORDS else TERMS_LINES
        val lp = before.logPrior(LyricsAutoSyncMath.Params().maxLag / LAG_STEP, wordTimed, cur)
        val p = posterior(DoubleArray(lp.size), lp, t.window)
        if (p.best - p.at(cur) < START_GAIN || abs(p.bestMs - cur) < t.moveMs) return cur
        // (the lyrics as they are, when the likeliest place is only the delay's own looseness from there)
        return if (abs(p.bestMs) < BtCalibration.ownLeast(wordTimed)) 0.0 else p.bestMs
    }

    private const val START_GAIN = 0.1

    /** The chance of an offset, summed about each lag ([chance]: within the window), with where it is centred. */
    class Posterior(val p: DoubleArray, val half: Int, window: Int) {
        val chance = DoubleArray(p.size)
        /** The offset (ms) most of the chance lies about, and how much. */
        val bestMs: Double
        val best: Double

        init {
            val c = DoubleArray(p.size + 1)
            for (k in p.indices) c[k + 1] = c[k] + p[k]
            var b = 0
            for (k in p.indices) {
                chance[k] = c[min(p.size, k + window + 1)] - c[max(0, k - window)]
                if (chance[k] > chance[b]) b = k
            }
            best = chance[b]
            var m = 0.0
            for (k in max(0, b - window)..min(p.size - 1, b + window)) m += p[k] * (k - half) * LAG_MS
            bestMs = m / best
        }

        /** The chance of the offset [ms]. */
        fun at(ms: Double): Double = chance[(Math.rint(ms / LAG_MS).toInt() + half).coerceIn(0, p.size - 1)]
    }

    /** The two together: the chance of every offset now. */
    fun posterior(score: DoubleArray, logPrior: DoubleArray, window: Int): Posterior {
        var top = Double.NEGATIVE_INFINITY
        for (k in score.indices) top = max(top, score[k] + logPrior[k])
        val p = DoubleArray(score.size) { exp(score[it] + logPrior[it] - top) }
        val sum = p.sum()
        for (k in p.indices) p[k] /= sum
        return Posterior(p, score.size / 2, window)
    }

    // ------------------------------------------------------------------------------------------ what to show, what to keep
    /**
     * When an offset is shown and when it is kept, by the lyrics' kind (tuned on the harness's songs, docs/DEV.md). A
     * quiet move that turns out wrong looks broken, more than a late right one: they are held to a few songs in a hundred.
     */
    class Terms(
        /** The window an offset's chance is summed in (lags on both sides), and the least move worth making (ms). */
        val window: Int,
        val moveMs: Double,
        /** Shown: this much of the chance about it, and this much more than about the one shown, at this many steps in a row. */
        val show: Double,
        val gain: Double,
        val steps: Int,
        /**
         * The same for leaving a place that was likelier before the song was heard than the new one is (the lyrics as they
         * are, when the Bluetooth delay is known): the more likely it was, the nearer to these. Coming back costs no more.
         */
        val leaveShow: Double,
        val leaveGain: Double,
        val leaveSteps: Int,
        /** ...after each move of a song the rest of the way to certain is halved, and at most this many moves. */
        val moves: Int,
        val again: Double = 0.5,
        /** No move before this much was heard (s). */
        val showAfterS: Double = 6.0,
        /** Kept (and told to Naghm, and counted for the Bluetooth delay): this much of the chance, this long, at this many steps. */
        val keep: Double,
        val keepAfterS: Double,
        val keepSteps: Int,
        /** Kept as a new offset from this far off the song's own (ms); nearer, the song's own is confirmed. */
        val keepMs: Double = 200.0,
        /**
         * Kept only once this many lines were heard to begin (beta 16): after an intro of half a minute the time heard says
         * little, and a line of an LRC is up to a quarter of a second off by itself.
         */
        val keepLines: Int = 0
    )

    val TERMS_WORDS = Terms(window = 5, moveMs = 250.0, show = 0.65, gain = 0.35, steps = 3, leaveShow = 0.75, leaveGain = 0.5, leaveSteps = 4,
        moves = 4, showAfterS = 10.0, keep = 0.985, keepAfterS = 15.0, keepSteps = 3)
    val TERMS_LINES = Terms(window = 7, moveMs = 300.0, show = 0.75, gain = 0.65, steps = 6, leaveShow = 0.85, leaveGain = 0.65, leaveSteps = 7,
        moves = 4, keep = 0.99, keepAfterS = 20.0, keepSteps = 5, keepLines = 4)

    /** A quiet move: [heardS] seconds in, to [ms] (as against the delay at the listening's start), the chance [p] it had. */
    class Move(val heardS: Double, val ms: Double, val p: Double)

    /**
     * From when on (s heard) what showed was right: within 0.3 s of the offset [end] the song was decided on. It began
     * at [first] and went through [moves].
     */
    fun rightFrom(first: Double, moves: List<Move>, end: Double): Double {
        var ok = abs(first - end) <= 300.0
        var at = 0.0
        for (m in moves) {
            val now = abs(m.ms - end) <= 300.0
            if (now && !ok) at = m.heardS
            ok = now
        }
        return if (ok) at else Double.NaN
    }

    /**
     * One song's choice of what to show, a step a second on the posterior: the best offset at once and quietly when it
     * clearly beats the one shown, taken back the same way if the evidence turns; kept only on strong evidence. [cur]:
     * the offset the song came with; [home]: the chance of every offset before it was heard; [shownFirst]: what shows
     * already (a listening of the same play broken off). Not thread-safe: one worker.
     */
    class Chooser(val cur: Double, private val t: Terms, private val home: Posterior, shownFirst: Double = cur) {
        /** The offset shown now. */
        var shown = shownFirst
            private set
        val moves = ArrayList<Move>()
        private var better = 0
        private var betterMs = 0.0
        private var sure = 0
        private var sureMs = 0.0

        /** The decision after [heardS] seconds, [lines] of them begun at the best offset: SHOW (now [shown]), LOCK or RIGHT (the end), or NONE and why. */
        fun step(p: Posterior, heardS: Double, lines: Int = Int.MAX_VALUE): Pair<LyricsAutoSyncMath.Kind, String> {
            if (heardS >= t.keepAfterS && lines >= t.keepLines && p.best >= t.keep) {
                if (sure > 0 && abs(p.bestMs - sureMs) > 200.0) sure = 0
                sure++
                sureMs = p.bestMs
                if (sure >= t.keepSteps) {
                    val right = abs(p.bestMs - cur) < t.keepMs
                    val to = if (right) cur else p.bestMs
                    if (to != shown) moves.add(Move(heardS, to, p.best))
                    shown = to
                    return if (right) LyricsAutoSyncMath.Kind.RIGHT to "confirmed" else LyricsAutoSyncMath.Kind.LOCK to "ok"
                }
            } else sure = 0
            if (heardS < t.showAfterS) return LyricsAutoSyncMath.Kind.NONE to "short"
            // how likely the place shown was before the song was heard: 1 when half the chance or more was there
            val here = home.at(shown)
            val h = if (here > home.at(p.bestMs)) min(1.0, here / 0.5) else 0.0
            var a = 1.0 - (t.show + (t.leaveShow - t.show) * h)
            repeat(moves.size) { a *= t.again }
            val gain = t.gain + (t.leaveGain - t.gain) * h
            val need = Math.rint(t.steps + (t.leaveSteps - t.steps) * h).toInt()
            val want = p.best >= 1.0 - a && p.best - p.at(shown) >= gain && abs(p.bestMs - shown) >= t.moveMs
            if (!want) { better = 0; return LyricsAutoSyncMath.Kind.NONE to (if (sure > 0) "sure $sure/${t.keepSteps}" else "weighing") }
            if (moves.size >= t.moves) return LyricsAutoSyncMath.Kind.NONE to "moved enough"
            if (better > 0 && abs(p.bestMs - betterMs) > 200.0) better = 0
            better++
            betterMs = p.bestMs
            if (better < need) return LyricsAutoSyncMath.Kind.NONE to "better $better/$need"
            better = 0
            shown = p.bestMs
            moves.add(Move(heardS, shown, p.best))
            return LyricsAutoSyncMath.Kind.SHOW to "better"
        }
    }
}
