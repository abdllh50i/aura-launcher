package com.abdllh.aura.chrome

import com.abdllh.aura.home.Screens

/**
 * What shows when and where, for what stays over every panel, with no view in it.
 */
internal object ChromeRules {
    /** The tiles' capsule, on every screen. */
    private const val CAPSULE_X = 292
    private const val CAPSULE_W = 716

    /** The one tile of the row that is no screen: it opens the climate's bar over the screen that is up ([ClimateBar]). There where the car can be asked for it ([com.abdllh.aura.system.CarAir.here]). */
    const val CLIMATE = "climate"

    /** The centre x of the tile at [index] of [count]: each in its own part of the capsule, so they are evenly spaced and the hits fill it. */
    fun tileX(index: Int, count: Int = 6): Int = CAPSULE_X + (CAPSULE_W * (2 * index + 1) + count) / (2 * count)

    /** A tile's hit: its part of the capsule, with what rounding leaves over; even, so its bitmap is on whole pixels. */
    fun tileW(count: Int = 6): Int = ((CAPSULE_W + count - 1) / count + 1) / 2 * 2

    /** The song's card: on Maps, with a song. Everywhere else he has the Music tile or Home's widget. */
    fun songCard(panel: String, song: Boolean): Boolean = song && panel == Screens.MAPS

    /**
     * The strip's speed: whenever the car is Moving and no speed card is on screen. Home on a trip; Home with no trip has it in the search's
     * slot. Maps has the column's card, unless a search or place card lies over it there ([mapsCardHidden]). Every other panel covers the whole screen, on a trip too.
     */
    fun stripSpeed(panel: String, moving: Boolean, trip: Boolean, mapsCardHidden: Boolean): Boolean = when {
        !moving -> false
        panel == Screens.HOME -> trip
        panel == Screens.MAPS -> mapsCardHidden
        else -> true
    }
}
