package com.abdllh.aura.car

/**
 * How the steering wheel stands, for the lines over the reversing camera, also while the car has not said it. The CAN box tells of the wheel when it moves and at no other time, and has no answer to the
 * question for it (the firmware puts that three times a second in every reverse). So after a start it is unknown until somebody touches the wheel, just when many a car is backed out of where it stood.
 *
 * But a wheel stands as it was left. That is kept over the stop, until the box says something else, or until the car has driven without a word of it: then the box is not being heard. With nothing to go
 * by it is taken for straight, as lines that do not bend at all take it, where its every movement is going to be told; elsewhere nobody knows. Main thread, and no Android in this file: it runs in the
 * unit tests. [keep] writes down how it was left (null: nothing any more).
 */
internal class WheelLeft(private var left: Float?, private val keep: (Float?) -> Unit) {
    private var stopped = false

    /** The unit goes to sleep ([yes]), with the wheel at [steer] as far as the car has said it; or it is awake again. */
    fun asleep(yes: Boolean, steer: Float?) {
        stopped = yes
        if (yes) set(steer)
    }

    /** News of the car: the wheel stands at [steer] (null: not said since the start, or not any more), and it goes [kmh]. */
    fun heard(steer: Float?, kmh: Float?) = when {
        (kmh ?: 0f) >= DRIVES -> set(null)
        steer == null || steer == left -> {}
        stopped -> set(steer) // (turned once more before the car went quiet)
        else -> set(null)
    }

    /** Degrees, + to the right; null: nobody knows. [told]: every movement of the wheel is going to be heard. */
    fun now(steer: Float?, told: Boolean): Float? = steer ?: left ?: if (told) 0f else null

    private fun set(v: Float?) {
        if (v == left) return
        left = v
        keep(v)
    }

    companion object {
        /** km/h: this is no car that is moved about where it stands, and no jump of the GPS either. */
        const val DRIVES = 15f
    }
}
