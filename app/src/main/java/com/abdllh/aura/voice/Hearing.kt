package com.abdllh.aura.voice

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlin.math.log10
import kotlin.math.max

/** Who is given the microphone's sound, on its thread: [n] samples at the start of [buf], which is used again. */
internal fun interface SoundSink {
    fun feed(buf: ShortArray, n: Int)
}

/**
 * The assistant's one recording and its ear ([Ear], [EarRules]): for the name while it is listened for ([AmriService]), and for the request after it or after a tap on the microphone ([Amri]). What was heard is
 * told on the main thread ([Amri.heard]). The last seconds stay in memory, so whoever writes the request down ([SpeechPipe]) gets it from its first word. [start] and [stop] on the main thread.
 */
internal object Hearing {
    const val RATE = 16000
    private const val TAG = "AuraAmri"
    /** The last 4 s. */
    private const val KEPT = RATE * 4
    /** What goes to the writer before the name was heard out: the name itself (said slowly it takes more than a second), so the sentence is whole. */
    private const val BEFORE = RATE * 16 / 10

    private val main = Handler(Looper.getMainLooper())
    private val guard = WakeGuard()
    private val rules = EarRules({ com.abdllh.aura.system.CarClimate.already(it) }) { limit }
    /** How sure the ear must be of the name now: the setting's, and what the last unmeant wakes add. */
    @Volatile private var limit = CallName.SINDIBAD.limits[1]
    private var loop: SoundLoop? = null
    private var ear: Ear? = null
    private var tried = false
    private val ring = ShortArray(KEPT)
    private var written = 0L
    @Volatile private var pipe: SpeechPipe? = null
    /** Until this sample the writer is given silence: the chime sounds. */
    private var hushUntil = 0L
    private var primed = false
    /** For the report: how much it has heard since the start of the app, and how long that took (ns). */
    private var samples = 0L
    private var busy = 0L
    /** Debug builds: a recording in the microphone's place ([DebugWav.hear]). */
    @Volatile var fake: ShortArray? = null

    val minutes: Long get() = synchronized(rules) { samples / RATE / 60 }
    /** The ear's share of one processor core, in percent. */
    val load: Double get() = synchronized(rules) { if (samples == 0L) 0.0 else busy / (samples * 1e9 / RATE) * 100 }

    val running: Boolean get() = loop != null

    /** Somebody is speaking, or was a moment ago. Without the ear on the microphone nobody knows: no. */
    val speech: Boolean get() = loop != null && synchronized(rules) { rules.speech }

    /** How long he has spoken for this request ([EarRules.talked]). */
    val talked: Int get() = if (loop == null) 0 else synchronized(rules) { rules.talked }

    /** Can this unit hear the name at all? */
    fun able(c: Context): Boolean {
        if (ear == null && !tried) { tried = true; ear = Ear.open(c)?.takeIf { it.outs == EarRules.OUTS } }
        return ear != null
    }

    /** On the microphone, waiting for the name. [onError]: on the main thread, and it is off it again. */
    fun start(c: Context, device: AudioDeviceInfo?, onStarted: () -> Unit, onError: (String) -> Unit) {
        if (loop != null || !able(c)) return
        retune()
        synchronized(rules) { ear?.reset(); primed = false; written = 0; nameAt = 0; hushUntil = 0; rules.name() }
        val sound = fake
        lateinit var l: SoundLoop
        l = if (sound != null) FakeLoop(sound) { b, n -> feed(b, n) }
        else MicLoop(device, { b, n -> feed(b, n) }, onStarted = { main.post { if (loop === l) onStarted() } }) { err ->
            Log.w(TAG, err)
            main.post { if (loop === l) { stop(); onError(err) } }
        }
        loop = l
        l.start()
    }

    fun stop() {
        pipe = null
        val l = loop ?: return
        loop = null
        l.quit()
        try { l.join(300) } catch (_: InterruptedException) { }
    }

    /** Waits for the name again. */
    fun forName() { pipe = null; retune(); synchronized(rules) { rules.name() } }

    /** Waits for a request; for [deafMs] the chime sounds. */
    fun forRequest(deafMs: Int) = synchronized(rules) {
        rules.request(deafMs)
        hushUntil = written + deafMs * RATE / 1000
    }

    /** Hears nothing until told what for. */
    fun rest() { pipe = null; synchronized(rules) { rules.off() } }

    /** The sound goes to [p] from now on; [named]: first what was said since just before the name. */
    fun into(p: SpeechPipe, named: Boolean) = synchronized(rules) {
        if (named) {
            val n = minOf(written, KEPT.toLong(), (written - nameAt) + BEFORE).toInt().coerceAtLeast(0)
            val old = ShortArray(n)
            for (i in 0 until n) old[i] = ring[((written - n + i) % KEPT).toInt()]
            // (the name is told a quarter of a second after its end; a little of its end may stay)
            p.named = (n - (written - nameAt) - RATE / 3).toInt().coerceAtLeast(0) * 2
            p.give(old, n)
        }
        pipe = p
    }

    /** A new one in [p]'s place, with all that one was given ([unnamed]: but the name). */
    fun again(p: SpeechPipe, unnamed: Boolean = false): SpeechPipe = synchronized(rules) { p.again(unnamed).also { if (pipe === p) pipe = it } }

    private var nameAt = 0L

