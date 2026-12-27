package com.abdllh.aura.music

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.voice.Amri
import com.abdllh.aura.voice.AmriService
import com.abdllh.aura.voice.MicTap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * The lyrics' timing by listening, on the unit (2.0 beta 11, beta 12): while a song with timed lyrics plays on the
 * music screen, the car's microphone hears it for up to 2.5 minutes and [LyricsAutoSyncMath] works out how far the
 * lyrics are from what the speakers play. Nothing of the sound is kept or sent: the samples become a few numbers per
 * frame on the spot, and those are dropped once their 5 s block is summed.
 *
 * The microphone is never fought for. The assistant's recording is shared when it runs ([MicTap]); the owner's server
 * listening ([LyricsSync]) shares its own recording ([LyricsSync.shareListener]) and takes the microphone first when it
 * wants one ([yieldMic]); only when neither records does this record by itself, and that recording stops (checked at
 * every read) when the assistant listens or answers, Settings records, a call or the reverse gear comes.
 *
 * beta 12, from the owner's car: with the lyrics up the music kept cutting out, the screen stuck for a moment with each
 * cut, and both stopped when he left the music screen. Opening or closing a recording disturbs the music on that unit,
 * and beta 11 closed and opened its own recording again and again within one song (at every jump of the song's clock,
 * and every second for a recording that had ended by itself), each time waiting on the main thread for it to let go.
 * Now our own recording is opened once and kept: across a pause, a jump of the clock, a decision and the end of the
 * song (the next song's listening takes it over). It closes only when it must: the screen left, the switch off, the
 * microphone wanted by the assistant, a call or reverse, a song that is not listened to, a long pause, or
 * [LINGER_MS] with no listening. It is opened only near a song's start ([OPEN_LATEST_MS]), never again in a session
 * after it failed, and nothing on the main thread ever waits for the audio system. The system's own sound
 * ([SystemAudio], an audio policy that moves the music's tracks) is not used on its own; its status still goes to the
 * Screen check. Nothing is shown on the screen while it listens (the owner's wish).
 *
 * A stretch of listening ends with the song paused, its place unknown, the microphone lent or the song's clock jumping;
 * the next one goes on with the same song's blocks while the song's clock goes on as it was
 * ([LyricsAutoSyncMath.Listener]). The decision goes to the screen ([Session.onDecision]): LOCK (a new offset, when
 * little doubt is left), RIGHT (the current offset confirmed), or nothing at the end. Before that, beta 15 shows the
 * best offset so far, quietly, as soon as it clearly beats the one shown ([Session.onShow]: nothing is kept or said, and
 * it is taken back the same way if the evidence turns). Every session leaves a summary in files/diag/autosync.json (no
 * song name, no sound) for the Screen check ([report]).
 */
object OnDeviceAudioSync {
    private const val TAG = "AuraAutoSync"
    private const val RATE = LyricsAutoSyncMath.RATE
    /**
     * The song's place is looked at four times a second (beta 13: a pause is caught within a quarter second, so little
     * of what is heard while it is paused gets in and the stretch after it continues the detector); the clock and the
     * detector's step once a second ([STEP_EVERY] polls), as the harness's steps.
     */
    private const val POLL_MS = 250L
    private const val STEP_EVERY = 4
    /** The last sessions kept for the report (beta 16: 8 were a drive's last twenty minutes). */
    private const val KEEP_SESSIONS = 24

    /** The system's own sound is not used on its own (beta 12, see above); [SystemAudio] stays for a later decision. */
    private const val USE_SYSTEM_AUDIO = false
    /** Our own recording is opened only this far into a song: later, a cut in the music would be heard mid-song. */
    private const val OPEN_LATEST_MS = 20_000L
    /** The song's place unknown (paused) for this many polls (a minute): the session ends and our recording closes. */
    private const val PAUSE_END_POLLS = (60_000L / POLL_MS).toInt()
    /** A recording kept for the next song that no listening took over in this long is closed. */
    private const val LINGER_MS = 10 * 60_000L

    /** What the screen is told: what was decided, and the session's own numbers. */
    class Outcome(val decision: LyricsAutoSyncMath.Decision, val heardSec: Double)

    /**
     * One song's listening as the screen asked for it. [kind]: "first", "refine" or "recheck"; "calibrate" (beta 13): a
     * song whose lyrics are right as they are, heard only for the Bluetooth delay ([BtCalibration]).
     */
    class Session(
        val key: String,
        val result: Lyrics.Result,
        val curOffset: Long,
        val kind: String,
        val source: String,
        val clockKind: String,
        val heardPosMs: () -> Long?,
        val onDecision: (Outcome) -> Unit,
        val onListeningChanged: (Boolean) -> Unit,
        /** What was likely before the song was heard (beta 15: the delay's chance, an offset found before). */
        val before: LyricsTimingEvidence.Before = LyricsTimingEvidence.Before(),
        /** The offset to show for now, not sure yet (beta 15; main thread). */
        val onShow: (Long) -> Unit = {},
        /** Whose the song's offset was as it began, and what Naghm said of it ([SyncOrigin]; for the report). */
        val origin: String = ""
    ) {
        val listener = LyricsAutoSyncMath.Listener(result.lines, curOffset, params, before)
        val startedAt = System.currentTimeMillis()
        @Volatile var stopped = false
        /** What is heard now is not the song's (paused, its place unknown, nothing heard yet): it is dropped. */
        @Volatile var paused = true
        var nullPolls = 0
        /** Polls since this stretch began (the clock and the step on every [STEP_EVERY]th). */
        var ticks = 0
        /** The song's place was known at least once in this session (a later long unknown is a pause). */
        var everPlayed = false
        var stretches = 0
        var modes = LinkedHashSet<String>()
        var endedBy = ""
        /** The decision's moments, a step a second: (heard s, best ms, its evidence, its chance in %). */
        val timeline = ArrayList<DoubleArray>()
        /** The system's own sound could not be used for this song (and why), so the microphone was. */
        @Volatile var systemFailed = false
        var systemNote = ""
        var systemOutLatencyMs = -1
        var systemLeadMs = -1
        /** Recordings of ours opened for this session; [reused]: the one kept from the song before was taken over. */
        var opens = 0
        var reused = false
        var jumps = 0
        /** Our own recording ended by itself (refused, an error): why; it is not opened again in this session. */
        var ownError = ""
        /** Why the microphone was not opened (diagnostics). */
        var micNote = ""
    }

    /** The detector's tunables (the harness's numbers: tools/autosync, docs/DEV.md). */
    val params = LyricsAutoSyncMath.Params()

    private val main = Handler(Looper.getMainLooper())
    // (the detector's work at a background priority: never before the screen or the sound)
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "lyrics-autosync").apply { isDaemon = true }
    }

    @Volatile private var session: Session? = null
    private var appCtx: Context? = null

    // the capture: 0 off, SYSTEM the system's own media playback (not used on its own, see above), TAP the assistant's
    // recording, SHARED LyricsSync's, OWN a recording of ours, FEED (debug) a file
    private const val OFF = 0
    private const val TAP = 1
    private const val SHARED = 2
    private const val OWN = 3
    private const val FEED = 4
    private const val SYSTEM = 5
    /** The system's sound heard as nothing but silence for this long while the song plays: the microphone takes over. */
    private const val SYSTEM_SILENT_MS = 8000L
    @Volatile private var mode = OFF
    /** Our own recording, kept open across stretches and songs (see above). Main thread. */
    @Volatile private var own: Recorder? = null
    /** The last recording of ours asked to close, until it has let go (the next one waits for it on its own thread). */
    private var closing: Thread? = null
    @Volatile private var feeder: Feeder? = null
    @Volatile private var system: SystemAudio.Capture? = null
    /** Sources whose playback the system capture did not hear in this run of the app (the Bluetooth daemon's, say). */
    private val systemDeaf = HashSet<String>()

    private val tapCallback: (ShortArray, Int, Int) -> Unit = { buf, n, rate ->
        if (mode == TAP && rate == RATE) take(buf, n, SystemClock.elapsedRealtimeNanos())
    }
    private val shareCallback: (ShortArray, Int, Int) -> Unit = { buf, n, rate ->
        if (mode == SHARED && rate == RATE) take(buf, n, SystemClock.elapsedRealtimeNanos())
    }

    /** A song's listening is under way (hearing now or waiting for the song to play, the microphone to be free). */
    val active: Boolean get() = session != null

    /** The microphone is heard now. */
    val hearing: Boolean get() = session != null && mode != OFF

    fun runningFor(key: String): Boolean = session?.key == key

    /**
     * Listen to [s]'s song. The screen calls it once its lyrics are up; a session for another song ends first (its
     * recording, if ours, is taken over).
     */
    fun begin(ctx: Context, s: Session) {
        end("another song", close = false)
        if (!s.result.synced || s.result.instrumental || s.result.lines.size < 2 ||
            (LyricsAutoSyncMath.isAlreadyAudioAligned(s.result.source) && s.kind != "calibrate") || !Amri.hasMicPermission(ctx)) {
            release("nothing to hear in this song")
            return
        }
        appCtx = ctx.applicationContext
        debugHook(ctx)
        main.removeCallbacks(lingerOver)
        session = s
        Log.i(TAG, "listening (${s.kind}, ${s.source}, ${s.clockKind}, offset ${s.curOffset} ms, ${s.result.lines.size} lines)")
        main.removeCallbacks(poll)
        main.postDelayed(poll, 350L)
    }

    /**
     * Listening stops (another song, the screen gone, the switch off, the owner's own timing, a decision): its summary
     * is kept. [close]: our own recording closes too; otherwise it is kept for the next song, whose listening takes it
     * over with no new cut in the music, until [release] or [LINGER_MS].
     */
    fun end(why: String = "stopped", close: Boolean = true) {
        main.removeCallbacks(poll)
        val s = session
        session = null
        detach()
        if (close) closeOwn()
        else if (own != null) { main.removeCallbacks(lingerOver); main.postDelayed(lingerOver, LINGER_MS) }
        if (s == null) return
        s.stopped = true
        if (s.endedBy.isEmpty()) s.endedBy = why
        val c = appCtx
        if (c != null) worker.execute { keep(c, s) }
        main.post { s.onListeningChanged(false) }
    }

    /** The recording kept for the next song is not wanted (this song is not listened to): it closes now. */
    fun release(why: String) {
        if (session != null || own == null) return
        Log.i(TAG, "own recording let go ($why)")
        closeOwn()
    }

    private val lingerOver = Runnable { if (session == null) closeOwn() }

    /** The owner took back what the last session of [key] (the screen's song) applied (its summary says so). */
    fun noteUndone(key: String) {
        val c = appCtx ?: return
        worker.execute { markUndone(c, key) }
    }

    /**
     * LyricsSync is about to record by itself: our own recording lets go first (it then hears through LyricsSync's).
     * Returns that recording's thread, for LyricsSync's to wait for before it opens the microphone. Main thread.
     */
    fun yieldMic(): Thread? {
        session?.let { pause(it) }
        if (mode == FEED) detach()
        return closeOwn() ?: closing?.takeIf { it.isAlive }
    }

    // ------------------------------------------------------------------------------------------ the clock and the steps
    private val poll = object : Runnable {
        override fun run() {
            val s = session ?: return
            if (s.stopped) return
            val ctx = appCtx ?: return
            val pos = s.heardPosMs()
            if (USE_SYSTEM_AUDIO) systemCheck(s)
            reapOwn(s)
            if (pos == null) {
                // paused, or the song's place not known: what is heard now is not the song's (the recording stays)
                pause(s)
                if (++s.nullPolls >= PAUSE_END_POLLS) {
                    // (a long pause: nothing plays, so our recording can close without a cut being heard; a song whose
                    // place was never known may be playing, so a recording kept from the song before stays)
                    Log.i(TAG, "paused for long: listening ends")
                    end("paused", close = s.everPlayed)
                    return
                }
                main.postDelayed(this, POLL_MS)
                return
            }
            s.nullPolls = 0
            s.everPlayed = true
            val want = wantNow(ctx, s, pos)
            if (want != mode) switchTo(ctx, want, s)
            if (mode == OFF) {
                pause(s)
                main.postDelayed(this, POLL_MS)
                return
            }
            if (s.paused) {
                // what comes from now on is the song's: a new stretch
                s.listener.gap()
                s.paused = false
                s.stretches++
                s.ticks = 0
            }
            if (++s.ticks % STEP_EVERY != 0) {
                main.postDelayed(this, POLL_MS)
                return
            }
            // where in this stretch's samples "now" is: the last buffer's own time (the audio system's timestamp when
            // our recording gives a sane one, else its arrival); the system's copy runs ahead of the speakers
            val now = SystemClock.elapsedRealtimeNanos()
            val lead = if (mode == SYSTEM) (system?.leadMs ?: 0) else 0
            val sample = s.listener.sampleAt(now - lead * 1_000_000L)
            if (sample >= 0) {
                s.listener.clock(sample, pos)
                if (s.listener.clockJumped()) {
                    // the song was moved, or its clock read anew: a new stretch (the recording stays open)
                    Log.i(TAG, "the song's clock jumped: a new stretch")
                    s.jumps++
                    s.stretches++
                    s.listener.gap()
                }
            }
            worker.execute { step(s) }
            if (s.listener.heardSec >= params.maxListenS) {
                // nothing sure enough in all that was heard: the screen is told (an old offset re-checked is left)
                s.endedBy = "listened out"
                val d = s.listener.lastDecision ?: LyricsAutoSyncMath.Decision(LyricsAutoSyncMath.Kind.NONE, "short",
                    s.curOffset, null, null, null, 0)
                val none = if (d.kind == LyricsAutoSyncMath.Kind.NONE) d else LyricsAutoSyncMath.Decision(
                    LyricsAutoSyncMath.Kind.NONE, d.why, s.curOffset, d.ev, d.even, d.odd, d.blocks)
                val heard = s.listener.heardSec
                val cb = s.onDecision
                end("listened out", close = false)
                cb(Outcome(none, heard))
                return
            }
            main.postDelayed(this, POLL_MS)
        }
    }

    /** The worker: the samples waiting are worked on; a decision after each block. */
    private fun step(s: Session) {
        if (s.stopped || session !== s) return
        val d = try { s.listener.work() } catch (t: Throwable) { Log.w(TAG, "work: $t"); null } ?: return
        d.ev?.let { s.timeline.add(doubleArrayOf(s.listener.heardSec, it.bestMs, it.zBest, 100.0 * d.chance)) }
        if (d.kind == LyricsAutoSyncMath.Kind.NONE) return
        if (d.kind == LyricsAutoSyncMath.Kind.SHOW) {
            // (shown quietly; the listening goes on)
            main.post {
                if (s.stopped || session !== s) return@post
                Log.i(TAG, "shown for now: ${d.offsetMs} ms, chance ${"%.2f".format(Locale.ROOT, d.chance)}, ${"%.0f".format(Locale.ROOT, s.listener.heardSec)} s heard")
                s.onShow(d.offsetMs)
            }
            return
        }
        main.post {
            if (s.stopped || session !== s) return@post
            Log.i(TAG, "decided ${d.kind} (${d.why}): ${d.offsetMs} ms, chance ${"%.3f".format(Locale.ROOT, d.chance)}, " +
                "${"%.0f".format(Locale.ROOT, s.listener.heardSec)} s heard")
            s.endedBy = d.kind.name.lowercase()
            val cb = s.onDecision
            // (our recording stays for the rest of the song and the next one: closing it now would cut the music)
            end(s.endedBy, close = false)
            cb(Outcome(d, s.listener.heardSec))
        }
    }

    /** What is heard from now on is not the song's: dropped, and the stretch ends (the recording stays as it is). */
    private fun pause(s: Session) {
        if (!s.paused) {
            s.paused = true
            s.listener.gap()
        }
    }

    private fun micFree(c: Context): Boolean {
        if (Amri.state != Amri.State.IDLE || Amri.enrolling || Amri.inCall || Amri.reversing) return false
        if (!Amri.hasMicPermission(c)) return false
        val m = (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).mode
        return !(m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_RINGTONE)
    }

    /**
     * How to hear now: the assistant's recording or LyricsSync's when they run, else ours: the one open is kept (never
     * opened again every second); a new one only near the song's start ([OPEN_LATEST_MS]) and not after one failed in
     * this session (debug: the file, or LyricsSync's).
     */
    private fun wantNow(c: Context, s: Session, pos: Long): Int {
        if (USE_SYSTEM_AUDIO && systemUsable(c, s)) return SYSTEM
        if (!micFree(c)) return OFF
        if (BuildConfig.DEBUG && debugWav != null) return if (LyricsSync.busyMic) SHARED else FEED
        if (MicTap.active) return TAP
        if (LyricsSync.busyMic) return SHARED
        if (own?.isAlive == true) return OWN
        if (s.ownError.isNotEmpty()) return OFF
        if (pos > OPEN_LATEST_MS) {
            if (s.micNote.isEmpty()) s.micNote = "not opened mid-song (${pos / 1000} s)"
            return OFF
        }
        return OWN
    }

    private fun modeName(m: Int) = when (m) {
        TAP -> "tap"; SHARED -> "shared"; OWN -> "own"; FEED -> "feed"; SYSTEM -> "system"; else -> "off"
    }

    /** Hear through [want] from now on: the stretch so far ends; our own recording is kept when it is still the way. */
    private fun switchTo(c: Context, want: Int, s: Session) {
        if (mode != OFF) pause(s)
        detach()
        when (want) {
            OWN -> {
                if (own?.isAlive == true) {
                    if (s.opens == 0) s.reused = true
                } else {
                    own = Recorder(c, closing).also { it.start() }
                    closing = null
                    s.opens++
                }
            }
            TAP -> { closeOwn(); MicTap.autoSyncListener = tapCallback }
            SHARED -> { closeOwn(); LyricsSync.shareListener = shareCallback }
            FEED -> { closeOwn(); feeder = debugWav?.let { Feeder(it, s).also { f -> f.start() } } }
            SYSTEM -> {
                closeOwn()
                system = SystemAudio.Capture(c) { buf, n -> if (mode == SYSTEM) take(buf, n, SystemClock.elapsedRealtimeNanos()) }
                    .also { it.start() }
            }
            else -> closeOwn()
        }
        mode = want
        if (want != OFF) s.modes.add(modeName(want))
        Log.i(TAG, "hearing through ${modeName(want)}")
    }

    /** Every way of hearing but our own recording let go (the callbacks, the debug feed, the system's sound). */
    private fun detach() {
        if (MicTap.autoSyncListener === tapCallback) MicTap.autoSyncListener = null
        if (LyricsSync.shareListener === shareCallback) LyricsSync.shareListener = null
        feeder?.running = false
        feeder = null
        system?.quit()
        system = null
        mode = OFF
    }

    /** Our own recording asked to close: it stops after its current read and lets go on its own thread. */
    private fun closeOwn(): Thread? {
        main.removeCallbacks(lingerOver)
        val o = own ?: return null
        own = null
        if (mode == OWN) mode = OFF
        o.quit()
        closing = o
        return o
    }

    /** A recording of ours that ended by itself: one that failed is not opened again in this session. */
    private fun reapOwn(s: Session) {
        val o = own ?: return
        if (o.isAlive) return
        own = null
        if (mode == OWN) mode = OFF
        val f = o.failure ?: return // (it made way: the assistant, a call, reverse, LyricsSync)
        s.ownError = f
        Log.i(TAG, "own recording failed: $f (not opened again for this song)")
    }

    /** The system's own sound may be used for [s]'s song: granted, not given up on, and not a debug feed. */
    private fun systemUsable(c: Context, s: Session): Boolean {
        if (s.systemFailed) return false
        if (BuildConfig.DEBUG && debugWav != null) return false
        if (!SystemAudio.granted(c)) {
            if (s.systemNote.isEmpty()) s.systemNote = "not granted (CAPTURE_AUDIO_OUTPUT, MODIFY_AUDIO_ROUTING)"
            return false
        }
        if (s.source in systemDeaf) {
            if (s.systemNote.isEmpty()) s.systemNote = "silent for ${s.source} earlier in this run"
            return false
        }
        return true
    }

    /**
     * The system capture failed to start, or hears only silence while the song plays (a player it does not get: the
     * microphone takes over for this song, and for this source until the app starts again).
     */
    private fun systemCheck(s: Session) {
        val sys = system ?: return
        if (mode != SYSTEM) return
        if (sys.outLatencyMs > 0) s.systemOutLatencyMs = sys.outLatencyMs
        s.systemLeadMs = sys.leadMs
        val err = sys.error
        val silent = sys.started && sys.silentMs >= SYSTEM_SILENT_MS && s.heardPosMs() != null
        if (err == null && !silent) return
        s.systemFailed = true
        s.systemNote = err ?: "silent ${sys.silentMs / 1000} s while the song played"
        if (silent) systemDeaf.add(s.source)
        Log.i(TAG, "the system's sound: ${s.systemNote}; the microphone instead")
        detach()
        // (what was heard of the silence counts for nothing)
        s.listener.restart()
        s.paused = true
    }

    // ------------------------------------------------------------------------------------------ the microphone
    /** Samples heard, the last of them taken at [atNs] (elapsedRealtimeNanos): to the session's song, unless paused. */
    private fun take(buf: ShortArray, n: Int, atNs: Long) {
        val s = session ?: return
        if (s.stopped || s.paused || n <= 0) return
        s.listener.feedAt(buf, n, atNs)
    }

    /**
     * Our own recording, only while neither the assistant nor LyricsSync records: the owner's chosen microphone, as the
     * assistant records it. It stops (checked at every read) when the assistant needs the microphone, a call or the
     * reverse gear comes, or another recording of ours starts; and when asked to ([quit]), on its own thread, after
     * [prev] (the one before) has let go.
     */
    private class Recorder(private val c: Context, private val prev: Thread?) : Thread("autosync-mic") {
        @Volatile private var running = true
        /** Why it ended by itself (refused, an error); null while it records, when asked to stop, or when it made way. */
        @Volatile var failure: String? = null
            private set

        /** Stops after the current read (40 ms) and lets go on this thread: nothing waits for it. */
        fun quit() {
            running = false
        }

        private fun free() = Amri.state == Amri.State.IDLE && !Amri.enrolling && !Amri.inCall && !Amri.reversing &&
            !MicTap.active && !LyricsSync.busyMic

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            // (one recording of ours at a time: the one before lets go first)
            try { prev?.join(2000) } catch (_: InterruptedException) { }
            if (!running || !free()) return
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, max(min, RATE))
            } catch (t: Throwable) {
                failure = "mic: $t"
                Log.w(TAG, "mic: $t")
                return
            }
            try {
                if (r.state != AudioRecord.STATE_INITIALIZED) { failure = "mic not initialised"; return }
                AmriService.device(c, Amri.micId)?.let { r.preferredDevice = it }
                if (!running || !free()) return
                r.startRecording()
                if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { failure = "mic did not start"; return }
                Log.i(TAG, "own recording open")
                val buf = ShortArray(RATE / 25) // 40 ms
                val ts = AudioTimestamp()
                var total = 0L
                while (running && free()) {
                    val n = r.read(buf, 0, buf.size)
                    if (n < 0) { if (running) failure = "read $n"; break }
                    if (n == 0) continue
                    total += n
                    val arrived = SystemClock.elapsedRealtimeNanos()
                    var at = arrived
                    // (the last sample's own time by the audio system's timestamp, on the boot clock as the poll's —
                    // the monotonic one stands still while the unit sleeps; believed only a little before its arrival)
                    if (r.getTimestamp(ts, AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS) {
                        val t = ts.nanoTime + (total - ts.framePosition) * LyricsAutoSyncMath.NS_PER_SAMPLE
                        if (t <= arrived && arrived - t < 250_000_000L) at = t
                    }
                    if (running) take(buf, n, at)
                }
            } catch (t: Throwable) {
                if (running) failure = "mic: $t"
                Log.w(TAG, "mic: $t")
            } finally {
                try { r.stop() } catch (_: Throwable) { }
                r.release()
                Log.i(TAG, "own recording closed")
            }
        }
    }

    // ------------------------------------------------------------------------------------------ debug builds
    // What the microphone would hear, from a file (the emulator's microphone hears nothing): the same broadcast as
    // LyricsSync's, a 16 kHz mono 16-bit WAV of the whole song played in real time from where the song is heard.
    //   am broadcast -a com.abdllh.aura.debug.LYRICS_FEED --es wav /sdcard/Download/song.wav   (--es wav "" : the mic)
    @Volatile private var debugWav: String? = null
    private var debugReceiver = false

    private fun debugHook(c: Context) {
        if (!BuildConfig.DEBUG || debugReceiver) return
        debugReceiver = true
        try {
            c.applicationContext.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: Context, i: android.content.Intent) {
                    debugWav = i.getStringExtra("wav")?.takeIf { it.isNotBlank() }
                    Log.i(TAG, "debug feed: $debugWav")
                    main.post { if (mode == FEED || debugWav != null) { session?.let { pause(it) }; detach(); closeOwn() } }
                }
            }, android.content.IntentFilter("com.abdllh.aura.debug.LYRICS_FEED"))
        } catch (_: Throwable) { }
    }

    private class Feeder(private val path: String, private val s: Session) : Thread("autosync-wav") {
        @Volatile var running = true

        override fun run() {
            val pcm = try { readWav(File(path)) } catch (t: Throwable) { Log.w(TAG, "debug feed: $t"); return } ?: return
            val start = s.heardPosMs() ?: return
            var at = (start * RATE / 1000).toInt().coerceIn(0, pcm.size)
            val buf = ShortArray(RATE / 25)
            var next = SystemClock.elapsedRealtime()
            while (running && at < pcm.size) {
                val n = minOf(buf.size, pcm.size - at)
                System.arraycopy(pcm, at, buf, 0, n)
                at += n
                next += n * 1000L / RATE
                val wait = next - SystemClock.elapsedRealtime()
                if (wait > 0) try { sleep(wait) } catch (_: InterruptedException) { return }
                if (running) take(buf, n, SystemClock.elapsedRealtimeNanos())
            }
        }

        private fun readWav(f: File): ShortArray? {
            val b = f.readBytes()
            var i = 12
            while (i + 8 <= b.size) {
                val id = String(b, i, 4, Charsets.US_ASCII)
                val n = (b[i + 4].toInt() and 255) or ((b[i + 5].toInt() and 255) shl 8) or ((b[i + 6].toInt() and 255) shl 16) or ((b[i + 7].toInt() and 255) shl 24)
                if (id == "data") {
                    val d = i + 8
                    val size = minOf(n, b.size - d)
                    return ShortArray(size / 2) { k -> ((b[d + 2 * k].toInt() and 255) or (b[d + 2 * k + 1].toInt() shl 8)).toShort() }
                }
                i += 8 + n
            }
            return null
        }
    }

    // ------------------------------------------------------------------------------------------ diagnostics
    private fun file(c: Context) = File(File(c.filesDir, "diag").apply { mkdirs() }, "autosync.json")

    /** A session in short: numbers only, no song name and no sound. */
    private fun summary(s: Session): JSONObject {
        val l = s.listener
        val d = l.lastDecision
        val o = JSONObject()
            .put("at", s.startedAt)
            .put("song", s.key.hashCode().toString(16))   // (only to tell sessions of the same song apart)
            .put("kind", s.kind)
            .put("source", s.source)
            .put("clock", s.clockKind)
            .put("lyrics", s.result.source)
            .put("wordTimed", s.result.wordsCovered >= 0.9f)
            .put("lines", s.result.lines.size)
            .put("cur", s.curOffset)
            .put("origin", s.origin)
            .put("startedAt", s.before.shown?.let { Math.round(it) } ?: JSONObject.NULL)
            .put("heardSec", round1(l.heardSec))
            .put("levelDb", round1(l.levelDb))
            .put("stretches", s.stretches)
            .put("jumps", s.jumps)
            .put("restarts", l.restarts)
            .put("mic", JSONArray(s.modes.toList()))
            .put("opens", s.opens)
            .put("reused", s.reused)
            .put("micNote", if (s.ownError.isNotEmpty()) "failed: ${s.ownError}" else s.micNote.ifEmpty { JSONObject.NULL })
            .put("system", if (s.systemNote.isEmpty()) (if ("system" in s.modes) "used" else "not tried") else s.systemNote)
            .put("systemOutLatencyMs", s.systemOutLatencyMs)
            .put("systemLeadMs", s.systemLeadMs)
            .put("blocks", l.blockPeaks.size)
            .put("endedBy", s.endedBy)
        if (d != null) {
            o.put("decision", d.kind.name.lowercase()).put("why", d.why)
            d.ev?.let { e ->
                // (beta 15: the evidence, in nats, for the best offset, the second one and the one shown; the chance in %)
                o.put("best", Math.round(e.bestMs)).put("z", round1(e.zBest)).put("zSecond", round1(e.zSecond))
                    .put("secondAt", if (e.secondMs.isNaN()) JSONObject.NULL else Math.round(e.secondMs)).put("zCur", round1(e.zCur))
                    .put("chance", round1(100.0 * d.chance)).put("chanceShown", round1(100.0 * d.chanceShown))
            }
        }
        // every quiet move: (heard s, to ms, its chance in %), and from when on what showed was right: within 0.3 s of
        // the offset decided (null: nothing decided)
        val moves = l.chooser.moves
        o.put("moves", JSONArray().apply { for (m in moves) put(JSONArray().put(round1(m.heardS)).put(Math.round(m.ms)).put(Math.round(100.0 * m.p))) })
        val end = when (d?.kind) {
            LyricsAutoSyncMath.Kind.LOCK -> d.offsetMs.toDouble()
            LyricsAutoSyncMath.Kind.RIGHT -> s.curOffset.toDouble()
            else -> null
        }
        o.put("rightAt", if (end == null) JSONObject.NULL else round1(LyricsTimingEvidence.rightFrom(s.before.shown ?: s.curOffset.toDouble(), moves, end)))
        // each block's own peak (where the lag curve of 5 s alone points, and how high)
        val peaks = JSONArray()
        for (b in l.blockPeaks) peaks.put(JSONArray().put(if (b[0].isNaN()) 0 else Math.round(b[0])).put(round1(b[1])))
        o.put("blockPeaks", peaks)
        val tl = JSONArray()
        // (a decision every second since beta 13: at most 40 of them, evenly, and always the last)
        val every = maxOf(1, (s.timeline.size + 39) / 40)
        for ((i, t) in s.timeline.withIndex()) {
            if (i % every != 0 && i != s.timeline.size - 1) continue
            tl.put(JSONArray().put(round1(t[0])).put(Math.round(t[1])).put(round1(t[2])).put(Math.round(t[3])))
        }
        o.put("timeline", tl)
        return o
    }

    private fun round1(v: Double): Double = if (v.isNaN() || v.isInfinite()) 0.0 else Math.round(v * 10.0) / 10.0

    @Synchronized private fun keep(c: Context, s: Session) {
        try {
            val f = file(c)
            val arr = try { if (f.isFile) JSONArray(f.readText()) else JSONArray() } catch (_: Throwable) { JSONArray() }
            arr.put(summary(s))
            val out = JSONArray()
            for (i in max(0, arr.length() - KEEP_SESSIONS) until arr.length()) out.put(arr.get(i))
            val tmp = File(f.path + ".tmp")
            tmp.writeText(out.toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (t: Throwable) {
            Log.w(TAG, "diag: $t")
        }
    }

    /** The last session of [key] was applied and then undone by the owner. */
    @Synchronized private fun markUndone(c: Context, key: String) {
        try {
            val f = file(c)
            if (!f.isFile) return
            val arr = JSONArray(f.readText())
            val tag = key.hashCode().toString(16)
            for (i in arr.length() - 1 downTo 0) {
                val o = arr.getJSONObject(i)
                if (o.optString("song") == tag) { o.put("undone", true); break }
            }
            f.writeText(arr.toString())
        } catch (_: Throwable) { }
    }

    /** Marks the last kept session of [key] as applied with [offset] (the screen applied the lock). */
    fun noteApplied(key: String, offset: Long) = note(key) { it.put("applied", offset) }

    /**
     * What the last session of [key] found out (beta 15): why the song was off ([cause]), the Bluetooth delay before and
     * after ([dStart], [dNow]), whether it counts as known, and what was left as the lyrics' own ([own]).
     */
    fun noteCause(key: String, cause: BtCalibration.Cause, dStart: Long, dNow: Long, known: Boolean, own: Long) = note(key) {
        it.put("cause", cause.name.lowercase()).put("delay", JSONArray().put(dStart).put(dNow)).put("delayKnown", known).put("own", own)
    }

    private fun note(key: String, change: (JSONObject) -> Unit) {
        val c = appCtx ?: return
        worker.execute {
            try {
                synchronized(this) {
                    val f = file(c)
                    if (!f.isFile) return@execute
                    val arr = JSONArray(f.readText())
                    val tag = key.hashCode().toString(16)
                    for (i in arr.length() - 1 downTo 0) {
                        val o = arr.getJSONObject(i)
                        if (o.optString("song") == tag) { change(o); break }
                    }
                    f.writeText(arr.toString())
                }
            } catch (_: Throwable) { }
        }
    }

    private fun terms(t: LyricsTimingEvidence.Terms) = JSONObject().put("show", t.show).put("gain", t.gain).put("steps", t.steps)
        .put("keep", t.keep).put("keepAfterS", t.keepAfterS).put("keepSteps", t.keepSteps).put("keepMs", t.keepMs).put("keepLines", t.keepLines)

    /**
     * The Screen check's part: the last sessions' summaries, whether the system's own sound can be had here and why not
     * ([SystemAudio.status]), and the detector's numbers.
     */
    fun report(c: Context): JSONObject {
        val arr = try { file(c).takeIf { it.isFile }?.let { JSONArray(it.readText()) } } catch (_: Throwable) { null } ?: JSONArray()
        return JSONObject()
            .put("sessions", arr)
            // (beta 19: the owner's analysis site, whose times are shown where it has the song)
            .put("site", try { LyricsSite.report(c) } catch (t: Throwable) { JSONObject().put("error", t.toString()) })
            .put("songs", try { SyncOrigin.count(c) } catch (t: Throwable) { JSONObject().put("error", t.toString()) })
            .put("systemAudio", try { SystemAudio.status(c) } catch (t: Throwable) { JSONObject().put("error", t.toString()) })
            // (beta 13: the Bluetooth delay heard from the songs, apart from each song's own lyrics)
            .put("btDelay", try { BtCalibration.report(c) } catch (t: Throwable) { JSONObject().put("error", t.toString()) })
            .put("params", JSONObject().put("words", terms(LyricsTimingEvidence.TERMS_WORDS)).put("lrc", terms(LyricsTimingEvidence.TERMS_LINES))
                .put("maxListenS", params.maxListenS))
            .put("now", JSONObject().put("session", active).put("hearing", hearing).put("mode", modeName(mode))
                .put("ownOpen", own?.isAlive == true).put("systemAudioUsed", USE_SYSTEM_AUDIO))
    }
}
