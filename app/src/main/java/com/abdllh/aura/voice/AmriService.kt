package com.abdllh.aura.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.abdllh.aura.R

/**
 * Keeps the assistant's ear on the microphone while its name is listened for ([Hearing]): a foreground service, as Android only lets an app hear the microphone from the background that way. Off it while the
 * recogniser has it, during calls and in reverse; on again by itself afterwards.
 */
class AmriService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var failures = 0                // the microphone, one after another
    private var retryAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, applicationContext.getString(R.string.set_voice), NotificationManager.IMPORTANCE_MIN))
        startForeground(ID, notice())
        instance = this
        state = RUNNING
        sync()
        main.postDelayed(watch, 2000)
    }

    /** In AMRI's own language, which the application's resources speak whatever the unit's is. */
    private fun notice(): Notification = applicationContext.let { c ->
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(c.getString(R.string.set_voice))
            .setContentText(c.getString(R.string.amri_notification, c.getString(Amri.call.label)))
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // stopped while this start was on its way, or brought back by Android (START_STICKY) in a process where it
        // is no longer wanted: switched off, the microphone taken away, AMRI switched off after crashes
        if (state == STOPPED || !Amri.shouldRun(this)) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(watch)
        if (instance === this) instance = null
        if (Amri.state != Amri.State.LISTENING) Hearing.stop()
        state = STOPPED
        super.onDestroy()
    }

    private fun shouldListen(): Boolean = !Amri.micGiven && !held && !inCall() && !Amri.reversing && SystemClock.elapsedRealtime() >= retryAt

    private fun inCall(): Boolean {
        if (Amri.inCall) return true // the unit's own Bluetooth calls
        val m = (getSystemService(Context.AUDIO_SERVICE) as AudioManager).mode
        return m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_RINGTONE
    }

    // calls and the reverse gear begin and end without telling: looked at every two seconds
    private val watch = object : Runnable {
        override fun run() { sync(); main.postDelayed(this, 2000) }
    }

    /** On the microphone or off it, as things are now (main thread). */
    fun sync() {
        if (!Amri.shouldRun(this)) { Hearing.stop(); stopSelf(); return }
        if (shouldListen()) {
            if (!Hearing.running) Hearing.start(this, device(this, Amri.micId), onStarted = { failures = 0 }) {
                // tried again by the watch, less often each time the microphone fails (2 s .. 1 min)
                failures++
                retryAt = SystemClock.elapsedRealtime() + minOf(60_000L, 2_000L shl minOf(failures - 1, 5))
            }
        } else if (Hearing.running) {
            // (a request being spoken to the ear ends with it)
            if (Amri.state == Amri.State.LISTENING) Amri.cancel(this)
            Hearing.stop()
        }
    }

    companion object {
        private const val TAG = "AuraAmri"
        private const val CHANNEL = "amri"
        private const val ID = 11
        private const val STOPPED = 0
        private const val STARTING = 1
        private const val RUNNING = 2
        private var state = STOPPED
        private var instance: AmriService? = null
        /** Something else records now ([DebugWav.record]). */
        @Volatile internal var held = false

        /** The name is listened for: the ear stays on the microphone between two requests. */
        internal val on: Boolean get() = instance != null

        fun start(ctx: Context) {
            if (state != STOPPED) { instance?.sync(); return }
            try {
                ctx.startForegroundService(Intent(ctx, AmriService::class.java))
                state = STARTING
            } catch (t: Throwable) {
                Log.w(TAG, "start: $t")
            }
        }

        fun stop(ctx: Context) {
            // always asked: in a new process [state] says STOPPED while Android may be bringing the service back
            state = STOPPED
            try { ctx.stopService(Intent(ctx, AmriService::class.java)) } catch (_: Throwable) { }
        }

        /** It has another name now: the notification says it. */
        fun renamed() { instance?.let { it.getSystemService(NotificationManager::class.java).notify(ID, it.notice()) } }

        /** On the microphone or off it, as things are now. */
        fun resumeMic() { instance?.sync() }

        /** The chosen input (0 or a device that is gone: the system's choice). */
        fun device(ctx: Context, id: Int): AudioDeviceInfo? {
            if (id == 0) return null
            return try {
                (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }
            } catch (_: Throwable) {
                null
            }
        }
    }
}
