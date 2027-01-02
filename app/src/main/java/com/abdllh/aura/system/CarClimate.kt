package com.abdllh.aura.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.abdllh.aura.car.CarPopup
import com.abdllh.aura.util.Prefs
import com.abdllh.aura.voice.Command
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the car's air conditioning stands at: its temperature, the fan, what is switched on. The CAN box never says it by itself, but it answers when it is asked ([CarAir.ask]), so it is asked once a
 * second while the screen is on, and quicker while somebody turns it or the climate's bar is open. What of an answer is believed is for [ClimateRule] to say: a part of it that has never been seen to
 * move is null here, and whoever shows it leaves it out. All of it on the main thread, but for [heard].
 *
 * The firmware has a window of its own for the same, over the whole screen for ten seconds at each change. It would come with the answers, so it is put away before the first question ([CarPopup.airAway]).
 */
object CarClimate {
    private const val TAG = "AuraClimate"
    private const val PROVED = "airProved"
    private const val STEP = "airStep"
    private const val SLOW_MS = 1_000L
    private const val QUICK_MS = 250L
    private const val QUICK_FOR_MS = 3_000L
    /** So many questions without an answer: a box that does not know this one is left alone until it comes anew. */
    private const val DEAF_AFTER = 12
    /** What changed so soon after a press from here is that press's doing. */
    private const val OURS_MS = 2_500L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(Int) -> Unit>()
    private var app: Context? = null
    private var rule = ClimateRule()
    private var awake = true
    private var deaf = false
    private var unanswered = 0
    private var quickUntil = 0L
    private var pressedAt = -1_000_000L
    private var asked = 0
    private var answers = 0
    private var changes = 0

    /** In the box's steps ([ClimateRule.words] has the number of degrees). */
    val temp: Int? get() = rule.temp
    val fan: Int? get() = rule.fan
    val way: Int? get() = rule.way
    val running: Boolean? get() = rule.running
    fun on(bit: Int): Boolean? = rule.on(bit)

    /** Does it stand so already that [cmd] would change nothing? Not known: no. Any thread. */
    internal fun already(cmd: Command): Boolean {
        val want = cmd as? Command.Air ?: return false
        return when (want.ask) {
            Command.AirAsk.ON -> running == true
            Command.AirAsk.OFF -> running == false
            Command.AirAsk.INSIDE -> want.to == 1f && on(ClimateRule.INSIDE) == true
            Command.AirAsk.FRONT -> want.to == 1f && on(ClimateRule.FRONT) == true
            else -> false
        }
    }

    /** Somebody looks at all of it just now (the climate's bar is open): it is asked quicker, and no change needs to be shown elsewhere. */
    var watched = false
        set(v) {
            field = v
            if (v) { quickUntil = SystemClock.uptimeMillis() + QUICK_FOR_MS; main.post(tick) }
        }

    /** Was the last change of AMRI's own making? */
    val ours: Boolean get() = SystemClock.uptimeMillis() - pressedAt < OURS_MS

    /** [l] gets the parts that changed ([ClimateRule.TEMP] and the others); 0: it is known anew, or not any more. */
    fun addListener(l: (Int) -> Unit) { listeners.add(l) }
    fun removeListener(l: (Int) -> Unit) { listeners.remove(l) }