    /** The name's number when it was last heard, before the sigmoid. */
    val score: Float get() = synchronized(rules) { rules.score }
    /** A request it heard and left to the recogniser ([EarRules.doubted]). */
    val doubted: Command? get() = synchronized(rules) { rules.doubted }

    /** ...and was it the name beyond doubt ([EarRules.sure])? */
    val sure: Boolean get() = synchronized(rules) { rules.sure }

    /** The name it waits for, and how sure of it the ear must be, as the settings are now. */
    fun retune() {
        val name = Amri.call
        synchronized(rules) { rules.said = name.out }
        limit = name.limits[Amri.sensitivity.coerceIn(0, 2)] + guard.more(android.os.SystemClock.elapsedRealtime())
    }
    fun unmeant() { guard.unmeant(android.os.SystemClock.elapsedRealtime()); retune() }
    fun meant() { guard.meant(); retune() }

    /** The microphone's thread (a debug build's file on another, [DebugWav]). */
    fun feed(buf: ShortArray, n: Int): Unit = synchronized(rules) {
        for (i in 0 until n) ring[((written + i) % KEPT).toInt()] = buf[i]
        written += n
        val e = ear ?: return
        val from = System.nanoTime()
        // (its longest look back is 3.3 s, and it answers nothing before it has heard that much: silence, then, so that it is awake at once)
        if (!primed) {
            primed = true
            val z = ShortArray(RATE / 10)
            repeat(34) { e.feed(z, z.size) }
        }
        val k = e.feed(buf, n)
        busy += System.nanoTime() - from
        samples += n
        for (i in 0 until k) {
            val ev = rules.row(e.rows, i * e.outs) ?: continue
            if (ev == EarRules.Event.Name) nameAt = written
            main.post { Amri.heard(ev) }
        }
        val p = pipe
        if (p != null) {
            if (written > hushUntil) p.give(buf, n) else p.give(ShortArray(n), n)
        }
        if (Amri.state == Amri.State.LISTENING) level(buf, n)
    }

    private var peak = 0f

    /** The voice's level for the card, 0..1: quick to rise, slow to fall. */
    private fun level(buf: ShortArray, n: Int) {
        var s = 0.0
        for (i in 0 until n) s += buf[i].toDouble() * buf[i]
        val l = ((10 * log10(s / max(1, n) + 1) - 34) / 34).toFloat().coerceIn(0f, 1f)
        peak = if (l > peak) l else peak * 0.82f + l * 0.18f
        val v = peak
        main.post { AmriOverlay.level(v) }
    }
}

/** Where the sound comes from, on a thread of its own, until [quit]. */
internal abstract class SoundLoop(name: String) : Thread(name) {
    abstract fun quit()
}

/** Debug builds: [pcm] as if the microphone gave it, as fast as it was spoken, and silence after it. */
internal class FakeLoop(private val pcm: ShortArray, private val sink: SoundSink) : SoundLoop("amri-fake") {
    @Volatile private var running = true

    override fun quit() { running = false }

    override fun run() {
        val buf = ShortArray(640)
        var at = 0
        var due = System.nanoTime()
        while (running) {
            for (i in buf.indices) buf[i] = if (at + i < pcm.size) pcm[at + i] else 0
            at += buf.size
            sink.feed(buf, buf.size)
            due += 40_000_000L
            val wait = (due - System.nanoTime()) / 1_000_000L
            if (wait > 0) try { sleep(wait) } catch (_: InterruptedException) { }
        }
    }
}

/** The microphone, read on its own thread at 16 kHz and passed to [sink]. [device]: a chosen input (null: the system's choice). Stops with [quit] (the thread ends after the current read). */
internal class MicLoop(
    private val device: AudioDeviceInfo?,
    private val sink: SoundSink,
    /** Recording (on this thread). */
    private val onStarted: (() -> Unit)? = null,
    private val onError: (String) -> Unit
) : SoundLoop("amri-mic") {
    @Volatile private var running = true
    @Volatile private var rec: AudioRecord? = null

    /** Ends the recording now (a read that waits for the microphone returns), and the thread right after. */
    override fun quit() {
        running = false
        try { rec?.stop() } catch (_: Throwable) { }
    }

    override fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rate = Hearing.RATE
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = try {
            // (a size under zero is an error code: the half second alone then)
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, rate / 2 * 2))
        } catch (t: Throwable) {
            onError("mic: $t"); return
        }
        try {
            if (r.state != AudioRecord.STATE_INITIALIZED) { onError("mic not initialised"); return }
            if (device != null) r.preferredDevice = device
            rec = r
            if (!running) return // quit while it was being made
            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { if (running) onError("mic did not start"); return }
            onStarted?.invoke()
            MicTap.active = true
            val buf = ShortArray(BLOCK)
            while (running) {
                val n = r.read(buf, 0, buf.size)
                if (n < 0) { if (running) onError("mic read $n"); break }
                if (n > 0 && running) {
                    sink.feed(buf, n)
                    MicTap.dispatch(buf, n, rate)
                }
            }
        } catch (t: Throwable) {
            if (running) onError("mic: $t")
        } finally {
            MicTap.active = false
            rec = null
            try { r.stop() } catch (_: Throwable) { }
            r.release()
        }
    }

    private companion object {
        /** 40 ms. */
        const val BLOCK = 640
    }
}
