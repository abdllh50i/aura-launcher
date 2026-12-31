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
 *
 * Which lamps they are the wire does not say; the CAN box does ([CarWire.beam]), and it has the two indicators as well, each on and off with its lamp ([blink]).
 */
object CarLamps {
    private const val TAG = "AuraLamps"
    private const val KEY = "mcu_light_state"
    const val DEBUG = "com.abdllh.aura.debug.LAMPS" // emulator: --ei on 0|1|-1 (never said)

    const val LEFT = 1
    const val RIGHT = 2
    /** An indicator's lamp is on for a third of a second. Its going off may get lost: then it goes by itself. */
    private const val BLINK_MOST_MS = 1000L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val blinkers = CopyOnWriteArrayList<() -> Unit>()
    private var app: Context? = null
    private var box: Int? = null
    private var boxWords = 0
    private var blinks = 0
    private var changes = 0
    private var changedAt = 0L

    /** Null: this unit has never said. */
    @Volatile var on: Boolean? = null
        private set

    /** What burns in front: 0 nothing, 1 the position lamps alone, 2 the dipped beam, 3 the high one. */
    val beam: Int get() = CarWire.beam(on, box)

    /** What a picture of the car shows: lit where nobody knows. */
    val lit: Boolean get() = beam > 0

    /** Which indicators' lamps are on at this very moment: [LEFT], [RIGHT] or both. */
    var blink = 0
        private set

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    /** Of [blink], some three times a second while an indicator is on: for who draws it. */
    fun addBlinker(l: () -> Unit) { blinkers.add(l) }
    fun removeBlinker(l: () -> Unit) { blinkers.remove(l) }

    /** The box's word, on whatever thread it came: all the lamps' bits as they are now. */
    internal fun heard(bits: Int) { main.post { boxWords++; take(bits) } }

    /** The box has gone, or the unit slept. */
    internal fun silent() { main.post { take(null) } }

    private fun take(bits: Int?) {
        val was = beam
        box = bits
        blinkTo(if (bits == null) 0 else (if (bits and CarWire.LAMP_LEFT != 0) LEFT else 0) or (if (bits and CarWire.LAMP_RIGHT != 0) RIGHT else 0))
        if (beam != was) for (l in listeners) l()
    }

    private val blinkOver = Runnable { blinkTo(0) }

    private fun blinkTo(v: Int) {
        main.removeCallbacks(blinkOver)
        if (v != 0) main.postDelayed(blinkOver, BLINK_MOST_MS)
        if (v == blink) return
        if (blink == 0) blinks++
        blink = v
        for (l in blinkers) l()
    }

    fun init(ctx: Context) {
        if (app != null) return
        val c = ctx.applicationContext
        app = c
        on = read(c)
        try {
            c.contentResolver.registerContentObserver(Settings.System.getUriFor(KEY), false, object : ContentObserver(main) {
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
        .put("box", box?.let { "%02X".format(it) } ?: JSONObject.NULL).put("boxWords", boxWords).put("beam", beam).put("blinks", blinks)
        .put("lastSecAgo", if (changedAt == 0L) JSONObject.NULL else (SystemClock.elapsedRealtime() - changedAt) / 1000)
}
