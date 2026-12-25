package com.abdllh.aura.system

import com.abdllh.aura.system.CarLink.BACK_LEFT
import com.abdllh.aura.system.CarLink.BACK_RIGHT
import com.abdllh.aura.system.CarLink.BONNET
import com.abdllh.aura.system.CarLink.FRONT_LEFT
import com.abdllh.aura.system.CarLink.FRONT_RIGHT
import com.abdllh.aura.system.CarLink.TRUNK
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Random

/** The CAN app's frames and the box's raw messages, byte by byte as its code (v.26) packs and reads them. */
class CarWireTest {
    private fun b(hex: String) = CarWire.bytes(hex)!!
    private fun frame(hex: String) = CarWire.frame(b(hex))
    private fun raw(hex: String) = CarWire.raw(b(hex))

    // --- frames ---

    @Test fun aDoorFrame() {
        assertEquals(0, frame("6E030100FF")!!.open)
        assertEquals(FRONT_LEFT, frame("6E030180FF")!!.open)
        assertEquals(FRONT_RIGHT, frame("6E030140FF")!!.open)
        assertEquals(BACK_LEFT, frame("6E030120FF")!!.open)
        assertEquals(BACK_RIGHT, frame("6E030110FF")!!.open)
        assertEquals(TRUNK, frame("6E030108FF")!!.open)
        assertEquals(BONNET, frame("6E030104FF")!!.open)
        assertEquals(FRONT_LEFT or BACK_RIGHT or TRUNK, frame("6E030198FF")!!.open)
        assertEquals(0, frame("6E030103FF")!!.open) // (the two bits that are no door)
    }

    @Test fun aLongerDoorFrameOfAnotherBuild() {
        assertEquals(FRONT_LEFT, frame("6E030380FFFFFF")!!.open)
    }

    @Test fun theSteeringFrameBothWays() {
        assertEquals(100f, frame("6E066400 2602 5400 FF".pad())!!.steer!!, 0f)   // 100 to the right
        assertEquals(-100f, frame("6E066480 2602 2500 FF".pad())!!.steer!!, 0f)  // the size, and the sign in the high byte
        assertEquals(540f, frame("6E061C02 2602 5A00 FF".pad())!!.steer!!, 0f)
        assertEquals(-540f, frame("6E061C82 2602 0000 FF".pad())!!.steer!!, 0f)
        assertEquals(0f, frame("6E060000 2602 2D00 FF".pad())!!.steer!!, 0f)
    }

    /** The frames above are easier to read without their length: 6E 06 [06] … */
    private fun String.pad() = replace(" ", "").let { it.substring(0, 4) + "06" + it.substring(4) }

    @Test fun theSensorsFrame() {
        val f = CarWire.makeFrame(CarWire.FRAME_RADAR, 1, 2, 5, 10, 0, 0xFF, 11, 7, *IntArray(12) { 33 })
        val s = CarWire.frame(f)!!
        assertEquals(listOf(1, 2, 5, 10), s.radarBack)
        assertEquals(listOf(0, 0, 0, 7), s.radarFront) // (FF: a side the firmware leaves out; over 10 is no level either)
        assertNull(s.open)
    }

    @Test fun framesOfAnotherShapeAreIgnored() {
        assertNull(CarWire.frame(ByteArray(0)))
        assertNull(frame("6E"))
        assertNull(frame("6E0301"))
        assertNull(frame("6E0301FF"))         // no data
        assertNull(frame("6F030180FF"))       // another first byte
        assertNull(frame("6E030180FE"))       // another last byte
        assertNull(frame("6E030280FF"))       // the length says one more
        assertNull(frame("6E03018000FF"))     // and one less
        assertNull(frame("6E06026400FF"))     // steering of another length
        assertNull(CarWire.frame(CarWire.makeFrame(CarWire.FRAME_RADAR, 1, 2, 3, 4)))
        assertNull(CarWire.frame(CarWire.makeFrame(CarWire.FRAME_RADAR, *IntArray(19))))
        assertNull(CarWire.frame(CarWire.makeFrame(CarWire.FRAME_RADAR, *IntArray(21))))
        assertNull(CarWire.frame(CarWire.makeFrame(1, *IntArray(20))))   // the air: only counted
        assertNull(CarWire.frame(CarWire.makeFrame(2, *IntArray(113))))  // the car info: the gear's, only counted
        assertNull(CarWire.frame(CarWire.makeFrame(CarWire.FRAME_STEER, 0xFF, 0x7F, 0, 0, 0, 0))) // no angle of a steering wheel
    }

    // --- raw messages ---

