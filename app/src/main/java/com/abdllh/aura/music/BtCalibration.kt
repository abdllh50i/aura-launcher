package com.abdllh.aura.music

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The Bluetooth delay, learnt by ear (2.0 beta 13; beta 15: as a chance). The owner's words: a lyric comes late or early
 * for two reasons — the Bluetooth delay, the same for every song on his car, and the lyrics' own timing, which is off on
 * his phone too — and the unit should know which is which.
 *
 * A listening that decides on a Bluetooth song with Naghm's exact clock tells the delay that song implies: the offset
 * m it found right while the delay was D is the lyrics' own error L plus D minus the true delay, so the true delay is
 * D + L − m ([implied]).
 *
 * Up to beta 14 that was a vote: two word-timed songs (three plain LRCs) had to agree before the delay was set, and
 * until then every song started wrong. beta 15 keeps the chance of every delay ([Belief]): each song heard says how
 * likely it is under each, its own error being mostly near nothing for lyrics timed on their words, less often for an
 * LRC, and now and then anything at all ([LyricsTimingEvidence.Own]). One word-timed song then usually says enough: that
 * its lyrics are wrong by just what an unknown delay would make of them is the unlikelier story. Songs that disagree
 * share the chance out, and nothing is set until one delay has most of it again; a song that is off by itself is an
 * unlikely delay to all the others and moves nothing.
 *
 * The delay the chance lies about is set ([BtMusic.setDelayByEar]), unless the owner set it himself since beta 13. While
 * the one set has the chance ([known]) what a listening finds on a song is that song's lyrics alone: kept as such
 * ([SyncOrigin.BTD_FOLLOW]) and sent to Naghm, so the phone shows it right too. And before a song is heard at all, the
 * same chance says where its timing may be found ([before]): the next song starts from there.
 */
object BtCalibration {
    private const val FILE = "aura_bt_cal"
    private const val KEY_MEASURES = "measures"
    private const val KEY_LEGACY = "legacyD"
    private const val KEY_CHANGES = "changes"
    private const val KEY_APART = "apart"
    /** The last songs' measures counted, and how old one may be. */
    const val KEEP = 12
    const val MAX_AGE_MS = 30L * 24 * 3600 * 1000
    /** The delay set and the delay believed are the same within this; a change smaller than [MIN_CHANGE_MS] is not made. */
    const val AGREE_MS = 150L
    const val MIN_CHANGE_MS = 80L
    /** A song's old offset is told apart in words only when the delay it was found with was this far from the true one. */
    const val TELL_MS = 200L
    /**
     * The chance about a delay for it to be set, and that of the one set for it to be [known]. About it: [SURE_MS] on both
     * sides, twice what one word-timed song leaves open (its words' own looseness and the listening's), so one is enough.
     */
    const val SURE = 0.72
    const val SURE_MS = 180L
    const val KNOWN = 0.75

    private const val GRID_MS = 10L
    private val GRID = (BtMusic.DELAY_MAX_MS / GRID_MS).toInt() + 1
    /** What one listening and one connection leave open: the peak's own error and the link's buffer, a little other each time. */
    private const val MEASURE_SD_MS = 60.0
    /** A decision may be wrong altogether. */
    private const val WRONG = 0.03

    /** One song's measure: the delay it implies ([dTrue], ms), how much it weighs, and what its lyrics were. */
    class Measure(val at: Long, val song: String, val dTrue: Long, val weight: Double, val kind: String)

    /** The delay was set by ear: from [fromMs] to [toMs]. */
    class Applied(val fromMs: Long, val toMs: Long)

    /** The chance of every delay from 0 to [BtMusic.DELAY_MAX_MS], and how many songs told of it. */
    class Belief(private val p: DoubleArray, val songs: Int) {
        /** The delay most of the chance lies about (to 10 ms), and how much of it does. */
        val bestMs: Long
        val sure: Double

        init {
            var b = 0
            var top = -1.0
            for (k in p.indices) { val v = sum(k, SURE_MS); if (v > top) { top = v; b = k } }
            sure = top
            var m = 0.0
            val w = (SURE_MS / GRID_MS).toInt()
            for (k in max(0, b - w)..min(p.size - 1, b + w)) m += p[k] * k * GRID_MS
            bestMs = Math.round(m / top / 10.0) * 10L
        }

