package com.abdllh.aura.music

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/*
 * How the lyrics move: the song's clock, a word's light with its lift and its swell, when a line takes over from the one before it, and the way a line still has to go. The numbers are the ones the
 * owner tuned on the analysis site (lyrics-analyzer, static/lyrics.js and app.css, 2026-12-25). Nothing of Android is in here, so the unit tests run what the screen draws with, and what is asked
 * every frame makes no objects.
 */

/** A CSS cubic-bezier, worked out once into a table. */
internal class Ease(x1: Float, y1: Float, x2: Float, y2: Float) {
    private val table = FloatArray(STEPS + 1)

    init {
        for (i in 1 until STEPS) {
            val x = i / STEPS.toFloat()
            var lo = 0f
            var hi = 1f
            repeat(24) { val s = (lo + hi) / 2f; if (bezier(s, x1, x2) < x) lo = s else hi = s }
            table[i] = bezier((lo + hi) / 2f, y1, y2)
        }
        table[STEPS] = 1f
    }

    fun at(u: Float): Float {
        if (u <= 0f) return 0f
        if (u >= 1f) return 1f
        val x = u * STEPS
        val i = x.toInt()
        return table[i] + (table[i + 1] - table[i]) * (x - i)
    }

    private fun bezier(s: Float, a: Float, b: Float): Float {
        val r = 1f - s
        return 3f * r * r * s * a + 3f * r * s * s * b + s * s * s
    }

    private companion object { const val STEPS = 256 }
}

/**
 * The song's time as the lyrics show it. A player says now and then where it is, a little early or a little late each time. Up to 2.0.0-beta.17 every word of it was taken at once: after a late one the
 * light stood still until it was caught up with, after an early one it jumped. Here the time runs on by itself and only leans towards what is said, 12 % of the difference in an eighth of a second, so
 * the light goes a fifth faster or slower at most and never stands or turns back. What is further off than any reading ([SEEK_MS]) is a seek and is taken at once.
 */
internal class SongClock {
    private var said = 0.0
    private var at = 0L
    private var off = 0.0 // (how far the shown time was from the last reading when it came)

    /** The song plays: its time runs. */
    var running = false
        private set

    /**
     * The song is at [ms] now ([now]: the uptime). [exact]: it was moved, or its timing was set, and shows there at once. True when what shows was moved by it, or the song began or stopped.
     */
    fun say(ms: Long, plays: Boolean, now: Long, exact: Boolean = false): Boolean {
        val was = at(now)
        val began = plays != running
        val jump = exact || !plays || began || abs(was - ms) > SEEK_MS
        off = if (jump) 0.0 else was - ms
        said = ms.toDouble()
        at = now
        running = plays
        return began || jump && abs(was - ms) >= 1.0
    }

    /** Where the song is (ms) in a frame of the uptime [now]. */
    fun at(now: Long): Double {
        if (!running) return said
        val since = (now - at).toDouble()
        return said + since + off * exp(-max(0.0, since) / LEAN_MS)
    }

    companion object {
        const val SEEK_MS = 200.0
        /** (12 % in an eighth of a second) */
        const val LEAN_MS = 978.0
    }
}

/**
 * The light through the words of one line, made once when its times are known. [t]: when each word begins, and where the last one ends (song ms). [ends]: where a word ends, before a pause or at the next
 * one (-1: nobody said). [syllables]: a word's parts, where its lyrics have them. [steps]: when 1/n, 2/n, ... of a word is sung, as the owner's analysis site heard its letters.
 */
internal class WordLight(t: LongArray, ends: LongArray?, syllables: Array<Array<Lyrics.Syllable>?>?, steps: Array<LongArray?>? = null) {
    val size = t.size - 1
    private val from = LongArray(size) { t[it] }
    private val to = LongArray(size)
    /** As long as it is sung, also where that runs a little into the next word (the light does not). */
    private val sung = LongArray(size)
    private val ways: Array<Way?>?

    init {
        for (j in 0 until size) {
            val next = t[j + 1]
            val given = ends?.getOrNull(j)?.takeIf { it >= t[j] }
            val real = given != null || syllables?.getOrNull(j) != null || j == size - 1
            val end = min(if (given != null) min(given, next) else next, t[j] + if (real) MAX_HELD_MS else MAX_IMPLICIT_MS)
            // (never over the beginning of the next word, whatever the lyrics say; only where both begin at once does it get a moment of its own)
            to[j] = if (next > t[j]) max(end, min(t[j] + SHORTEST_MS, next)) else t[j] + SHORTEST_MS
            sung[j] = max(to[j], if (given != null) min(given, t[j] + MAX_HELD_MS) else 0L) - t[j]
        }
        ways = if (syllables == null && steps == null) null else Array(size) { j ->
            steps?.getOrNull(j)?.let { Way.through(it, from[j], to[j]) } ?: syllables?.getOrNull(j)?.let { Way.of(it, from[j], to[j]) }
        }
    }

    /** The light is through with the last word. */
    val end: Long get() = to[size - 1]

    fun from(j: Int) = from[j]
    fun to(j: Int) = to[j]

