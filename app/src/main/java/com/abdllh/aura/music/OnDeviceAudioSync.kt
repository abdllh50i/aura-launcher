package com.abdllh.aura.music

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.abdllh.aura.voice.Amri
import com.abdllh.aura.voice.AmriService
import com.abdllh.aura.voice.MicTap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Pure-Kotlin acoustic DSP math for on-device lyrics auto-sync.
 *
 * Isolates the human singing formant band (350–2800 Hz), rejects low-frequency car engine/AC rumble,
 * subtracts the adaptive cabin noise floor, and cross-correlates the resulting vocal activity envelope
 * against the song's synced lyrics mask across [-8 s, +8 s].
 *
 * Sign convention matches [MusicPanel.lyricsOffset] and Naghm `LyricsStore.offset`:
 *   `effectiveLyricTimeMs = heardSongTimeMs + offsetMs`
 *   - Positive `offsetMs`: lyrics were LATE (advances lyrics earlier to match singing).
 *   - Negative `offsetMs`: lyrics were EARLY (delays lyrics later to match singing).
 */
object LyricsAutoSyncMath {
    const val STEP_MS = 100L
    const val MAX_WINDOW_BINS = 320 // 32 seconds at 10 Hz

    data class Estimate(val offsetMs: Long, val confidence: Double)

    fun isAlreadyAudioAligned(source: String): Boolean {
        val s = source.lowercase()
        return s.contains("cloud") || s.contains("aligned")
    }

    /**
     * Stateful 10 Hz vocal-prominence envelope extractor for mono 16-bit PCM (typically 16 kHz car mic).
     * Rejects steady cabin road/engine rumble via 350–2800 Hz bandpass + vocal-to-rumble ratio.
     */
    class VocalEnvelopeTracker(private val sampleRate: Int = 16_000) {
        private val bins = FloatArray(MAX_WINDOW_BINS) { -1f }
        private var windowStartMs = -1L
        private var maxFilledBin = -1
        private var lastChunkEndMs = -1L

        // 1-pole high-pass (~350 Hz) + 1-pole low-pass (~2800 Hz)
        private val dt = 1f / max(8000, sampleRate)
        private val rcHp = 1f / (2f * PI.toFloat() * 350f)
        private val alphaHp = rcHp / (rcHp + dt)
        private val rcLp = 1f / (2f * PI.toFloat() * 2800f)
        private val alphaLp = dt / (rcLp + dt)
        private var hpPrevX = 0f
        private var hpPrevY = 0f
        private var lpPrevY = 0f

        fun reset() {
            bins.fill(-1f)
            windowStartMs = -1L
            maxFilledBin = -1
            lastChunkEndMs = -1L
            hpPrevX = 0f
            hpPrevY = 0f
            lpPrevY = 0f
        }

        /** Feeds a PCM chunk whose first sample corresponds to [chunkStartSongMs] on the speaker timeline. */
        fun feed(pcm: ShortArray, count: Int, chunkStartSongMs: Long) {
            if (count <= 0 || chunkStartSongMs < 0L) return
            val chunkDurMs = count * 1000L / max(8000, sampleRate)
            // If playback jumped (seek/pause/track restart), cleanly restart the analysis window here.
            if (windowStartMs < 0L || (lastChunkEndMs >= 0L && abs(chunkStartSongMs - lastChunkEndMs) > 1300L)) {
                reset()
                windowStartMs = (chunkStartSongMs / STEP_MS) * STEP_MS
            }
            lastChunkEndMs = chunkStartSongMs + chunkDurMs

            val samplesPerBin = max(1, (sampleRate * STEP_MS / 1000L).toInt())
            var off = 0
            while (off < count) {
                val end = min(count, off + samplesPerBin)
                val n = end - off
                var sumFullSq = 0.0
                var sumVocalSq = 0.0
                for (i in off until end) {
                    val x = pcm[i] / 32768f
                    sumFullSq += x * x
                    val hp = alphaHp * (hpPrevY + x - hpPrevX)
                    hpPrevX = x
                    hpPrevY = hp
                    val bp = lpPrevY + alphaLp * (hp - lpPrevY)
                    lpPrevY = bp
                    sumVocalSq += bp * bp
                }
                val fullRms = sqrt(sumFullSq / n).toFloat()
                val vocalRms = sqrt(sumVocalSq / n).toFloat()
                val rumbleRms = sqrt(max(0.0, sumFullSq / n - sumVocalSq / n)).toFloat()
                // Vocal prominence: strong inside 350–2800 Hz relative to engine/road bass rumble
                val prominence = vocalRms / max(0.008f, rumbleRms * 0.70f + 0.004f)
                val score = if (fullRms < 0.0012f) 0f else (vocalRms * 8f).coerceAtMost(2.0f) * prominence.coerceAtMost(1.8f)

                val sampleMs = chunkStartSongMs + (off * 1000L / max(8000, sampleRate))
                val bin = ((sampleMs - windowStartMs) / STEP_MS).toInt()
                if (bin in 0 until MAX_WINDOW_BINS) {
                    bins[bin] = if (bins[bin] < 0f) score else (bins[bin] + score) * 0.5f
                    if (bin > maxFilledBin) maxFilledBin = bin
                }
                off = end
            }
        }

