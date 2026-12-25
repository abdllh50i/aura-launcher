package com.abdllh.aura.car

import android.content.Context
import com.abdllh.aura.R
import com.abdllh.aura.system.CarLink
import kotlin.math.roundToInt

/**
 * What the car says ([CarLink]), weighed and put into words: what stands open, and which tyre wants a look. The numbers are the box's own through the firmware's sums, never yet compared with a gauge,
 * so AMRI's own opinion of a pressure counts only while the four of them look like a car's: a scale that is wrong must not raise four alarms.
 */
internal object CarNews {
    enum class Wheel {
        /** Nothing has come from it. */
        NONE,
        FINE, LOW, EMPTY, HIGH, HOT,
        /** The car itself warns of it, and the numbers do not say why. */
        SAID;

        val wrong: Boolean get() = this != NONE && this != FINE
    }

    /** In bar. A saloon of this size stands on 2.2 to 2.4. */
    private const val LOW = 1.9f
    private const val EMPTY = 1.6f
    private const val HIGH = 3.1f
    /** So much under the others: a slow puncture, long before [LOW]. */
    private const val APART = .35f
    private const val HOT_C = 85
    private const val PSI = 14.5038f

    /** Front left, front right, back left, back right. */
    fun wheels(tyres: List<CarLink.Tyre>?): List<Wheel> {
        if (tyres == null || tyres.size < 4) return List(4) { Wheel.NONE }
        val bars = tyres.map { it.bar }
        val usual = bars.filterNotNull().filter { it in LOW..HIGH }.sorted()
        val sane = usual.size >= 2
        val middle = if (sane) usual[usual.size / 2] else 0f
        return tyres.map { t ->
            val b = t.bar
            when {
                b != null && sane && b < EMPTY -> Wheel.EMPTY
                b != null && sane && (b < LOW || b < middle - APART) -> Wheel.LOW
                b != null && sane && b > HIGH -> Wheel.HIGH
                t.celsius != null && t.celsius >= HOT_C -> Wheel.HOT
                t.warn -> Wheel.SAID
                b == null && t.celsius == null -> Wheel.NONE
                else -> Wheel.FINE
            }
        }
    }

    /** The wheel to speak of: the worst, and of two alike the first. Null: none. */
    fun worst(wheels: List<Wheel>): Int? = ORDER.firstNotNullOfOrNull { w -> wheels.indexOf(w).takeIf { it >= 0 } }

    private val ORDER = listOf(Wheel.EMPTY, Wheel.LOW, Wheel.SAID, Wheel.HOT, Wheel.HIGH)

    fun psi(bar: Float): Int = (bar * PSI).roundToInt()

    /** `2.3`, or `33` in psi. */
    fun pressure(bar: Float, inBar: Boolean): String {
        if (!inBar) return psi(bar).toString()
        val tenths = (bar * 10).roundToInt()
        return "${tenths / 10}.${tenths % 10}"
    }

    /** What stands open, in words: a part by its name when it is alone or one of two, else the doors by their number. Null: nothing does. */
    fun open(c: Context, bits: Int): String? {
        val doors = DOORS.indices.filter { bits shr it and 1 == 1 }
        val boot = bits and CarLink.TRUNK != 0
        val bonnet = bits and CarLink.BONNET != 0
        val said = ArrayList<String>(3)
        when (doors.size) {
            0 -> { }
            1 -> said.add(c.getString(DOORS[doors[0]]))
            2 -> said.add(c.getString(R.string.car_two_doors))
            else -> said.add(c.getString(R.string.car_doors, doors.size))
        }
        if (boot) said.add(c.getString(R.string.car_boot))
        if (bonnet) said.add(c.getString(R.string.car_bonnet))
        return when {
            said.isEmpty() -> null
            said.size > 1 -> {
                val names = said.mapIndexed { i, s -> if (i == 0) s else small(s) }
                c.getString(R.string.car_open_many, names.dropLast(1).joinToString(c.getString(R.string.car_comma)) + c.getString(R.string.car_and) + names.last())
            }
            // (an adjective goes with its word: بابين مفتوحين، شنطة مفتوحة)
            doors.size == 2 -> c.getString(R.string.car_open_two, said[0])
            boot || doors.size > 2 -> c.getString(R.string.car_open_many, said[0])
            else -> c.getString(R.string.car_open_one, said[0])
        }
    }

    fun wheel(c: Context, i: Int, w: Wheel): String {
        val name = c.getString(WHEELS[i])
        return when (w) {
            Wheel.EMPTY -> c.getString(R.string.car_tyre_empty, name)
            Wheel.LOW -> c.getString(R.string.car_tyre_low, name)
            Wheel.HIGH -> c.getString(R.string.car_tyre_high, name)
            Wheel.HOT -> c.getString(R.string.car_tyre_hot, name)
            Wheel.SAID -> c.getString(R.string.car_tyre_check, small(name))
            else -> name
        }
    }

    /** Inside a sentence (in Arabic there is nothing to change). */
    private fun small(s: String) = s.replaceFirstChar { it.lowercaseChar() }

    private val DOORS = intArrayOf(R.string.car_door_fl, R.string.car_door_fr, R.string.car_door_bl, R.string.car_door_br)
    private val WHEELS = intArrayOf(R.string.car_tyre_fl, R.string.car_tyre_fr, R.string.car_tyre_bl, R.string.car_tyre_br)

    /** What the 12 V battery, the fuel and the service say, if it can be meant: a box that has none of them sends noughts. */
    fun volts(v: Float?): Float? = v?.takeIf { it in 9f..16f }
    fun fuel(v: Int?): Int? = v?.takeIf { it in 1..100 }
    fun service(v: Int?): Int? = v?.takeIf { it in 1..60_000 }

    const val FUEL_LOW = 12
    /** From here on a car's number for its fuel is believed ([lowFuel]). */
    const val FUEL_SEEN = 20
    private const val FUEL_BACK = 15

    /**
     * The fuel, when there is so little of it that it is worth a word. Only of a car that has said more than that before ([believed]): a box that sends some small number for good must not send him to a
     * station every day. [was]: it is being said already, and what sloshes in the tank does not take it back.
     */
    fun lowFuel(v: Int?, believed: Boolean, was: Boolean): Int? = fuel(v)?.takeIf { believed && it <= if (was) FUEL_BACK else FUEL_LOW }
}
