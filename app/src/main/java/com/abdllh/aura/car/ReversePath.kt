package com.abdllh.aura.car

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * Where the car goes when it reverses with its steering wheel as it stands, and where that lies in the reversing camera's picture. No Android in this file: all of it runs in the unit tests.
 *
 * On the ground, in metres: [x] across, to the right in the picture (which is turned round as in a mirror, so that it is the car's own right side too), [y] away from the rear bumper.
 */
internal class ReversePath(private val eye: Eye = Eye()) {
    /**
     * The camera: how high it sits, how far it looks down, how many of the picture's dots one radian is at its axis (the picture is pulled wider than it was taken, so across and down are two numbers),
     * where its axis meets the picture, and how its [lens] draws what lies farther off: 1 as a pinhole does, straight lines straight; towards 0 equal angles equally long, as the widest ones do.
     *
     * The usual one is measured, out of pictures of an Eado's own camera: the ground's marks as the car rolled over them, kerbs and the edges of houses, the wheel of the car beside it for the size. It is
     * sure to about a tenth of every distance.
     */
    class Eye(
        val height: Float = .9f,
        val down: Float = 38.3f,
        val across: Float = 345f,
        val upright: Float = 272f,
        val cx: Float = 499f,
        val cy: Float = 308f,
        val lens: Float = .885f,
        /** Its glass is this far inside the bumper's edge. */
        val inside: Float = .09f,
    ) {
        companion object {
            /** From `height,down,across,upright,cx,cy,lens`, the beginning of it or all; null: not a camera. */
            fun of(s: String): Eye? {
                val n = s.split(',').map { it.trim().toFloatOrNull()?.takeIf(Float::isFinite) ?: return null }
                val usual = Eye()
                val e = Eye(n[0], n.getOrElse(1) { usual.down }, n.getOrElse(2) { usual.across }, n.getOrElse(3) { usual.upright }, n.getOrElse(4) { usual.cx }, n.getOrElse(5) { usual.cy },
                    n.getOrElse(6) { usual.lens })
                return e.takeIf { n.size <= 7 && it.height in .3f..2f && it.down in 0f..85f && it.across in 150f..1500f && it.upright in 100f..1500f && it.cx in 0f..1024f && it.cy in -300f..900f &&
                    it.lens in .05f..1f }
            }
        }
    }

    private val sin = sin(eye.down.rad)
    private val cos = cos(eye.down.rad)

    /** The last answer of [ground] and [see]. */
    var x = 0f; private set
    var y = 0f; private set
    var u = 0f; private set
    var v = 0f; private set

    /** The point that lies [across] of the car's middle at its bumper, after the car went back by [along] with the front wheels at [curve]. */
    fun ground(across: Float, along: Float, curve: Float) {
        val turn = curve * along
        val s = sin(turn)
        val c = cos(turn)
        // (the turning point lies on the rear axle's line, at 1/curve to the side; near to straight the two quotients go over into their limits)
        val aside = if (abs(turn) < SMALL) curve * along * along / 2 else (1 - c) / curve
        val back = if (abs(turn) < SMALL) along else s / curve
        x = across * c + OVERHANG * s + aside
        y = -across * s + OVERHANG * c + back - OVERHANG
    }

    /** Where the ground at [gx], [gy] is in the picture. */
    fun see(gx: Float, gy: Float) {
        val far = gy + eye.inside
        val deep = far * cos + eye.height * sin
        val low = eye.height * cos - far * sin
        val off = hypot(gx, low)
        val angle = atan2(off, deep)
        val k = if (off < 1e-4f) 0f else tan(min(eye.lens * angle, WIDEST)) / eye.lens / off
        u = eye.cx + eye.across * k * gx
        v = eye.cy + eye.upright * k * low
    }

    /** [ground], seen. */
    fun at(across: Float, along: Float, curve: Float) {
        ground(across, along, curve)
        see(x, y)
    }

    companion object {
        /** A saloon of the Eado's size. */
        const val WHEELBASE = 2.7f
        /** From the rear axle to the bumper. */
        const val OVERHANG = 1f
        /** Turns of the steering wheel to one of the front wheels'. Measured on the road: how the car turned (by satellite) against what it said of its steering wheel, 200 times. */
        const val RATIO = 16.3f
        /** Half of the way the car needs: its body and a hand's width. */
        const val SIDE = .98f
        private const val SMALL = 1e-3f
        /** (beyond it a lens draws nothing that lies anywhere near) */
        private const val WIDEST = 1.45f
        private const val MOST = 560f

        private val Float.rad: Float get() = (this * PI / 180).toFloat()

        /** One over the turning circle's radius for a steering wheel at [steer] degrees: + to the right, as the rear of the car goes then. */
        fun curve(steer: Float): Float = tan((steer.coerceIn(-MOST, MOST) / RATIO).rad) / WHEELBASE
    }
}
