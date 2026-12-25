package com.abdllh.aura.car

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.abdllh.aura.system.CarLink
import com.abdllh.aura.system.Device
import com.abdllh.aura.system.LocalAdb
import com.abdllh.aura.system.SystemProps
import com.abdllh.aura.util.Prefs
import java.util.concurrent.Executors

/**
 * The firmware's CAN app puts a window of its own over the whole screen when a door moves, over AMRI's own car. It has a switch for that, `can_hide_door_view_4out` in Settings.System, which only the
 * system may write: the unit's own adbd does. Only once AMRI has heard the doors itself (a car that does not tell AMRI keeps the firmware's window), while AMRI is the home screen and may draw its own
 * banner. The CAN app puts the switch back at each of its starts, which is heard here; AMRI puts it back when it is not the home screen any more ([release]).
 */
internal object CarPopup {
    private const val TAG = "AuraCarPopup"
    private const val KEY = "can_hide_door_view_4out"
    /** AMRI has heard the doors of this car, ever. */
    private const val HEARD = "carDoorsHeard"
    private const val MINE = "carPopupHidden"
    private const val WAIT_MS = 1500L
    private const val MOST = 12

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "car-popup").apply { isDaemon = true } }
    private var app: Context? = null
    private var times = 0
    /** For the Screen check: what the last try gave. */
    @Volatile var last = "not asked"; private set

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
        }
        try {
            c.contentResolver.registerContentObserver(Settings.System.getUriFor(KEY), false, object : ContentObserver(main) {
                override fun onChange(self: Boolean) = later()
            })
        } catch (t: Throwable) {
            Log.w(TAG, "observer: $t")
        }
        later()
    }

    private val hide = Runnable { app?.let(::apply) }

    private fun later() {
        main.removeCallbacks(hide)
        main.postDelayed(hide, WAIT_MS)
    }

    private fun value(c: Context) = try { Settings.System.getInt(c.contentResolver, KEY, 0) } catch (_: Throwable) { 0 }

    private fun apply(c: Context) {
        if (!Prefs.raw.getBoolean(HEARD, false) || SystemProps.get(Device.DISABLED_PROP) == "1" || !Device.isDefaultHome(c) || !Settings.canDrawOverlays(c)) return
        if (value(c) == 1 || times >= MOST) return // (somebody who puts it back each time is let have it)
        times++
        write(c, 1)
    }

    /** AMRI is not the home screen any more: the firmware has its window again, if AMRI took it. */
    fun release(ctx: Context) {
        if (Prefs.raw.getBoolean(MINE, false)) write(ctx.applicationContext, 0)
    }

    private fun write(c: Context, v: Int) = worker.execute {
        val r = LocalAdb.run("settings put system $KEY $v", 8000)
        val now = value(c)
        last = if (r.ok && now == v) "$v" else "failed: ${r.output.take(60)}"
        if (r.ok && now == v) Prefs.raw.edit().putBoolean(MINE, v == 1).apply() else Log.w(TAG, "the door window: ${r.output.take(120)}")
    }
}
