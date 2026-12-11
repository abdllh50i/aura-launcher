package com.abdllh.aura.music

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.abdllh.aura.system.SystemProps
import org.json.JSONObject

/**
 * The music as the system plays it (beta 11, the owner's wish: "like a screen recording hears the system's sound"):
 * a copy of what the players hand to the mixer, taken the way Android 10 itself lets a privileged system app take it —
 * an AudioPolicy (`android.media.audiopolicy`, system API, reached by reflection) with one AudioMix whose rule matches
 * the media usages, whose route flags are LOOP_BACK | RENDER (the sound still goes to the speakers as before, a copy
 * comes to us) and which asks for privileged capture (`allowPrivilegedPlaybackCapture`: also players that opted out
 * of capture, and a uid without a package such as the Bluetooth daemon, whose tracks carry NO_MEDIA_PROJECTION; never
 * a track marked NO_SYSTEM_CAPTURE), at 16 kHz mono 16-bit, the most Android allows for that.
 *
 * It needs CAPTURE_AUDIO_OUTPUT and MODIFY_AUDIO_ROUTING, privileged permissions: granted only to a privileged system
 * app, and for an updated one (AMRI on the unit: the ROM's 1.0.0 in /system/priv-app, newer versions in /data) only
 * if the copy on the system partition asked for them too, and with `ro.control_privapp_permissions=enforce` only if
 * the privapp XML lists them. [status] tells what the unit says; without them the microphone is the way.
 *
 * Nothing is kept or sent: the samples go straight into the detector ([LyricsAutoSyncMath.Listener]). No mix that
 * could take the sound off the speakers is ever made (no LOOP_BACK without RENDER), and the policy is let go the moment
 * listening stops.
 */
object SystemAudio {
    private const val TAG = "AuraSysAudio"
    const val CAPTURE = "android.permission.CAPTURE_AUDIO_OUTPUT"
    const val ROUTING = "android.permission.MODIFY_AUDIO_ROUTING"
    private const val RATE = LyricsAutoSyncMath.RATE
    private const val MATCH_FACTORY_ONLY = 0x00200000

    /** The last attempt, for the Screen check. */
    @Volatile var last: JSONObject = JSONObject().put("tried", false)
        private set

    /**
     * How far the copy runs ahead of what the speakers play: the output latency the audio system tells (unproven: on
     * the emulator the copy's locks came out about 0.2 s early with it; the debug SysCaptureProbe measures the real lead
     * of a unit by a click, see docs/DEV.md).
     */
    fun granted(c: Context): Boolean = c.checkSelfPermission(CAPTURE) == PackageManager.PERMISSION_GRANTED &&
        c.checkSelfPermission(ROUTING) == PackageManager.PERMISSION_GRANTED

