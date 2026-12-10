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
 */
object SyncOrigin {
    enum class Kind { NONE, AUTO, MANUAL, PHONE, CHECKED, LEGACY_AUTO }

    class Origin(val kind: Kind, val offsetMs: Long, val confirms: Int = 0, val at: Long = 0L)

    /** Confirmations after which an automatic offset on an exact clock (the unit's own file, Naghm) is left alone. */
    const val CONFIRMS_ENOUGH = 2

    private const val FILE = "aura_lyrics_offset_src"

    // ------------------------------------------------------------------------------------------ pure (JVM-tested)
    /** The record as kept: "a|offset|confirms|at" (a, m, p, c). */
    fun encode(o: Origin): String {
        val k = when (o.kind) { Kind.AUTO -> "a"; Kind.MANUAL -> "m"; Kind.PHONE -> "p"; Kind.CHECKED -> "c"; else -> return "" }
        return "$k|${o.offsetMs}|${o.confirms}|${o.at}"
    }

    fun decode(s: String?): Origin? {
        if (s.isNullOrBlank()) return null
        val p = s.split('|')
        if (p.size < 2) return null
        val kind = when (p[0]) { "a" -> Kind.AUTO; "m" -> Kind.MANUAL; "p" -> Kind.PHONE; "c" -> Kind.CHECKED; else -> return null }
        val v = p[1].toLongOrNull() ?: return null
        return Origin(kind, v, p.getOrNull(2)?.toIntOrNull() ?: 0, p.getOrNull(3)?.toLongOrNull() ?: 0L)
    }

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
