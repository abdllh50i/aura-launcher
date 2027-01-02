package com.abdllh.aura.system

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What the car's CAN box says, out of its bytes ([CarLink] brings them; docs/DEV.md, "What the car says", has where the
 * layouts come from): the frames the firmware's CAN app hands out over its binder, and the box's own raw messages as the
 * CAN app writes them into its log. No Android in this file: all of it runs in the unit tests.
 */
object CarWire {
    // the CAN app's frames: 6E, kind, length, data, FF
    const val FRAME_DOORS = 3
    const val FRAME_RADAR = 4
    const val FRAME_STEER = 6

    // the box's raw messages: 2E, kind, length, data, a check byte
    /** What the air conditioning stands at. The box never says it by itself: it has to be asked ([question]). */
    const val RAW_AIR = 0x21
    const val RAW_RADAR_BACK = 0x22
    const val RAW_RADAR_FRONT = 0x23
    const val RAW_STEER = 0x29
    const val RAW_TYRES = 0x38
    const val RAW_TYRE_WARNINGS = 0x39
    const val RAW_DOORS = 0x3A
    const val RAW_STATUS = 0x54
    /** The box makers' general message: many small ones under one kind, told apart by its first data byte. */
    const val RAW_BASIC = 0x7D
    const val BASIC_LAMPS = 0x01
    const val BASIC_SPEED = 0x03
    const val BASIC_ODOMETER = 0x04
    /** The car's own settings, one at a time: which, and what it stands at. Said only when one changes. */
    const val RAW_SETTING = 0x52
    const val SETTING_ESC = 0x50

    /** The lamps' bits as the box has them; an indicator's is on and off with its lamp. */
    const val LAMP_POSITION = 0x80
    const val LAMP_DIPPED = 0x40
    const val LAMP_HIGH = 0x20
    const val LAMP_LEFT = 0x10
    const val LAMP_RIGHT = 0x08

    /** What goes to the box for the air conditioning: six bytes with one button's bit in them, and the same with none when it is let go. */
    const val ORDER_AIR = 0x86
    /** What the maker's own voice control asks of the car, by number ([said]). */
    const val ORDER_SAID = 0xA6

    /** What goes to the box as a question: the kind of message that is to be the answer, and which of its sort. It changes nothing in the car. */
    const val QUESTION = 0x90

    /** The top bit of the six door bits in a frame and in a raw message. */
    private const val FRAME_DOOR_TOP = 0x80
    private const val RAW_DOOR_TOP = 0x20

    /** More than two turns of the steering wheel is no angle (the firmware itself stops at 550). */
    private const val STEER_MAX = 720f
    private const val KMH_MAX = 300f
    private const val KM_MAX = 2_000_000

    /** What one message says; what it does not speak of is null. Wheels: front left, front right, back left, back right. */
    class Said(
        val open: Int? = null,
        val steer: Float? = null,
        /** Left, left centre, right centre, right: 1 very near .. 10 far, 0 nothing there. */
        val radarBack: List<Int>? = null,
        val radarFront: List<Int>? = null,
        val bar: List<Float?>? = null,
        val celsius: List<Int?>? = null,
        val warn: List<Boolean>? = null,
        val volts: Float? = null,
        val fuel: Int? = null,
        val serviceKm: Int? = null,
        /** [LAMP_POSITION] and the others, all of them at this moment. */
        val lamps: Int? = null,
        val kmh: Float? = null,
        val odoKm: Int? = null,
        /** The car keeps itself from skidding (its ESC): false when that is switched off. */
        val esc: Boolean? = null,
        /** The air conditioning, in answer to a question. */
        val air: AirNow? = null,
    )

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    /** A frame of the CAN app; null: another kind, or not the length and the shape it has in the CAN app that was read. */
    fun frame(f: ByteArray): Said? {
        if (f.size < 5 || u(f, 0) != 0x6E || u(f, 2) != f.size - 4 || u(f, f.size - 1) != 0xFF) return null
        return when (u(f, 1)) {
            FRAME_DOORS -> Said(open = doorBits(u(f, 3), FRAME_DOOR_TOP)) // (some builds have more behind this byte)
            FRAME_RADAR -> if (f.size != 24) null else {
                fun levels(from: Int) = List(4) { u(f, from + it).let { l -> if (l in 1..10) l else 0 } } // (FF: a side the firmware leaves out)
                Said(radarBack = levels(3), radarFront = levels(7))
            }
            FRAME_STEER -> if (f.size != 10) null else {
                val degrees = u(f, 3) + (u(f, 4) and 0x7F) * 256f // (the size, and the sign as a bit of its own)
                steer(if (u(f, 4) >= 0x80) -degrees else degrees)
            }
            else -> null
        }
    }

