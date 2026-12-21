package com.abdllh.aura.music.autosync

import kotlin.math.abs

/**
 * The Bluetooth delay as beta 13 and 14 learnt it (a vote: the weighted median of the songs' implied delays, trusted once
 * songs of weight 3 agree on it), as it shipped: what the harness compares beta 15's [com.abdllh.aura.music.BtCalibration]
 * with.
 */
object Beta14Calibration {
    class Measure(val dTrue: Long, val weight: Double)

    fun weightOf(words: Boolean): Double = if (words) 1.5 else 1.0

    /** The delay to set after [ms] (a song each) while [dNow] is set, or null. */
    fun change(ms: List<Measure>, dNow: Long): Long? {
        val last = ms.takeLast(12)
        if (last.isEmpty()) return null
        val xs = last.sortedBy { it.dTrue }
        val total = xs.sumOf { it.weight }
        var acc = 0.0
        var med = xs.last().dTrue
        for (m in xs) {
            acc += m.weight
            if (acc >= total / 2.0) { med = m.dTrue; break }
        }
        val inn = xs.filter { abs(it.dTrue - med) <= 150L }
        val agree = inn.sumOf { it.weight }
        val d = Math.round(inn.sumOf { it.dTrue * it.weight } / agree / 10.0) * 10L
        return if (agree < 3.0 || agree < 0.6 * total || abs(d - dNow) < 80L) null else d.coerceIn(0L, 2000L)
    }
}