    fun start(ctx: Context) {
        if (app != null) return
        val c = ctx.applicationContext
        if (!CarAir.here(c)) return
        app = c
        rule = ClimateRule(Prefs.raw.getInt(PROVED, 0))
        awake = try { (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive } catch (_: Throwable) { true }
        try {
            c.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(x: Context, i: Intent) {
                    awake = i.action == Intent.ACTION_SCREEN_ON
                    if (awake) begin() else silence()
                }
            }, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) })
        } catch (t: Throwable) {
            Log.w(TAG, "receiver: $t")
        }
        if (CarAir.played) begin()
    }

    /** The box's messages can be heard from here on ([CarLink]). */
    internal fun begin() {
        main.post {
            deaf = false
            unanswered = 0
            tick.run()
        }
    }

    /** They cannot any more, or the unit slept: nobody knows what it stands at. Any thread. */
    internal fun silent() { main.post { silence() } }

    private fun silence() {
        if (rule.now == null) return
        rule.gone()
        for (l in listeners) l(0)
    }

    /** A button of it was pressed from here: what comes of it is wanted at once. Any thread. */
    internal fun pressed() {
        main.post {
            pressedAt = SystemClock.uptimeMillis()
            quickUntil = pressedAt + QUICK_FOR_MS
            main.removeCallbacks(tick)
            main.postDelayed(tick, QUICK_MS / 2)
        }
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            val c = app ?: return
            if (!awake || deaf || !(CarAir.played || CarLink.hears)) return // ([begin] starts it again)
            if (CarPopup.airAway(c)) {
                if (++unanswered > DEAF_AFTER) {
                    Log.i(TAG, "no answer: this box is not asked any more")
                    deaf = true
                    if (answers == 0) CarPopup.airBack(c)
                    silence()
                    return
                }
                asked++
                CarAir.ask()
            }
            main.postDelayed(this, if (SystemClock.uptimeMillis() < quickUntil || watched) QUICK_MS else SLOW_MS)
        }
    }

    /** The box's answer, on whatever thread it came. */
    internal fun heard(a: AirNow) { main.post { take(a) } }

    private fun take(a: AirNow) {
        answers++
        unanswered = 0
        val first = rule.now == null
        val was = rule.proved
        val moved = rule.hear(a, SystemClock.elapsedRealtime())
        if (rule.proved != was) {
            Log.i(TAG, "believed from now on: ${Integer.toHexString(rule.proved)}")
            Prefs.raw.edit().putInt(PROVED, rule.proved).apply()
        }
        if (moved != 0) {
            changes++
            quickUntil = SystemClock.uptimeMillis() + QUICK_FOR_MS
        }
        if (moved != 0 || first) for (l in listeners) l(moved)
        val t = SystemClock.uptimeMillis()
        for (s in settling.toList()) s.hear(a, t)
    }

    // --- what the voice asks of it: to press and to see what came of it ---

    private val settling = ArrayList<Settling>()

    /** Waits for what it comes to rest at from now on: the same answer over [SAME_MS]. [then] gets the last one, or null when there was none. */
    private class Settling(private val then: (AirNow?) -> Unit) {
        private val from = SystemClock.uptimeMillis()
        private var last: AirNow? = null
        private var since = 0L
        private val late = Runnable { end() }

        init {
            settling.add(this)
            main.postDelayed(late, LATE_MS)
            quickUntil = from + LATE_MS
            main.post(tick)
        }

        fun hear(a: AirNow, at: Long) {
            val l = last
            if (l == null || l != a) { last = a; since = at } else if (at - since >= SAME_MS && at - from >= LEAST_MS) end()
        }

        private fun end() {
            main.removeCallbacks(late)
            if (settling.remove(this)) then(last)
        }
    }

    private const val SAME_MS = 400L
    /** So long at least after a press: the car takes a moment to do it. */
    private const val LEAST_MS = 700L
    private const val LATE_MS = 2_500L

    /** Does the box answer just now? (Whether its answers are believed is another question.) */
    val open: Boolean get() = rule.now != null

    /** Presses [key] [times] times and tells on the main thread when it has come to rest. */
    fun press(ctx: Context, key: CarAir.Key, times: Int, done: (AirNow?) -> Unit) {
        CarAir.press(ctx, key, times)
        // (the presses go out one by one, and only the last one's effect is at rest)
        main.postDelayed({ Settling(done) }, CarAir.lasts(times))
    }

    /** Brings the temperature to [to], in the box's steps, as near as the car lets it; [done]: true when it is there, false when the car does not follow. */
    fun reach(ctx: Context, to: Int, done: (Boolean) -> Unit) {
        val known = Prefs.raw.getInt(STEP, 0)
        val way = AirReach(to.coerceIn(0, ClimateRule.HOTTEST), known)
        go(ctx, way, CarAir.Key.WARMER, CarAir.Key.COLDER, { it.temp }) { ok ->
            if (way.step != known) Prefs.raw.edit().putInt(STEP, way.step).apply()
            done(ok)
        }
    }

    /** The fan at [to], or at what the car has nearest to that. */
    fun reachFan(ctx: Context, to: Int, done: (Boolean) -> Unit) = go(ctx, AirReach(to, 1), CarAir.Key.FAN_UP, CarAir.Key.FAN_DOWN, { it.fan }, done)

    private fun go(ctx: Context, way: AirReach, more: CarAir.Key, less: CarAir.Key, at: (AirNow) -> Int, done: (Boolean) -> Unit) {
        fun on(a: AirNow?) {
            val n = a?.let { way.next(at(it)) }
            if (n == null || n == 0) done(n == 0) else press(ctx, if (n > 0) more else less, kotlin.math.abs(n), ::on)
        }
        on(rule.now)
    }

    private var powers = 0

    /** Switches it on or off by the car's own order for it, which does the same however it stood; [done]: what it does then, or null when nobody knows. */
    fun power(ctx: Context, on: Boolean, done: (Boolean?) -> Unit) {
        if (running == on) return done(on)
        val mine = ++powers
        CarAir.say(ctx, if (on) CarAir.Said.ON else CarAir.Said.OFF)
        main.postDelayed({
            // (asked for the other of the two meanwhile: that one counts)
            Settling { if (running == null || running == on || mine != powers) done(running) else byButtons(ctx, on, done) }
        }, CarAir.lasts(1))
    }

    /** ...and where that order does nothing, as another car behind the same box may have it: its power button, which does the other of the two each time, and then its fan. */
    private fun byButtons(ctx: Context, on: Boolean, done: (Boolean?) -> Unit) = press(ctx, CarAir.Key.POWER, 1) {
        if (running == null || running == on) done(running)
        else press(ctx, if (on) CarAir.Key.FAN_UP else CarAir.Key.FAN_DOWN, if (on) 1 else fan ?: 1) { done(running) }
    }

    /** One of [ClimateRule.BITS] on or off, or the other way than it is ([on] null), by its own button; [done]: how it stands then, or null when nobody knows. */
    fun turn(ctx: Context, key: CarAir.Key, bit: Int, on: Boolean?, done: (Boolean?) -> Unit) {
        if (on != null && on(bit) == on) return done(on)
        press(ctx, key, 1) {
            val now = on(bit)
            // (it stood so already and nobody knew: once more)
            if (on == null || now == null || now == on) done(now) else press(ctx, key, 1) { done(on(bit)) }
        }
    }

    /** Where the air goes: the next of its ways, or on until it is [to] ([AirNow.way]). */
    fun blow(ctx: Context, to: Int?, done: (Int?) -> Unit) {
        fun on(left: Int) {
            if (left == 0 || (to != null && way == to)) return done(way)
            press(ctx, CarAir.Key.WAY, 1) { if (to == null || way == null) done(way) else on(left - 1) }
        }
        on(WAYS)
    }

    private const val WAYS = 5

    /** For the Screen check: is the box asked, does it answer, and what of it has proved itself. */
    fun report(): JSONObject {
        val n = rule.now
        return JSONObject().put("started", app != null).put("asked", asked).put("answers", answers).put("changes", changes).put("deaf", deaf).put("believed", Integer.toHexString(rule.proved))
            .put("step", Prefs.raw.getInt(STEP, 0)).put("window", CarPopup.lastAir)
            .put("now", if (n == null) JSONObject.NULL else JSONObject().put("temp", n.temp).put("fan", n.fan).put("way", n.way).put("bits", Integer.toHexString(n.bits)))
    }
}
