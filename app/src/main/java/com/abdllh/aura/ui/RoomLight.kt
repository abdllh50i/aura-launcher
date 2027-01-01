package com.abdllh.aura.ui

/**
 * The light in the car's room on Home: the sun's, where the car is ([Daylight]). Under the dark look night, dusk from Maghrib on and dawn before sunrise; under the light one day, the first hour of the morning and
 * the last of the afternoon. `tools/car3d/room.py` draws the six. What is on the screen keeps its light ([of]) until [ThemeSwap] finds another one due and takes it, the wall and the car at once. No Android in
 * the rule ([at], RoomLightTest).
 */
object RoomLight {
    /** [part]: what its files are called between the stem and the theme. [cast]: what the light does to the car's own colours. */
    enum class Hour(@JvmField val part: String, r: Float, g: Float, b: Float) {
        NIGHT("", 1f, 1f, 1f), DUSK("-dusk", 1.03f, .975f, .965f), DAWN("-dawn", 1.02f, .985f, 1f),
        DAY("", 1f, 1f, 1f), MORNING("-morning", 1.01f, 1f, .985f), EVENING("-evening", 1.02f, .99f, .96f);

        @JvmField val cast = floatArrayOf(r, g, b)
    }

    @Volatile private var dark: Hour? = null
    @Volatile private var light: Hour? = null

    /** The light that theme has on the screen; asked for the first time, the sun's of now. */
    fun of(night: Boolean): Hour = (if (night) dark else light) ?: wanted(night).also { take(night, it) }

    fun take(night: Boolean, h: Hour) { if (night) dark = h else light = h }

    /** The one it should have now. */
    fun wanted(night: Boolean): Hour {
        forced?.let { f -> if ((f.ordinal < Hour.DAY.ordinal) == night) return f }
        val (lat, lon) = Daylight.place()
        val t = System.currentTimeMillis()
        val h = Daylight.altitude(lat, lon, t)
        return at(night, h, Daylight.altitude(lat, lon, t + 60_000L) > h)
    }

    /** Debug builds: one light whatever the hour (HomeProbe; `setprop debug.aura.room dusk` for a start in it). */
    @Volatile var forced: Hour? = if (com.abdllh.aura.BuildConfig.DEBUG) com.abdllh.aura.system.SystemProps.get("debug.aura.room").let { p -> Hour.values().firstOrNull { it.name.equals(p, true) } } else null

    /** By the sun's height, degrees, and whether it goes up. A look chosen for the whole day has its plain light where the sun says the other one. */
    fun at(night: Boolean, height: Double, rising: Boolean): Hour = when {
        night -> if (rising && height > -13 && height < 6) Hour.DAWN else if (!rising && height > -11 && height < 6) Hour.DUSK else Hour.NIGHT
        height < -3 || height > 13 -> Hour.DAY
        else -> if (rising) Hour.MORNING else Hour.EVENING
    }
}
