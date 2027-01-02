package com.abdllh.aura.system

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.R
import com.abdllh.aura.ui.Snack
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The car's air conditioning by its own buttons: the CAN box takes a press of each of them and passes it on to the car ([CarWire.airOrder]), and lets it go again 50 ms later. Tried on the owner's
 * car on 2026-12-31, each by itself and with the owner's word on it; [Key.POWER] is the only one here without one. For on and off there is better: an order for each ([Said]), seen to work by the car's
 * own answers on 2027-01-02. What it stands at the box says only when it is asked ([ask]): [CarClimate].
 *
 * The order goes to the box's port itself, where the firmware's CAN app also writes: it has a door of its own for such orders, but that one refuses the inside air for this car. The port is open to
 * every app of this unit; should it not be one day, the unit's own shell writes the same bytes, as it did in the trials.
 */
object CarAir {
    /** A button of the car's own panel: its byte of the order and its bit in it. */
    enum class Key(val at: Int, val bit: Int) {
        POWER(0, 0x80), COOL(0, 0x02), INSIDE(0, 0x04), FRONT(0, 0x10), WAY(0, 0x40),
        FAN_UP(1, 0x02), FAN_DOWN(1, 0x01), WARMER(3, 0x02), COLDER(3, 0x01)
    }

    /** What the car does when it is told to by number ([CarWire.said]): the same each time, where the power button does the other of the two. */
    enum class Said(val n: Int) { OFF(3), ON(4) }

    private const val TAG = "AuraCarAir"
    private const val PORT = "/dev/ttyS2"
    /** The boxes that know these orders. */
    private const val MANAGER = "changan.raise"
    private const val HELD_MS = 50L
    /** Between one press and the next, or two of the same are one long one. */
    private const val APART_MS = 60L
    /** ...and between those of one order with several: as fast as a finger, so the car takes each for one. */
    private const val STEPS_MS = 130L
    /** So many wait at most: what a finger still holds down goes on later, and does not run on after it. */
    private const val MOST = 2

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "car-air") }
    private val waiting = AtomicInteger()
    private val asking = AtomicBoolean()
    @Volatile private var byShell = false
    @Volatile private var sent = 0
    @Volatile private var failed = 0
    @Volatile private var lastError: String? = null
    private var known: Boolean? = null

    /** Emulator (`setprop debug.aura.air 1`, then a new start): a car that is not there; what would go to it is only logged, and [PlayedAir] answers as a car would. */
    internal val played = BuildConfig.DEBUG && SystemProps.get("debug.aura.air") == "1"

    /** Can this car's air conditioning be worked from here? Asked once a start. */
    fun here(ctx: Context): Boolean = known ?: (played || CanGear.manager(ctx) == MANAGER && File(PORT).exists()).also { known = it }

    /** How long [times] presses take to go out. */
    internal fun lasts(times: Int): Long = times * (HELD_MS + if (times == 1) APART_MS else STEPS_MS)

    /** One press of [key], or [times] of them one after another ("نزّل الحرارة ثلاث درجات"). Main thread; it is on its way when this returns. */
    fun press(ctx: Context, key: Key, times: Int = 1) = go(ctx, key.name, times) { send(key) }

    /** Tells it to. As [press]. */
    fun say(ctx: Context, what: Said) = go(ctx, what.name, 1) { send(what) }

    private fun go(ctx: Context, name: String, times: Int, send: () -> String?) {
        if (waiting.get() >= MOST) return
        waiting.incrementAndGet()
        worker.execute {
            try {
                for (i in 0 until times) {
                    val why = send()
                    if (why != null) {
                        failed++
                        lastError = why
                        Log.w(TAG, "$name: $why")
                        Snack.show(ctx, R.string.climate_failed)
                        break
                    }
                    sent++
                    CarClimate.pressed()
                    Thread.sleep(if (times == 1) APART_MS else STEPS_MS)
                }
            } catch (_: InterruptedException) {
            } finally {
                waiting.decrementAndGet()
            }
        }
    }

    /** Asks the box what the air conditioning stands at: a question, which changes nothing in the car. The answer comes as all its messages do, through [CarLink]. */
    internal fun ask() {
        if (!asking.compareAndSet(false, true)) return
        worker.execute {
            try {
                if (played) { PlayedAir.answer(); return@execute }
                val q = CarWire.question(CarWire.RAW_AIR)
                if (byShell || itself { write(it, q) } != null) LocalAdb.run(echo(q), 4000)
            } finally {
                asking.set(false)
            }
        }
    }

    private fun send(key: Key): String? = out(key.name, CarWire.airOrder(key.at, key.bit), CarWire.airOrder(0, 0)) { PlayedAir.press(key) }
    private fun send(what: Said): String? = out(what.name, CarWire.said(what.n)) { PlayedAir.say(what) }

    /** Null: [parts] went out, one after the other with [HELD_MS] between them (a button's press and its letting go). [play]: what the car that is not there does. */
    private fun out(name: String, vararg parts: ByteArray, play: () -> Unit): String? {
        if (played) {
            Log.i(TAG, "$name ${parts.joinToString(" ") { CarWire.hex(it) }}")
            play()
            return null
        }
        val own = if (byShell) null else itself { fd ->
            write(fd, parts[0])
            for (i in 1 until parts.size) try { Thread.sleep(HELD_MS) } finally { write(fd, parts[i]) }
        } ?: return null
        val shell = shell(parts)
        byShell = shell == null // (once it had to go this way the next one does at once; if that failed too, both are tried again)
        return shell?.let { listOfNotNull(own, it).joinToString("; ") }
    }

    private fun itself(what: (java.io.FileDescriptor) -> Unit): String? = try {
        val fd = Os.open(PORT, OsConstants.O_WRONLY or OsConstants.O_NOCTTY or OsConstants.O_NONBLOCK, 0)
        try {
            what(fd)
        } finally {
            Os.close(fd)
        }
        null
    } catch (t: Throwable) {
        t.toString()
    }

    private fun write(fd: java.io.FileDescriptor, b: ByteArray) {
        val n = Os.write(fd, b, 0, b.size)
        if (n != b.size) throw IllegalStateException("$n of ${b.size} bytes")
    }

    private fun echo(b: ByteArray) = "printf '${b.joinToString("") { "\\x%02x".format(it) }}' > $PORT"

    private fun shell(parts: Array<out ByteArray>): String? {
        val r = LocalAdb.run(parts.joinToString(" && sleep 0.05 && ") { echo(it) } + " && echo sent", 4000)
        return if (r.ok && r.output.contains("sent")) null else "shell: ${r.output.trim().take(120)}"
    }

    /** For the Screen check: did the orders go out, and which way. */
    fun report(ctx: Context): JSONObject = JSONObject().put("here", here(ctx)).put("by", if (byShell) "shell" else "itself").put("sent", sent).put("failed", failed).put("lastError", lastError ?: JSONObject.NULL)
}
