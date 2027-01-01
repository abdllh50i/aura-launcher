package com.abdllh.aura.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.util.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

/**
 * What the car itself says: doors, tyres, steering wheel, parking sensors and a few numbers. Read and called on the main
 * thread. What the car has not said is null, and may stay so for good: most of it comes only from some CAN boxes.
 *
 * Two ways in, both through the firmware's CAN app:
 *  1. the frames of its binder, over the gear's connection ([CanGear.ear]): doors, parking sensors and, in reverse only,
 *     the steering wheel; each when it changes;
 *  2. the box's raw messages, which the CAN app writes into its log while its debug switch is on: tyres, battery, fuel and
 *     service, and doors and steering wheel as long as no frame has them. AMRI may not read another app's log, the unit's
 *     own adbd does it ([LocalAdb.stream]).
 * [CarWire] knows the bytes, [CarState] whom to believe and for how long. All of it was read out of the CAN app's code;
 * [report] is there to show what this car really sends.
 */
object CarLink {
    const val FRONT_LEFT = 1
    const val FRONT_RIGHT = 2
    const val BACK_LEFT = 4
    const val BACK_RIGHT = 8
    const val TRUNK = 16
    const val BONNET = 32

    /** [bar] and [celsius] null: this wheel gave no value. [warn]: the car itself warns about it. */
    data class Tyre(val bar: Float?, val celsius: Int?, val warn: Boolean)

    /** What stands open, as bits of the above; null: the car has not said yet. */
    var open: Int? = null; private set

    /** Front left, front right, back left, back right; null: the car has never said. */
    var tyres: List<Tyre>? = null; private set

    /** The steering wheel, degrees, + to the right (clockwise); null: never said. Told in steps of 2 degrees or more. */
    var steer: Float? = null; private set

    /** The 12 V battery in volts, the fuel left in percent, the km to the service; null: never said. */
    var volts: Float? = null; private set
    var fuel: Int? = null; private set
    var serviceKm: Int? = null; private set

    /** The odometer, km: as the car last said it, in an earlier drive if not in this one ([Prefs.carOdometer]). Null: never said. */
    var odoKm: Int? = null; private set

    /** Does the car keep itself from skidding (ESC)? False: it has been switched off. Null: not said since the start; it says so only when that changes, and is on at every start. */
    var esc: Boolean? = null; private set

    /** The parking sensors, back L LC RC R, then front L LC RC R: 1 very near .. 10 far, 0 nothing there; null: never said. The last ones may stay when the sensors go off. */
    var radar: IntArray? = null; private set

    private const val TAG = "AuraCarLink"
    private const val PKG = "com.nwd.can.setting"
    private const val ACTION_NWD_WAKE = "com.nwd.ACTION_AUTO_SLEEP_WAKE_STATE"
    private const val ACTION_SWITCH = "com.nwd.netapp.ACTION_DEBUG_DOOR"
    /** What the CAN app logs when it has heard the switch. */
    private const val SWITCH_HEARD = "setPrintLog:true"
    private const val SWITCH_AFTER_MS = 500L        // after the log is open: what it still has from before is through by then
    private const val OPEN_MS = 20_000L             // and it is open long before this
    private const val LASTED_MS = 10 * 60_000L      // a log that ran this long did not fail: the waits begin again
    const val DEBUG_CAR = "com.abdllh.aura.debug.CAR" // emulator: see [play]

    // the first words of the log's stream: the CAN app's process, or that there is none
    private const val PID = "pid "
    private const val NO_PROCESS = "the CAN app has no process"
    private const val SILENT = "the log had gone silent"
    private const val STEER_ASKS = 5
    private const val STEER_ASK_MS = 2_000L
    /**
     * The CAN app's lines under the tag of its raw messages, bare, from this second on. logd picks the process: nothing else of the unit's log is read. From a time and not "from the last line on"
     * (-T 1): for that logd counts the app's lines and then counts them off again, and Android 10's never gets to the end of it if one of them was cleared away between the two. (A clock that is set
     * back silences a reader too, until it is where it was: [LogWatch].)
     */
    private const val COMMAND = "p=\$(pidof $PKG); [ -n \"\$p\" ] || { echo '$NO_PROCESS'; exit; }; echo \"$PID\$p\"; " +
        "exec logcat --pid=\${p%% *} -v raw -T \"\$(date +%s).0\" CAN:D '*:S'"