    /** A raw message of the box; null: a kind that is only counted, or one cut short. The check byte is not looked at: the CAN app did. */
    fun raw(m: ByteArray): Said? {
        if (m.size < 3 || u(m, 0) != 0x2E) return null
        val n = u(m, 2)
        if (m.size < 3 + n) return null
        fun d(i: Int) = u(m, 3 + i)
        return when (u(m, 1)) {
            RAW_DOORS -> if (n < 1) null else Said(
                open = doorBits(d(0), RAW_DOOR_TOP), // (bit 6 is the sunroof)
                serviceKm = if (n < 3) null else (d(1) * 256 + d(2)).takeIf { it in 1..0xFFFE }, // (0, here and for the fuel: most likely a box that does not know it)
            )
            RAW_STEER -> if (n < 2) null else steer(-(d(0) * 256 + d(1)).toShort() / 10f) // (the box counts to the left)
            RAW_TYRES -> if (n < 8) null else Said(
                celsius = List(4) { valueOf(d(it))?.minus(40) },
                bar = List(4) { valueOf(d(4 + it))?.let { r -> hundredths(r / 70f - 0.1f).coerceAtLeast(0f) } }, // (the firmware's own sum)
            )
            RAW_TYRE_WARNINGS -> if (n < 4) null else Said(warn = List(4) { d(it) != 0xFF && d(it) and 0xBF != 0 }) // (bit 6: the firmware does not read it)
            RAW_STATUS -> if (n < 3) null else Said(volts = valueOf(d(1))?.let { it / 10f }, fuel = d(2).takeIf { it in 1..100 })
            RAW_RADAR_BACK -> if (n < 4) null else Said(radarBack = List(4) { rawLevel(d(it)) })
            RAW_RADAR_FRONT -> if (n < 4) null else Said(radarFront = List(4) { rawLevel(d(it)) })
            RAW_BASIC -> if (n < 2) null else when (d(0)) {
                BASIC_LAMPS -> Said(lamps = d(1))
                BASIC_SPEED -> if (n < 3) null else ((d(1) + d(2) * 256) / 100f).let { if (it > KMH_MAX) null else Said(kmh = it) }
                BASIC_ODOMETER -> if (n < 4) null else (d(1) + d(2) * 256 + d(3) * 65536).let { if (it in 1..KM_MAX) Said(odoKm = it) else null }
                else -> null
            }
            RAW_AIR -> if (n < 4) null else Said(air = AirNow(temp = d(3), fan = d(1), way = d(2), bits = d(0)))
            RAW_SETTING -> if (n < 2 || d(0) != SETTING_ESC) null else when (d(1)) { 1 -> Said(esc = true); 2 -> Said(esc = false); else -> null }
            else -> null
        }
    }

    private fun steer(degrees: Float) = if (abs(degrees) > STEER_MAX) null else Said(steer = degrees)

    /** The box's word for "no value" is 0 or 255. */
    private fun valueOf(raw: Int): Int? = raw.takeIf { it in 1..254 }

    private fun hundredths(v: Float) = (v * 100).roundToInt() / 100f

    /** The box's 1 far, 2 nearer, 3 very near, on the scale of the CAN app's frames (it makes the same of them). */
    private fun rawLevel(raw: Int) = when (raw) { 1 -> 10; 2 -> 5; 3 -> 2; else -> 0 }

    /** Six bits from [top] down: front left, front right, back left, back right, trunk, bonnet. [CarLink]'s count up in the same order. */
    private fun doorBits(b: Int, top: Int): Int {
        var open = 0
        for (i in 0..5) if (b and (top shr i) != 0) open = open or (1 shl i)
        return open
    }

    /**
     * What burns in front: 0 nothing, 1 the position lamps alone, 2 the dipped beam, 3 the high one. [wire] is the unit's own lamp wire, which is live with any of them and says nothing of which;
     * [box] the box's last word, null before its first (it speaks only when something changes). Nobody knows: dipped, as a car is mostly seen.
     */
    fun beam(wire: Boolean?, box: Int?): Int {
        val lit = if (box == null) 0 else box and (LAMP_POSITION or LAMP_DIPPED or LAMP_HIGH)
        return when {
            lit and LAMP_HIGH != 0 -> 3 // (a flash of it by day, too)
            wire == false || wire == null && box != null && lit == 0 -> 0
            lit == LAMP_POSITION -> 1
            else -> 2
        }
    }

