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
 * The lyrics' timing by listening, on the unit (2.0 beta 11): while a song with timed lyrics plays on the music screen,
 * the car's microphone hears it for up to 2.5 minutes and [LyricsAutoSyncMath] works out how far the lyrics are from
 * what the speakers play. Nothing of the sound is kept or sent: the samples become a few numbers per frame on the
 * spot, and those are dropped once their 5 s block is summed.
 *
 * The system's own sound comes first when AMRI may have it ([SystemAudio]: a privileged copy of the media playback, the
 * music still on the speakers; the copy is ahead of the speakers by the output's latency, which the clock accounts
 * for). Without it, or when it hears only silence while the song plays (a player it does not get), the microphone:
 * it is never fought for. The assistant's recording is shared when it runs ([MicTap]); the owner's server
 * listening ([LyricsSync]) shares its own recording ([LyricsSync.shareListener]) and takes the microphone first when it
 * wants one ([yieldMic]); only when neither records does this record by itself, and it stops at once (checked at every
 * read) when the assistant listens or answers, Settings records, a call or the reverse gear comes. A stretch of
 * listening ends with the song paused, its place unknown or the microphone lent; the next one goes on with the same
 * song's blocks while the song's clock goes on as it was ([LyricsAutoSyncMath.Listener]).
 *
 * The decision goes to the screen ([Session.onDecision]): LOCK (a new offset, when the evidence is strong and found
 * again by both halves of what was heard), RIGHT (the current offset confirmed), or nothing at the end. Every session
 * leaves a summary in files/diag/autosync.json (no song name, no sound) for the Screen check ([report]).
 */
object OnDeviceAudioSync {
    private const val TAG = "AuraAutoSync"
    private const val RATE = LyricsAutoSyncMath.RATE
    private const val POLL_MS = 1000L
    private const val KEEP_SESSIONS = 8

    /** What the screen is told: what was decided, and the session's own numbers. */
    class Outcome(val decision: LyricsAutoSyncMath.Decision, val heardSec: Double)

    /** One song's listening as the screen asked for it. [kind]: "first", "refine" or "recheck" (diagnostics). */
    class Session(
        val key: String,
        val result: Lyrics.Result,
        val curOffset: Long,
        val kind: String,
        val source: String,
        val clockKind: String,
        val heardPosMs: () -> Long?,
        val onDecision: (Outcome) -> Unit,
        val onListeningChanged: (Boolean) -> Unit
    ) {
        val listener = LyricsAutoSyncMath.Listener(result.lines, curOffset, params)
        val startedAt = System.currentTimeMillis()
        @Volatile var stopped = false
        var stretches = 0
        var modes = LinkedHashSet<String>()
        var endedBy = ""
        /** The decision's moments: (heard s, best ms, z) after each block. */
        val timeline = ArrayList<DoubleArray>()
        /** The system's own sound could not be used for this song (and why), so the microphone was. */
        @Volatile var systemFailed = false
        var systemNote = ""
        var systemOutLatencyMs = -1
        var systemLeadMs = -1
    }