    /** The firmware's own settings round all this, for the report: what swaps, turns round or stops its frames, its door window, its log. */
    private const val SWAP_FRONT = "car_config_front_door_need_reverse"
    private const val SWAP_BACK = "car_config_back_door_need_reverse"
    private const val MIRROR_STEER = "can_track_line_reverse"
    private val FIRMWARE = listOf(SWAP_FRONT, SWAP_BACK, MIRROR_STEER, "car_config_shielded_car_door", "car_config_shielded_rear_door", "car_config_shielded_engine_cover",
        "can_hide_door_view_4out", "can_config_obd_door", "can_config_obd_angle", "factory_backcar_track_switch", "can_forward_track_switch", "out_radar_type", "canapp_debug")

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var app: Context? = null

    // what is known, and what came: under state's lock, from the CAN app's calls and the log's thread
    private val state = CarState()
    private val frames = CarTally()
    private val raws = CarTally()
    private val basics = CarTally()
    private var told = CarNow()
    private var telling = false
    private var tyresAt = 0L

    // the connection and the log: changed on the main thread
    @Volatile private var kinds: Map<String, Boolean> = emptyMap()
    @Volatile private var connected = false
    @Volatile private var connects = 0
    @Volatile private var stream: Closeable? = null
    @Volatile private var streamAt = 0L
    @Volatile private var streams = 0
    @Volatile private var lastEnd: String? = null
    @Volatile private var switchSent: String? = null
    private var ends = 0
    private val watch = LogWatch()
    /** How often the log was opened anew because it had gone silent: ever, and in a row. */
    @Volatile private var silences = 0
    @Volatile private var silentInARow = 0
    // the log's thread
    @Volatile private var lines = 0
    /** The first of the log's lines that were no message of the box, one of each kind: what else that app has to say of its port. */
    private val said = LinkedHashMap<String, Int>()
    @Volatile private var switchHeard = false
    @Volatile private var noProcess = false
    /** Messages count from the moment the switch is sent: what the log hands out before that may be a last line from hours ago, with a door in it that is long closed. */
    @Volatile private var live = false

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun start(ctx: Context) {
        if (app != null) return
        val c = ctx.applicationContext
        app = c
        odoKm = Prefs.carOdometer.takeIf { it > 0 }
        CanGear.ear = ear
        Gear.addListener { if (Gear.current != Gear.Pos.R) hear(CarState::reverseOver) }
        hear { } // (the clocks: from here on a sleep is noticed)
        try {
            c.registerReceiver(receiver, IntentFilter().apply {
                // the unit came on again: did it sleep, and are the doors old news?
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(ACTION_NWD_WAKE)
                if (BuildConfig.DEBUG) addAction(DEBUG_CAR)
            })
        } catch (t: Throwable) {
            Log.w(TAG, "receiver: $t")
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try {
                if (i.action == DEBUG_CAR) play(i) else hear { }
            } catch (t: Throwable) {
                Log.w(TAG, "receive: $t")
            }
        }
    }

    /**
     * Something the car said, on whatever thread it came. It is told on the main thread, all that came until then at once,
     * and only what is news.
     */
    private fun hear(what: CarState.() -> Unit) = synchronized(state) {
        if (state.slept(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())) quick()
        state.what()
        if (!telling && CarWire.news(told, state.now)) { telling = true; main.post(tell) }
    }

    /** What the box says so often that it goes past [tell], each its own way: not known any more. */
    private fun quick() {
        CarLamps.silent()
        CarSpeed.silent()
        CarClimate.silent()
    }

