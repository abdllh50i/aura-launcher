package com.abdllh.aura.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/**
 * The gear as the car's CAN box reports it, through the firmware's CAN app (com.nwd.can.setting, exported CanService,
 * binder com.nwd.can.sdk.outer.adil.ICanRemote4OuterFeature), the way the NWD apps get their car info:
 *  - initSdkCfg (transaction 2: "nwdapp", the CAN app's key for NWD apps, 0, "") lets the car-info frames out,
 *  - addCarInfoCallBack (17) adds a com.nwd.can.sdk.outer.adil.ICanRemoteModelCallback;
 *  - the CAN app then calls onDistributeCanData (1) with the packed car info, a frame 6E 02 71 <113 bytes> FF whose byte
 *    74 is the gear (RemoteProtocalPack.packCarInfo). Clients that registered for CarInfo objects (27) switch the CAN
 *    app to calling onDistributeCarInfo (2) for everybody instead; those are read too ([CARINFO_V26], the CarInfo
 *    parcel of CAN app v.26: its 105th value is the gear). Aura never registers 27 itself: the stock clients only
 *    understand the frames.
 * CAN app v.24 (the copy in /system) has no gear; v.26 fills it only for some cars and boxes — the Raise boxes (Changan
 * among them) give 1 P, 2 R, 3 N, 4 D (11..15: the forward gears of S / M). Frames of another layout are ignored.
 *
 * The same connection carries what else the CAN app hands out (doors, steering wheel, parking sensors, air, tyres): it is
 * asked for after the car info, and goes to [CarLink] as it is ([ear]).
 */
object CanGear {
    private const val TAG = "AuraCanGear"
    private const val PKG = "com.nwd.can.setting"
    private const val ACTION = "com.nwd.can.service.ACTION_CAN_SERVICE"
    private const val FEATURE = "com.nwd.can.sdk.outer.adil.ICanRemote4OuterFeature"
    private const val CALLBACK = "com.nwd.can.sdk.outer.adil.ICanRemoteModelCallback"
    private const val TX_INIT_SDK = 2
    private const val TX_ADD_CAR_INFO_CALLBACK = 17
    /** The other kinds, each with a list of its own in the CAN app; the frames say which kind they are, so one callback does for all. (Never 27: see above.) */
    private val TX_ADD_MORE = listOf("doors" to 11, "steer" to 13, "radar" to 15, "air" to 9, "tyres" to 33)
    private const val TX_ON_CAN_DATA = 1
    private const val TX_ON_CAR_INFO = 2
    private const val SDK_APP = "nwdapp"
    private const val SDK_KEY = "d6049e9ae396480cbd8358ed3d07df21"
    private const val FRAME_SIZE = 117
    private const val FRAME_GEAR = 74
    private const val GEAR_AT = 104 // in CARINFO_V26
    private const val CARINFO_V26 =
        "IIIIIIIFFFIIIFFIIIIBIIIIFFFFFBFBFFBIBBBBIIIIIBBBBBBBBBBBBBBIBBBBIBIBBIBIBBBIBIBBSSIIBBFFFFFFBBBBBBBBBBBB" +
            "BBBBBBBBBFFIIIIIBBBBBBBBBBBBBBBBBBFSSB"

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor() // calls into the CAN app wait on its lock: never on main
    private var app: Context? = null
    private var onGear: ((Int) -> Unit)? = null

    /** The last raw gear value the CAN app sent (-1: none), for the settings page. */
    @Volatile var raw = -1; private set

    /** Car-info messages from the CAN app so far (diagnostics: does it talk to us at all?). */
    @Volatile var messages = 0; private set

    /** Who gets everything the CAN app sends, as it came. Called on the CAN app's own calls, which wait for it: it has to be quick. */
    interface Ear {
        /** Connected, and asked for each kind: false where the CAN app would not have it. */
        fun asked(kinds: Map<String, Boolean>)
        fun frame(f: ByteArray)
        /** An object instead of a frame (2 car info, 3 the amplifier, 4 tyres): only its first bytes. */
        fun other(code: Int, head: ByteArray)
        fun gone()
    }

