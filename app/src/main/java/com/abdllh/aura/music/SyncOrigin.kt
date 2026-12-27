package com.abdllh.aura.music

import android.content.Context

/**
 * Where a song's timing offset came from (2.0 beta 11), kept beside the offset itself ([Lyrics.keepOffset]) in a
 * preferences file of its own (`aura_lyrics_offset_src`; the four old files take no new keys, docs/DEV.md):
 *
 * - AUTO: set by listening ([OnDeviceAudioSync]); a later listening may refine it, and after [CONFIRMS_ENOUGH]
 *   confirmations on an exact clock it is not listened to again.
 * - MANUAL: the owner's own (a nudge, a tap, a reset, the undo of an automatic one): it always wins, and nothing
 *   automatic changes that song again.
 * - PHONE: the owner's own on the phone, in Naghm: never fought.
 * - GUESS (beta 16): Naghm's own estimate, or the owner's: Naghm does not say which ([phoneWord]). Shown as Naghm shows it,
 *   and listened to once more.
 * - CHECKED: an offset of before beta 11 that was listened to once and left as it was.
 *
 * An offset with no record of its own (kept before beta 11) is LEGACY_AUTO when it looks like beta 10's automatic one
 * (a multiple of 50 ms within +-8 s: beta 10 locked on that grid and kept it as if the owner had set it, possibly
 * wrong), which is listened to once more; any other is MANUAL (a tap gives an offset to the millisecond). A record
 * whose offset is not the song's offset any more says nothing of it: the song is listened to once more ([resolve]).
 *
 * beta 13, the owner's two causes of a late or early lyric: the Bluetooth delay (the same for every song on his car,
 * [BtCalibration]) and the lyrics' own timing (each song's; off on his phone too). A record keeps [Origin.btD], the
 * Bluetooth delay its offset was set against. An offset set on the unit before that delay was known by ear holds both
 * causes together, so the song goes on showing as it did when the delay changes later ([delayRef]); one set while the
 * delay is known ([BTD_FOLLOW]) is the lyrics' own error alone, as Naghm's are, and goes with the delay as it is.
 *
 * beta 15: an automatic one also keeps the delay it was found right with ([Origin.foundD]), so once the delay is known, or
 * turns out to be another, the offset is taken apart into the delay's part and the lyrics' own ([split]).
 *
 * beta 16, from his car: what Naghm says of a song's timing is heard as what it is ([phoneWord]). Up to beta 15 every
 * number that came was the owner's: the next song's, taken for the one before as the songs changed; the unit's own, back
 * from the phone rounded to 10 ms; a 0, which only says Naghm has none; and Naghm's own estimate, half a second off.
 */
object SyncOrigin {
    enum class Kind { NONE, AUTO, MANUAL, PHONE, CHECKED, LEGACY_AUTO, GUESS }

    /** [foundD] (beta 15): the Bluetooth delay as it was when a listening found [offsetMs] right; -1 when none did. */
    class Origin(val kind: Kind, val offsetMs: Long, val confirms: Int = 0, val at: Long = 0L, val btD: Long = BTD_UNKNOWN,
                 val foundD: Long = -1L) {
        /** The same origin for [ms] (rounded to [grid]). */
        fun at(ms: Long) = if (ms == offsetMs) this else Origin(kind, ms, confirms, at, btD, foundD)
    }

    /** The record says nothing of the Bluetooth delay (made before beta 13): the delay of then, [BtCalibration.legacyD]. */
    const val BTD_UNKNOWN = -1L
    /** The offset is the lyrics' own error alone: it goes with the Bluetooth delay as it is now. */
    const val BTD_FOLLOW = -2L

    /** Confirmations after which an automatic offset on an exact clock (the unit's own file, Naghm) is left alone. */
    const val CONFIRMS_ENOUGH = 2

    private const val FILE = "aura_lyrics_offset_src"

    // ------------------------------------------------------------------------------------------ pure (JVM-tested)
    /** The record as kept: "a|offset|confirms|at|btD|foundD" (a, m, p, c, g; btD since beta 13, foundD since beta 15). */
    fun encode(o: Origin): String {
        val k = when (o.kind) { Kind.AUTO -> "a"; Kind.MANUAL -> "m"; Kind.PHONE -> "p"; Kind.CHECKED -> "c"; Kind.GUESS -> "g"; else -> return "" }
        return "$k|${o.offsetMs}|${o.confirms}|${o.at}|${o.btD}" + if (o.foundD >= 0L) "|${o.foundD}" else ""
    }