    /** Does what the box says come through at all just now? Who wants to ask it something waits for that. */
    internal val hears: Boolean get() = live && stream != null

    private val tell = Runnable {
        val n = synchronized(state) {
            telling = false
            state.now.also { if (!CarWire.news(told, it)) return@Runnable; told = it } // (it may have gone back meanwhile)
        }
        open = n.open
        tyres = n.tyres
        val lost = steer != null && n.steer == null
        steer = n.steer
        if (lost) wantSteer()
        volts = n.volts
        fuel = n.fuel
        serviceKm = n.serviceKm
        esc = n.esc
        n.odoKm?.let { if (it != odoKm) { odoKm = it; Prefs.carOdometer = it } }
        radar = n.radar?.toIntArray()
        for (l in listeners) l()
    }

    /**
     * The box says how the steering wheel stands when that changes. Who starts the car and reverses at once has not turned it yet, and the lines over the reversing camera want to know: so it is asked,
     * a few times at most, since not every box may know this question.
     */
    private val askSteer = Runnable {
        if (steer != null || steerAsks <= 0 || !hears) return@Runnable
        steerAsks--
        steerAsked++
        CarAir.ask(CarWire.RAW_STEER)
        wantSteer(steerAsks)
    }
    private var steerAsks = 0
    private var steerAsked = 0

    private fun wantSteer(times: Int = STEER_ASKS) {
        main.removeCallbacks(askSteer)
        val c = app ?: return
        if (steer != null || !hears || !CarAir.here(c)) return
        steerAsks = times
        main.postDelayed(askSteer, STEER_ASK_MS)
    }

    // --- the binder ---

    private val ear = object : CanGear.Ear {
        /** A thread of CanGear's. */
        override fun asked(kinds: Map<String, Boolean>) {
            // left and right as the firmware was set up for this car: its frames have that in them, the raw messages do not
            val front = firmware(SWAP_FRONT) == "1"
            val back = firmware(SWAP_BACK) == "1"
            val mirror = firmware(MIRROR_STEER) == "1"
            synchronized(state) { state.swapFront = front; state.swapBack = back; state.mirrorSteer = mirror }
            main.post {
                this@CarLink.kinds = kinds
                connected = kinds.containsValue(true) // (none: it went away again while it was asked)
                connects++
                main.removeCallbacks(openLog)
                if (connected) main.postDelayed(openLog, CarWire.pause(ends))
            }
        }

        override fun frame(f: ByteArray) {
            val said = CarWire.frame(f)
            val at = SystemClock.elapsedRealtime()
            if (live && watch.frame(at)) main.post(turnOn)
            hear {
                frames.note(if (f.size > 1 && f[0] == 0x6E.toByte()) f[1].toInt() and 0xFF else STRANGE, f, at)
                if (said != null) framed(said, at)
            }
        }

        override fun other(code: Int, head: ByteArray) = synchronized(state) { frames.note(OBJECT + code, head, SystemClock.elapsedRealtime()) }

        /** The main thread. */
        override fun gone() {
            connected = false
            main.removeCallbacks(openLog)
            main.removeCallbacks(turnOn)
            main.removeCallbacks(check)
            stream?.let { it.close(); ended("the CAN app went away") }
            hear(CarState::gone)
            quick()
        }
    }

    private fun firmware(key: String): String? = try { Settings.System.getString(app!!.contentResolver, key) } catch (_: Throwable) { null }

    // --- the box's raw messages, out of the CAN app's log ---

    private val openLog = Runnable {
        if (!connected || stream != null) return@Runnable
        noProcess = false
        switchSent = null
        switchHeard = false
        live = false
        streams++
        streamAt = SystemClock.elapsedRealtime()
        due(OPEN_MS)
        var s: Closeable? = null
        s = LocalAdb.stream(COMMAND, onLine = { line(it) }, onEnd = { why -> main.post { if (stream === s) ended(why) } })
        stream = s
    }

