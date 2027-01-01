package com.abdllh.aura.car

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.abdllh.aura.system.CarLink
import com.abdllh.aura.system.Device
import com.abdllh.aura.system.LocalAdb
import com.abdllh.aura.system.SystemProps
import com.abdllh.aura.util.Prefs
import java.util.concurrent.Executors

/**
 * The firmware's CAN app puts windows of its own over the whole screen, over AMRI's own car and its own climate: one when a door moves, one when the air conditioning changes. Each has a switch in
 * Settings.System, which only the system may write: the unit's own adbd does. They stay away while AMRI is the home screen and may draw over other apps, and only where AMRI says the same itself: the
 * doors' once it has heard them (a car that does not tell AMRI keeps the firmware's window; the CAN app puts that switch back at each of its starts, which is heard here), the climate's when
 * [com.abdllh.aura.system.CarClimate] is going to ask the box for it, since the box says nothing of it unasked. AMRI puts both back when it is not the home screen any more ([release]).
 *
 * The firmware's reversing screen has its lines switched the same way: theirs off where AMRI draws its own ([ReverseScreen]), and back whenever AMRI may not be there in time to do so. With them goes
 * what lies beside them, a panel for the parking sensors and a button with views of other cars' cameras, unless this car has ever told of a parking sensor.
 */
internal object CarPopup {
    private const val TAG = "AuraCarPopup"
    /** AMRI has heard the doors of this car, ever. */
    private const val HEARD = "carDoorsHeard"
    /** And its parking sensors. */
    private const val SENSORS = "carRadarHeard"
    private const val WAIT_MS = 1500L
    private const val MOST = 12
    /** So long after a switch moved it is not sure which of its two states the firmware has read. */
    private const val MOVING_MS = 600L

    /** One of them: its switch, what that stands at while the window stays away and otherwise, and AMRI's own note that it did that. */
    private class Window(val key: String, val away: Int, val back: Int, val mine: String) {
        var times = 0
        /** For the Screen check: what the last try gave. */
        @Volatile var last = "not asked"
        @Volatile var writing = false
        /** When AMRI last moved it (elapsed realtime). */
        @Volatile var movedAt = -MOVING_MS
    }

    private val doors = Window("can_hide_door_view_4out", 1, 0, "carPopupHidden")
    private val air = Window("car_config_air_switch", 0, 1, "airPopupHidden")
    /** The lines over the reversing camera: those that bend, and the fixed ones. */
    private val lines = listOf(Window("factory_backcar_track_switch", 0, 1, "backTrackHidden"), Window("factory_backcar_assist_line_switch", 0, 1, "backLinesHidden"))
    /** What else lies over it, drawn by the CAN app (which puts this switch back at each of its starts, as the doors'). */
    private val beside = Window("can_hide_backcar_radar_view_4out", 1, 0, "backPanelHidden")
    val last: String get() = doors.last
    val lastAir: String get() = air.last
    val lastLines: String get() = lines.joinToString { it.last }
    val lastBeside: String get() = beside.last

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "car-popup").apply { isDaemon = true } }
    private var app: Context? = null

    /** Also when AMRI is the home screen again: a second call only looks at the switch. */
    fun init(ctx: Context) {
        if (app != null) return later()
        val c = ctx.applicationContext
        app = c
        CarLink.addListener {
            if (CarLink.open != null && !Prefs.raw.getBoolean(HEARD, false)) {
                Prefs.raw.edit().putBoolean(HEARD, true).apply()
                later()
            }
            if (CarLink.radar?.any { it > 0 } == true && !Prefs.raw.getBoolean(SENSORS, false)) Prefs.raw.edit().putBoolean(SENSORS, true).apply()
        }
        try {
            c.contentResolver.registerContentObserver(Settings.System.getUriFor(doors.key), false, object : ContentObserver(main) {
                override fun onChange(self: Boolean) = later()
            })
        } catch (t: Throwable) {
            Log.w(TAG, "observer: $t")
        }
        later()
    }

    private val hide = Runnable { app?.let { if (Prefs.raw.getBoolean(HEARD, false)) away(it, doors) } }

    private fun later() {
        main.removeCallbacks(hide)
        main.postDelayed(hide, WAIT_MS)
    }

    /** Is the climate's window away, so that the box may be asked? If not it is being put away: ask again. Main thread. */
    fun airAway(ctx: Context): Boolean = away(ctx.applicationContext, air)

    /** The box had no answer: its window is the firmware's again. */
    fun airBack(ctx: Context) = giveBack(ctx.applicationContext, air)

    /** The firmware's lines over the reversing camera off from the next time it shows, AMRI has its own. Main thread, and not while it shows: the firmware looks at these only as its screen comes up. */
    fun linesAway(ctx: Context) {
        val c = ctx.applicationContext
        for (w in lines) away(c, w)
        if (!Prefs.raw.getBoolean(SENSORS, false)) away(c, beside) else back(c, beside)
    }

    /** And on again: AMRI may be gone when the camera shows next (the unit sleeps and may start cold), or does not hear the steering wheel any more. */
    fun linesBack(ctx: Context) {
        for (w in lines) back(ctx.applicationContext, w)
        back(ctx.applicationContext, beside)
    }

    private fun back(c: Context, w: Window) {
        if (w.writing) return
        w.times = 0
        giveBack(c, w)
    }

    /** Has the firmware's screen, coming up now, no lines of its own? */
    fun linesOff(ctx: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        return lines.all { !it.writing && value(ctx.applicationContext, it) == it.away && now - it.movedAt > MOVING_MS }
    }

    private fun value(c: Context, w: Window) = try { Settings.System.getInt(c.contentResolver, w.key, 0) } catch (_: Throwable) { 0 }

    /** True: it is away. Otherwise it is being put away, if it may be. */
    private fun away(c: Context, w: Window): Boolean {
        if (value(c, w) == w.away) return true
        // (somebody who puts it back each time is let have it)
        if (w.writing || w.times >= MOST || SystemProps.get(Device.DISABLED_PROP) == "1" || !Device.isDefaultHome(c) || !Settings.canDrawOverlays(c)) return false
        w.times++
        write(c, w, w.away)
        return false
    }

    /** AMRI is not the home screen any more: the firmware has its windows again, if AMRI took them. */
    fun release(ctx: Context) {
        giveBack(ctx.applicationContext, doors)
        giveBack(ctx.applicationContext, air)
        linesBack(ctx)
    }

    private fun giveBack(c: Context, w: Window) {
        if (Prefs.raw.getBoolean(w.mine, false)) write(c, w, w.back)
    }

    private fun write(c: Context, w: Window, v: Int) {
        w.writing = true
        worker.execute {
            val r = LocalAdb.run("settings put system ${w.key} $v", 8000)
            val now = value(c, w)
            w.last = if (r.ok && now == v) "$v" else "failed: ${r.output.take(60)}"
            if (r.ok && now == v) Prefs.raw.edit().putBoolean(w.mine, v == w.away).apply() else Log.w(TAG, "${w.key}: ${r.output.take(120)}")
            w.movedAt = SystemClock.elapsedRealtime()
            w.writing = false
        }
    }
}