    /** A long note: it swells and glows. */
    fun held(j: Int) = sung[j] >= HELD_MS

    /** How much of word [j] is lit at [ms], 0 to 1: at an even speed, or as its letters or syllables are sung. */
    fun lit(j: Int, ms: Double): Float {
        if (ms <= from[j]) return 0f
        if (ms >= to[j]) return 1f
        val x = (ms - from[j]).toFloat()
        val way = if (ways == null) null else ways[j]
        return if (way != null) way.at(x) else x / (to[j] - from[j])
    }

    /** How far up it has come, 0 to 1: a word rises as it is sung, and stays there. */
    fun lift(j: Int, ms: Double): Float {
        val x = (ms - from[j]).toFloat()
        return if (held(j)) IN_OUT.at(x / (PEAK * swellMs(j))) else RISE.at(x / RISE_MS)
    }

    /** How much a held note has swollen, 0 to 1 and back to 0 by its end; nothing for the others. */
    fun swell(j: Int, ms: Double): Float {
        if (!held(j)) return 0f
        val u = (ms - from[j]).toFloat() / swellMs(j)
        return if (u < PEAK) IN_OUT.at(u / PEAK) else IN_OUT.at((1f - u) / (1f - PEAK))
    }

    private fun swellMs(j: Int): Float = min(SWELL_MOST_MS, (to[j] - from[j]).toFloat())

    /** Something of the line moves at [ms], or did a moment ago (its last frame is the one it stays with). */
    fun moving(ms: Double): Boolean {
        for (j in 0 until size) if (ms >= from[j] - BEFORE_MS && ms <= max(to[j].toFloat(), from[j] + RISE_MS) + AFTER_MS) return true
        return false
    }

    /** When the next word begins after [ms]; [Long.MAX_VALUE]: none does. */
    fun next(ms: Double): Long {
        var n = Long.MAX_VALUE
        for (j in 0 until size) if (from[j] > ms && from[j] < n) n = from[j]
        return n
    }

    /**
     * One curve through a word's syllables: it is at each when that one is sung, never turns back, never stands and has no corners (a cubic between every two points; the slope at a point is the harmonic
     * mean of the two straight ways'). Straight ways, with a stop where one syllable ended before the next began, were what beta 17 had.
     */
    private class Way(private val t: FloatArray, private val y: FloatArray) {
        private val m = FloatArray(t.size)

        init {
            val n = t.size
            for (i in 0 until n) {
                val a = slope(max(0, i - 1))
                val b = slope(min(n - 2, i))
                m[i] = if (a <= 0f || b <= 0f) 0f else 2f / (1f / a + 1f / b)
            }
        }

        private fun slope(i: Int) = (y[i + 1] - y[i]) / (t[i + 1] - t[i])

        fun at(x: Float): Float {
            var i = 0
            while (i < t.size - 2 && x > t[i + 1]) i++
            val h = t[i + 1] - t[i]
            val u = ((x - t[i]) / h).coerceIn(0f, 1f)
            val u2 = u * u
            val u3 = u2 * u
            return ((2f * u3 - 3f * u2 + 1f) * y[i] + (u3 - 2f * u2 + u) * h * m[i] + (3f * u2 - 2f * u3) * y[i + 1] + (u3 - u2) * h * m[i + 1]).coerceIn(0f, 1f)
        }

        companion object {
            /** Through the [at]s, each when so many of their count and one is sung: as the site draws them, so all of them or, when two are too near to be told apart, none (null). */
            fun through(at: LongArray, from: Long, to: Long): Way? {
                val n = at.size
                if (n == 0) return null
                // (reckoned in seconds, as the site does: a letter just at the limit falls on the same side of it)
                val s = from / 1000.0
                val e = s + max(.08, to / 1000.0 - s)
                for (i in 0 until n) (at[i] / 1000.0).let { if (it <= s + .02 || it >= e - .02 || i > 0 && it <= at[i - 1] / 1000.0 + .01) return null }
                val t = FloatArray(n + 2)
                val y = FloatArray(n + 2)
                for (i in 0 until n) { t[i + 1] = (at[i] - from).toFloat(); y[i + 1] = (i + 1f) / (n + 1) }
                t[n + 1] = (to - from).toFloat()
                y[n + 1] = 1f
                return Way(t, y)
            }

            /** Null: nothing of its syllables can be used, and the word is lit at an even speed. */
            fun of(s: Array<Lyrics.Syllable>, from: Long, to: Long): Way? {
                if (s.size < 2) return null
                var all = 0f
                for (x in s) all += max(1, LyricsEngine.visibleLength(x.text))
                val t = FloatArray(s.size + 1)
                val y = FloatArray(s.size + 1)
                var n = 1 // (the word's own beginning, where nothing is lit)
                var before = 0f
                for (i in 1 until s.size) {
                    before += max(1, LyricsEngine.visibleLength(s[i - 1].text)) / all
                    val x = (s[i].startMs - from).toFloat()
                    if (x < t[n - 1] + APART_MS || x > to - from - APART_MS) continue
                    t[n] = x
                    y[n] = before
                    n++
                }
                if (n < 2) return null
                t[n] = (to - from).toFloat()
                y[n] = 1f
                return Way(t.copyOf(n + 1), y.copyOf(n + 1))
            }
        }
    }