        private fun sum(k: Int, about: Long): Double {
            val w = (about / GRID_MS).toInt()
            var v = 0.0
            for (j in max(0, k - w)..min(p.size - 1, k + w)) v += p[j]
            return v
        }

        /** The chance that the delay is [ms], within [AGREE_MS]. */
        fun chance(ms: Long): Double = sum((ms / GRID_MS).toInt().coerceIn(0, p.size - 1), AGREE_MS)

        /** Where a song may be found while [dNow] is set: the delay's error (set minus true) in steps of 40 ms, each with its chance. */
        fun errors(dNow: Long): List<LyricsTimingEvidence.Likely> {
            val out = ArrayList<LyricsTimingEvidence.Likely>()
            var k = 0
            while (k < p.size) {
                var v = 0.0
                var at = 0.0
                for (j in k until min(k + 4, p.size)) { v += p[j]; at += p[j] * j * GRID_MS }
                if (v > 1e-4) out.add(LyricsTimingEvidence.Likely(dNow - at / v, v, 45.0))
                k += 4
            }
            return out
        }
    }

    // ------------------------------------------------------------------------------------------ pure (JVM-tested)
    /** The delay a listening implies: it found [mMs] right while the delay was [dMs], and the lyrics' own error is [lMs]. */
    fun implied(dMs: Long, mMs: Long, lMs: Long): Long = dMs + lMs - mMs

    /** What a song's measure weighed up to beta 14 (kept beside it, so an older version still reads the file). */
    fun weightOf(kind: String): Double = when (kind) { "aligned", "phone" -> 2.0; "words" -> 1.5; else -> 1.0 }

    /**
     * How far lyrics of [kind] are off by themselves: timed on the very recording, right by Naghm's own offset for the
     * song, timed on their words (Apple Music's), or a plain LRC.
     */
    fun ownOf(kind: String): LyricsTimingEvidence.Own = when (kind) {
        "aligned" -> LyricsTimingEvidence.Own(0.93, 50.0, 0.05, 1000.0)
        "phone" -> LyricsTimingEvidence.Own(0.85, 90.0, 0.12, 700.0)
        "words" -> LyricsTimingEvidence.OWN_WORDS
        else -> LyricsTimingEvidence.OWN_LINES
    }

    /**
     * The chance of every delay after the last songs' measures (a song counts once, with its last one; none older than
     * [MAX_AGE_MS], an old one less). Before any song: a car's Bluetooth takes between a fifth of a second and 1.2 s,
     * mostly; more likely about the delay set when the unit heard it ([BtMusic.SRC_EAR]) or the owner set it himself.
     */
    fun belief(ms: List<Measure>, now: Long, dNow: Long, source: String): Belief {
        val bySong = LinkedHashMap<String, Measure>()
        for (m in ms) {
            if (now - m.at > MAX_AGE_MS || m.weight <= 0.0) continue
            bySong.remove(m.song)
            bySong[m.song] = m
        }
        val last = bySong.values.toList().takeLast(KEEP)
        val share = when (source) { BtMusic.SRC_OWNER -> 0.7; BtMusic.SRC_EAR -> 0.15; else -> 0.0 }
        val log = DoubleArray(GRID) { k ->
            val d = (k * GRID_MS).toDouble()
            fun bell(at: Double, sd: Double) = exp(-0.5 * ((d - at) / sd) * ((d - at) / sd)) / (sd * 2.5066)
            var v = ln((1.0 - share) * (0.6 * bell(600.0, 300.0) + 0.4 / BtMusic.DELAY_MAX_MS) + share * bell(dNow.toDouble(), 100.0))
            for (m in last) {
                val own = ownOf(m.kind).at(m.dTrue - d, MEASURE_SD_MS)
                val fresh = 0.5.pow((now - m.at).coerceAtLeast(0L) / (14.0 * 24 * 3600 * 1000))
                v += fresh * ln((1.0 - WRONG) * own + WRONG / BtMusic.DELAY_MAX_MS)
            }
            v
        }
        val top = log.maxOrNull()!!
        val p = DoubleArray(GRID) { exp(log[it] - top) }
        val sum = p.sum()
        for (k in p.indices) p[k] /= sum
        return Belief(p, last.size)
    }