    // --- the log line round a raw message ---

    /** The method that prints every raw message; the same printer is used for what goes to the box and for other devices, in methods of other names. */
    private const val PRINTED_BY = "--distribution--"
    private const val BEFORE_BYTES = "------"

    /**
     * The raw message in a line of the CAN app's log ("DataHandler.java--distribution--185------2E3A03…"), or null. The
     * file and the line number are not looked at: they may be missing, and the number is written in the unit's language.
     */
    fun logLine(line: String): ByteArray? {
        val by = line.indexOf(PRINTED_BY)
        val at = line.lastIndexOf(BEFORE_BYTES)
        if (by < 0 || at < by + PRINTED_BY.length) return null
        return bytes(line.substring(at + BEFORE_BYTES.length))
    }

    /** A raw message as the CAN app logs it (the debug broadcast's way in). */
    fun asLogged(hex: String) = "DataHandler.java${PRINTED_BY}1$BEFORE_BYTES$hex"

    /** "2E3A03…" as bytes, blanks between them allowed; null: something else. */
    fun bytes(hex: String): ByteArray? {
        val s = if (hex.any { it.isWhitespace() }) hex.filterNot { it.isWhitespace() } else hex
        if (s.isEmpty() || s.length % 2 != 0) return null
        val b = ByteArray(s.length / 2)
        for (i in b.indices) {
            val hi = digit(s[i * 2])
            val lo = digit(s[i * 2 + 1])
            if (hi < 0 || lo < 0) return null
            b[i] = (hi * 16 + lo).toByte()
        }
        return b
    }

    private fun digit(c: Char) = when (c) { in '0'..'9' -> c - '0'; in 'A'..'F' -> c - 'A' + 10; in 'a'..'f' -> c - 'a' + 10; else -> -1 }

    /** At most [max] bytes as hex. */
    fun hex(b: ByteArray, max: Int = Int.MAX_VALUE): String {
        val n = minOf(b.size, max)
        val s = StringBuilder(n * 2)
        for (i in 0 until n) s.append("0123456789ABCDEF"[u(b, i) shr 4]).append("0123456789ABCDEF"[u(b, i) and 15])
        return s.toString()
    }

    // --- made here, for the debug broadcast and the tests ---

    fun makeFrame(kind: Int, vararg data: Int) = byteArrayOf(0x6E, kind.toByte(), data.size.toByte()) + ByteArray(data.size) { data[it].toByte() } + 0xFF.toByte()

    fun makeRaw(kind: Int, vararg data: Int) = byteArrayOf(0x2E, kind.toByte(), data.size.toByte()) + ByteArray(data.size) { data[it].toByte() } +
        ((kind + data.size + data.sum()) xor 0xFF).toByte()

    fun makeDoorsFrame(open: Int) = makeFrame(FRAME_DOORS, doorByte(open, FRAME_DOOR_TOP))

    fun makeRawDoors(open: Int, serviceKm: Int) = makeRaw(RAW_DOORS, doorByte(open, RAW_DOOR_TOP), serviceKm shr 8 and 0xFF, serviceKm and 0xFF)

    fun makeRawSpeed(kmh: Float) = (kmh * 100).roundToInt().let { makeRaw(RAW_BASIC, BASIC_SPEED, it and 0xFF, it shr 8 and 0xFF, 0, 0) }

    fun makeRawOdometer(km: Int) = makeRaw(RAW_BASIC, BASIC_ODOMETER, km and 0xFF, km shr 8 and 0xFF, km shr 16 and 0xFF, 0, 0)

    /** One button of the air conditioning held: [bit] in the byte [at] of the six. No bit: let go. */
    fun airOrder(at: Int, bit: Int) = makeRaw(ORDER_AIR, *IntArray(6) { if (it == at) bit else 0 })

    /** The thing with the number [what], as if it had been asked for by voice: no button, so it does the same however things stand. */
    fun said(what: Int, value: Int = 0) = makeRaw(ORDER_SAID, what, value)

    /** "What is your [kind]?", of a kind that has several: of its [which]. */
    fun question(kind: Int, which: Int = 0) = makeRaw(QUESTION, kind, which)

    fun makeRawAir(a: AirNow) = makeRaw(RAW_AIR, a.bits, a.fan, a.way, a.temp)

    fun makeRawSteer(degrees: Float) = (-degrees * 10).roundToInt().let { makeRaw(RAW_STEER, it shr 8 and 0xFF, it and 0xFF) }