    @Volatile var ear: Ear? = null

    /**
     * The CAN box and the car the CAN app is set up for ("Raise · Changan Eado 2018"), from its configuration
     * (Settings.System can_config_app_cartype_json, its CanConfig as JSON), or null.
     */
    fun boxInfo(c: Context): String? = try {
        val s = android.provider.Settings.System.getString(c.contentResolver, "can_config_app_cartype_json")
        if (s.isNullOrBlank()) null else {
            val j = org.json.JSONObject(s)
            fun f(k: String) = j.optString(k).trim().takeIf { it.isNotEmpty() && it != "null" }
            val car = listOfNotNull(f("carBandName"), f("carTypeName"), f("carYearName")).joinToString(" ")
            listOfNotNull(f("canProviderName"), car.ifBlank { null }).joinToString(" · ").ifBlank { null }
        }
    } catch (_: Throwable) {
        null
    }

    /**
     * The CAN app's parser for this car, short ("changan.raise"), from its configuration's canManagerClassName, or
     * null. Which one it is says whether a gear can come at all (see [gearPossible]).
     */
    fun manager(c: Context): String? = try {
        val s = android.provider.Settings.System.getString(c.contentResolver, "can_config_app_cartype_json")
        val m = if (s.isNullOrBlank()) "" else org.json.JSONObject(s).optString("canManagerClassName").trim()
        if (m.isEmpty() || m == "null") null else {
            // com.nwd.can.setting.carcase.changan.raise.SomeManager -> changan.raise
            val parts = m.substringAfter("carcase.", m).split('.').filter { it.isNotEmpty() }
            parts.filter { it.first().isLowerCase() }.joinToString(".").ifEmpty { parts.joinToString(".") }
        }
    } catch (_: Throwable) {
        null
    }

    /**
     * Can this parser ever pass a gear on? In CAN app v.26 the Changan ones fill it only through the generic Raise
     * "basic info" frame (a Raise box that sends 0x7D subtype 6): never for the oudi, hiworld, binary, xinbas, daojun,
     * xfeiyang or zhiqixin ones. Null: not known (another make, or no configuration).
     */
    fun gearPossible(manager: String?): Boolean? {
        val m = manager ?: return null
        if (!m.startsWith("changan")) return null
        if (m.contains("raise")) return true
        return if (listOf("oudi", "hiworld", "binary", "xinbas", "daojun", "xfeiyang", "zhiqixin").any { m.contains(it) }) false else null
    }

    /** What the CAN box says about itself (its version), or null. */
    fun boxVersion(c: Context): String? = try {
        listOf("can_box_version", "can_version_info").firstNotNullOfOrNull { k ->
            android.provider.Settings.System.getString(c.contentResolver, k)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
        }
    } catch (_: Throwable) {
        null
    }

    /** Is a CAN app with a gear in its car info installed (v.26 or later)? */
    fun supported(c: Context): Boolean = try {
        val v = c.packageManager.getPackageInfo(PKG, 0).versionName.orEmpty() // "v.26.04.09A_..."
        (Regex("""v\.(\d+)\.""").find(v)?.groupValues?.get(1)?.toIntOrNull() ?: 0) >= 26
    } catch (_: Throwable) {
        false
    }

    /** Starts listening; [gear] gets each new raw value (-1: gone) on the main thread. */
    fun start(ctx: Context, gear: (Int) -> Unit) {
        if (app != null) return
        val c = ctx.applicationContext
        if (!supported(c)) return
        app = c
        onGear = gear
        bind()
    }