    @Test fun rawDoors() {
        assertEquals(0, raw("2E3A03000000C2")!!.open)
        assertEquals(FRONT_LEFT, raw("2E3A03200000A2")!!.open)
        assertEquals(FRONT_RIGHT, raw("2E3A0310000000")!!.open)
        assertEquals(BACK_LEFT, raw("2E3A0308000000")!!.open)
        assertEquals(BACK_RIGHT, raw("2E3A0304000000")!!.open)
        assertEquals(TRUNK, raw("2E3A0302000000")!!.open)
        assertEquals(BONNET, raw("2E3A0301000000")!!.open)
        assertEquals(0, raw("2E3A0340000000")!!.open) // the sunroof is no door
        assertEquals(63, raw("2E3A03FF000000")!!.open)
    }

    @Test fun theKmToTheService() {
        assertEquals(5000, raw("2E3A0300138800")!!.serviceKm)
        assertEquals(0xABCD, raw("2E3A0300ABCD00")!!.serviceKm)
        assertNull(raw("2E3A0300000000")!!.serviceKm)
        assertNull(raw("2E3A0300FFFF00")!!.serviceKm)
        val doorsOnly = raw("2E3A012000")!!
        assertEquals(FRONT_LEFT, doorsOnly.open)
        assertNull(doorsOnly.serviceKm)
    }

    @Test fun tyres() {
        // 71 = 31 C, 168 = 2.3 bar (raw / 70 - 0.1); C8 and up are not negative numbers
        val s = CarWire.raw(CarWire.makeRaw(CarWire.RAW_TYRES, 71, 40, 1, 200, 168, 161, 133, 254))!!
        assertEquals(listOf<Int?>(31, 0, -39, 160), s.celsius)
        assertEquals(listOf<Float?>(2.3f, 2.2f, 1.8f, 3.53f), s.bar)
        assertNull(s.warn)
    }

    @Test fun aTyreWithoutAValue() {
        val s = CarWire.raw(CarWire.makeRaw(CarWire.RAW_TYRES, 0, 255, 71, 71, 255, 0, 168, 3))!!
        assertEquals(listOf<Int?>(null, null, 31, 31), s.celsius)
        assertEquals(listOf<Float?>(null, null, 2.3f, 0f), s.bar) // (raw 3 is a little under nothing: flat)
    }

    @Test fun tyreWarnings() {
        fun of(vararg d: Int) = CarWire.raw(CarWire.makeRaw(CarWire.RAW_TYRE_WARNINGS, *d))!!.warn
        assertEquals(listOf(false, false, false, false), of(0, 0, 0, 0))
        assertEquals(listOf(true, false, true, false), of(1, 0, 2, 0))
        for (bit in listOf(0, 1, 2, 3, 4, 5, 7)) assertEquals("bit $bit", listOf(false, true, false, false), of(0, 1 shl bit, 0, 0))
        assertEquals(listOf(false, false, false, false), of(0x40, 0, 0xFF, 0)) // (a bit the firmware does not read; no value at all)
    }

    @Test fun rawSteeringBothWays() {
        // the box counts tenths of a degree to the left
        assertEquals(100f, raw("2E2902FC1800")!!.steer!!, 0.001f)
        assertEquals(-100f, raw("2E290203E800")!!.steer!!, 0.001f)
        assertEquals(0.5f, raw("2E2902FFFB00")!!.steer!!, 0.001f)
        assertEquals(0f, raw("2E2902000000")!!.steer!!, 0f)
        assertEquals(540f, raw("2E2902EAE800")!!.steer!!, 0.001f)
        assertNull(raw("2E29027FFF00")) // no angle of a steering wheel
        assertNull(raw("2E2902800000"))
    }

    @Test fun batteryAndFuel() {
        val s = raw("2E5404057E3700F2")!!
        assertEquals(12.6f, s.volts!!, 0.001f)
        assertEquals(55, s.fuel)
        assertEquals(14.4f, raw("2E540300906400")!!.volts!!, 0.001f) // 0x90 is 144, not a negative number
        assertEquals(100, raw("2E540300906400")!!.fuel)
        val none = raw("2E54030000FF00")!!
        assertNull(none.volts)
        assertNull(none.fuel)
        assertNull(raw("2E540300FF0000")!!.volts)
        assertNull(raw("2E540300FF0000")!!.fuel)
    }

    @Test fun rawSensors() {
        val back = raw("2E22040102030000")!!
        assertEquals(listOf(10, 5, 2, 0), back.radarBack) // on the frames' scale: 3 is the nearest, 10 the farthest there
        assertNull(back.radarFront)
        val front = raw("2E23040000010900")!!
        assertEquals(listOf(0, 0, 10, 0), front.radarFront)
        assertNull(front.radarBack)
    }

    @Test fun shortAndBrokenRawMessages() {
        assertNull(CarWire.raw(ByteArray(0)))
        assertNull(raw("2E"))
        assertNull(raw("2E3A"))
        assertNull(raw("2E3A0320"))       // the length says three
        assertNull(raw("2E3A00C5"))       // no data at all
        assertNull(raw("2F3A03200000A2")) // another first byte
        assertNull(raw("2E3804010203047F"))
        assertNull(raw("2E390301020300"))
        assertNull(raw("2E29010500"))
        assertNull(raw("2E54020102"))
        assertNull(raw("2E22030102030000"))
        assertNull(raw("2E7D06060000000000"))     // only counted
        assertNull(raw("2E2106000000000000D8"))   // (the air)
        assertNotNull(raw("2E3A03200000"))        // without its check byte, by hand: enough
    }