    /** Whether the system API is there at all (Android 10's audiopolicy classes and the privileged-capture switch). */
    fun apiPresent(): Boolean = try {
        val rb = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        rb.getMethod("allowPrivilegedPlaybackCapture", Boolean::class.javaPrimitiveType)
        Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
        Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        AudioManager::class.java.getMethod("registerAudioPolicy", Class.forName("android.media.audiopolicy.AudioPolicy"))
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * What the Screen check reports: whether AMRI is a privileged system app here, how the unit treats privileged
     * permissions (`ro.control_privapp_permissions`), whether the two are granted, whether the system partition's copy
     * of AMRI asks for them (an update cannot get a privileged permission its system copy did not ask for), whether
     * the API is there, and how the last capture went.
     */
    fun status(c: Context): JSONObject {
        val o = JSONObject()
        o.put("sdk", Build.VERSION.SDK_INT)
        o.put("controlPrivappPermissions", SystemProps.get("ro.control_privapp_permissions").ifEmpty { "(unset)" })
        try {
            val ai = c.packageManager.getApplicationInfo(c.packageName, 0)
            o.put("systemApp", ai.flags and ApplicationInfo.FLAG_SYSTEM != 0)
            o.put("updatedSystemApp", ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0)
            val pf = try { ApplicationInfo::class.java.getField("privateFlags").getInt(ai) } catch (_: Throwable) { -1 }
            if (pf >= 0) o.put("privileged", pf and 8 != 0) // (PRIVATE_FLAG_PRIVILEGED = 1 << 3)
        } catch (t: Throwable) {
            o.put("appInfo", t.javaClass.simpleName)
        }
        o.put("captureGranted", c.checkSelfPermission(CAPTURE) == PackageManager.PERMISSION_GRANTED)
        o.put("routingGranted", c.checkSelfPermission(ROUTING) == PackageManager.PERMISSION_GRANTED)
        try {
            // (MATCH_FACTORY_ONLY, a system API: the copy on the system partition, not the update over it)
            @Suppress("DEPRECATION")
            val factory = c.packageManager.getPackageInfo(c.packageName, MATCH_FACTORY_ONLY or PackageManager.GET_PERMISSIONS)
            val req = factory.requestedPermissions?.toSet() ?: emptySet()
            o.put("systemCopyVersion", factory.versionName ?: JSONObject.NULL)
            o.put("systemCopyAsksCapture", CAPTURE in req)
            o.put("systemCopyAsksRouting", ROUTING in req)
        } catch (_: PackageManager.NameNotFoundException) {
            o.put("systemCopyVersion", JSONObject.NULL) // (not a system app: no copy on the system partition)
        } catch (t: Throwable) {
            o.put("systemCopy", t.javaClass.simpleName)
        }
        o.put("apiPresent", apiPresent())
        o.put("last", last)
        return o
    }

    /**
     * One capture: the policy registered, its record sink read on this thread, [onPcm] given every buffer (16 kHz mono)
     * and its capture timestamp. [quit] lets everything go. [error] says why it could not start; [silentMs] how long
     * it has heard only digital silence (a player it does not get: the Bluetooth daemon, say).
     */
    class Capture(private val c: Context, private val onPcm: (ShortArray, Int) -> Unit) : Thread("autosync-system") {
        @Volatile private var running = true
        @Volatile var error: String? = null
            private set
        @Volatile var started = false
            private set
        @Volatile var silentMs = 0L
            private set
        @Volatile var heardFrames = 0L
            private set
        /** The sink's own timestamp of the last buffer (frame, monotonic ns), -1 when it gives none. */
        @Volatile var tsFrame = -1L
            private set
        @Volatile var tsNanos = 0L
            private set
        /** The music output's latency (ms) as the audio system tells it (the copy's lead when it was never measured). */
        @Volatile var outLatencyMs = 0
            private set
        /** How far the copy is ahead of the speakers (ms): the output latency, for now. */
        val leadMs: Int get() = outLatencyMs
        private var policy: Any? = null
        private var rec: AudioRecord? = null
        private val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        fun quit() {
            running = false
            try { rec?.stop() } catch (_: Throwable) { }
        }

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val t0 = SystemClock.elapsedRealtime()
            try {
                if (!granted(c)) { fail("not granted"); return }
                val p = build() ?: return
                policy = p
                val reg = AudioManager::class.java.getMethod("registerAudioPolicy", p.javaClass).invoke(am, p) as Int
                if (reg != 0) { fail("register refused ($reg)"); policy = null; return }
                val mix = mixOf(p) ?: run { fail("no mix"); return }
                val r = p.javaClass.getMethod("createAudioRecordSink", mix.javaClass).invoke(p, mix) as AudioRecord?
                    ?: run { fail("no sink"); return }
                rec = r
                if (r.state != AudioRecord.STATE_INITIALIZED) { fail("sink not initialised"); return }
                outLatencyMs = try {
                    AudioManager::class.java.getMethod("getOutputLatency", Int::class.javaPrimitiveType)
                        .invoke(am, AudioManager.STREAM_MUSIC) as Int
                } catch (_: Throwable) { 0 }
                if (!running) return
                r.startRecording()
                if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { fail("sink did not start"); return }
                started = true
                Log.i(TAG, "capturing the system's media playback (16 kHz mono), output latency $outLatencyMs ms")
                val buf = ShortArray(RATE / 25) // 40 ms
                val ts = AudioTimestamp()
                var zeroRun = 0L
                while (running) {
                    val n = r.read(buf, 0, buf.size)
                    if (n < 0) { fail("read $n"); break }
                    if (n == 0) continue
                    var loud = false
                    for (i in 0 until n) if (buf[i] > 1 || buf[i] < -1) { loud = true; break }
                    if (loud) { zeroRun = 0; heardFrames += n } else zeroRun += n
                    silentMs = zeroRun * 1000L / RATE
                    if (r.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                        tsFrame = ts.framePosition
                        tsNanos = ts.nanoTime
                    }
                    if (running) onPcm(buf, n)
                }
            } catch (t: Throwable) {
                fail((t.cause ?: t).toString())
            } finally {
                try { rec?.stop() } catch (_: Throwable) { }
                // (the policy first: unregistering stops the sinks it made, and throws on a released one before it has
                // told the audio service — the policy would stay until the process dies)
                unregister()
                try { rec?.release() } catch (_: Throwable) { }
                rec = null
                last = JSONObject().put("tried", true).put("at", System.currentTimeMillis()).put("started", started)
                    .put("error", error ?: JSONObject.NULL).put("heardSec", heardFrames / RATE)
                    .put("forSec", (SystemClock.elapsedRealtime() - t0) / 1000).put("outLatencyMs", outLatencyMs)
                    .put("timestamps", tsFrame >= 0)
            }
        }

        private fun fail(why: String) {
            if (error == null) error = why
            Log.i(TAG, "system capture: $why")
        }

        private var theMix: Any? = null

        private fun mixOf(@Suppress("UNUSED_PARAMETER") p: Any): Any? = theMix

        /** The policy: one LOOP_BACK | RENDER mix of the media usages, privileged capture, 16 kHz mono 16-bit. */
        private fun build(): Any? {
            try {
                val ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule")
                val ruleB = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder").getConstructor().newInstance()
                val byUsage = ruleCls.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
                val addRule = ruleB.javaClass.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
                for (u in intArrayOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)) {
                    addRule.invoke(ruleB, AudioAttributes.Builder().setUsage(u).build(), byUsage)
                }
                ruleB.javaClass.getMethod("allowPrivilegedPlaybackCapture", Boolean::class.javaPrimitiveType).invoke(ruleB, true)
                val rule = ruleB.javaClass.getMethod("build").invoke(ruleB)
                val mixCls = Class.forName("android.media.audiopolicy.AudioMix")
                val loopBack = mixCls.getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
                val render = mixCls.getField("ROUTE_FLAG_RENDER").getInt(null)
                val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                val mixB = Class.forName("android.media.audiopolicy.AudioMix\$Builder").getConstructor(ruleCls).newInstance(rule)
                mixB.javaClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixB, fmt)
                // (LOOP_BACK with RENDER: the music keeps playing where it played; never LOOP_BACK alone, which would
                // take it off the speakers)
                if (render == 0 || loopBack == 0) { fail("route flags unknown"); return null }
                mixB.javaClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixB, loopBack or render)
                val mix = mixB.javaClass.getMethod("build").invoke(mixB)
                theMix = mix
                val polB = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder").getConstructor(Context::class.java).newInstance(c)
                polB.javaClass.getMethod("addMix", mixCls).invoke(polB, mix)
                return polB.javaClass.getMethod("build").invoke(polB)
            } catch (t: Throwable) {
                fail("api: ${(t.cause ?: t)}")
                return null
            }
        }

        private fun unregister() {
            val p = policy ?: return
            policy = null
            try {
                AudioManager::class.java.getMethod("unregisterAudioPolicy", p.javaClass).invoke(am, p)
                Log.i(TAG, "policy let go")
            } catch (t: Throwable) {
                // (the plain call to the audio service, which does not touch the sinks)
                Log.w(TAG, "unregister: ${t.cause ?: t}; asking the service directly")
                try {
                    AudioManager::class.java.getMethod("unregisterAudioPolicyAsync", p.javaClass).invoke(am, p)
                } catch (t2: Throwable) {
                    Log.w(TAG, "unregister: ${t2.cause ?: t2}")
                }
            }
        }
    }
}