    private fun doorByte(open: Int, top: Int): Int {
        var b = 0
        for (i in 0..5) if (open and (1 shl i) != 0) b = b or (top shr i)
        return b
    }

    // --- when to try again, when to tell ---

    /** The wait before the log is opened again, after it ended [ends] times in a row. */
    fun pause(ends: Int): Long = when {
        ends <= 0 -> 0L
        ends == 1 -> 5_000L
        ends == 2 -> 30_000L
        ends == 3 -> 120_000L
        else -> 600_000L
    }

    /** The steering wheel is told in steps of this many degrees: it says something many times a second. */
    const val STEER_STEP = 2f

    /** Is what is known [now] news to somebody who was told [told]? */
    fun news(told: CarNow, now: CarNow): Boolean {
        val a = told.steer
        val b = now.steer
        val turned = if (a == null || b == null) a != b else abs(a - b) >= STEER_STEP
        return turned || told.open != now.open || told.radar != now.radar || told.tyres != now.tyres ||
            told.volts != now.volts || told.fuel != now.fuel || told.serviceKm != now.serviceKm || told.odoKm != now.odoKm || told.esc != now.esc
    }
}

/** What is known of the car at one moment; [CarLink]'s properties are these. (Its lamps and its speed change many times a second and go their own ways: [CarLamps], [CarSpeed].) */
data class CarNow(
    val open: Int? = null,
    val steer: Float? = null,
    val radar: List<Int>? = null,
    val tyres: List<CarLink.Tyre>? = null,
    val volts: Float? = null,
    val fuel: Int? = null,
    val serviceKm: Int? = null,
    val odoKm: Int? = null,
    val esc: Boolean? = null,
)

/**
 * Whom to believe, and for how long. Not safe for several threads: [CarLink] holds a lock round it.
 * The CAN app's frames come first: the firmware's settings (a left and right that had to be swapped for a car) are already in
 * them. The box's raw messages fill what no frame has said.
 */
class CarState {
    var now = CarNow(); private set

    /** The firmware's own settings, which a raw message does not have in it: front doors swapped, back doors swapped, the steering the other way round. */
    var swapFront = false
    var swapBack = false
    var mirrorSteer = false

    /** How often the unit slept since the start, and how long the last time. */
    var sleeps = 0; private set
    var lastSleepMs = 0L; private set

    /** The CAN app has spoken of the doors since it was connected, or since the unit woke. */
    var doorsFramed = false; private set
    /** Every door that was ever said to be open, by each of the two ways and as it came (for the Screen check: do both mean the same left?). */
    var everFramed = 0; private set
    var everRaw = 0; private set
    private var radarFramed = false
    private var steerFramed: Float? = null
    private var steerFramedAt = 0L
    private var steerByFrame = false
    /** The farthest the steering wheel was seen turned to the left and to the right (for the Screen check: is the scale right?). */
    var farLeft = 0f; private set
    var farRight = 0f; private set
    private var bar: List<Float?>? = null
    private var celsius: List<Int?>? = null
    private var warn: List<Boolean>? = null
    private var sleptSinceTyres = 0L
    private var clockGap: Long? = null

    /** A frame of the CAN app said [s] at [at] (any clock in ms, the same for both ways). */
    fun framed(s: CarWire.Said, at: Long) {
        s.open?.let { doorsFramed = true; everFramed = everFramed or it; now = now.copy(open = it) }
        s.steer?.let { steerFramed = it; steerFramedAt = at; turned(it, true) }
        if (s.radarBack != null && s.radarFront != null) { radarFramed = true; now = now.copy(radar = s.radarBack + s.radarFront) }
    }

    /** A raw message of the box said [s]. */
    fun raw(s: CarWire.Said, at: Long) {
        s.open?.let {
            everRaw = everRaw or it
            // frames of the doors come at every change, so after the first one they are never behind
            if (!doorsFramed) now = now.copy(open = swapped(it))
        }
        s.steer?.let { rawSteer(if (mirrorSteer) -it else it, at) }
        if (!radarFramed && (s.radarBack != null || s.radarFront != null)) {
            val old = now.radar ?: NO_RADAR
            now = now.copy(radar = (s.radarBack ?: old.take(4)) + (s.radarFront ?: old.drop(4)))
        }
        if (s.bar != null || s.warn != null) {
            bar = s.bar ?: bar
            celsius = s.celsius ?: celsius
            warn = s.warn ?: warn
            sleptSinceTyres = 0L
            val t = List(4) { CarLink.Tyre(bar?.get(it), celsius?.get(it), warn?.get(it) ?: false) }
            // a first message without a single value has said nothing (a car without the sensors)
            if (now.tyres != null || t.any { it.bar != null || it.celsius != null || it.warn }) now = now.copy(tyres = t)
        }
        s.volts?.let { now = now.copy(volts = it) }
        s.fuel?.let { now = now.copy(fuel = it) }
        s.serviceKm?.let { now = now.copy(serviceKm = it) }
        s.odoKm?.let { now = now.copy(odoKm = it) }
        s.esc?.let { now = now.copy(esc = it) }
    }