    private fun bind() {
        val c = app ?: return
        try {
            c.bindService(Intent(ACTION).setPackage(PKG), connection, Context.BIND_AUTO_CREATE)
        } catch (t: Throwable) {
            Log.w(TAG, "bind: $t")
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, b: IBinder?) {
            val s = b ?: return
            worker.execute {
                call(s, TX_INIT_SDK) { it.writeString(SDK_APP); it.writeString(SDK_KEY); it.writeByte(0); it.writeString("") }
                val info = call(s, TX_ADD_CAR_INFO_CALLBACK) { it.writeStrongBinder(callback) }
                if (info) Log.i(TAG, "listening to the CAN car info")
                // one by one: a kind this CAN app does not have costs nothing but itself
                val kinds = linkedMapOf("carInfo" to info)
                for ((kind, code) in TX_ADD_MORE) kinds[kind] = call(s, code) { it.writeStrongBinder(callback) }
                ear?.asked(kinds)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) = gone() // the system binds again when it is back

        override fun onBindingDied(name: ComponentName?) {
            gone()
            try { app?.unbindService(this) } catch (_: Throwable) { }
            main.postDelayed({ bind() }, 5000)
        }
    }

    private fun gone() {
        raw = -1
        main.post { onGear?.invoke(-1) } // an old gear must not stay on screen
        ear?.gone()
    }

    private fun call(b: IBinder, code: Int, write: (Parcel) -> Unit): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(FEATURE)
            write(data)
            b.transact(code, data, reply, 0)
            reply.readException()
            true
        } catch (t: Throwable) {
            Log.w(TAG, "call $code: $t")
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private val callback = object : Binder() {
        init { attachInterface(null, CALLBACK) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) { reply?.writeString(CALLBACK); return true }
            if (code < FIRST_CALL_TRANSACTION || code > LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            try {
                data.enforceInterface(CALLBACK)
                val start = data.dataPosition()
                val f = if (code == TX_ON_CAN_DATA) data.createByteArray() else null
                if (code == TX_ON_CAR_INFO || (f != null && f.size > 1 && f[1] == 2.toByte())) messages++
                val g = when (code) {
                    TX_ON_CAN_DATA -> fromFrame(f)
                    TX_ON_CAR_INFO -> if (data.readInt() != 0) fromCarInfo(data) else null
                    else -> null
                }
                if (g != null && g != raw) { raw = g; main.post { onGear?.invoke(g) } }
                if (f != null) ear?.frame(f) else ear?.let { data.setDataPosition(start); it.other(code, head(data)) }
            } catch (t: Throwable) {
                Log.w(TAG, "car info: $t")
            }
            reply?.writeNoException()
            return true
        }
    }

    /** The first bytes of an object nobody here can read. */
    private fun head(p: Parcel): ByteArray {
        val b = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        while (b.remaining() >= 4 && p.dataAvail() >= 4) b.putInt(p.readInt())
        return b.array().copyOf(b.position())
    }

    /** The packed car info: 6E 02 71, 113 data bytes, FF; anything else (other kinds of data, another layout) is not it. */
    private fun fromFrame(f: ByteArray?): Int? {
        if (f == null || f.size != FRAME_SIZE) return null
        if (f[0] != 0x6E.toByte() || f[1] != 2.toByte() || f[2] != 113.toByte() || f[FRAME_SIZE - 1] != 0xFF.toByte()) return null
        val g = f[FRAME_GEAR].toInt()
        return if (g in 0..31) g else null
    }

    /** The CarInfo parcel of CAN app v.26, all of it: a parcel of another length is another layout and is not used. */
    private fun fromCarInfo(p: Parcel): Int? {
        var gear = -1
        for ((i, t) in CARINFO_V26.withIndex()) {
            if (p.dataAvail() <= 0) return null
            when (t) {
                'I' -> p.readInt()
                'F' -> p.readFloat()
                'B' -> { val v = p.readByte().toInt(); if (i == GEAR_AT) gear = v }
                'S' -> p.readString()
            }
        }
        if (p.dataAvail() != 0) return null
        return if (gear in 0..31) gear else null
    }
}