        val collectedMs: Long
            get() = if (windowStartMs < 0L || maxFilledBin < 0) 0L else (maxFilledBin + 1) * STEP_MS

        fun snapshot(): Pair<Long, FloatArray> {
            if (windowStartMs < 0L || maxFilledBin < 0) return -1L to FloatArray(0)
            val len = maxFilledBin + 1
            val out = FloatArray(len)
            var last = 0f
            for (i in 0 until len) {
                val v = bins[i]
                if (v >= 0f) {
                    last = v
                    out[i] = v
                } else {
                    out[i] = last
                }
            }
            return windowStartMs to out
        }
    }

    /**
     * Subtracts steady cabin background noise (20th-percentile floor) and applies gentle 300ms smoothing.
     * Returns null if the signal is too flat/quiet (pure silence or constant cabin noise with no singing).
     */
    fun denoiseAndSmooth(raw: FloatArray): FloatArray? {
        val n = raw.size
        if (n < 40) return null
        val sorted = raw.copyOf()
        sorted.sort()
        val floor = sorted[(n * 0.20).toInt().coerceIn(0, n - 1)]
        val p92 = sorted[(n * 0.92).toInt().coerceIn(0, n - 1)]
        val span = p92 - floor
        // Guard against pure silence or flat steady road/AC noise with no vocal bursts
        if (p92 < 0.015f || span < max(0.012f, floor * 0.45f)) return null

        val clean = FloatArray(n) { i -> max(0f, raw[i] - floor) / span }
        val smooth = FloatArray(n)
        for (i in 0 until n) {
            val lo = max(0, i - 1)
            val hi = min(n - 1, i + 1)
            var s = 0f
            for (j in lo..hi) s += clean[j]
            smooth[i] = (s / (hi - lo + 1)).coerceAtMost(1.8f)
        }
        return smooth
    }

    /**
     * Builds a 10 Hz lyric vocal-activity mask starting at [maskStartMs] with [frameCount] bins.
     */
    fun lyricsMask(lines: List<Lyrics.Line>, maskStartMs: Long, frameCount: Int): FloatArray {
        val mask = FloatArray(frameCount)
        if (frameCount <= 0 || lines.isEmpty()) return mask
        val sung = ArrayList<Pair<Long, Long>>(lines.size)
        for (l in lines) {
            val t = l.text.trim()
            if (t.isEmpty() || t == "♪" || t == "♫" || t == "..." || t == "•••") continue
            val start = l.ms
            val wordEnd = l.words?.lastOrNull()?.takeIf { it > start }
            val end = when {
                l.endMs > start -> l.endMs
                wordEnd != null -> wordEnd
                else -> start + 3200L
            }
            sung.add(start to max(start + 350L, end))
        }
        if (sung.isEmpty()) return mask
        for (idx in sung.indices) {
            val (start, rawEnd) = sung[idx]
            val nextStart = if (idx + 1 < sung.size) sung[idx + 1].first else start + 4000L
            val end = min(rawEnd, max(start + 350L, nextStart - 50L))
            val a = ((start - maskStartMs) / STEP_MS).toInt().coerceIn(0, frameCount - 1)
            val b = ((end - maskStartMs + STEP_MS - 1) / STEP_MS).toInt().coerceIn(0, frameCount - 1)
            if (end >= maskStartMs && start <= maskStartMs + frameCount * STEP_MS && a <= b) {
                for (i in a..b) mask[i] = 1f
            }
        }
        return mask
    }

