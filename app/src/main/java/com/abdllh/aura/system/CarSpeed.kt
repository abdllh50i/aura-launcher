package com.abdllh.aura.system

import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.abdllh.aura.nav.CarLocation
import com.abdllh.aura.util.Prefs
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Which speed to believe, with no clock and no Android of its own. The box says the car's own many times a second and at once, where the unit's receiver has a new one every two seconds, a second old. But
 * only the firmware's code says what the box's number is, so it has to prove itself first: at a steady speed it must stand in one and the same proportion to the GPS's [PROOFS] times in a row, near 1. That
 * proportion ([scale]) stays with it, so what is shown means what it always did, the true speed, and only comes sooner.
 *
 * The box speaks when the number changes and at no other time: at a standstill it has said 0 and then nothing, for as long as it takes.
 */
class SpeedRule(scale: Float = 0f) {
    /** The GPS's speed over the car's own; 0: not proved (yet, or not any more). */
    var scale = scale.takeIf { it in LEAST..MOST } ?: 0f
        private set

    private var car: Float? = null
    private var carAt = 0L
    private var gps: Float? = null
    private var gpsAt = 0L
    private val lately = ArrayDeque<Pair<Long, Float>>()
    private val proofs = ArrayDeque<Float>()
    private var against = 0

    fun car(kmh: Float, at: Long) {
        car = kmh
        carAt = at
        lately.addLast(at to kmh)
        while (lately.size > 1 && (lately.size > LATELY_MOST || at - lately.first().first > STEADY_MS)) lately.removeFirst()
    }

    /** A fix, or that there is none any more (null). True: [scale] is another. */
    fun gps(kmh: Float?, at: Long): Boolean {
        gps = kmh
        gpsAt = at
        val own = steady(at) ?: return false
        if (kmh == null || kmh < PROOF_KMH) return false
        val r = kmh / own
        if (r !in LEAST..MOST) {
            proofs.clear()
            if (++against < AGAINST || scale == 0f) return false
            scale = 0f
            return true
        }
        against = 0
        if (scale > 0f) {
            scale += (r - scale) * FOLLOW
            return true
        }
        proofs.addLast(r)
        while (proofs.size > PROOFS) proofs.removeFirst()
        if (proofs.size < PROOFS || proofs.max() - proofs.min() > ALIKE) return false
        scale = proofs.average().toFloat()
        return true
    }

    /** The car's own mean speed over the last seconds, when it hardly changed in them; else null: the GPS's is of a moment ago, and then the two are of two moments. */
    private fun steady(at: Long): Float? {
        val l = lately.filter { at - it.first <= STEADY_MS }
        if (l.size < 2 || at - carAt > HOLDS_MS) return null
        val most = l.maxOf { it.second }
        val least = l.minOf { it.second }
        val mean = l.map { it.second }.average().toFloat()
        return mean.takeIf { it > 1f && most - least <= 1f + mean * .04f }
    }

    /** The box has gone, or the unit slept: its last word is no word any more. */
    fun silent() {
        car = null
        lately.clear()
    }

    /** The car itself says it at the moment. */
    fun own(at: Long): Boolean {
        val c = car ?: return false
        if (scale == 0f) return false
        val g = fix(at)
        // (it stands and says nothing more, unless the GPS has seen it drive off since: then its word did not get here)
        if (c < STANDS_KMH) return g == null || g < DRIVES_KMH || gpsAt - carAt < HOLDS_MS
        return at - carAt < if (g == null) HOLDS_ALONE_MS else HOLDS_MS
    }

    // (GPS reports 1-3 km/h for a parked car: that is standing still)
    private fun fix(at: Long) = gps?.takeIf { at - gpsAt < FIX_MS }?.let { if (it < CREEPS_KMH) 0f else it }

    /** km/h now; null: nobody knows. */
    fun now(at: Long): Float? = if (own(at)) car!!.let { if (it < STANDS_KMH) 0f else it * scale } else fix(at)