    @Test fun nothingThrowsWhateverComes() {
        val r = Random(17)
        repeat(200_000) {
            val m = ByteArray(r.nextInt(30)).also(r::nextBytes)
            if (m.size > 2 && r.nextBoolean()) {
                m[0] = if (r.nextBoolean()) 0x6E else 0x2E
                m[1] = listOf(3, 4, 6, 0x22, 0x23, 0x29, 0x38, 0x39, 0x3A, 0x54, 0x7D)[r.nextInt(11)].toByte()
                m[2] = r.nextInt(30).toByte()
                m[m.size - 1] = 0xFF.toByte()
            }
            CarWire.frame(m)
            CarWire.raw(m)
        }
    }

    // --- the log ---

    @Test fun aLineOfTheLog() {
        val m = b("2E3A03200000A2")
        assertArrayEquals(m, CarWire.logLine("DataHandler.java--distribution--185------2E3A03200000A2"))
        assertArrayEquals(m, CarWire.logLine(CarWire.asLogged("2E3A03200000A2")))
        // the file's name and the line may be missing, and the number is written in the unit's language
        assertArrayEquals(m, CarWire.logLine("null--distribution---1------2E3A03200000A2"))
        assertArrayEquals(m, CarWire.logLine("DataHandler.java--distribution--\u0661\u0668\u0665------2E3A03200000A2"))
    }

    @Test fun linesThatAreNoMessageOfTheBox() {
        assertNull(CarWire.logLine(""))
        assertNull(CarWire.logLine("--------- beginning of main"))
        assertNull(CarWire.logLine("pid 1234"))
        assertNull(CarWire.logLine("setPrintLog:true"))
        assertNull(CarWire.logLine("DataHandler.java--distribution--185------distribution#nomal data  = is ok"))
        assertNull(CarWire.logLine("DataHandler.java--distribution--185------"))
        assertNull(CarWire.logLine("DataHandler.java--distribution--185------2E3A0"))     // cut in a byte
        assertNull(CarWire.logLine("DataHandler.java--distribution--185------2E3A03 is ok"))
        assertNull(CarWire.logLine("DataHandler.java--distribution--185"))
        assertNull(CarWire.logLine("--distribution------2E3A03200000A2")) // (the dashes of the name are not the dashes before the bytes)
        // the same printer in other methods: what goes to the box, and other devices
        assertNull(CarWire.logLine("CanProtocal.java--packMcuProtocalAndWirteToMcu--99------2E3A03200000A2"))
        assertNull(CarWire.logLine("DataHandler.java--distributionTyreDeviceData--300------2E3A03200000A2"))
        assertNull(CarWire.logLine("DataHandler.java--printLog--300------2E3A03200000A2"))
    }

    @Test fun hex() {
        assertArrayEquals(byteArrayOf(0, 0x7F, -128, -1), CarWire.bytes("007f80FF"))
        assertArrayEquals(byteArrayOf(0x2E, 0x3A), CarWire.bytes(" 2E 3A\n"))
        assertNull(CarWire.bytes(""))
        assertNull(CarWire.bytes("2E3"))
        assertNull(CarWire.bytes("2G"))
        assertNull(CarWire.bytes("\u0662\u0662")) // (Arabic digits are no hex)
        assertEquals("007F80FF", CarWire.hex(byteArrayOf(0, 0x7F, -128, -1)))
        assertEquals("007F", CarWire.hex(byteArrayOf(0, 0x7F, -128, -1), 2))
    }

    /** What the debug broadcast plays is read back as it was meant. */
    @Test fun whatIsMadeHereIsReadBack() {
        for (open in 0..63) {
            assertEquals(open, CarWire.frame(CarWire.makeDoorsFrame(open))!!.open)
            val s = CarWire.raw(CarWire.makeRawDoors(open, 5000 + open))!!
            assertEquals(open, s.open)
            assertEquals(5000 + open, s.serviceKm)
        }
        for (d in -550..550 step 7) assertEquals(d.toFloat(), CarWire.raw(CarWire.makeRawSteer(d.toFloat()))!!.steer!!, 0.001f)
        assertEquals("2E3A03200000A2", CarWire.hex(CarWire.makeRaw(CarWire.RAW_DOORS, 0x20, 0, 0)))
    }

    @Test fun theWaitsGrowAndStopGrowing() {
        assertEquals(listOf(0L, 5_000L, 30_000L, 120_000L, 600_000L, 600_000L), (0..5).map { CarWire.pause(it) })
        assertEquals(600_000L, CarWire.pause(10_000))
    }
}