    /** The log ended, or its app did: again after a while, the longer the more often it happened. An adbd that will not have us is left alone until the CAN app comes anew. */
    private fun ended(why: String) {
        stream = null
        main.removeCallbacks(check)
        val reason = if (noProcess) NO_PROCESS else why
        if (reason != lastEnd) Log.i(TAG, "the CAN app's log ended: $reason")
        lastEnd = reason
        ends = if (SystemClock.elapsedRealtime() - streamAt >= LASTED_MS) 1 else ends + 1
        if (connected && why != LocalAdb.REFUSED && why != LocalAdb.WANTS_KEY) main.postDelayed(openLog, CarWire.pause(ends))
    }

    private fun due(ms: Long) {
        watch.asked(SystemClock.elapsedRealtime())
        main.removeCallbacks(check)
        main.postDelayed(check, ms)
    }

    /** What was asked for has to be here by now. If it is not, this reader will not hand out anything any more ([LogWatch]): another one, at once the first time. */
    private val check = Runnable {
        val s = stream ?: return@Runnable
        if (!watch.due) return@Runnable
        s.close()
        stream = null
        live = false
        main.removeCallbacks(turnOn)
        silences++
        lastEnd = SILENT
        Log.i(TAG, "$SILENT: opened anew")
        quick()
        if (connected) main.postDelayed(openLog, CarWire.pause(silentInARow++))
    }

    /** The log's thread. */
    private fun line(s: String) {
        lines++
        val m = CarWire.logLine(s)
        watch.line(SystemClock.elapsedRealtime(), m != null)
        if (live) silentInARow = 0
        when {
            m != null -> if (live) rawMessage(m)
            s.startsWith(PID) -> main.postDelayed(turnOn, SWITCH_AFTER_MS)
            s == NO_PROCESS -> noProcess = true
            s.endsWith(SWITCH_HEARD) -> switchHeard = true
        }
        if (m == null) synchronized(said) {
            val kind = s.replace(DIGITS, "#").take(140)
            if (said.size < SAID_MOST || kind in said) said[kind] = (said[kind] ?: 0) + 1
        }
    }

    private val DIGITS = Regex("[0-9]+")
    private const val SAID_MOST = 40

    /**
     * The debug switch of the CAN app, which has it write the box's messages into its log. It holds until that app's process ends, and leaves nothing in the firmware's settings. Sent again it changes
     * nothing, but is answered again.
     */
    private val turnOn = Runnable {
        if (stream == null) return@Runnable
        val first = !live
        live = true
        due(LogWatch.ANSWER_MS)
        switchSent = try {
            app?.sendBroadcast(Intent(ACTION_SWITCH).setPackage(PKG).putExtra("ext_appkey", "canapp").putExtra("ext_cmd", "business_debug").putExtra("ext_cmd_data", "1"))
            if (first) { CarClimate.begin(); wantSteer() }
            "sent"
        } catch (t: Throwable) {
            t.toString()
        }
    }

    private fun rawMessage(m: ByteArray) {
        val said = CarWire.raw(m)
        val at = SystemClock.elapsedRealtime()
        val kind = if (m.size > 1 && m[0] == 0x2E.toByte()) m[1].toInt() and 0xFF else STRANGE
        hear {
            raws.note(kind, m, at)
            if (kind == CarWire.RAW_BASIC && m.size > 3) basics.note(m[3].toInt() and 0xFF, m, at)
            if (said != null) {
                if (said.bar != null || said.warn != null) tyresAt = at
                raw(said, at)
            }
        }
        said?.lamps?.let(CarLamps::heard)
        said?.kmh?.let(CarSpeed::heard)
        said?.air?.let(CarClimate::heard)
    }

    // --- for the Screen check ---

    private const val OBJECT = 0x100  // an object instead of a frame
    private const val STRANGE = 0x200 // not even the first byte is right
    private val FRAME_NAMES = mapOf(1 to "air", 2 to "carInfo", CarWire.FRAME_DOORS to "doors", CarWire.FRAME_RADAR to "radar", 5 to "key", CarWire.FRAME_STEER to "steer",
        OBJECT + 2 to "carInfoObject", OBJECT + 3 to "ampObject", OBJECT + 4 to "tyresObject")

