package com.abdllh.aura.music

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * The Bluetooth delay, learnt by ear (2.0 beta 13). The owner's words: a lyric comes late or early for two reasons —
 * the Bluetooth delay, the same for every song on his car, and the lyrics' own timing, which is off on his phone too —
 * and the unit should know which is which.
 *
 * A listening that decides on a Bluetooth song with Naghm's exact clock tells the delay that song implies: the offset
 * m it found right while the delay was D is the lyrics' own error L plus D minus the true delay, so the true delay is
 * D + L − m ([implied]). L is taken as nothing for lyrics timed on the very recording (Naghm's cloud, aligned) and for
 * word-timed ones (Apple Music's), as Naghm's own offset for a song that has one (set on the phone: the lyrics' own),
 * and as nothing, weighed less, for a plain LRC. The delay is the weighted median of the last songs' (one each); once
 * enough of them agree ([Estimate.ok]) it is set ([BtMusic.setDelayByEar]), unless the owner set it himself since beta
 * 13. From then on ([known]) what a listening finds on a song is that song's lyrics alone: kept as such
 * ([SyncOrigin.BTD_FOLLOW]) and sent to Naghm, so the phone shows it right too.
 */
object BtCalibration {
    private const val FILE = "aura_bt_cal"
    private const val KEY_MEASURES = "measures"
    private const val KEY_LEGACY = "legacyD"
    private const val KEY_CHANGES = "changes"
    /** The last songs' measures kept, and how old one may be. */
    const val KEEP = 12
    const val MAX_AGE_MS = 30L * 24 * 3600 * 1000
    /**
     * Weight that must agree with the estimate (within [AGREE_MS]) before it is trusted: two songs timed on their words
     * (or one timed on its recording and any other), or three plain LRCs. Beta 13 asked for 4, three word-timed songs:
     * his car's Screen check of 2026-12-15 had two that agreed (0.71 s and 0.81 s, with 0.15 s set) and every song in
     * the meantime 0.6 s early, each set right by a listening of a minute (beta 14).
     */
    const val NEEDED = 3.0
    const val AGREE_MS = 150L
    /** ...and that share of all the weight. */
    const val SUPPORT = 0.6
    /** A change smaller than this is not made. */
    const val MIN_CHANGE_MS = 80L

    /** One song's measure: the delay it implies ([dTrue], ms), how much it weighs, and what its lyrics were. */
    class Measure(val at: Long, val song: String, val dTrue: Long, val weight: Double, val kind: String)

    /** The delay the measures point at, the weight that agrees with it, of how much, over how many songs. */
    class Estimate(val dMs: Long, val agree: Double, val total: Double, val n: Int) {
        val ok: Boolean get() = agree >= NEEDED && agree >= SUPPORT * total
    }

    /** The delay was set by ear: from [fromMs] to [toMs]. */
    class Applied(val fromMs: Long, val toMs: Long)

    // ------------------------------------------------------------------------------------------ pure (JVM-tested)
    /** The delay a listening implies: it found [mMs] right while the delay was [dMs], and the lyrics' own error is [lMs]. */
    fun implied(dMs: Long, mMs: Long, lMs: Long): Long = dMs + lMs - mMs

    /** What a song's measure weighs by its lyrics: timed on the recording, Naghm's own offset, word-timed, or an LRC. */
    fun weightOf(kind: String): Double = when (kind) { "aligned", "phone" -> 2.0; "words" -> 1.5; else -> 1.0 }

    /**
     * The weighted median of the last songs' implied delays (a song counts once, with its last measure; none older
     * than [MAX_AGE_MS]), refined to the weighted mean of those that agree with it, to 10 ms.
     */
    fun estimate(ms: List<Measure>, now: Long): Estimate? {
        val bySong = LinkedHashMap<String, Measure>()
        for (m in ms) {
            if (now - m.at > MAX_AGE_MS || m.weight <= 0.0) continue
            bySong.remove(m.song)
            bySong[m.song] = m
        }
        val last = bySong.values.toList().takeLast(KEEP)
        if (last.isEmpty()) return null
        val xs = last.sortedBy { it.dTrue }
        val total = xs.sumOf { it.weight }
        var acc = 0.0
        var med = xs.last().dTrue
        for (m in xs) {
            acc += m.weight
            if (acc >= total / 2.0) { med = m.dTrue; break }
        }
        val inn = xs.filter { abs(it.dTrue - med) <= AGREE_MS }
        val agree = inn.sumOf { it.weight }
        val mean = inn.sumOf { it.dTrue * it.weight } / agree
        return Estimate(Math.round(mean / 10.0) * 10L, agree, total, xs.size)
    }

    /** Whether the delay [dNow] is the one the measures point at (what a listening finds is then the lyrics' own). */
    fun agrees(e: Estimate?, dNow: Long): Boolean = e != null && e.ok && abs(e.dMs - dNow) <= AGREE_MS

    /**
     * The delay to set from estimate [e] while [dNow] is set, by [source] ([BtMusic.delaySource]): null to leave it (not
     * trusted, less than [MIN_CHANGE_MS] off, or the owner's own since beta 13).
     */
    fun change(e: Estimate?, dNow: Long, source: String): Long? =
        if (e == null || !e.ok || abs(e.dMs - dNow) < MIN_CHANGE_MS || source == BtMusic.SRC_OWNER) null
        else e.dMs.coerceIn(0L, BtMusic.DELAY_MAX_MS)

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

    /** The delay as set agrees with what was heard: what a listening finds on a song is the song's lyrics alone. */
    fun known(c: Context): Boolean = agrees(estimate(measures(c), System.currentTimeMillis()), BtMusic.effectiveDelayMs)

    /** More songs are worth hearing for the delay (none agreeing yet, or nothing heard for three days). */
    fun wants(c: Context): Boolean {
        val now = System.currentTimeMillis()
        val ms = measures(c)
        val e = estimate(ms, now)
        return e == null || !agrees(e, BtMusic.effectiveDelayMs) || ms.none { now - it.at < 3L * 24 * 3600 * 1000 }
    }

    /**
     * A song's measure kept; when the songs now agree on a delay other than the one set (and the owner has not set it
     * himself since beta 13), that delay is set. Main thread.
     */
    fun add(c: Context, m: Measure): Applied? {
        legacyD(c)
        val now = System.currentTimeMillis()
        val all = (measures(c) + m).filter { now - it.at <= MAX_AGE_MS }.takeLast(3 * KEEP)
        val a = JSONArray()
        for (x in all) a.put(JSONObject().put("at", x.at).put("song", x.song).put("d", x.dTrue).put("w", x.weight).put("k", x.kind))
        prefs(c).edit().putString(KEY_MEASURES, a.toString()).apply()
        return set(c, estimate(all, now), now)
    }

    /**
     * The delay the kept measures agree on, set now when it is not the one set (beta 14: as a song starts, so measures
     * kept before count at once, not only when the next song is decided). Main thread.
     */
    fun settle(c: Context): Applied? {
        legacyD(c)
        val now = System.currentTimeMillis()
        return set(c, estimate(measures(c), now), now)
    }

    private fun set(c: Context, e: Estimate?, now: Long): Applied? {
        if (e == null) return null
        val dNow = BtMusic.effectiveDelayMs
        val to = change(e, dNow, BtMusic.delaySource) ?: return null
        BtMusic.setDelayByEar(to)
        val ch = try { JSONArray(prefs(c).getString(KEY_CHANGES, "[]")) } catch (_: Throwable) { JSONArray() }
        ch.put(JSONObject().put("at", now).put("from", dNow).put("to", to).put("agree", e.agree).put("of", e.total).put("songs", e.n))
        val keep = JSONArray()
        for (i in maxOf(0, ch.length() - 8) until ch.length()) keep.put(ch.get(i))
        prefs(c).edit().putString(KEY_CHANGES, keep.toString()).apply()
        return Applied(dNow, to)
    }

    /** The Screen check's part: the delay now and whose, the songs' measures, the estimate, and the changes made. */
    fun report(c: Context): JSONObject {
        val now = System.currentTimeMillis()
        val ms = measures(c)
        val e = estimate(ms, now)
        val arr = JSONArray()
        for (m in ms.takeLast(KEEP)) arr.put(JSONObject().put("at", m.at).put("d", m.dTrue).put("w", m.weight).put("k", m.kind).put("song", m.song))
        return JSONObject()
            .put("delayNow", BtMusic.effectiveDelayMs)
            .put("delaySet", BtMusic.delaySet)
            .put("delaySource", BtMusic.delaySource.ifEmpty { "(before beta 13 or automatic)" })
            .put("legacyD", if (prefs(c).contains(KEY_LEGACY)) prefs(c).getLong(KEY_LEGACY, 0L) else JSONObject.NULL)
            .put("estimate", if (e == null) JSONObject.NULL else JSONObject().put("d", e.dMs).put("agree", e.agree)
                .put("of", e.total).put("songs", e.n).put("ok", e.ok))
            .put("known", agrees(e, BtMusic.effectiveDelayMs))
            .put("measures", arr)
            .put("changes", try { JSONArray(prefs(c).getString(KEY_CHANGES, "[]")) } catch (_: Throwable) { JSONArray() })
    }
}
