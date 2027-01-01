package com.abdllh.aura.voice

import com.abdllh.aura.util.Prefs

/**
 * The last wakes by the name, for the report ([com.abdllh.aura.diag.Collect]): when each was, how sure the ear was of it, whether it was meant, and by which of the two names, so that these can be compared
 * and their limits ([CallName.limits]) set by what happens in the car. Numbers only: nothing that was said is kept anywhere.
 */
internal object WakeDiary {
    class Wake(val score: Float, val name: CallName)

    private const val KEY = "amriWakes"
    private const val KEPT = 60

    /** [meant]: a request followed (true), nothing did or it was sent away (false), nobody knows (null). */
    fun keep(w: Wake, meant: Boolean?) {
        val line = "${System.currentTimeMillis() / 1000}:${Math.round(w.score * 10)}:${if (meant == null) "?" else if (meant) "y" else "n"}:${w.name.key[0]}"
        Prefs.raw.edit().putString(KEY, (all() + line).takeLast(KEPT).joinToString(" ")).apply()
    }

    /** "seconds:score x 10:y|n|?:s|g", the oldest first (those of beta.23, for the name before these two, have no letter at the end). */
    fun all(): List<String> = Prefs.raw.getString(KEY, null)?.split(' ')?.filter { it.isNotEmpty() } ?: emptyList()
}