    /** The delay [dNow] has the chance, from songs heard: what a listening finds is then the lyrics' own. */
    fun agrees(b: Belief, dNow: Long): Boolean = b.songs > 0 && b.chance(dNow) >= KNOWN

    /**
     * The delay to set by [b] while [dNow] is set, by [source] ([BtMusic.delaySource]): null to leave it (no song, not
     * sure enough, less than [MIN_CHANGE_MS] off, or the owner's own since beta 13).
     */
    fun change(b: Belief, dNow: Long, source: String): Long? =
        if (b.songs == 0 || b.sure < SURE || abs(b.bestMs - dNow) < MIN_CHANGE_MS || source == BtMusic.SRC_OWNER) null
        else b.bestMs.coerceIn(0L, BtMusic.DELAY_MAX_MS)

    /** Why a song was off (what he is told, once: the Bluetooth delay, this song's own lyrics, or both). */
    enum class Cause { NONE, DELAY, LYRICS, BOTH, UNSURE }

    /** The part of a song's offset that is the lyrics' own is taken as nothing below this (an LRC is good to a quarter of a second). */
    fun ownLeast(words: Boolean): Long = if (words) 130L else 220L

    /** What a decision leaves a song with: its own offset, as against the delay as it is now; whether that moves it; and why it was off. */
    class Verdict(val offsetMs: Long, val moved: Boolean, val cause: Cause)

    /**
     * A song was decided on: [found] is right as against the delay it was heard with ([dStart]), [lock]: which is not where
     * it stood. The delay is [dNow] now ([set]: just set, by this very song), the song's own offset stands at [before] as
     * against it. What is left of [found] once the delay is as it is now is the lyrics' own ([ownOffset]); for a Bluetooth
     * song ([bt]) less than its lyrics' own looseness is nothing. The lyrics are said to be the cause only when that can be
     * told: the delay is [known] by the songs heard and this one's clock is exact, or there is no Bluetooth in it. A song
     * left with no offset of its own was not off by itself: an old one went, and there is nothing to tell (beta 16).
     */
    fun verdict(found: Long, lock: Boolean, dStart: Long, dNow: Long, set: Boolean, known: Boolean, bt: Boolean, words: Boolean, before: Long): Verdict {
        val left = ownOffset(found, dStart, dNow)
        val next = when {
            !lock && !set -> before
            bt && abs(left) < ownLeast(words) -> 0L
            else -> SyncOrigin.grid(left).coerceIn(-15_000L, 15_000L)
        }
        val moved = abs(next - before) >= 100L
        return Verdict(next, moved, when {
            set -> if (moved && next != 0L) Cause.BOTH else Cause.DELAY
            !moved || next == 0L -> Cause.NONE
            known || !bt -> Cause.LYRICS
            else -> Cause.UNSURE
        })
    }

    /** What is left of an offset [mMs] found with the delay at [dStart] once the delay is [dNow]. */
    fun ownOffset(mMs: Long, dStart: Long, dNow: Long): Long = mMs + (dNow - dStart)

    // ------------------------------------------------------------------------------------------ kept
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * The Bluetooth delay before beta 13 (the delay the offsets kept before it were set against): the delay as it was
     * the first time this asked, kept from then on.
     */
    fun legacyD(c: Context): Long {
        val p = prefs(c)
        if (p.contains(KEY_LEGACY)) return p.getLong(KEY_LEGACY, 0L)
        val d = BtMusic.effectiveDelayMs
        p.edit().putLong(KEY_LEGACY, d).apply()
        return d
    }

