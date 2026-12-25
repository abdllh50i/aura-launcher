package com.abdllh.aura.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.abdllh.aura.BuildConfig
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Are the car's lamps on? The unit has the lamps' own wire (the one that dims its buttons at night): its MCU reports it and the firmware keeps it in `Settings.System.mcu_light_state`, 1 on and 0 off, whether
 * or not the CAN box says anything (com.nwd.setting.service, SettingManager.onGetLightState). In the owner's reports it was 1 by night and 0 by day. The car on Home and the one on its card carry their lamps
 * as this says.
 */
object CarLamps {
    private const val TAG = "AuraLamps"
    private const val KEY = "mcu_light_state"
    const val DEBUG = "com.abdllh.aura.debug.LAMPS" // emulator: --ei on 0|1|-1 (never said)

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var app: Context? = null
    private var changes = 0
    private var changedAt = 0L

    /** Null: this unit has never said. */
    @Volatile var on: Boolean? = null
        private set

    /** What a picture of the car shows: lit where nobody knows. */
    val lit: Boolean get() = on != false

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun init(ctx: Context) {
        if (app != null) return
        val c = ctx.applicationContext
        app = c
        on = read(c)
        try {
            c.contentResolver.registerContentObserver(Settings.System.getUriFor(KEY), false, object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { set(read(c)) }
            })
            if (BuildConfig.DEBUG) c.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) { set(when (i.getIntExtra("on", -1)) { 0 -> false; 1 -> true; else -> null }) }
            }, IntentFilter(DEBUG))
        } catch (t: Throwable) {
            Log.w(TAG, "init: $t")
        }
    }

    private fun read(c: Context): Boolean? = try {
        when (Settings.System.getInt(c.contentResolver, KEY, -1)) { -1 -> null; 0 -> false; else -> true }
    } catch (_: Throwable) { null }

    private fun set(v: Boolean?) {
        if (v == on) return
        on = v
        changes++
        changedAt = SystemClock.elapsedRealtime()
        for (l in listeners) l()
    }

    /** For the Screen check's report. */
    fun report(): JSONObject = JSONObject().put("on", on ?: JSONObject.NULL).put("changes", changes)
        .put("lastSecAgo", if (changedAt == 0L) JSONObject.NULL else (SystemClock.elapsedRealtime() - changedAt) / 1000)
}