    /**
     * Estimates the absolute [MusicPanel.lyricsOffset] (ms) needed to align [lines] to the heard vocal [envelope]
     * captured starting at [windowStartMs]. Returns null unless confidence, margin over [currentOffsetMs],
     * and unimodal peak clarity all pass strict guards.
     */
    fun estimateOffset(
        windowStartMs: Long,
        envelope: FloatArray,
        lines: List<Lyrics.Line>,
        currentOffsetMs: Long = 0L,
        maxLagMs: Long = 8000L,
        minCleanMs: Long = 11_000L
    ): Estimate? {
        val n = envelope.size
        if (windowStartMs < 0L || n * STEP_MS < minCleanMs || lines.size < 2) return null
        val smooth = denoiseAndSmooth(envelope) ?: return null

        val maxLag = (maxLagMs / STEP_MS).toInt()
        val maskStartMs = windowStartMs - maxLag * STEP_MS
        val maskLen = n + 2 * maxLag + 4
        val mask = lyricsMask(lines, maskStartMs, maskLen)

        // Check that the lyric mask actually contains alternating sung lines and pauses in this window
        var maskSum = 0.0
        for (i in 0 until n) maskSum += mask[i + maxLag]
        val activeFrac = maskSum / n
        if (activeFrac < 0.12 || activeFrac > 0.88) return null

        val minOverlap = (minCleanMs * 0.72 / STEP_MS).toInt().coerceAtLeast(60)
        fun corrAt(offsetBins: Int): Double {
            // Compare smooth[i] (audio at windowStartMs + i*STEP) with mask at (windowStartMs + i*STEP + offsetBins*STEP)
            val baseMaskIdx = maxLag + offsetBins
            var sumA = 0.0
            var sumB = 0.0
            var count = 0
            for (i in 0 until n) {
                val mi = baseMaskIdx + i
                if (mi in 0 until maskLen) {
                    sumA += smooth[i]
                    sumB += mask[mi]
                    count++
                }
            }
            if (count < minOverlap) return -1.0
            val meanA = sumA / count
            val meanB = sumB / count
            var num = 0.0
            var denA = 0.0
            var denB = 0.0
            for (i in 0 until n) {
                val mi = baseMaskIdx + i
                if (mi in 0 until maskLen) {
                    val da = smooth[i] - meanA
                    val db = mask[mi] - meanB
                    num += da * db
                    denA += da * da
                    denB += db * db
                }
            }
            val denom = sqrt(denA * denB)
            return if (denom > 1e-6) num / denom else 0.0
        }

        val totalLags = maxLag * 2 + 1
        val scores = DoubleArray(totalLags)
        var bestIdx = maxLag
        var bestScore = -2.0
        for (k in 0 until totalLags) {
            val lag = k - maxLag
            val c = corrAt(lag)
            scores[k] = c
            if (c > bestScore) {
                bestScore = c
                bestIdx = k
            }
        }

        val curBins = (currentOffsetMs.toDouble() / STEP_MS).roundToInt().coerceIn(-maxLag, maxLag)
        val curScore = scores[curBins + maxLag]

        // Strict confidence & improvement guards so already-synced lyrics are NEVER disturbed
        if (bestScore < 0.40) return null
        if (bestScore - curScore < 0.14) return null

        // Unimodal peak check: no competing peak outside +/- 1.0s within 0.06 of bestScore
        val excl = (1000L / STEP_MS).toInt()
        var secondBest = -2.0
        for (k in 0 until totalLags) {
            if (abs(k - bestIdx) > excl && scores[k] > secondBest) secondBest = scores[k]
        }
        if (bestScore - secondBest < 0.06) return null

        // 3-point parabolic sub-frame peak refinement for ~50ms accuracy
        var refinedLag = (bestIdx - maxLag).toDouble()
        if (bestIdx in 1 until (totalLags - 1)) {
            val y0 = scores[bestIdx - 1]
            val y1 = scores[bestIdx]
            val y2 = scores[bestIdx + 1]
            val denom = (y0 - 2.0 * y1 + y2)
            if (abs(denom) > 1e-6) {
                val delta = (0.5 * (y0 - y2) / denom).coerceIn(-0.5, 0.5)
                refinedLag += delta
            }
        }

        val rawMs = refinedLag * STEP_MS
        val roundedMs = ((rawMs / 50.0).roundToLong() * 50L).coerceIn(-maxLagMs, maxLagMs)
        if (abs(roundedMs - currentOffsetMs) < 450L) return null

        return Estimate(offsetMs = roundedMs, confidence = bestScore)
    }
}