    /** What came and what was made of it, on any thread. The bytes are the box's own (doors, tyres, distances): nothing personal is in them. */
    fun report(): JSONObject {
        val at = SystemClock.elapsedRealtime()
        val o = JSONObject()
        o.put("started", app != null)
        val s = stream
        o.put("binder", JSONObject().put("connected", connected).put("times", connects).put("asked", JSONObject(kinds)))
        o.put("log", JSONObject().put("running", s != null).put("forS", if (s == null) JSONObject.NULL else (at - streamAt) / 1000).put("times", streams).put("silences", silences).put("lines", lines)
            .put("switch", switchSent ?: "not sent").put("switchHeard", switchHeard).put("lastEnd", lastEnd ?: JSONObject.NULL)
            .put("said", synchronized(said) { JSONObject(said as Map<*, *>) }))
        synchronized(state) {
            o.put("frames", tally(frames, at) { FRAME_NAMES[it] ?: hex(it) })
            o.put("raw", tally(raws, at, ::hex))
            o.put("raw7D", tally(basics, at, ::hex)) // (the general message, by what it is about)
            val n = state.now
            val t = JSONObject()
            t.put("open", n.open ?: JSONObject.NULL).put("openBy", if (n.open == null) JSONObject.NULL else if (state.doorsFramed) "frame" else "raw")
            t.put("everOpenByFrame", state.everFramed).put("everOpenByRaw", state.everRaw) // (which doors were ever seen open: is left left?)
            t.put("tyres", n.tyres?.let { l -> JSONArray(l.map { w -> JSONObject().put("bar", num(w.bar)).put("c", w.celsius ?: JSONObject.NULL).put("warn", w.warn) }) } ?: JSONObject.NULL)
            t.put("tyresAgoS", if (tyresAt == 0L) JSONObject.NULL else (at - tyresAt) / 1000)
            t.put("steer", num(n.steer)).put("steerAsked", steerAsked).put("farLeft", num(state.farLeft)).put("farRight", num(state.farRight)).put("volts", num(n.volts)).put("fuel", n.fuel ?: JSONObject.NULL).put("serviceKm", n.serviceKm ?: JSONObject.NULL)
                .put("odometer", n.odoKm != null).put("esc", n.esc ?: JSONObject.NULL)
            t.put("radar", n.radar?.let { JSONArray(it) } ?: JSONObject.NULL)
            t.put("sleeps", state.sleeps).put("lastSleepS", state.lastSleepMs / 1000)
            o.put("known", t)
        }
        val f = JSONObject()
        if (app != null) for (k in FIRMWARE) f.put(k, firmware(k) ?: JSONObject.NULL)
        return o.put("firmware", f)
    }

    private fun tally(t: CarTally, at: Long, name: (Int) -> String): JSONObject {
        val o = JSONObject()
        for ((kind, k) in t.kinds) {
            o.put(if (kind == STRANGE) "strange" else name(kind), JSONObject().put("n", k.count).put("last", CarWire.hex(k.last, 40)).put("agoS", (at - k.at) / 1000))
        }
        if (t.others > 0) o.put("others", t.others)
        return o
    }

    private fun hex(kind: Int) = CarWire.hex(byteArrayOf(kind.toByte()))
    private fun num(v: Float?): Any = if (v == null) JSONObject.NULL else (v * 100).roundToInt() / 100.0

    // --- an emulator without a car ---

    /** A message of a part of the car that is only played ([PlayedAir]). */
    internal fun asIfSaid(m: ByteArray) { if (BuildConfig.DEBUG) rawMessage(m) }

    private val playedTyres = IntArray(8)
    private val playedStatus = IntArray(4)