    fun decode(s: String?): Origin? {
        if (s.isNullOrBlank()) return null
        val p = s.split('|')
        if (p.size < 2) return null
        val kind = when (p[0]) { "a" -> Kind.AUTO; "m" -> Kind.MANUAL; "p" -> Kind.PHONE; "c" -> Kind.CHECKED; "g" -> Kind.GUESS; else -> return null }
        val v = p[1].toLongOrNull() ?: return null
        return Origin(kind, v, p.getOrNull(2)?.toIntOrNull() ?: 0, p.getOrNull(3)?.toLongOrNull() ?: 0L,
            p.getOrNull(4)?.toLongOrNull() ?: BTD_UNKNOWN, p.getOrNull(5)?.toLongOrNull() ?: -1L)
    }

    /**
     * A Bluetooth song's automatic offset [o] taken apart now that the delay is known to be [dNow] (beta 15; the owner's
     * two causes): it was found right while the delay was another, so part of it, or of what was missing in it, was the
     * delay's. What is left is the lyrics' own: less than [least] is nothing (the song goes with the delay alone); more
     * is kept as theirs, and the song shows as it did. Null: nothing to take apart (the owner's own and Naghm's offsets
     * never are; nor one found with this very delay).
     */
    fun split(o: Origin, legacyD: Long, dNow: Long, least: Long): Origin? {
        if (o.kind != Kind.AUTO) return null
        val found = foundWith(o, legacyD)
        if (found < 0L || (follows(o) && kotlin.math.abs(dNow - found) < BtCalibration.MIN_CHANGE_MS)) return null
        val own = grid(o.offsetMs + (dNow - found))
        return Origin(Kind.AUTO, if (kotlin.math.abs(own) < least) 0L else own, minOf(o.confirms, 1), o.at, BTD_FOLLOW, dNow)
    }

    /** What [o] says of the song goes with the Bluetooth delay as it is: no offset, or the lyrics' own alone. */
    private fun follows(o: Origin) = o.btD == BTD_FOLLOW || o.offsetMs == 0L

    /** The Bluetooth delay as it was when a listening found the automatic offset [o] right; -1 when that is not known. */
    fun foundWith(o: Origin, legacyD: Long): Long = if (follows(o)) o.foundD else if (o.btD >= 0L) o.btD else legacyD

    /**
     * Why the song of [was] had been off, now that it is taken apart ([split]) and [own] of it is the lyrics' own: both, when
     * the offset held the delay's part as well; the lyrics, when they had passed for right (or for another error) only
     * because the delay of then was wrong. NONE: nothing to tell (nothing is left for the lyrics, and the delay was told
     * when it was set; or the delay is only a little other than it was).
     */
    fun whyApart(was: Origin, legacyD: Long, dNow: Long, own: Long): BtCalibration.Cause = when {
        own == 0L || kotlin.math.abs(dNow - foundWith(was, legacyD)) < BtCalibration.TELL_MS -> BtCalibration.Cause.NONE
        follows(was) -> BtCalibration.Cause.LYRICS
        else -> BtCalibration.Cause.BOTH
    }

    /**
     * The Bluetooth delay a Bluetooth song's offset ([o]) is set against (beta 13): what shows is the offset minus it.
     * No offset, Naghm's (the lyrics' own) or one set while the delay was known by ear: the delay as it is now
     * ([dNow]). One set on the unit before: the delay it was set with, or the delay of before beta 13 ([legacyD]) when
     * the record does not say — so the song shows as it did, whatever the delay becomes.
     */
    fun delayRef(o: Origin, legacyD: Long, dNow: Long): Long = refOf(o, legacyD).let { if (it == BTD_FOLLOW) dNow else it }

    /** As [delayRef], with [BTD_FOLLOW] for "the delay as it is now". */
    fun refOf(o: Origin, legacyD: Long): Long = when {
        o.kind == Kind.NONE || o.kind == Kind.PHONE || o.kind == Kind.GUESS || o.offsetMs == 0L -> BTD_FOLLOW
        o.btD == BTD_FOLLOW -> BTD_FOLLOW
        o.btD >= 0L -> o.btD
        else -> legacyD
    }

    /** The offset is the lyrics' own error alone, and vouched for (his on the phone, or set on the unit while the Bluetooth delay was known). */
    fun lyricsOnly(o: Origin): Boolean = o.kind == Kind.PHONE || ((o.kind == Kind.AUTO || o.kind == Kind.MANUAL) && o.btD == BTD_FOLLOW)