    /** When [now] will be another with nothing new said; null: not by itself. */
    fun wakeAt(at: Long): Long? {
        val c = car
        val ends = ArrayList<Long>(3)
        if (c != null && c >= STANDS_KMH && scale > 0f) { ends.add(carAt + HOLDS_MS); ends.add(carAt + HOLDS_ALONE_MS) }
        if (gps != null) ends.add(gpsAt + FIX_MS)
        return ends.filter { it > at }.minOrNull()
    }

    companion object {
        const val PROOFS = 5
        const val PROOF_KMH = 25f
        const val LEAST = .85f
        const val MOST = 1.15f
        /** The proofs lie no farther apart than this. */
        const val ALIKE = .06f
        /** So many fixes in a row against it, and it is not believed any more. */
        const val AGAINST = 4
        private const val FOLLOW = .05f
        const val STEADY_MS = 4_000L
        private const val LATELY_MOST = 60
        /** At a steady speed the same number may stand for a while, and is not said again. */
        const val HOLDS_MS = 2_500L
        const val HOLDS_ALONE_MS = 10_000L
        /** A fix's speed counts this long: the design's "having GPS". */
        const val FIX_MS = 5_000L
        const val STANDS_KMH = .5f
        private const val CREEPS_KMH = 3f
        const val DRIVES_KMH = 10f

        /** The number for the screen: it goes over to the next only when that is nearer by a good bit, so it does not flicker between two. */
        fun shown(was: Int?, kmh: Float?): Int? = when {
            kmh == null -> null
            was != null && kmh >= STANDS_KMH && abs(kmh - was) < .75f -> was
            else -> kmh.roundToInt()
        }
    }
}

/**
 * How fast the car goes, for every screen that says so and for [DriveState]: the one place the speed comes from. [SpeedRule] says whose word it is, the car's own or the receiver's. Main thread.
 */
object CarSpeed {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var rule = SpeedRule()
    private var started = false
    private var words = 0
    private var saved = 0f

    /** km/h; null: nobody knows. */
    var kmh: Float? = null
        private set

    /** The same as a number for the screen. */
    var shown: Int? = null
        private set

    /** Called at every new word on the speed, also when it is the same again. */
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    /** Before whoever reads it at a fix: the listeners of [CarLocation] are called in the order they came. */
    fun init() {
        if (started) return
        started = true
        saved = Prefs.carSpeedScale
        rule = SpeedRule(saved)
        CarLocation.addListener { l -> if (Looper.myLooper() == main.looper) take(l) else main.post { take(l) } }
    }

    private fun take(l: Location) {
        val now = SystemClock.elapsedRealtime()
        val at = l.elapsedRealtimeNanos / 1_000_000L
        // (the last known one at a start, or a fix with no speed from the network, says nothing about now)
        val v = if (l.hasSpeed() && now - at < SpeedRule.FIX_MS) l.speed * 3.6f else null
        if (CarLocation.simulated) rule.silent()
        if (rule.gps(v, minOf(at, now)) && abs(rule.scale - saved) >= .005f) {
            saved = rule.scale
            Prefs.carSpeedScale = saved
        }
        tell()
    }

    /** The box's word, on whatever thread it came. */
    internal fun heard(v: Float) {
        main.post {
            if (CarLocation.simulated) return@post
            words++
            rule.car(v, SystemClock.elapsedRealtime())
            if (rule.scale > 0f) tell()
        }
    }

    internal fun silent() { main.post { rule.silent(); tell() } }

    private val again = Runnable { tell() }

    private fun tell() {
        val now = SystemClock.elapsedRealtime()
        kmh = rule.now(now)
        shown = SpeedRule.shown(shown, kmh)
        main.removeCallbacks(again)
        rule.wakeAt(now)?.let { main.postDelayed(again, it - now + 1) }
        for (l in listeners) l()
    }

    /** For the Screen check: has the car's own been believed, and in what proportion to the GPS. */
    fun report(): JSONObject = JSONObject().put("words", words).put("scale", (rule.scale * 1000).roundToInt() / 1000.0).put("own", rule.own(SystemClock.elapsedRealtime()))
        .put("kmh", kmh?.let { (it * 10).roundToInt() / 10.0 } ?: JSONObject.NULL)
}
