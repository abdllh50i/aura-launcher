package com.abdllh.aura.music

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln1p
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The lyrics' timing by listening, the math (2.0 beta 11; pure Kotlin, JVM-tested). What the car's microphone hears is
 * matched against the lyrics' own times, and the lag that fits best is the song's offset:
 *
 *   `lyric time = heard song time + offset` (the sign of [MusicPanel]'s lyricsOffset and Naghm's)
 *   - positive offset: the lyrics were late (they are moved earlier); negative: they were early.
 *
 * The front end (16 kHz, frames of 512 every 320 samples: 50 a second) keeps the log power of the FFT bins of
 * 300-3400 Hz. The voice feature ([Front]): how far each bin stands above both its own median over the frames 0.24 s
 * before and after it (a held chord, the road, the fan: steady in time) and the median of its neighbours +-125 Hz (a
 * drum, a clap, a door: broad in frequency), summed where that is more than 2 dB. A singer's harmonics move from
 * syllable to syllable and stand above the bins between them; the band's notes hold still and its drums are broad.
 * Then ([Post]) log(1 + vox / its median over the last 10 s), smoothed over 100 ms, and its rise over 60 ms.
 *
 * The templates ([Templates]) on the lyrics' clock, 20 ms a step: where a voice sings, where none does and where the
 * lyrics do not say (word times give it all; an LRC only each line's start), and the starts as bumps.
 *
 * Blocks of 5 s ([Detector]): each maps its frames to the song's clock (the median, over the polls of its stretch of
 * listening, of the heard position minus the microphone's time) and keeps, for every lag in +-8 s, the sums of a
 * weighted Pearson correlation of the feature with the template moved by that lag (and of the rise with the starts).
 * Any set of blocks then gives a lag curve: all of them, the even ones, the odd ones. The noise of a curve comes from
 * Bartlett's formula (the feature's and the template's own autocorrelation), so every lag reads as a z-score.
 *
 * The decision ([Detector.decide]): a new offset only when the peak of all blocks is far above the noise (more so for a
 * far move), alone (no other peak near its height more than 0.4 s away), clearly above the current offset, at least
 * [Params.minMoveMs] from it, and the even blocks and the odd blocks each find it again on their own. The current offset is confirmed when
 * the peak lies within [Params.minMoveMs] of it on the same terms. Nothing here keeps or sends any sound: the frames'
 * numbers are dropped as their block is summed.
 *
 * tools/autosync/algo_new.py is the same in numpy (the harness and the parity fixtures come from it).
 */
object LyricsAutoSyncMath {
    const val RATE = 16_000
    /** One sample's time in ns (62 500 at 16 kHz). */
    const val NS_PER_SAMPLE = 1_000_000_000L / RATE
    const val FRAME = 512
    const val HOP = 320
    const val STEP_MS = 20.0
    /** Frames in a block: 5 s. */
    const val BLOCK = 250
    /** Lags of the autocorrelations in Bartlett's formula: 2 s. */
    const val ACF_K = 100

    /** The tunables, under the harness's names. */
    class Params(
        val loHz: Double = 300.0,
        val hiHz: Double = 3400.0,
        val ht: Int = 12,
        val hf: Int = 4,
        val thrDb: Double = 2.0,
        val normFrames: Int = 500,
        val maxLagMs: Double = 8000.0,
        val minBlocks: Int = 4,
        val maxListenS: Double = 150.0,
        val zLock: Double = 6.0,
        val zSep: Double = 1.5,
        val zGain: Double = 3.0,
        val zHalf: Double = 3.0,
        val agreeMs: Double = 200.0,
        val minMoveMs: Double = 250.0,
        val zConfirm: Double = 5.0,
        /** A far move needs up to this much more z: from [farFromMs] away, all of it [farSpanMs] further. */
        val zFar: Double = 1.5,
        val farFromMs: Double = 1000.0,
        val farSpanMs: Double = 5000.0,
        /** Lyrics with line times only (an LRC: good to about a quarter of a second) need this much more z... */
        val lrcZ: Double = 0.5,
        /** ...and move at least this far. */
        val lrcMinMoveMs: Double = 400.0,
        val wOnset: Double = 0.7,
        val smooth: Int = 5,
        val lrcSigmaMs: Double = 150.0,
        val wordSigmaMs: Double = 60.0,
        val wordWeight: Double = 0.5
    ) {
        val loBin: Int get() = Math.rint(loHz / (RATE.toDouble() / FRAME)).toInt()
        val hiBin: Int get() = Math.rint(hiHz / (RATE.toDouble() / FRAME)).toInt()
        val maxLag: Int get() = Math.rint(maxLagMs / STEP_MS).toInt()
    }

    /** Lyrics already timed on the very recording by listening (Naghm's cloud, the owner's server): not listened to. */
    fun isAlreadyAudioAligned(source: String): Boolean {
        val s = source.lowercase()
        return s.contains("cloud") || s.contains("aligned")
    }

    // ------------------------------------------------------------------------------------------ the FFT
    /** A radix-2 FFT of [n] points (a power of two), in place on re/im. */
    class Fft(private val n: Int) {
        private val cosT = DoubleArray(n / 2) { cos(2.0 * PI * it / n) }
        private val sinT = DoubleArray(n / 2) { -sin(2.0 * PI * it / n) }
        private val rev = IntArray(n).also { r ->
            var bits = 0
            while ((1 shl bits) < n) bits++
            for (i in 0 until n) {
                var x = i
                var y = 0
                for (b in 0 until bits) { y = (y shl 1) or (x and 1); x = x shr 1 }
                r[i] = y
            }
        }

        fun run(re: DoubleArray, im: DoubleArray) {
            for (i in 0 until n) {
                val j = rev[i]
                if (j > i) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            var len = 2
            while (len <= n) {
                val half = len / 2
                val step = n / len
                var i = 0
                while (i < n) {
                    var k = 0
                    for (j in i until i + half) {
                        val wr = cosT[k]
                        val wi = sinT[k]
                        val xr = re[j + half] * wr - im[j + half] * wi
                        val xi = re[j + half] * wi + im[j + half] * wr
                        re[j + half] = re[j] - xr
                        im[j + half] = im[j] - xi
                        re[j] += xr
                        im[j] += xi
                        k += step
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }

    // ------------------------------------------------------------------------------------------ the front end
    /**
     * PCM in (any chunk sizes, from one stretch of listening), the raw voice feature of each frame out, [Params.ht]
     * frames after the frame (its time median needs the frames after it). Not thread-safe: one thread feeds it.
     */
    class Front(private val p: Params = Params()) {
        private val nb = p.hiBin - p.loBin + 1
        private val win = DoubleArray(FRAME) { 0.5 - 0.5 * cos(2.0 * PI * it / FRAME) }
        private val fft = Fft(FRAME)
        private val re = DoubleArray(FRAME)
        private val im = DoubleArray(FRAME)
        private val buf = ShortArray(FRAME)
        private var filled = 0
        /** The last 2 ht + 1 frames' dB rows, a ring. */
        private val rows = Array(2 * p.ht + 1) { DoubleArray(nb) }
        private var frames = 0       // frames made
        private var emitted = 0      // frames whose feature was given out
        private val colT = DoubleArray(2 * p.ht + 1)
        private val colF = DoubleArray(2 * p.hf + 1)
        private val ht = DoubleArray(nb)

        /** Frames made so far (the feature of the first [emittedFrames] of them is out). */
        val framesMade: Int get() = frames
        val emittedFrames: Int get() = emitted

        /** Samples in; the features of frames that became final, in order, to [out]. */
        fun feed(pcm: ShortArray, off: Int, n: Int, out: (Double) -> Unit) {
            var i = off
            val end = off + n
            while (i < end) {
                val k = min(end - i, FRAME - filled)
                System.arraycopy(pcm, i, buf, filled, k)
                filled += k
                i += k
                if (filled == FRAME) {
                    frame()
                    // keep the overlap: the next frame starts HOP samples on
                    System.arraycopy(buf, HOP, buf, 0, FRAME - HOP)
                    filled = FRAME - HOP
                    // the frame ht back is final now (the first ones repeat frame 0 before them)
                    while (emitted + p.ht < frames) out(vox(emitted++))
                }
            }
        }

        private fun frame() {
            for (j in 0 until FRAME) { re[j] = buf[j] / 32768.0 * win[j]; im[j] = 0.0 }
            fft.run(re, im)
            val row = rows[frames % rows.size]
            for (b in 0 until nb) {
                val k = p.loBin + b
                row[b] = 10.0 * log10(re[k] * re[k] + im[k] * im[k] + 1e-10)
            }
            frames++
        }

        /** The feature of frame [t] (frames t - ht .. t + ht are in the ring; before 0, frame 0 stands in). */
        private fun vox(t: Int): Double {
            val w = 2 * p.ht + 1
            for (b in 0 until nb) {
                for (j in 0 until w) {
                    val f = (t - p.ht + j).coerceIn(0, frames - 1)
                    colT[j] = rows[f % rows.size][b]
                }
                ht[b] = median(colT, w)
            }
            val row = rows[t % rows.size]
            var sum = 0.0
            val wf = 2 * p.hf + 1
            for (b in 0 until nb) {
                for (j in 0 until wf) colF[j] = row[(b - p.hf + j).coerceIn(0, nb - 1)]
                val pf = median(colF, wf)
                val e = row[b] - max(ht[b], pf) - p.thrDb
                if (e > 0) sum += e
            }
            return sum
        }
    }

    /** The median of a[0 until n] (sorted in place; for an even n the mean of the middle two, as numpy). */
    fun median(a: DoubleArray, n: Int): Double {
        // insertion sort: n is 9, 25 or at most a few hundred
        for (i in 1 until n) {
            val v = a[i]
            var j = i - 1
            while (j >= 0 && a[j] > v) { a[j + 1] = a[j]; j-- }
            a[j + 1] = v
        }
        return if (n % 2 == 1) a[n / 2] else 0.5 * (a[n / 2 - 1] + a[n / 2])
    }

    /**
     * The raw feature in, the two series the blocks use out: log(1 + v / m) with m the median of the last
     * [Params.normFrames] values (at least 1), smoothed over [Params.smooth] frames centred (zeros before the first),
     * and its rise over 3 frames. A value comes out [Params.smooth] / 2 frames after its frame.
     */
    class Post(private val p: Params = Params()) {
        private val last = DoubleArray(p.normFrames)
        private var count = 0
        private val scratch = DoubleArray(p.normFrames)
        private val norm = ArrayList<Double>()
        private val sm = ArrayList<Double>()
        private val half = p.smooth / 2

        fun push(v: Double, out: (Double, Double) -> Unit) {
            last[count % last.size] = v
            count++
            val k = min(count, last.size)
            for (i in 0 until k) scratch[i] = last[(count - k + i) % last.size]
            val m = max(1.0, median(scratch, k))
            norm.add(ln1p(v / m))
            // the smoothed value of frame t = count - 1 - half, now that frame t + half is in
            val t = norm.size - 1 - half
            if (t >= 0) {
                var s = 0.0
                for (j in t - half..t + half) if (j >= 0) s += norm[j]
                val smoothed = s / p.smooth
                sm.add(smoothed)
                val r = if (t >= 3) max(0.0, smoothed - sm[t - 3]) else 0.0
                out(smoothed, r)
            }
        }
    }

    // ------------------------------------------------------------------------------------------ the templates
    /** The lyrics as templates, [n] steps of 20 ms from [t0Ms]. */
    class Templates(val t0Ms: Double, val mask: DoubleArray, val known: DoubleArray, val onsets: DoubleArray)

    private fun sung(l: Lyrics.Line): Boolean {
        val t = l.text.trim()
        return !(t.isEmpty() || t == "♪" || t == "♫" || t == "..." || t == "•••")
    }

    /**
     * Word-timed lyrics (90 % of the sung lines with word times): every word is sung from its start to its end and
     * nothing else in the song is (all known), except around a line without word times, which is taken as below.
     * Line-timed lyrics (an LRC: a start each): sung from the start for up to 1.2 s (to 0.4 s before the next line of
     * any kind), or to the line's own end when the source gives one (and not sung from 150 ms after it to the next
     * line); not sung before the first line, in the 0.4 s before a start when the line before began 1.5 s earlier or
     * more, and after a blank line (an LRC's "end of singing" stamp) until the next sung line; unknown elsewhere.
     */
    fun templates(lines: List<Lyrics.Line>, t0Ms: Double, n: Int, p: Params = Params()): Templates {
        val mask = DoubleArray(n)
        val known = DoubleArray(n)
        val ons = DoubleArray(n)
        val all = lines.sortedBy { it.ms }
        val ls = all.filter { sung(it) }
        if (ls.isEmpty()) return Templates(t0Ms, mask, known, ons)

        fun gauss(c: Double, sigma: Double, w: Double) {
            val a = max(floor((c - 3 * sigma - t0Ms) / STEP_MS).toInt(), 0)
            val b = min(ceil((c + 3 * sigma - t0Ms) / STEP_MS).toInt(), n - 1)
            for (i in a..b) {
                val d = (t0Ms + i * STEP_MS - c) / sigma
                ons[i] += w * exp(-0.5 * d * d)
            }
        }
        fun from(aMs: Double) = max(ceil((aMs - t0Ms) / STEP_MS).toInt(), 0)
        fun to(bMs: Double) = min(ceil((bMs - t0Ms) / STEP_MS).toInt(), n)
        fun span(aMs: Double, bMs: Double, sungHere: Boolean) {
            for (i in from(aMs) until to(bMs)) {
                if (sungHere) { mask[i] = 1.0; known[i] = 1.0 } else if (mask[i] == 0.0) known[i] = 1.0
            }
        }
        fun unknown(aMs: Double, bMs: Double) {
            for (i in from(aMs) until to(bMs)) if (mask[i] == 0.0) known[i] = 0.0
        }

        val withWords = ls.count { it.words != null && it.words.isNotEmpty() }
        val wordMode = withWords >= 0.9 * ls.size
        if (wordMode) known.fill(1.0)
        for ((i, l) in ls.withIndex()) {
            val start = l.ms.toDouble()
            val nxt = if (i + 1 < ls.size) ls[i + 1].ms.toDouble() else start + 6000.0
            val later = all.firstOrNull { it.ms > l.ms }
            val nextAny = later?.ms?.toDouble() ?: (start + 6000.0)
            val blankNext = later != null && !sung(later)
            val prevAny = all.lastOrNull { it.ms < l.ms }?.ms?.toDouble()
            val words = if (wordMode) l.words?.takeIf { it.isNotEmpty() } else null
            if (words != null) {
                val ends = l.ends
                for (j in words.indices) {
                    val w = words[j].toDouble()
                    val e = if (ends != null && j < ends.size && ends[j] > words[j]) ends[j].toDouble()
                        else if (j + 1 < words.size) words[j + 1].toDouble() else w + 400.0
                    span(w, min(e, nxt), true)
                    if (j > 0) gauss(w, p.wordSigmaMs, p.wordWeight)
                }
                gauss(start, p.wordSigmaMs, 1.0)
                continue
            }
            if (wordMode) unknown(start - 400.0, nxt)
            val end = l.endMs.toDouble()
            if (end > start + 200.0) {
                span(start + 60.0, end - 60.0, true)
                if (nxt - end >= 500.0) span(end + 150.0, nxt - 150.0, false)
            } else {
                val sure = min(1200.0, nextAny - start - 400.0)
                if (sure >= 200.0) span(start + 60.0, start + sure, true)
                if (blankNext && nxt - nextAny >= 500.0) span(nextAny + 150.0, nxt - 150.0, false)
            }
            if (prevAny == null) span(start - 60_000.0, start - 400.0, false)
            else if (start - prevAny >= 1500.0) span(start - 400.0, start - 100.0, false)
            gauss(start, p.lrcSigmaMs, 1.0)
        }
        return Templates(t0Ms, mask, known, ons)
    }

    // ------------------------------------------------------------------------------------------ blocks and curves
    /** A block's sums: per pair (0: feature and sung mask, 1: rise and onsets) and lag, Σw Σwf Σwf² Σwg Σwg² Σwfg. */
    class Block(nLags: Int) {
        var n = 0
        val s = Array(2) { Array(6) { DoubleArray(nLags) } }
        val acfF = Array(2) { DoubleArray(ACF_K + 1) }
        val acfG = Array(2) { DoubleArray(ACF_K + 1) }
        /** This block's own peak (ms) and its z, for the diagnostics. */
        var peakMs = Double.NaN
        var peakZ = Double.NaN
        var songMs = 0.0
    }

    /** What the curve of a set of blocks says. */
    class Evidence(val bestMs: Double, val zBest: Double, val zSecond: Double, val zCur: Double, val secondMs: Double)

    enum class Kind { NONE, LOCK, RIGHT }

    /** A decision and what it was made from (diagnostics take it as it is). */
    class Decision(
        val kind: Kind,
        val why: String,
        val offsetMs: Long,
        val ev: Evidence?,
        val even: Evidence?,
        val odd: Evidence?,
        val blocks: Int
    )

    /**
     * The blocks of one song's listening and the decisions. [cur]: the offset the song has now. Not thread-safe:
     * one worker adds blocks and decides.
     */
    class Detector(private val lines: List<Lyrics.Line>, val cur: Long, private val p: Params = Params()) {
        private val maxLag = p.maxLag
        val nLags = 2 * maxLag + 1
        val blocks = ArrayList<Block>()
        private var tpl: Templates? = null
        private val curL = (Math.rint(cur / STEP_MS).toInt()).coerceIn(-maxLag, maxLag)
        /** Word-timed lyrics as the templates take them (90 % of the sung lines with word times). */
        val wordTimed: Boolean = lines.filter { sung(it) }.let { sl ->
            sl.isNotEmpty() && sl.count { it.words != null && it.words.isNotEmpty() } >= 0.9 * sl.size
        }

        val templates: Templates? get() = tpl

        private fun templatesFor(songMs: Double): Templates {
            tpl?.let { return it }
            val last = max(lines.maxOfOrNull { it.ms.toDouble() } ?: songMs, songMs) + 30_000.0
            val t0 = floor((songMs - p.maxLagMs - 10_000.0) / STEP_MS) * STEP_MS
            val n = ceil((last + p.maxLagMs - t0) / STEP_MS).toInt() + 1
            return templates(lines, t0, n, p).also { tpl = it }
        }

        /** A block of frames: the feature, its rise and each frame's song time (ms). */
        fun addBlock(fMask: DoubleArray, fOn: DoubleArray, songMs: DoubleArray, n: Int = songMs.size): Block {
            val t = templatesFor(songMs[0])
            val b = Block(nLags)
            b.n = n
            b.songMs = songMs[0]
            val ng = t.mask.size
            val gi = IntArray(n) { Math.rint((songMs[it] - t.t0Ms) / STEP_MS).toInt() }
            val fs = arrayOf(fMask, fOn)
            val gs = arrayOf(t.mask, t.onsets)
            for (c in 0..1) {
                val f = fs[c]
                val g = gs[c]
                val w = if (c == 0) t.known else null
                val sw = b.s[c][0]; val swf = b.s[c][1]; val swff = b.s[c][2]
                val swg = b.s[c][3]; val swgg = b.s[c][4]; val swfg = b.s[c][5]
                for (k in 0 until nLags) {
                    val lag = k - maxLag
                    var a0 = 0.0; var a1 = 0.0; var a2 = 0.0; var a3 = 0.0; var a4 = 0.0; var a5 = 0.0
                    for (i in 0 until n) {
                        val ix = gi[i] + lag
                        if (ix < 0 || ix >= ng) continue
                        val ww = if (w == null) 1.0 else w[ix]
                        if (ww == 0.0) continue
                        val fv = f[i]
                        val gv = g[ix]
                        val wf = ww * fv
                        a0 += ww; a1 += wf; a2 += wf * fv; a3 += ww * gv; a4 += ww * gv * gv; a5 += wf * gv
                    }
                    sw[k] = a0; swf[k] = a1; swff[k] = a2; swg[k] = a3; swgg[k] = a4; swfg[k] = a5
                }
                // the autocorrelation sums about the block's own means (the template at the current offset)
                var mf = 0.0
                var mg = 0.0
                val gz = DoubleArray(n)
                for (i in 0 until n) {
                    mf += f[i]
                    gz[i] = g[(gi[i] + curL).coerceIn(0, ng - 1)]
                    mg += gz[i]
                }
                mf /= n
                mg /= n
                for (k in 0..ACF_K) {
                    if (k >= n) break
                    var af = 0.0
                    var ag = 0.0
                    for (i in 0 until n - k) {
                        af += (f[i] - mf) * (f[i + k] - mf)
                        ag += (gz[i] - mg) * (gz[i + k] - mg)
                    }
                    b.acfF[c][k] = af
                    b.acfG[c][k] = ag
                }
            }
            blocks.add(b)
            curve(listOf(b))?.let { z ->
                val k = argmax(z)
                b.peakMs = (k - maxLag) * STEP_MS
                b.peakZ = z[k]
            }
            return b
        }

        /** The z-score of every lag for a set of blocks (null when they hold too little). */
        fun curve(set: List<Block>): DoubleArray? {
            if (set.isEmpty()) return null
            val n = set.sumOf { it.n }
            if (n < 100) return null
            val wts = doubleArrayOf(1.0, p.wOnset)
            val sc = DoubleArray(nLags)
            var variance = 0.0
            for (c in 0..1) {
                for (k in 0 until nLags) {
                    var sw = 0.0; var swf = 0.0; var swff = 0.0; var swg = 0.0; var swgg = 0.0; var swfg = 0.0
                    for (b in set) {
                        val s = b.s[c]
                        sw += s[0][k]; swf += s[1][k]; swff += s[2][k]; swg += s[3][k]; swgg += s[4][k]; swfg += s[5][k]
                    }
                    if (sw <= 50.0) continue
                    val vf = swff - swf * swf / sw
                    val vg = swgg - swg * swg / sw
                    if (vf <= 1e-9 || vg <= 1e-9) continue
                    sc[k] += wts[c] * (swfg - swf * swg / sw) / sqrt(vf * vg)
                }
                val af = DoubleArray(ACF_K + 1)
                val ag = DoubleArray(ACF_K + 1)
                for (b in set) for (k in 0..ACF_K) { af[k] += b.acfF[c][k]; ag[k] += b.acfG[c][k] }
                var q = 1.0
                if (af[0] > 1e-12 && ag[0] > 1e-12) {
                    var s = 0.0
                    for (k in 1..ACF_K) s += (af[k] / af[0]) * (ag[k] / ag[0])
                    q = 1.0 + 2.0 * s
                }
                variance += wts[c] * wts[c] * max(q, 1.0) / n
            }
            val sd = sqrt(variance)
            for (k in 0 until nLags) sc[k] /= sd
            return sc
        }

        fun evidence(set: List<Block> = blocks): Evidence? {
            val z = curve(set) ?: return null
            val k = argmax(z)
            val best = (refine(z, k) - maxLag) * STEP_MS
            var second = Double.NEGATIVE_INFINITY
            var secondK = -1
            for (j in 0 until nLags) {
                if (abs(j - k) * STEP_MS > 400.0 && z[j] > second) { second = z[j]; secondK = j }
            }
            if (secondK < 0) second = -9.0
            return Evidence(best, z[k], second, z[curL + maxLag], if (secondK >= 0) (secondK - maxLag) * STEP_MS else Double.NaN)
        }

        fun decide(): Decision {
            if (blocks.size < p.minBlocks) return Decision(Kind.NONE, "short", cur, null, null, null, blocks.size)
            val ev = evidence() ?: return Decision(Kind.NONE, "short", cur, null, null, null, blocks.size)
            val even = evidence(blocks.filterIndexed { i, _ -> i % 2 == 0 })
            val odd = evidence(blocks.filterIndexed { i, _ -> i % 2 == 1 })
            val agree = listOf(even, odd).all { h -> h != null && abs(h.bestMs - ev.bestMs) <= p.agreeMs && h.zBest >= p.zHalf }
            val sep = ev.zBest - ev.zSecond
            val move = abs(ev.bestMs - cur)
            fun d(kind: Kind, why: String) = Decision(kind, why, if (kind == Kind.LOCK) Math.rint(ev.bestMs).toLong() else cur,
                ev, even, odd, blocks.size)
            // (an LRC's lines are only good to about a quarter of a second: no smaller move from them, more evidence)
            val minMove = if (wordTimed) p.minMoveMs else max(p.minMoveMs, p.lrcMinMoveMs)
            val zLock = if (wordTimed) p.zLock else p.zLock + p.lrcZ
            if (move < minMove) {
                return if (ev.zBest >= p.zConfirm && agree && sep >= p.zSep) d(Kind.RIGHT, "confirmed")
                else d(Kind.NONE, "near the current")
            }
            val need = zLock + p.zFar * ((move - p.farFromMs) / p.farSpanMs).coerceIn(0.0, 1.0)
            if (ev.zBest < need) return d(Kind.NONE, "weak")
            if (sep < p.zSep) return d(Kind.NONE, "second peak")
            if (ev.zBest - ev.zCur < p.zGain) return d(Kind.NONE, "no gain")
            if (!agree) return d(Kind.NONE, "halves disagree")
            return d(Kind.LOCK, "ok")
        }
    }

    private fun argmax(z: DoubleArray): Int {
        var k = 0
        for (j in 1 until z.size) if (z[j] > z[k]) k = j
        return k
    }

    /** The peak's position (in steps) by a parabola through it and its neighbours. */
    fun refine(y: DoubleArray, k: Int): Double {
        if (k > 0 && k < y.size - 1) {
            val d = y[k - 1] - 2 * y[k] + y[k + 1]
            if (abs(d) > 1e-12) return k + (0.5 * (y[k - 1] - y[k + 1]) / d).coerceIn(-0.5, 0.5)
        }
        return k.toDouble()
    }

    /**
     * Which sample of a stretch is heard from the speakers at [nowNs] (elapsedRealtimeNanos): from the recording's own
     * timestamp (sample [tsFrame] was taken at [tsNs]) when there is one, else from the last buffer's arrival ([count]
     * samples had come at [lastAtNs]). [aheadMs]: how far the samples are ahead of the speakers (the system's own copy
     * is taken at the mixer, the output's latency before the speakers; the microphone's are not ahead: 0).
     */
    fun sampleHeardAt(nowNs: Long, tsFrame: Long, tsNs: Long, count: Long, lastAtNs: Long, aheadMs: Int = 0): Long {
        val t = nowNs - aheadMs * 1_000_000L
        // (it may be before the stretch's first sample: the clock's offset is worked out all the same, never clamped,
        // which would read as a jump of the song's clock)
        return when {
            tsFrame >= 0 -> tsFrame + (t - tsNs) / 62_500L
            lastAtNs > 0 -> count + (t - lastAtNs) / 62_500L
            else -> count - aheadMs * 16L
        }
    }

    // ------------------------------------------------------------------------------------------ a listening
    /**
     * One song's listening, without Android: samples in ([feed], the microphone's thread), the clock ([clock], each
     * second: how many samples had come and where the song was heard then), and on a worker [work] closes the blocks
     * whose frames are final and decides. A stretch of listening ends with [gap] (the microphone was lent, the song
     * paused): the next starts its frames afresh; one whose clock does not continue the last starts all over
     * ([restarts]), as a seek or a new reading of the phone's clock may have moved the offset itself.
     */
    class Listener(val lines: List<Lyrics.Line>, val cur: Long, val p: Params = Params()) {
        var detector = Detector(lines, cur, p)
            private set
        private var front = Front(p)
        private var post = Post(p)
        private val lock = Any()
        /** PCM waiting for the worker (the microphone's thread only copies). */
        private var pending = ShortArray(RATE * 4)
        private var pendingN = 0
        /** Samples fed in this stretch (pending included). */
        private var fedTotal = 0L
        /** This stretch's clock: (sample, heard ms) of each poll. */
        private val polls = ArrayList<Pair<Long, Long>>()
        /** The clock's offset (heard ms - sample ms) of the stretch before, to see whether this one continues it. */
        private var lastB = Double.NaN
        private val blockF = DoubleArray(BLOCK)
        private val blockR = DoubleArray(BLOCK)
        private var inBlock = 0
        private var blockFirstFrame = 0
        private var frameOut = 0
        var restarts = 0
            private set
        /**
         * The stretch's number (under [lock]): [gap] and [restart] come on the main thread while the worker may be in
         * [work], so they only count it up, and the worker starts its own state afresh (front end, block, and for a
         * restart the detector) when it sees a new number; a block it was closing as the stretch ended is dropped.
         */
        private var generation = 0
        private var restartPending = false
        /** The stretch the worker's own state belongs to (worker only). */
        private var workerGen = 0
        /** Seconds of sound worked on, over all stretches. */
        @Volatile var heardSec = 0.0
            private set
        /** The level of what was heard (dBFS, RMS of the last stretch). */
        private var sumSq = 0.0
        private var sumN = 0L
        var lastDecision: Decision? = null
            private set
        /** The decisions' history in short, for the diagnostics. */
        val history = ArrayList<Decision>()

        /** The microphone's samples (any thread; returns at once). */
        fun feed(pcm: ShortArray, n: Int) {
            if (n <= 0) return
            synchronized(lock) {
                if (pendingN + n > pending.size) pending = pending.copyOf(max(pending.size * 2, pendingN + n))
                System.arraycopy(pcm, 0, pending, pendingN, n)
                pendingN += n
                fedTotal += n
            }
        }

        /**
         * The microphone's samples with the time their last one was taken ([atNs], elapsedRealtimeNanos: the audio
         * system's own timestamp when it gives a sane one, else the buffer's arrival) — beta 12: the clock of a stretch
         * is kept here, under the same lock as the stretch itself, so a recording that stays open across stretches
         * (a pause, a jump of the song's clock) never mixes one stretch's count with another's.
         */
        fun feedAt(pcm: ShortArray, n: Int, atNs: Long) {
            if (n <= 0) return
            synchronized(lock) {
                if (pendingN + n > pending.size) pending = pending.copyOf(max(pending.size * 2, pendingN + n))
                System.arraycopy(pcm, 0, pending, pendingN, n)
                pendingN += n
                fedTotal += n
                lastFedCount = fedTotal
                lastFedAt = atNs
            }
        }

        /** The sample of this stretch that was taken at [atNs] (elapsedRealtimeNanos), or -1 before its first buffer. */
        fun sampleAt(atNs: Long): Long = synchronized(lock) {
            if (lastFedAt == 0L) -1L else lastFedCount + (atNs - lastFedAt) / NS_PER_SAMPLE
        }

        /** The last buffer of this stretch ([feedAt]): how many samples had come with it, and when its last was taken. */
        private var lastFedCount = 0L
        private var lastFedAt = 0L

        /** Samples fed in this stretch (the clock's poll reads it). */
        val samples: Long get() = synchronized(lock) { fedTotal }

        /** A poll: at [sample] (of this stretch) the song was heard at [heardMs]. */
        fun clock(sample: Long, heardMs: Long) {
            synchronized(lock) { polls.add(sample to heardMs) }
        }

        /** Everything heard so far counts for nothing (the sound was not the song's): a new detector and stretch. */
        fun restart() {
            synchronized(lock) {
                pendingN = 0
                fedTotal = 0
                lastFedCount = 0L
                lastFedAt = 0L
                polls.clear()
                lastB = Double.NaN
                generation++
                restartPending = true
            }
            heardSec = 0.0 // (at once for the poll's count; the worker sets it again with its new detector)
        }

        /** The microphone stops for a while (or the clock jumped): the next samples begin a new stretch. */
        fun gap() {
            synchronized(lock) {
                val b = clockB()
                if (!b.isNaN()) lastB = b
                pendingN = 0
                fedTotal = 0
                lastFedCount = 0L
                lastFedAt = 0L
                polls.clear()
                generation++
            }
        }

        /** The clock's offset of this stretch: median of (heard ms - sample ms), NaN with no poll. */
        private fun clockB(): Double {
            if (polls.isEmpty()) return Double.NaN
            val a = DoubleArray(polls.size) { polls[it].second - polls[it].first * 1000.0 / RATE }
            return median(a, a.size)
        }

        /** The clock of this stretch jumped against itself by more than [ms] (a seek, a new reading). */
        fun clockJumped(ms: Double = 600.0): Boolean = synchronized(lock) {
            if (polls.size < 2) return false
            val b = clockB()
            val lastP = polls.last()
            abs(lastP.second - lastP.first * 1000.0 / RATE - b) > ms
        }

        /**
         * The worker's step: the samples waiting go through the front end; each block whose frames are final is
         * mapped to the song's clock and summed; then the decision. Returns the decision when a block closed.
         */
        fun work(): Decision? {
            val chunk: ShortArray
            val n: Int
            val b: Double
            val lb: Double
            val gen: Int
            val restartNow: Boolean
            synchronized(lock) {
                n = pendingN
                chunk = pending.copyOf(n)
                pendingN = 0
                b = clockB()
                lb = lastB
                gen = generation
                restartNow = restartPending
                restartPending = false
            }
            if (gen != workerGen) {
                // a new stretch since the last step: its frames start afresh (all over after a restart)
                workerGen = gen
                front = Front(p)
                post = Post(p)
                inBlock = 0
                frameOut = 0
                if (restartNow) {
                    detector = Detector(lines, cur, p)
                    heardSec = 0.0
                }
            }
            if (n == 0) return null
            // a stretch that does not continue the clock of the one before: start over
            if (!lb.isNaN() && !b.isNaN() && abs(b - lb) > 600.0) {
                detector = Detector(lines, cur, p)
                restarts++
                synchronized(lock) { if (generation == gen) lastB = Double.NaN }
            }
            var closed: Decision? = null
            front.feed(chunk, 0, n) { v ->
                post.push(v) { f, r ->
                    if (inBlock == 0) blockFirstFrame = frameOut
                    blockF[inBlock] = f
                    blockR[inBlock] = r
                    inBlock++
                    frameOut++
                    if (inBlock == BLOCK) {
                        inBlock = 0
                        // (a stretch that ended while this was worked on: its block is dropped)
                        val bb = synchronized(lock) { if (generation != gen) Double.NaN else clockB() }
                        if (!bb.isNaN()) {
                            val song = DoubleArray(BLOCK) { bb + (blockFirstFrame + it).toLong() * HOP * 1000.0 / RATE + FRAME / 2 * 1000.0 / RATE }
                            detector.addBlock(blockF.copyOf(), blockR.copyOf(), song)
                            heardSec += BLOCK / (RATE.toDouble() / HOP)
                            closed = detector.decide().also { d -> lastDecision = d; history.add(d) }
                        }
                    }
                }
            }
            for (i in 0 until n) { val v = chunk[i].toDouble(); sumSq += v * v }
            sumN += n
            return closed
        }

        /** The level heard (dBFS), over everything worked on. */
        val levelDb: Double get() = if (sumN == 0L || sumSq <= 0.0) -96.0 else 10.0 * log10(sumSq / sumN) - 20.0 * log10(32768.0)
    }
}