/**
 * 100% on-device acoustic lyrics auto-sync controller for AMRI OS.
 *
 * Listens briefly (12–28 s) to the car speakers via the head unit's existing safe microphone channel
 * ([MicTap] when Amri wake-word is active, or its own short-lived [AudioRecord] when Amri is off),
 * detects whether synced lyrics are running early or late for ANY audio source (Bluetooth, Naghm,
 * YouTube Music, or USB), locks the exact offset automatically, and releases the mic immediately.
 */
object OnDeviceAudioSync {
    private const val TAG = "AuraAutoSync"
    private const val RATE = 16_000
    private const val FAST_CHECK_MS = 12_000L
    private const val FULL_CHECK_MS = 22_000L
    private const val GIVE_UP_MS = 30_000L
    private const val POLL_MS = 1000L

    private class Session(
        val key: String,
        val lines: List<Lyrics.Line>,
        val currentOffset: () -> Long,
        val heardPosMs: () -> Long?,
        val onLocked: (Long) -> Unit,
        val onListeningChanged: (Boolean) -> Unit
    ) {
        val tracker = LyricsAutoSyncMath.VocalEnvelopeTracker(RATE)
        @Volatile var stopped = false
        var fastChecked = false
        var fullChecked = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "lyrics-autosync").apply { isDaemon = true } }
    private val lock = Any()

    @Volatile private var session: Session? = null
    @Volatile private var capturingMode = 0 // 0=off, 1=MicTap, 2=own AudioRecord
    @Volatile private var ownRec: OwnRecorder? = null
    @Volatile private var appCtx: Context? = null
    @Volatile private var lastClockPos = -1L
    @Volatile private var lastClockAt = 0L

    private val tapCallback: (ShortArray, Int, Int) -> Unit = { buf, n, rate ->
        if (rate == RATE) ingestPcm(buf, n)
    }

    val active: Boolean get() = session != null && capturingMode != 0

    fun begin(
        ctx: Context,
        key: String,
        result: Lyrics.Result,
        currentOffset: () -> Long,
        heardPosMs: () -> Long?,
        onLocked: (Long) -> Unit,
        onListeningChanged: (Boolean) -> Unit
    ) {
        end()
        if (!result.synced || result.instrumental || result.lines.size < 2) return
        if (LyricsAutoSyncMath.isAlreadyAudioAligned(result.source)) return
        if (!Amri.hasMicPermission(ctx)) return

        appCtx = ctx.applicationContext
        val s = Session(key, result.lines, currentOffset, heardPosMs, onLocked, onListeningChanged)
        session = s
        lastClockPos = -1L
        lastClockAt = 0L
        main.removeCallbacks(pollTick)
        main.postDelayed(pollTick, 350L)
    }

    fun end() {
        main.removeCallbacks(pollTick)
        val prev = session
        session = null
        if (prev != null) {
            prev.stopped = true
            stopCapture()
            main.post { prev.onListeningChanged(false) }
        } else {
            stopCapture()
        }
    }

    private val pollTick = object : Runnable {
        override fun run() {
            val s = session ?: return
            if (s.stopped) return
            val ctx = appCtx ?: return

            val pos = s.heardPosMs()
            val canUseMic = pos != null &&
                Amri.state == Amri.State.IDLE &&
                !Amri.enrolling &&
                !Amri.inCall &&
                !Amri.reversing &&
                !LyricsSync.busyMic

            if (!canUseMic) {
                if (capturingMode != 0) {
                    stopCapture()
                    s.onListeningChanged(false)
                }
                main.postDelayed(this, POLL_MS)
                return
            }

            // Refresh monotonic speaker-clock anchor for the audio thread
            lastClockPos = pos!!
            lastClockAt = SystemClock.elapsedRealtime()

            val wantMode = if (MicTap.active) 1 else 2
            if (capturingMode != wantMode || (wantMode == 2 && ownRec?.isAlive != true)) {
                startCapture(ctx, wantMode)
                s.onListeningChanged(capturingMode != 0)
            }

            val collected = synchronized(lock) { s.tracker.collectedMs }
            if (!s.fastChecked && collected >= FAST_CHECK_MS) {
                s.fastChecked = true
                evaluateAsync(s, minCleanMs = 11_000L, finalPass = false)
            } else if (!s.fullChecked && collected >= FULL_CHECK_MS) {
                s.fullChecked = true
                evaluateAsync(s, minCleanMs = 19_000L, finalPass = true)
            } else if (collected >= GIVE_UP_MS) {
                Log.i(TAG, "already in sync or low SNR after ${collected}ms — releasing mic")
                end()
                return
            }

            main.postDelayed(this, POLL_MS)
        }
    }

    private fun evaluateAsync(s: Session, minCleanMs: Long, finalPass: Boolean) {
        val snap = synchronized(lock) { s.tracker.snapshot() }
        val curOff = s.currentOffset()
        worker.execute {
            if (s.stopped || session !== s) return@execute
            val est = LyricsAutoSyncMath.estimateOffset(
                windowStartMs = snap.first,
                envelope = snap.second,
                lines = s.lines,
                currentOffsetMs = curOff,
                minCleanMs = minCleanMs
            )
            main.post {
                if (s.stopped || session !== s) return@post
                if (est != null) {
                    Log.i(TAG, "auto-locked lyrics offset=${est.offsetMs}ms (conf=${"%.2f".format(est.confidence)}) for ${s.key}")
                    val cb = s.onLocked
                    end()
                    cb(est.offsetMs)
                } else if (finalPass) {
                    Log.i(TAG, "no confident drift detected on final pass — releasing mic")
                    end()
                }
            }
        }
    }

    private fun ingestPcm(buf: ShortArray, n: Int) {
        val s = session ?: return
        if (s.stopped || n <= 0) return
        val basePos = lastClockPos
        val baseAt = lastClockAt
        if (basePos < 0L || baseAt <= 0L) return
        val elapsed = (SystemClock.elapsedRealtime() - baseAt).coerceIn(0L, 2500L)
        val chunkDurMs = n * 1000L / RATE
        val startMs = (basePos + elapsed - chunkDurMs).coerceAtLeast(0L)
        synchronized(lock) {
            if (!s.stopped && session === s) {
                s.tracker.feed(buf, n, startMs)
            }
        }
    }

    private fun startCapture(ctx: Context, mode: Int) {
        stopCapture()
        if (mode == 1) {
            MicTap.autoSyncListener = tapCallback
            capturingMode = 1
        } else {
            val rec = OwnRecorder(ctx)
            ownRec = rec
            capturingMode = 2
            rec.start()
        }
    }

    private fun stopCapture() {
        if (MicTap.autoSyncListener === tapCallback) MicTap.autoSyncListener = null
        ownRec?.let {
            it.quit()
            try { it.join(250) } catch (_: InterruptedException) { }
        }
        ownRec = null
        capturingMode = 0
    }

    private class OwnRecorder(private val ctx: Context) : Thread("autosync-mic") {
        @Volatile private var running = true
        @Volatile private var rec: AudioRecord? = null

        fun quit() {
            running = false
            try { rec?.stop() } catch (_: Throwable) { }
        }

        private fun free() = Amri.state == Amri.State.IDLE &&
            !Amri.enrolling && !Amri.inCall && !Amri.reversing &&
            !MicTap.active && !LyricsSync.busyMic

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            if (!free()) return
            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf, RATE)
                )
            } catch (t: Throwable) {
                Log.w(TAG, "mic init: $t"); return
            }
            try {
                if (r.state != AudioRecord.STATE_INITIALIZED) return
                AmriService.device(ctx, Amri.micId)?.let { r.preferredDevice = it }
                rec = r
                if (!running || !free()) return
                r.startRecording()
                if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) return
                val buf = ShortArray(RATE / 10)
                while (running && free()) {
                    val n = r.read(buf, 0, buf.size)
                    if (n < 0) break
                    if (n > 0 && running) ingestPcm(buf, n)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "mic read: $t")
            } finally {
                rec = null
                try { r.stop() } catch (_: Throwable) { }
                r.release()
            }
        }
    }
}