    /**
     * A song's offset [o] for lyrics whose words are [laterMs] later than those it was set on (beta 19: the owner's analysis site
     * timed the song again, [LyricsSite]). The same one while that is a tenth of a second at most. The owner's own goes with the
     * words he set it by, unless that is next to nothing or the words are others; any other goes, with its record: it was found
     * for times that were off.
     */
    fun onOtherTimes(o: Origin, laterMs: Long): Origin {
        if (o.kind == Kind.NONE || kotlin.math.abs(laterMs) <= Lyrics.Site.HOLDS_MS) return o
        val his = (o.kind == Kind.MANUAL || o.kind == Kind.PHONE) && o.offsetMs != 0L && laterMs != Lyrics.Site.OTHER
        val next = if (his) grid(o.offsetMs + laterMs) else 0L
        return if (kotlin.math.abs(next) <= Lyrics.Site.HOLDS_MS) Origin(Kind.NONE, 0L) else o.at(next)
    }

    /** Offsets are kept, and told to Naghm, to 10 ms, as Naghm keeps them: what comes back is then what was sent (beta 16). */
    const val GRID_MS = 10L
    fun grid(ms: Long): Long = Math.round(ms / GRID_MS.toDouble()) * GRID_MS

    /**
     * The origin of [offsetMs], the song's offset now, given its record (null: none kept). A record of another offset
     * (beta 16: up to beta 15 one song's could be written over with the next one's) leaves an offset of the unit's own whose
     * it is nobody knows: listened to once more, and read against the delay of before beta 13 ([legacyD]) or as the lyrics' own,
     * whichever leaves the song nearer to its lyrics as they are, which most songs are ([dNow]: the delay now).
     *
     * Up to beta 15 every number Naghm sent was kept as the owner's own on the phone (such a record says nothing of the
     * delay): a 0 of those says only that Naghm had none, and one it may have found itself is a guess.
     */
    fun resolve(record: Origin?, offsetMs: Long, legacyD: Long = 0L, dNow: Long = legacyD): Origin {
        if (record != null && kotlin.math.abs(record.offsetMs - offsetMs) <= GRID_MS) return when {
            record.kind != Kind.PHONE || record.btD != BTD_UNKNOWN -> record
            offsetMs == 0L -> Origin(Kind.NONE, 0L)
            mayBeEstimate(offsetMs) -> Origin(Kind.GUESS, offsetMs, at = record.at, btD = BTD_FOLLOW)
            else -> record
        }
        if (offsetMs == 0L) return Origin(Kind.NONE, 0L)
        if (record != null) return Origin(Kind.LEGACY_AUTO, offsetMs,
            btD = if (kotlin.math.abs(offsetMs) <= kotlin.math.abs(offsetMs + dNow - legacyD)) BTD_FOLLOW else legacyD)
        return if (offsetMs % 50L == 0L && kotlin.math.abs(offsetMs) <= 8000L) Origin(Kind.LEGACY_AUTO, offsetMs)
        else Origin(Kind.MANUAL, offsetMs)
    }

    // ---- beta 16: what Naghm says
    /**
     * The song on this screen is the one Naghm speaks of: by Naghm's own id once it is known ([boundId]), else by its title
     * (the Bluetooth module's may be cut). As the songs change Naghm's word of the next one comes first.
     */
    fun isNaghms(boundId: String, title: String, naghmId: String, naghmTitle: String): Boolean =
        if (boundId.isNotEmpty()) boundId == naghmId else sameTitle(naghmTitle, title)

    /** One title as two of the car's sources write it: the module may cut a long one. */
    fun sameTitle(a: String, b: String): Boolean {
        val x = a.trim()
        val y = b.trim()
        if (x.isEmpty() || y.isEmpty()) return false
        return x.equals(y, ignoreCase = true) || (x.length >= 8 && y.startsWith(x)) || (y.length >= 8 && x.startsWith(y))
    }

    /** What Naghm's offset is to the unit: nothing new, the owner's own, perhaps only Naghm's estimate, or no offset any more. */
    enum class Word { NOTHING, HIS, GUESS, GONE }

    /** Naghm's own estimate: in steps of 50 ms, and never less than this (its AudioSyncDetector). */
    private const val ESTIMATE_LEAST_MS = 450L
    private fun mayBeEstimate(ms: Long) = ms % 50L == 0L && kotlin.math.abs(ms) >= ESTIMATE_LEAST_MS
    /** A tap on Naghm's timing buttons. */
    private const val TAP_MS = 250L
    private fun same(a: Long, b: Long) = kotlin.math.abs(a - b) <= GRID_MS
    fun isTap(byMs: Long) = same(kotlin.math.abs(byMs), TAP_MS)