    /**
     * A car that is not there, played through the same ways as the real bytes (debug builds):
     * --ei doors <bits, -1 not known>, --es tyres "2.3,2.3,2.2,1.8" (bar), --es temps "31,31,33,34", --ei tyrewarn <bits: 1 front
     * left, 2 front right, 4 back left, 8 back right>, --ef steer <degrees>, --ei fuel <percent>, --ef volts <volts>, --ei service
     * <km>, --es radar "0,0,0,0,0,0,0,0", --ei lamps <the box's bits>, --ef kmh <the car's own speed>, --ei odo <km>, --ei esc 0|1,
     * --es air <a button of the climate's own panel, [CarAir.Key]>, --es hex <a raw message of the box>, --es frame <a frame of the CAN app>.
     */
    private fun play(i: Intent) {
        fun numbers(key: String) = i.getStringExtra(key)?.split(',')?.map { it.trim().toFloatOrNull() }
        fun box(hex: String) { CarWire.logLine(CarWire.asLogged(hex))?.let(::rawMessage) }
        fun box(m: ByteArray) = box(CarWire.hex(m))
        if (i.hasExtra("doors")) i.getIntExtra("doors", -1).let { d -> if (d < 0) hear(CarState::gone) else ear.frame(CarWire.makeDoorsFrame(d)) }
        val bar = numbers("tyres")
        val celsius = numbers("temps")
        if (bar != null || celsius != null) {
            for (w in 0..3) {
                if (celsius != null) playedTyres[w] = celsius.getOrNull(w)?.let { (it + 40).roundToInt().coerceIn(1, 254) } ?: 0
                if (bar != null) playedTyres[4 + w] = bar.getOrNull(w)?.let { ((it + 0.1f) * 70).roundToInt().coerceIn(1, 254) } ?: 0
            }
            box(CarWire.makeRaw(CarWire.RAW_TYRES, *playedTyres))
        }
        if (i.hasExtra("tyrewarn")) i.getIntExtra("tyrewarn", 0).let { b -> box(CarWire.makeRaw(CarWire.RAW_TYRE_WARNINGS, b and 1, b shr 1 and 1, b shr 2 and 1, b shr 3 and 1)) }
        if (i.hasExtra("steer")) box(CarWire.makeRawSteer(i.getFloatExtra("steer", 0f)))
        if (i.hasExtra("volts")) playedStatus[1] = (i.getFloatExtra("volts", 0f) * 10).roundToInt().coerceIn(0, 255)
        if (i.hasExtra("fuel")) playedStatus[2] = i.getIntExtra("fuel", 0).coerceIn(0, 255)
        if (i.hasExtra("volts") || i.hasExtra("fuel")) box(CarWire.makeRaw(CarWire.RAW_STATUS, *playedStatus))
        if (i.hasExtra("service")) box(CarWire.makeRawDoors(synchronized(state) { state.now.open } ?: 0, i.getIntExtra("service", 0))) // (the box says both in one message)
        numbers("radar")?.let { r ->
            val level = IntArray(20) { r.getOrNull(it)?.roundToInt() ?: 0 }
            ear.frame(CarWire.makeFrame(CarWire.FRAME_RADAR, *level))
        }
        if (i.hasExtra("lamps")) box(CarWire.makeRaw(CarWire.RAW_BASIC, CarWire.BASIC_LAMPS, i.getIntExtra("lamps", 0) and 0xFF))
        if (i.hasExtra("kmh")) box(CarWire.makeRawSpeed(i.getFloatExtra("kmh", 0f)))
        if (i.hasExtra("odo")) box(CarWire.makeRawOdometer(i.getIntExtra("odo", 1)))
        if (i.hasExtra("esc")) box(CarWire.makeRaw(CarWire.RAW_SETTING, CarWire.SETTING_ESC, if (i.getIntExtra("esc", 1) == 0) 2 else 1))
        i.getStringExtra("air")?.let { k -> CarAir.Key.values().firstOrNull { it.name == k }?.let(PlayedAir::press) }
        i.getStringExtra("hex")?.let { box(it) }
        i.getStringExtra("frame")?.let { f -> CarWire.bytes(f)?.let { ear.frame(it) } }
    }
}