    /**
     * The CAN app hands the steering wheel out only in reverse (for the camera's lines) and in steps of 12 degrees; the box
     * says it all the time and to a tenth. So while frames come, a raw angle may only be finer than the last one, not
     * something else; without frames it is the angle.
     */
    private fun rawSteer(degrees: Float, at: Long) {
        val framed = steerFramed
        if (framed != null && at - steerFramedAt < STEER_FRAME_HOLDS_MS && abs(degrees - framed) > STEER_FRAME_STEP) return
        turned(degrees, false)
    }

    private fun turned(degrees: Float, byFrame: Boolean) {
        now = now.copy(steer = degrees)
        steerByFrame = byFrame
        farLeft = minOf(farLeft, degrees)
        farRight = maxOf(farRight, degrees)
    }

    /**
     * The car is out of reverse, and the CAN app silent about the steering wheel from here on: an angle that only it gave
     * would stand turned for the whole drive, so it is not known any more. One from the box goes on by itself.
     */
    fun reverseOver() {
        steerFramed = null
        if (steerByFrame) now = now.copy(steer = null)
    }

    private fun swapped(open: Int): Int {
        var o = open
        if (swapFront) o = swap(o, CarLink.FRONT_LEFT, CarLink.FRONT_RIGHT)
        if (swapBack) o = swap(o, CarLink.BACK_LEFT, CarLink.BACK_RIGHT)
        return o
    }

    private fun swap(o: Int, l: Int, r: Int) = (o and (l or r).inv()) or (if (o and l != 0) r else 0) or (if (o and r != 0) l else 0)

    /** The CAN app went away: what changes from one moment to the next is not known any more, nor what the car sets back by itself (its ESC is on at every start). The tyres change slowly and stay. */
    fun gone() {
        doorsFramed = false
        radarFramed = false
        steerFramed = null
        now = now.copy(open = null, steer = null, radar = null, esc = null)
    }

    /**
     * The two clocks, before anything is believed or told: uptimeMillis stands still while the unit sleeps with the ignition
     * off, elapsedRealtime does not. A gap that grew was a sleep, and the doors have been used since: true, and nobody knows
     * them until the car speaks again. The tyres' last word stays over a stop at a shop, not over a night.
     */
    fun slept(elapsed: Long, uptime: Long): Boolean {
        val gap = elapsed - uptime
        val slept = gap - (clockGap ?: gap)
        clockGap = gap
        if (slept < SLEEP_MS) return false
        sleeps++
        lastSleepMs = slept
        gone()
        now = now.copy(volts = null)
        sleptSinceTyres += slept
        if (sleptSinceTyres >= TYRES_OLD_MS) { bar = null; celsius = null; warn = null; now = now.copy(tyres = null) }
        return true
    }

    private companion object {
        const val STEER_FRAME_STEP = 13f          // (550 degrees in 45 steps: 12.2)
        const val STEER_FRAME_HOLDS_MS = 1_500L
        const val SLEEP_MS = 2_000L               // (the two clocks are read one after the other: a few ms are nothing)
        const val TYRES_OLD_MS = 60 * 60_000L
        val NO_RADAR = List(8) { 0 }
    }
}

/** What came, by kind: how often, the last one, and when. More than [MAX_KINDS] kinds are only counted together. For the Screen check. */
class CarTally {
    class Kind(var last: ByteArray) { var count = 0; var at = 0L }

    val kinds = LinkedHashMap<Int, Kind>()
    var others = 0; private set

    fun note(kind: Int, bytes: ByteArray, at: Long) {
        val k = kinds[kind] ?: if (kinds.size < MAX_KINDS) Kind(bytes).also { kinds[kind] = it } else { others++; return }
        k.count++
        k.last = bytes
        k.at = at
    }

    companion object { const val MAX_KINDS = 24 }
}