    /** The detector's tunables (the harness's numbers: tools/autosync, docs/DEV.md). */
    val params = LyricsAutoSyncMath.Params()

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "lyrics-autosync").apply { isDaemon = true } }

    @Volatile private var session: Session? = null
    private var appCtx: Context? = null

    // the capture: 0 off, SYSTEM the system's own media playback (preferred), TAP the assistant's recording, SHARED
    // LyricsSync's, OWN a recording of ours, FEED (debug) a file
    private const val OFF = 0
    private const val TAP = 1
    private const val SHARED = 2
    private const val OWN = 3
    private const val FEED = 4
    private const val SYSTEM = 5
    /** The system's sound heard as nothing but silence for this long while the song plays: the microphone takes over. */
    private const val SYSTEM_SILENT_MS = 8000L
    @Volatile private var mode = OFF
    @Volatile private var own: Recorder? = null
    @Volatile private var feeder: Feeder? = null
    @Volatile private var system: SystemAudio.Capture? = null
    /** Sources whose playback the system capture did not hear in this run of the app (the Bluetooth daemon's, say). */
    private val systemDeaf = HashSet<String>()
    /** The last samples' arrival (elapsedRealtimeNanos) and how many of this stretch had come by then. */
    @Volatile private var lastAt = 0L
    @Volatile private var lastCount = 0L
    /** From our own recording: the frame position and its time as the audio system tells it (more exact). */
    @Volatile private var tsFrame = -1L
    @Volatile private var tsNanos = 0L

    private val tapCallback: (ShortArray, Int, Int) -> Unit = { buf, n, rate -> if (mode == TAP && rate == RATE) take(buf, n) }
    private val shareCallback: (ShortArray, Int, Int) -> Unit = { buf, n, rate -> if (mode == SHARED && rate == RATE) take(buf, n) }

    /** A song's listening is under way (hearing now or waiting for the song to play, the microphone to be free). */
    val active: Boolean get() = session != null

    /** The microphone is heard now. */
    val hearing: Boolean get() = session != null && mode != OFF

    fun runningFor(key: String): Boolean = session?.key == key

    /**
     * Listen to [s]'s song. The screen calls it once its lyrics are up; a session for another song ends first.
     */
    fun begin(ctx: Context, s: Session) {
        end("another song")
        if (!s.result.synced || s.result.instrumental || s.result.lines.size < 2) return
        if (LyricsAutoSyncMath.isAlreadyAudioAligned(s.result.source)) return
        if (!Amri.hasMicPermission(ctx) && !SystemAudio.granted(ctx)) return
        appCtx = ctx.applicationContext
        debugHook(ctx)
        session = s
        Log.i(TAG, "listening (${s.kind}, ${s.source}, ${s.clockKind}, offset ${s.curOffset} ms, ${s.result.lines.size} lines)")
        main.removeCallbacks(poll)
        main.postDelayed(poll, 350L)
    }

    /** Listening stops (another song, the screen gone, the switch off, the owner's own timing): its summary is kept. */
    fun end(why: String = "stopped") {
        main.removeCallbacks(poll)
        val s = session ?: run { stopCapture(); return }
        session = null
        s.stopped = true
        stopCapture()
        if (s.endedBy.isEmpty()) s.endedBy = why
        val c = appCtx
        if (c != null) worker.execute { keep(c, s) }
        main.post { s.onListeningChanged(false) }
    }

    /** The owner took back what the last session of [key] (the screen's song) applied (its summary says so). */
    fun noteUndone(key: String) {
        val c = appCtx ?: return
        worker.execute { markUndone(c, key) }
    }

    /**
     * LyricsSync is about to record by itself: our own recording lets go first (it then hears through LyricsSync's).
     * Main thread.
     */
    fun yieldMic() {
        if (mode == OWN || own != null || mode == FEED) {
            stopCapture()
            session?.listener?.gap()
        }
    }

    // ------------------------------------------------------------------------------------------ the clock and the steps
    private val poll = object : Runnable {
        override fun run() {
            val s = session ?: return
            if (s.stopped) return
            val ctx = appCtx ?: return
            val pos = s.heardPosMs()
            // the system's own sound when it can be had (no microphone then), else the microphone when it is free
            systemCheck(s)
            val want = when {
                pos == null -> OFF
                systemUsable(ctx, s) -> SYSTEM
                !micFree(ctx) -> OFF
                else -> wanted()
            }
            if (want == OFF) {
                if (mode != OFF) {
                    stopCapture()
                    s.listener.gap()
                    s.onListeningChanged(false)
                }
                main.postDelayed(this, POLL_MS)
                return
            }
            if (mode != want || (want == OWN && own?.isAlive != true) || (want == FEED && feeder?.isAlive != true) ||
                (want == SYSTEM && system?.isAlive != true)) {
                if (mode != OFF) s.listener.gap()
                startCapture(ctx, want, s)
                s.stretches++
                s.modes.add(modeName(want))
                s.onListeningChanged(true)
            }
            // where in this stretch's samples "now" is: the audio system's timestamp when we record, else the last
            // buffer's arrival
            val now = SystemClock.elapsedRealtimeNanos()
            val sys = system
            val sample = when {
                // (the system's copy is taken at the mixer: the sample heard now went there the output's latency ago)
                mode == SYSTEM && sys != null ->
                    LyricsAutoSyncMath.sampleHeardAt(now, sys.tsFrame, sys.tsNanos, lastCount, lastAt, sys.leadMs)
                mode == OWN -> LyricsAutoSyncMath.sampleHeardAt(now, tsFrame, tsNanos, lastCount, lastAt)
                else -> LyricsAutoSyncMath.sampleHeardAt(now, -1L, 0L, lastCount, lastAt)
            }
            s.listener.clock(sample, pos!!)
            if (s.listener.clockJumped()) {
                // the song was moved, or its clock read anew: a new stretch (the listener starts over if it must)
                Log.i(TAG, "the song's clock jumped: a new stretch")
                stopCapture()
                s.listener.gap()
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
                end()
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
        d.ev?.let { s.timeline.add(doubleArrayOf(s.listener.heardSec, it.bestMs, it.zBest)) }
        if (d.kind == LyricsAutoSyncMath.Kind.NONE) return
        main.post {
            if (s.stopped || session !== s) return@post
            Log.i(TAG, "decided ${d.kind} (${d.why}): ${d.offsetMs} ms, z ${"%.1f".format(Locale.ROOT, d.ev?.zBest ?: 0.0)}, " +
                "${"%.0f".format(Locale.ROOT, s.listener.heardSec)} s heard")
            s.endedBy = d.kind.name.lowercase()
            val cb = s.onDecision
            end()
            cb(Outcome(d, s.listener.heardSec))
        }
    }

    private fun micFree(c: Context): Boolean {
        if (Amri.state != Amri.State.IDLE || Amri.enrolling || Amri.inCall || Amri.reversing) return false
        if (!Amri.hasMicPermission(c)) return false
        val m = (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).mode
        return !(m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_RINGTONE)
    }

    /** How to hear now: the assistant's recording, LyricsSync's, or one of our own (debug: the file, or LyricsSync's). */
    private fun wanted(): Int = when {
        BuildConfig.DEBUG && debugWav != null -> if (LyricsSync.busyMic) SHARED else FEED
        MicTap.active -> TAP
        LyricsSync.busyMic -> SHARED
        else -> OWN
    }

    private fun modeName(m: Int) = when (m) {
        TAP -> "tap"; SHARED -> "shared"; OWN -> "own"; FEED -> "feed"; SYSTEM -> "system"; else -> "off"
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
        stopCapture()
        // (what was heard of the silence counts for nothing)
        s.listener.restart()
    }

    // ------------------------------------------------------------------------------------------ the microphone
    private fun take(buf: ShortArray, n: Int) {
        val s = session ?: return
        if (s.stopped || n <= 0) return
        s.listener.feed(buf, n)
        lastCount = s.listener.samples
        lastAt = SystemClock.elapsedRealtimeNanos()
    }

    private fun startCapture(c: Context, m: Int, s: Session) {
        stopCapture()
        lastAt = 0L
        lastCount = 0L
        tsFrame = -1L
        mode = m
        when (m) {
            TAP -> MicTap.autoSyncListener = tapCallback
            SHARED -> LyricsSync.shareListener = shareCallback
            OWN -> own = Recorder(c).also { it.start() }
            FEED -> feeder = Feeder(debugWav ?: return, s).also { it.start() }
            SYSTEM -> system = SystemAudio.Capture(c) { buf, n -> if (mode == SYSTEM) take(buf, n) }.also { it.start() }
        }
        Log.i(TAG, "hearing through ${modeName(m)}")
    }

    private fun stopCapture() {
        if (MicTap.autoSyncListener === tapCallback) MicTap.autoSyncListener = null
        if (LyricsSync.shareListener === shareCallback) LyricsSync.shareListener = null
        own?.let { it.quit(); try { it.join(300) } catch (_: InterruptedException) { } }
        own = null
        feeder?.running = false
        feeder = null
        system?.let { it.quit(); try { it.join(500) } catch (_: InterruptedException) { } }
        system = null
        mode = OFF
    }

    /**
     * Our own recording, only while neither the assistant nor LyricsSync records: the owner's chosen microphone, as the
     * assistant records it. It stops at once (checked at every read) when the assistant needs the microphone, a call
     * or the reverse gear comes, or another recording of ours starts.
     */
    private class Recorder(private val c: Context) : Thread("autosync-mic") {
        @Volatile private var running = true
        @Volatile private var rec: AudioRecord? = null

        fun quit() {
            running = false
            try { rec?.stop() } catch (_: Throwable) { }
        }

        private fun free() = Amri.state == Amri.State.IDLE && !Amri.enrolling && !Amri.inCall && !Amri.reversing &&
            !MicTap.active && !LyricsSync.busyMic

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            if (!free()) return
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, max(min, RATE))
            } catch (t: Throwable) {
                Log.w(TAG, "mic: $t"); return
            }
            try {
                if (r.state != AudioRecord.STATE_INITIALIZED) return
                AmriService.device(c, Amri.micId)?.let { r.preferredDevice = it }
                rec = r
                if (!running || !free()) return
                r.startRecording()
                if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) return
                val buf = ShortArray(RATE / 25) // 40 ms
                val ts = AudioTimestamp()
                while (running && free()) {
                    val n = r.read(buf, 0, buf.size)
                    if (n < 0) break
                    if (n > 0 && running) {
                        take(buf, n)
                        if (r.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                            tsFrame = ts.framePosition
                            tsNanos = ts.nanoTime
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "mic: $t")
            } finally {
                rec = null
                try { r.stop() } catch (_: Throwable) { }
                r.release()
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
                    main.post { if (mode == FEED || debugWav != null) { stopCapture(); session?.listener?.gap() } }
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
                if (running) take(buf, n)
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
            .put("heardSec", round1(l.heardSec))
            .put("levelDb", round1(l.levelDb))
            .put("stretches", s.stretches)
            .put("restarts", l.restarts)
            .put("mic", JSONArray(s.modes.toList()))
            .put("system", if (s.systemNote.isEmpty()) (if ("system" in s.modes) "used" else "not tried") else s.systemNote)
            .put("systemOutLatencyMs", s.systemOutLatencyMs)
            .put("systemLeadMs", s.systemLeadMs)
            .put("blocks", l.detector.blocks.size)
            .put("endedBy", s.endedBy)
        if (d != null) {
            o.put("decision", d.kind.name.lowercase()).put("why", d.why)
            d.ev?.let { e ->
                o.put("best", Math.round(e.bestMs)).put("z", round1(e.zBest)).put("zSecond", round1(e.zSecond))
                    .put("secondAt", if (e.secondMs.isNaN()) JSONObject.NULL else Math.round(e.secondMs)).put("zCur", round1(e.zCur))
            }
            d.even?.let { o.put("even", JSONArray().put(Math.round(it.bestMs)).put(round1(it.zBest))) }
            d.odd?.let { o.put("odd", JSONArray().put(Math.round(it.bestMs)).put(round1(it.zBest))) }
        }
        // each block's own peak (where the lag curve of 5 s alone points, and how high)
        val peaks = JSONArray()
        for (b in l.detector.blocks) peaks.put(JSONArray().put(if (b.peakMs.isNaN()) 0 else Math.round(b.peakMs)).put(round1(b.peakZ)))
        o.put("blockPeaks", peaks)
        val tl = JSONArray()
        for (t in s.timeline) tl.put(JSONArray().put(round1(t[0])).put(Math.round(t[1])).put(round1(t[2])))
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
    fun noteApplied(key: String, offset: Long) {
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
                        if (o.optString("song") == tag) { o.put("applied", offset); break }
                    }
                    f.writeText(arr.toString())
                }
            } catch (_: Throwable) { }
        }
    }

    /**
     * The Screen check's part: the last sessions' summaries, whether the system's own sound can be had here and why not
     * ([SystemAudio.status]), and the detector's numbers.
     */
    fun report(c: Context): JSONObject {
        val arr = try { file(c).takeIf { it.isFile }?.let { JSONArray(it.readText()) } } catch (_: Throwable) { null } ?: JSONArray()
        return JSONObject()
            .put("sessions", arr)
            .put("systemAudio", try { SystemAudio.status(c) } catch (t: Throwable) { JSONObject().put("error", t.toString()) })
            .put("params", JSONObject().put("zLock", params.zLock).put("zConfirm", params.zConfirm).put("zSep", params.zSep)
                .put("zGain", params.zGain).put("zHalf", params.zHalf).put("agreeMs", params.agreeMs).put("minMoveMs", params.minMoveMs)
                .put("maxListenS", params.maxListenS))
            .put("now", JSONObject().put("session", active).put("hearing", hearing).put("mode", modeName(mode)))
    }
}