    companion object {
        /** From this long on a word is a held note. */
        const val HELD_MS = 1050L
        /** Its swell is at its largest here, as a part of it. */
        const val PEAK = .55f
        private const val SWELL_MOST_MS = 4000f
        const val RISE_MS = 700f
        /** The longest a word is lit for whose end is known, and one whose end nobody gave before a long gap. */
        private const val MAX_HELD_MS = 12_000L
        private const val MAX_IMPLICIT_MS = 3500L
        private const val SHORTEST_MS = 80L
        private const val APART_MS = 20f
        private const val BEFORE_MS = 30
        private const val AFTER_MS = 40f
        private val RISE = Ease(.3f, .7f, .3f, 1f)
        private val IN_OUT = Ease(.42f, 0f, .58f, 1f)
    }
}

/** When each line takes over from the one before it, and how long that one stays lit all the same. */
internal object LineTurns {
    /** A word lights a little before it is heard: the eye needs it a little before the ear. */
    const val WORD_LEAD_MS = 60L
    /** A line after one whose words have no times: so much before it is sung, as ever. */
    const val LEAD_MS = 150L
    /** After a pause a line is in place in good time; right after the last word it comes as late as it can. */
    const val SOONEST_MS = 320L
    const val LATEST_MS = 100L
    /** A line is let go this long after its last word. */
    private const val AFTER_MS = 50L
    /** A second voice that begins so long before a line with no words' times ends: both are lit. */
    private const val BOTH_MS = 200L

    /**
     * When each of [rows] takes over (song ms, never one before the other). [ends]: when the light is through with a row's words (song ms), -1: it has none. The line that comes waits for the last word as
     * long as it can (up to beta 17 it always came 150 ms early, and a last word sung right up to it lost its end).
     */
    fun of(rows: List<LyricsEngine.DisplayRow>, ends: LongArray): LongArray {
        val on = LongArray(rows.size)
        for (k in rows.indices) {
            val start = rows[k].ms
            val before = if (k > 0) ends[k - 1] else -1L
            val lead = when {
                rows[k].isInterlude -> LATEST_MS
                k == 0 || rows[k - 1].isInterlude -> SOONEST_MS
                before < 0L -> LEAD_MS
                else -> (start - before + WORD_LEAD_MS).coerceIn(LATEST_MS, SOONEST_MS)
            }
            on[k] = if (k > 0) max(on[k - 1], start - lead) else start - lead
        }
        return on
    }

    /** Until when (song ms) row [k] stays lit though the next one has taken over; -1: it goes when that one comes. */
    fun litUntil(rows: List<LyricsEngine.DisplayRow>, ends: LongArray, k: Int): Long {
        val r = rows[k]
        if (r.isInterlude) return -1L
        if (ends[k] >= 0L) return ends[k] - WORD_LEAD_MS + AFTER_MS
        val next = rows.getOrNull(k + 1) ?: return -1L
        return if (r.line.endMs >= next.ms + BOTH_MS) r.line.endMs else -1L
    }

    /** The row whose turn it is at [ms], -1 before the first. */
    fun rowAt(on: LongArray, ms: Double): Int {
        var lo = 0
        var hi = on.size - 1
        var i = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (on[mid] <= ms) { i = mid; lo = mid + 1 } else hi = mid - 1
        }
        return i
    }
}

/**
 * The way a line still has to go to its place. When the song goes on to another line the list is there at once, and every line is put back to where it was and glides after the one before it
 * ([STAGGER_MS]). A turn that comes while the last is still under way adds its own: both run on, so nothing stops or starts anew.
 */
internal class Glide {
    private val way = FloatArray(MOST)
    private val since = LongArray(MOST)
    private var n = 0

    val moving: Boolean get() = n > 0

    fun clear() { n = 0 }

    /** [px] from its place (below it: more than 0), from the uptime [at] on; it stays there until then. */
    fun add(px: Float, at: Long) {
        if (px == 0f) return
        if (n == MOST) { // (the oldest is all but there: the one after it takes what is left)
            way[1] += way[0] * (1f - CURVE.at((at - since[0]) / LONG_MS))
            for (i in 1 until n) { way[i - 1] = way[i]; since[i - 1] = since[i] }
            n--
        }
        way[n] = px
        since[n] = at
        n++
    }

    /** How far from its place it is at [now]. */
    fun left(now: Long): Float {
        var sum = 0f
        var kept = 0
        for (i in 0 until n) {
            val u = (now - since[i]) / LONG_MS
            if (u >= 1f) continue
            sum += way[i] * (1f - CURVE.at(u))
            way[kept] = way[i]
            since[kept] = since[i]
            kept++
        }
        n = kept
        return sum
    }

    companion object {
        const val STAGGER_MS = 34L
        const val STAGGERED = 9
        const val LONG_MS = 720f
        private const val MOST = 5
        val CURVE = Ease(.24f, .92f, .28f, 1f)
    }
}
