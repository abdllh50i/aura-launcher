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
 * - PHONE: Naghm's (the iPhone's own setting or its own listening): never fought.
 * - CHECKED: an offset of before beta 11 that was listened to once and left as it was.
 *
 * An offset with no record of its own (kept before beta 11) is LEGACY_AUTO when it looks like beta 10's automatic one
 * (a multiple of 50 ms within +-8 s: beta 10 locked on that grid and kept it as if the owner had set it, possibly
 * wrong), which is listened to once more; any other is MANUAL (a tap gives an offset to the millisecond). A record
 * whose offset is not the song's offset any more (new lyrics, another timing) counts for nothing.
 *
 * beta 13, the owner's two causes of a late or early lyric: the Bluetooth delay (the same for every song on his car,
 * [BtCalibration]) and the lyrics' own timing (each song's; off on his phone too). A record keeps [Origin.btD], the
 * Bluetooth delay its offset was set against. An offset set on the unit before that delay was known by ear holds both
 * causes together, so the song goes on showing as it did when the delay changes later ([delayRef]); one set while the
 * delay is known ([BTD_FOLLOW]) is the lyrics' own error alone, as Naghm's are, and goes with the delay as it is.
 *
 * beta 15: an automatic one also keeps the delay it was found right with ([Origin.foundD]), so once the delay is known, or
 * turns out to be another, the offset is taken apart into the delay's part and the lyrics' own ([split]).
 */
object SyncOrigin {
    enum class Kind { NONE, AUTO, MANUAL, PHONE, CHECKED, LEGACY_AUTO }

    /** [foundD] (beta 15): the Bluetooth delay as it was when a listening found [offsetMs] right; -1 when none did. */
    class Origin(val kind: Kind, val offsetMs: Long, val confirms: Int = 0, val at: Long = 0L, val btD: Long = BTD_UNKNOWN,
                 val foundD: Long = -1L)

    /** The record says nothing of the Bluetooth delay (made before beta 13): the delay of then, [BtCalibration.legacyD]. */
    const val BTD_UNKNOWN = -1L
    /** The offset is the lyrics' own error alone: it goes with the Bluetooth delay as it is now. */
    const val BTD_FOLLOW = -2L

    /** Confirmations after which an automatic offset on an exact clock (the unit's own file, Naghm) is left alone. */
    const val CONFIRMS_ENOUGH = 2

    private const val FILE = "aura_lyrics_offset_src"

    // ------------------------------------------------------------------------------------------ pure (JVM-tested)
    /** The record as kept: "a|offset|confirms|at|btD|foundD" (a, m, p, c; btD since beta 13, foundD since beta 15). */
    fun encode(o: Origin): String {
        val k = when (o.kind) { Kind.AUTO -> "a"; Kind.MANUAL -> "m"; Kind.PHONE -> "p"; Kind.CHECKED -> "c"; else -> return "" }
        return "$k|${o.offsetMs}|${o.confirms}|${o.at}|${o.btD}" + if (o.foundD >= 0L) "|${o.foundD}" else ""
    }

    fun decode(s: String?): Origin? {
        if (s.isNullOrBlank()) return null
        val p = s.split('|')
        if (p.size < 2) return null
        val kind = when (p[0]) { "a" -> Kind.AUTO; "m" -> Kind.MANUAL; "p" -> Kind.PHONE; "c" -> Kind.CHECKED; else -> return null }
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
        val own = o.offsetMs + (dNow - found)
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
        o.kind == Kind.NONE || o.kind == Kind.PHONE || o.offsetMs == 0L -> BTD_FOLLOW
        o.btD == BTD_FOLLOW -> BTD_FOLLOW
        o.btD >= 0L -> o.btD
        else -> legacyD
    }

    /** The offset is the lyrics' own error alone (Naghm's, or set on the unit while the Bluetooth delay was known). */
    fun lyricsOnly(o: Origin): Boolean = o.kind == Kind.PHONE || (o.kind != Kind.NONE && o.btD == BTD_FOLLOW)

    /** The origin of [offsetMs], the song's offset now, given its record (null: none kept). */
    fun resolve(record: Origin?, offsetMs: Long): Origin {
        if (record != null && record.offsetMs == offsetMs) return record
        if (offsetMs == 0L) return Origin(Kind.NONE, 0L)
        return if (offsetMs % 50L == 0L && kotlin.math.abs(offsetMs) <= 8000L) Origin(Kind.LEGACY_AUTO, offsetMs)
        else Origin(Kind.MANUAL, offsetMs)
    }

    /**
     * Whether a listening may run for a song whose offset is of [o]: never against the owner's own or Naghm's, once
     * for an old automatic one, again for an automatic one until it was confirmed [CONFIRMS_ENOUGH] times on an exact
     * clock ([exactClock]: the unit's own file or Naghm's milliseconds; the Bluetooth module's whole seconds differ at
     * every play). Returns the session's kind, or null.
     */
    fun listenKind(o: Origin, exactClock: Boolean): String? = when (o.kind) {
        Kind.NONE -> "first"
        Kind.AUTO -> if (exactClock && o.confirms >= CONFIRMS_ENOUGH) null else "refine"
        Kind.LEGACY_AUTO -> "recheck"
        Kind.MANUAL, Kind.PHONE, Kind.CHECKED -> null
    }

    // ------------------------------------------------------------------------------------------ kept
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun of(c: Context, title: String, artist: String, offsetMs: Long): Origin =
        resolve(decode(prefs(c).getString(Lyrics.songKey(title, artist), null)), offsetMs)

    fun keep(c: Context, title: String, artist: String, o: Origin) {
        val k = Lyrics.songKey(title, artist)
        val e = encode(o)
        prefs(c).edit().apply { if (e.isEmpty()) remove(k) else putString(k, e) }.apply()
    }
}
