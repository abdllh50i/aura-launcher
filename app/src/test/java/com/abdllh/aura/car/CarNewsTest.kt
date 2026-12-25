package com.abdllh.aura.car

import com.abdllh.aura.car.CarNews.Wheel
import com.abdllh.aura.system.CarLink.Tyre
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarNewsTest {
    private fun tyres(vararg bar: Float?, celsius: List<Int?> = listOf(31, 31, 33, 34), warn: Int = 0) =
        bar.mapIndexed { i, b -> Tyre(b, celsius[i], warn shr i and 1 == 1) }

    private fun wheels(vararg bar: Float?, celsius: List<Int?> = listOf(31, 31, 33, 34), warn: Int = 0) = CarNews.wheels(tyres(*bar, celsius = celsius, warn = warn))

    @Test fun nothingCame() {
        assertEquals(List(4) { Wheel.NONE }, CarNews.wheels(null))
        assertEquals(List(4) { Wheel.NONE }, wheels(null, null, null, null, celsius = listOf(null, null, null, null)))
        assertEquals(List(4) { Wheel.NONE }, CarNews.wheels(listOf(Tyre(2.3f, 30, false))))
        assertNull(CarNews.worst(CarNews.wheels(null)))
    }

    @Test fun fourGoodOnes() {
        assertEquals(List(4) { Wheel.FINE }, wheels(2.3f, 2.3f, 2.2f, 2.2f))
        assertEquals(List(4) { Wheel.FINE }, wheels(2.5f, 2.5f, 2.2f, 2.2f)) // (more air in front than behind)
        assertNull(CarNews.worst(wheels(2.3f, 2.3f, 2.2f, 2.2f)))
    }

    @Test fun aLowOne() {
        assertEquals(listOf(Wheel.FINE, Wheel.FINE, Wheel.FINE, Wheel.LOW), wheels(2.3f, 2.3f, 2.2f, 1.8f))
        // under the others by more than they differ, long before 1.9: a slow puncture
        assertEquals(listOf(Wheel.FINE, Wheel.LOW, Wheel.FINE, Wheel.FINE), wheels(2.4f, 2.0f, 2.4f, 2.4f))
        assertEquals(List(4) { Wheel.FINE }, wheels(2.4f, 2.1f, 2.4f, 2.4f))
    }

    @Test fun anEmptyOne() {
        assertEquals(listOf(Wheel.EMPTY, Wheel.FINE, Wheel.FINE, Wheel.FINE), wheels(1.2f, 2.3f, 2.2f, 2.2f))
        assertEquals(0, CarNews.worst(wheels(1.2f, 2.3f, 2.2f, 1.8f)))
        assertEquals(3, CarNews.worst(wheels(1.8f, 2.3f, 2.2f, 1.2f)))
    }

    @Test fun tooMuchAndTooHot() {
        assertEquals(listOf(Wheel.FINE, Wheel.FINE, Wheel.HIGH, Wheel.FINE), wheels(2.3f, 2.3f, 3.3f, 2.2f))
        assertEquals(listOf(Wheel.FINE, Wheel.HOT, Wheel.FINE, Wheel.FINE), wheels(2.3f, 2.3f, 2.3f, 2.2f, celsius = listOf(40, 88, 41, 40)))
    }

    /** A scale that is wrong puts all four off: that is no four punctures. */
    @Test fun aScaleThatIsWrongSaysNothing() {
        for (all in listOf(0.0f, 0.9f, 1.4f, 4.8f, 33f)) assertEquals("$all", List(4) { Wheel.FINE }, wheels(all, all, all, all))
        // (but the car's own warning counts whatever the numbers are)
        assertEquals(listOf(Wheel.FINE, Wheel.FINE, Wheel.SAID, Wheel.FINE), wheels(.9f, .9f, .9f, .9f, warn = 4))
    }

    @Test fun theCarsOwnWarning() {
        assertEquals(listOf(Wheel.SAID, Wheel.FINE, Wheel.FINE, Wheel.FINE), wheels(2.3f, 2.3f, 2.2f, 2.2f, warn = 1))
        // the number says more than the warning
        assertEquals(Wheel.LOW, wheels(1.8f, 2.3f, 2.2f, 2.2f, warn = 1)[0])
        // a warning without a number
        assertEquals(Wheel.SAID, wheels(null, 2.3f, 2.2f, 2.2f, celsius = listOf(null, 30, 30, 30), warn = 1)[0])
    }

    @Test fun oneThatIsNotHeard() {
        assertEquals(listOf(Wheel.NONE, Wheel.FINE, Wheel.FINE, Wheel.LOW), wheels(null, 2.3f, 2.2f, 1.7f, celsius = listOf(null, 30, 30, 30)))
    }

    @Test fun onlyWrongOnesAreWrong() {
        assertFalse(Wheel.NONE.wrong)
        assertFalse(Wheel.FINE.wrong)
        for (w in listOf(Wheel.LOW, Wheel.EMPTY, Wheel.HIGH, Wheel.HOT, Wheel.SAID)) assertTrue("$w", w.wrong)
    }

    @Test fun asNumbers() {
        assertEquals("33", CarNews.pressure(2.3f, false))
        assertEquals("2.3", CarNews.pressure(2.3f, true))
        assertEquals("2.0", CarNews.pressure(1.96f, true))
        assertEquals("26", CarNews.pressure(1.8f, false))
        assertEquals("0.0", CarNews.pressure(0f, true))
    }

    @Test fun whatCannotBeMeant() {
        assertNull(CarNews.volts(0f)); assertNull(CarNews.volts(25.5f)); assertEquals(12.6f, CarNews.volts(12.6f)!!, 0f)
        assertNull(CarNews.fuel(0)); assertNull(CarNews.fuel(255)); assertEquals(55, CarNews.fuel(55))
        assertNull(CarNews.service(0)); assertNull(CarNews.service(65535)); assertEquals(5000, CarNews.service(5000))
    }
}