    fun measures(c: Context): List<Measure> = try {
        val a = JSONArray(prefs(c).getString(KEY_MEASURES, "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Measure(o.getLong("at"), o.getString("song"), o.getLong("d"), o.getDouble("w"), o.optString("k"))
        }
    } catch (_: Throwable) { emptyList() }

    /** The chance of every delay now, by the songs kept. */
    fun beliefNow(c: Context): Belief = belief(measures(c), System.currentTimeMillis(), BtMusic.effectiveDelayMs, BtMusic.delaySource)

    /** The delay as set agrees with what was heard: what a listening finds on a song is the song's lyrics alone. */
    fun known(c: Context): Boolean = agrees(beliefNow(c), BtMusic.effectiveDelayMs)

    /** More songs are worth hearing for the delay (none agreeing yet, or nothing heard for three days). */
    fun wants(c: Context): Boolean {
        val now = System.currentTimeMillis()
        return !known(c) || measures(c).none { now - it.at < 3L * 24 * 3600 * 1000 }
    }

    /**
     * A song's measure kept; when the songs now point at a delay other than the one set (and the owner has not set it
     * himself since beta 13), that delay is set. Main thread.
     */
    fun add(c: Context, m: Measure): Applied? {
        legacyD(c)
        val now = System.currentTimeMillis()
        val all = (measures(c) + m).filter { now - it.at <= MAX_AGE_MS }.takeLast(3 * KEEP)
        val a = JSONArray()
        for (x in all) a.put(JSONObject().put("at", x.at).put("song", x.song).put("d", x.dTrue).put("w", x.weight).put("k", x.kind))
        prefs(c).edit().putString(KEY_MEASURES, a.toString()).apply()
        return set(c, now)
    }

    /**
     * The delay the kept measures point at, set now when it is not the one set (beta 14: as a song starts, so measures
     * kept before count at once, not only when the next song is decided). Main thread.
     */
    fun settle(c: Context): Applied? {
        legacyD(c)
        return set(c, System.currentTimeMillis())
    }

    private fun set(c: Context, now: Long): Applied? {
        val dNow = BtMusic.effectiveDelayMs
        val b = beliefNow(c)
        val to = change(b, dNow, BtMusic.delaySource) ?: return null
        BtMusic.setDelayByEar(to)
        val ch = list(c, KEY_CHANGES)
        ch.put(JSONObject().put("at", now).put("from", dNow).put("to", to).put("chance", Math.round(b.sure * 100)).put("songs", b.songs))
        prefs(c).edit().putString(KEY_CHANGES, last(ch, 8).toString()).apply()
        return Applied(dNow, to)
    }

    /**
     * A song's kept offset [was] was taken apart ([SyncOrigin.split]): [own] of it is the lyrics' own, the rest was the
     * delay's ([why]: what he was told; the last few, for the Screen check; [song]: a hash).
     */
    fun noteApart(c: Context, song: String, was: SyncOrigin.Origin, own: Long, why: Cause) {
        val a = list(c, KEY_APART)
        a.put(JSONObject().put("at", System.currentTimeMillis()).put("song", song).put("was", was.offsetMs)
            .put("with", SyncOrigin.foundWith(was, legacyD(c))).put("own", own).put("delay", BtMusic.effectiveDelayMs)
            .put("cause", why.name.lowercase()))
        prefs(c).edit().putString(KEY_APART, last(a, 8).toString()).apply()
    }

    private fun list(c: Context, key: String) = try { JSONArray(prefs(c).getString(key, "[]")) } catch (_: Throwable) { JSONArray() }
    private fun last(a: JSONArray, n: Int) = JSONArray().also { for (i in max(0, a.length() - n) until a.length()) it.put(a.get(i)) }

    /** The Screen check's part: the delay now and whose, the songs' measures, the estimate, and the changes made. */
    fun report(c: Context): JSONObject {
        val now = System.currentTimeMillis()
        val ms = measures(c)
        val b = beliefNow(c)
        val arr = JSONArray()
        for (m in ms.takeLast(KEEP)) arr.put(JSONObject().put("at", m.at).put("d", m.dTrue).put("w", m.weight).put("k", m.kind).put("song", m.song))
        return JSONObject()
            .put("delayNow", BtMusic.effectiveDelayMs)
            .put("delaySet", BtMusic.delaySet)
            .put("delaySource", BtMusic.delaySource.ifEmpty { "(before beta 13 or automatic)" })
            .put("legacyD", if (prefs(c).contains(KEY_LEGACY)) prefs(c).getLong(KEY_LEGACY, 0L) else JSONObject.NULL)
            // (beta 15: the delay the songs point at, the chance about it, and that of the one set, in %)
            .put("estimate", JSONObject().put("d", b.bestMs).put("chance", Math.round(b.sure * 100)).put("songs", b.songs)
                .put("chanceOfSet", Math.round(b.chance(BtMusic.effectiveDelayMs) * 100)))
            .put("known", agrees(b, BtMusic.effectiveDelayMs))
            .put("measures", arr)
            .put("changes", list(c, KEY_CHANGES))
            // (beta 15: kept offsets taken apart into the delay's part and the lyrics' own)
            .put("apart", list(c, KEY_APART))
    }
}