    /**
     * What Naghm's offset [p] says of a song whose offset here is [own]. [seen]: what Naghm's was when last looked at while
     * this song plays; null: this is the first look.
     *
     * Naghm sends one number, whoever set it: the owner (a tap is a quarter of a second; back to 0), the unit (what it sent,
     * to 10 ms), or Naghm itself, which listens on the phone 12 and 22 s into a song nobody set, and speaks for songs whose
     * lyrics are right almost as often as for those that are off. So a number it may have found itself is only a guess, and
     * nothing against what the unit's own ear or the owner's hand has set here (unless it is whole taps away from what his
     * hand set: then he went on with it on the phone); and a 0 at the first look says only that Naghm has none. A song he
     * set on the phone before is his from then on: Naghm's own estimate leaves it alone.
     */
    fun phoneWord(p: Long, seen: Long?, own: Origin): Word {
        val here = own.kind == Kind.AUTO || own.kind == Kind.MANUAL || own.kind == Kind.CHECKED || own.kind == Kind.LEGACY_AUTO
        val estimate = mayBeEstimate(p)
        if (seen == null) return when {
            p == 0L -> if (here || own.kind == Kind.NONE) Word.NOTHING else Word.GONE
            same(p, own.offsetMs) && refOf(own, 0L) == BTD_FOLLOW -> Word.NOTHING
            !estimate || (own.kind == Kind.PHONE && own.offsetMs != 0L) ||
                (own.kind == Kind.MANUAL && same(p, own.offsetMs + Math.round((p - own.offsetMs) / TAP_MS.toDouble()) * TAP_MS)) -> Word.HIS
            else -> if (here) Word.NOTHING else Word.GUESS
        }
        return when {
            same(p, seen) || (same(p, own.offsetMs) && refOf(own, 0L) == BTD_FOLLOW) -> Word.NOTHING
            // (while the song plays: his taps; what Naghm found just now waits for the unit's own ear)
            p == 0L || same(kotlin.math.abs(p - seen), TAP_MS) || !estimate -> Word.HIS
            else -> Word.NOTHING
        }
    }

    /**
     * How much of the chance is at a song's own offset before it is heard ([LyricsTimingEvidence.Before.kept]). Found by
     * listening, with what it was found with still holding ([holds]): most of it. Naghm's guess: as often right as it was on
     * the harness's songs (more for an LRC, whose lines are off by themselves more often; and more for a whole number of
     * taps, which may be the owner's). An old one whose origin nobody knows: a third.
     */
    fun chanceOf(o: Origin, holds: Boolean, wordTimed: Boolean): Double = when (o.kind) {
        Kind.AUTO -> if (holds) 0.7 else 0.0
        Kind.GUESS -> (if (wordTimed) 0.3 else 0.45) + (if (o.offsetMs % TAP_MS == 0L) 0.2 else 0.0)
        Kind.LEGACY_AUTO -> 0.35
        else -> 0.0
    }

    /**
     * Whether a listening may run for a song whose offset is of [o]: never against the owner's own (here or on the phone),
     * once for an old automatic one or Naghm's guess, again for an automatic one until it was confirmed [CONFIRMS_ENOUGH] times on an exact
     * clock ([exactClock]: the unit's own file or Naghm's milliseconds; the Bluetooth module's whole seconds differ at
     * every play). Returns the session's kind, or null.
     */
    fun listenKind(o: Origin, exactClock: Boolean): String? = when (o.kind) {
        Kind.NONE -> "first"
        Kind.AUTO -> if (exactClock && o.confirms >= CONFIRMS_ENOUGH) null else "refine"
        Kind.LEGACY_AUTO, Kind.GUESS -> "recheck"
        Kind.MANUAL, Kind.PHONE, Kind.CHECKED -> null
    }

    // ------------------------------------------------------------------------------------------ kept
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** For the Screen check: how many songs have a record of each kind ("phone15": kept as the phone's by beta 15 or before), and how many of them an offset that is not 0. */
    fun count(c: Context): org.json.JSONObject {
        val n = java.util.TreeMap<String, IntArray>()
        for (v in prefs(c).all.values) {
            val o = decode(v as? String) ?: continue
            val a = n.getOrPut(o.kind.name.lowercase() + (if (o.kind == Kind.PHONE && o.btD == BTD_UNKNOWN) "15" else "")) { IntArray(2) }
            a[0]++
            if (o.offsetMs != 0L) a[1]++
        }
        return org.json.JSONObject().apply { for ((k, a) in n) put(k, org.json.JSONArray().put(a[0]).put(a[1])) }
    }

    fun of(c: Context, title: String, artist: String, offsetMs: Long): Origin =
        resolve(decode(prefs(c).getString(Lyrics.songKey(title, artist), null)), offsetMs, BtCalibration.legacyD(c), BtMusic.effectiveDelayMs)

    fun keep(c: Context, title: String, artist: String, o: Origin) {
        val k = Lyrics.songKey(title, artist)
        val e = encode(o)
        prefs(c).edit().apply { if (e.isEmpty()) remove(k) else putString(k, e) }.apply()
    }
}
