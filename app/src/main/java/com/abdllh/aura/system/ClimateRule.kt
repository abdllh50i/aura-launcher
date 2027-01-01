package com.abdllh.aura.system

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * The air conditioning at one moment, as the box says it when it is asked. [temp] in the box's own steps: 0 the coldest there is, 1 18 degrees and half a degree with each step after it, 30 the hottest.
 * [fan]: 0 is off. [way]: 0 face, 1 face and feet, 2 feet, 3 the windscreen, 4 feet and windscreen. [bits]: what is switched on ([ClimateRule.COOL] and the others).
 */
data class AirNow(val temp: Int, val fan: Int, val way: Int, val bits: Int) {
    /** What the box says before it has heard the car. */
    internal val blank get() = temp == 0 && fan == 0 && way == 0 && bits == 0
}

/**
 * What of it is believed. That those bytes are the temperature, the fan and the rest is only known from the firmware's code, and that code is wrong for some cars: so every part has to prove itself, once
 * and for good, by changing from one answer to the next. Until it has, it is as if the car had not said it. No Android in this file: its tests are in ClimateRuleTest.
 */
class ClimateRule(proved: Int = 0) {
    /** The parts that were seen moving: [TEMP], [FAN], [WAY], and the bits of [BITS] as they are. */
    var proved = proved
        private set
    var now: AirNow? = null
        private set
    private var since = 0L

    /** An answer of the box, at any clock in ms. Gives the parts that are other than they were and are believed. */
    fun hear(a: AirNow, at: Long): Int {
        val was = now
        now = a
        if (was == null) { since = at; return 0 }
        val moved = (if (a.temp != was.temp) TEMP else 0) or (if (a.fan != was.fan) FAN else 0) or (if (a.way != was.way) WAY else 0) or ((a.bits xor was.bits) and BITS)
        // (at the start the box may still be filling in what it has not heard from the car yet: that is no change)
        if (at - since >= SETTLED_MS && !was.blank && !a.blank) proved = proved or moved
        return moved and proved
    }

    /** The box went away, or the unit slept: nobody knows what it stands at, only what may be believed of the next answer. */
    fun gone() { now = null }

    val temp: Int? get() = now?.temp?.takeIf { proved and TEMP != 0 && it in 0..HOTTEST }
    val fan: Int? get() = now?.fan?.takeIf { proved and FAN != 0 && it in 0..FAN_ODD }
    val way: Int? get() = now?.way?.takeIf { proved and WAY != 0 && it in 0..4 }

    /** Does the air blow at all? Null: not known. */
    val running: Boolean? get() = fan?.let { it > 0 }

    /** Is one of [BITS] on? Null: not known. */
    fun on(bit: Int): Boolean? = now?.takeIf { proved and bit != 0 }?.let { it.bits and bit != 0 }

    companion object {
        // the box's own bits
        const val COOL = 0x08
        const val INSIDE = 0x04
        const val FRONT = 0x02
        const val BITS = COOL or INSIDE or FRONT
        const val TEMP = 0x100
        const val FAN = 0x200
        const val WAY = 0x400

        const val HOTTEST = 30
        private const val FIRST = 18f
        /** What a full bar of the fan stands for. */
        const val FAN_TOP = 7
        /** More than any fan has: then it is no fan. */
        private const val FAN_ODD = 15
        private const val SETTLED_MS = 5_000L

        /** "23", "22.5"; the two ends have no number on any car. */
        fun words(temp: Int): String = when {
            temp <= 0 -> "LO"
            temp >= HOTTEST -> "HI"
            temp % 2 == 1 -> "${FIRST.toInt() + temp / 2}"
            else -> "${FIRST.toInt() + (temp - 1) / 2}.5"
        }

        /** As it stands on a screen: "23°". */
        fun label(temp: Int): String = if (temp in 1 until HOTTEST) words(temp) + "\u00B0" else words(temp)

        /** The box's step for so many degrees; what is beyond its ends is the end. */
        fun step(celsius: Float): Int = (((celsius - FIRST) * 2).roundToInt() + 1).coerceIn(0, HOTTEST)
    }
}

/**
 * The way to a temperature where the car has only "warmer" and "colder": press, look what came of it, press the rest, look again. [step]: how far one press goes, as it was the last time; 0: not known yet.
 */
class AirReach(private val to: Int, step: Int = 0) {
    var step = step
        private set
    private var from = 0
    private var pressed = 0
    private var rounds = 0
    private var deaf = 0

    /** How often to press now that it stands at [now]: + warmer, - colder, 0: it is there, or as near as it goes. Null: it does not follow the presses. */
    fun next(now: Int): Int? {
        if (pressed != 0) {
            val moved = abs(now - from)
            if (moved == 0) { if (++deaf >= 2) return null }
            else {
                deaf = 0
                // (the far end of the scale stops it short: that says nothing of the step)
                if (now in 1 until ClimateRule.HOTTEST) step = (moved.toFloat() / abs(pressed)).roundToInt().coerceAtLeast(1)
            }
        }
        val left = to - now
        val n = when {
            left == 0 || ++rounds > ROUNDS -> 0
            step == 0 || deaf > 0 -> left.sign
            else -> (left.toFloat() / step).roundToInt()
        }
        from = now
        pressed = n
        return n
    }

    private companion object { const val ROUNDS = 4 }
}
