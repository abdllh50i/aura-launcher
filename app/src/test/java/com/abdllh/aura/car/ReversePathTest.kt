package com.abdllh.aura.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/** The way back over the reversing camera: where the car goes, and where that lies in the picture. */
class ReversePathTest {
    private val eye = ReversePath.Eye()
    private val way = ReversePath(eye)

    private fun ground(across: Float, along: Float, steer: Float): Pair<Float, Float> { way.ground(across, along, ReversePath.curve(steer)); return way.x to way.y }
    private fun seen(across: Float, along: Float, steer: Float): Pair<Float, Float> { way.at(across, along, ReversePath.curve(steer)); return way.u to way.v }

    @Test fun straightGoesStraight() {
        for (along in listOf(0f, .5f, 2f, 3.6f)) {
            val (x, y) = ground(.98f, along, 0f)
            assertEquals(.98f, x, 1e-4f)
            assertEquals(along, y, 1e-4f)
        }
    }

    /** The steering wheel to the right: the rear goes to the car's right, which is the right of the picture. And the same to the left. */
    @Test fun bendsWithTheSteeringWheel() {
        for (along in listOf(1f, 2f, 3.5f)) {
            val (right, back) = ground(0f, along, 300f)
            val (left, same) = ground(0f, along, -300f)
            assertTrue("$right", right > .1f)
            assertEquals(right, -left, 1e-4f)
            assertEquals(back, same, 1e-4f)
            assertTrue(back < along)
        }
        assertTrue(ground(0f, 2f, 400f).first > ground(0f, 2f, 200f).first)
    }

    /** Every point goes round the same spot on the rear axle's line, and no body changes its width on the way. */
    @Test fun isACircleRoundTheRearAxle() {
        val curve = ReversePath.curve(420f)
        val r = 1 / curve
        for (across in listOf(-.98f, 0f, .98f)) {
            val start = ground(across, 0f, 420f)
            val from = hypot(start.first - r, start.second + ReversePath.OVERHANG)
            for (along in listOf(.4f, 1.3f, 3.6f)) {
                val (x, y) = ground(across, along, 420f)
                assertEquals(from, hypot(x - r, y + ReversePath.OVERHANG), 2e-3f)
            }
        }
        for (along in listOf(.4f, 1.3f, 3.6f)) {
            val a = ground(-.98f, along, 420f)
            val b = ground(.98f, along, 420f)
            assertEquals(2 * .98f, hypot(a.first - b.first, a.second - b.second), 1e-3f)
        }
    }

    /** Nearly straight is as good as straight, with no step where the sums change over. */
    @Test fun smallAnglesAreSmooth() {
        var last = ground(.98f, 3f, 0f).first
        var s = 0f
        while (s < 20f) {
            s += .1f
            val x = ground(.98f, 3f, s).first
            assertTrue("at $s: $last -> $x", x - last in 0f.. .01f)
            last = x
        }
    }

    /** At the stop a car of this size turns in about 11 metres from kerb to kerb: the rear axle's circle has a radius near 4. */
    @Test fun turnsAsTightAsSuchACar() {
        assertEquals(4f, 1 / ReversePath.curve(530f), .35f)
        assertEquals(ReversePath.curve(560f), ReversePath.curve(2000f), 0f)
    }

    /** Farther is higher in the picture, and narrower; the middle stays the middle. */
    @Test fun getsSmallerWithTheDistance() {
        var high = Float.MAX_VALUE
        var wide = Float.MAX_VALUE
        for (i in 0..36) {
            val along = i * .1f
            val left = seen(-.98f, along, 0f)
            val right = seen(.98f, along, 0f)
            assertEquals(left.second, right.second, 1e-2f)
            assertEquals(eye.cx, (left.first + right.first) / 2, 1e-2f)
            assertTrue(left.second < high)
            assertTrue(right.first - left.first < wide)
            high = left.second
            wide = right.first - left.first
        }
        // what is close is in the picture, what is far is below the top of it
        assertTrue("$high", high in 60f..300f)
        assertTrue(seen(0f, .45f, 0f).second in 300f..600f)
    }

    /** The measured camera: what lies on the ground half a metre, one and two metres behind the bumper is where it was in the pictures, and the bumper's own edge (at a height of 507) hides what is nearer than a hand. */
    @Test fun seesWhatTheCarSaw() {
        for ((along, v) in listOf(.5f to 398f, 1f to 314f, 2f to 235f, 3.6f to 185f)) assertEquals("$along", v, seen(0f, along, 0f).second, 3f)
        assertEquals(1.96f * 220, seen(.98f, 1.2f, 0f).first - seen(-.98f, 1.2f, 0f).first, 20f)
        assertTrue(seen(0f, .1f, 0f).second > 507f)
        assertTrue(seen(0f, .16f, 0f).second < 507f)
    }

    /** What is straight below the camera is where a camera looking straight down has its middle. */
    @Test fun looksWhereItPoints() {
        for (lens in listOf(1f, .5f, .05f)) {
            val down = ReversePath(ReversePath.Eye(height = 1f, down = 90f, across = 400f, upright = 300f, cx = 512f, cy = 300f, lens = lens, inside = 0f))
            down.see(0f, 0f)
            assertEquals(512f, down.u, 1e-2f)
            assertEquals(300f, down.v, 1e-2f)
            // one metre off at one metre's height is 45 degrees: as far as it is high for a pinhole, and just the angle for a lens of the other kind
            down.see(1f, 0f)
            val off = when (lens) { 1f -> 1f; .5f -> 2 * kotlin.math.tan(Math.PI / 8).toFloat(); else -> (Math.PI / 4).toFloat() }
            assertEquals(512f + 400f * off, down.u, .3f)
        }
    }

    /** At no steering angle does a point leave for somewhere that cannot be drawn. */
    @Test fun staysDrawable() {
        for (s in -560..560 step 20) for (i in 0..40) for (a in listOf(-1.02f, 0f, 1.02f)) {
            val (u, v) = seen(a, i * .09f, s.toFloat())
            assertTrue("$s $i: $u $v", abs(u) < 3000 && abs(v) < 3000)
        }
    }

    @Test fun anEyeFromOutside() {
        assertNull(ReversePath.Eye.of(""))
        assertNull(ReversePath.Eye.of("high"))
        assertNull(ReversePath.Eye.of("NaN,30"))
        assertNull(ReversePath.Eye.of("9,30"))
        assertNull(ReversePath.Eye.of("0.9,30,451,353,512,300,2"))
        assertNull(ReversePath.Eye.of("0.9,30,451,353,512,300,1,1"))
        val e = ReversePath.Eye.of("0.8, 28")
        assertNotNull(e)
        assertEquals(.8f, e!!.height, 0f)
        assertEquals(28f, e.down, 0f)
        assertEquals(eye.across, e.across, 0f)
        assertEquals(330f, ReversePath.Eye.of("0.9,30,451,353,500,330")!!.cy, 0f)
        assertEquals(eye.lens, ReversePath.Eye.of("0.9,30,451,353,500,330")!!.lens, 0f)
        assertEquals(.5f, ReversePath.Eye.of("0.9,30,451,353,500,330,.5")!!.lens, 0f)
    }
}
