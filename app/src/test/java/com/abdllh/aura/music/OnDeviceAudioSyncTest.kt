package com.abdllh.aura.music

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class OnDeviceAudioSyncTest {

    private fun sampleLyrics(): List<Lyrics.Line> = listOf(
        Lyrics.Line(ms = 3_000L, text = "أول سطر في الأغنية", endMs = 5_800L),
        Lyrics.Line(ms = 8_000L, text = "ثاني سطر بعد وقفة موسيقية", endMs = 10_600L),
        Lyrics.Line(ms = 13_500L, text = "ثالث سطر بصوت واضح", endMs = 16_000L),
        Lyrics.Line(ms = 19_000L, text = "رابع سطر يكمل اللحن", endMs = 21_800L),
        Lyrics.Line(ms = 24_500L, text = "خامس سطر في المقطع", endMs = 27_200L)
    )

    /**
     * Synthesizes 16 kHz mono car-cabin PCM containing steady low-frequency engine rumble (110 Hz)
     * plus 950 Hz vocal formant singing during each lyric line shifted by [actualDriftMs]:
     *   - positive [actualDriftMs]: singing happens EARLIER than LRC timestamps (lyrics are LATE -> need +offset).
     *   - negative [actualDriftMs]: singing happens LATER than LRC timestamps (lyrics are EARLY -> need -offset).
     */
    private fun synthesizeCabinAudio(
        lines: List<Lyrics.Line>,
        startMs: Long,
        durationMs: Long,
        actualDriftMs: Long
    ): Pair<Long, FloatArray> {
        val rate = 16_000
        val tracker = LyricsAutoSyncMath.VocalEnvelopeTracker(rate)
        val chunkSamples = rate / 10 // 100ms chunks
        val buf = ShortArray(chunkSamples)
        var tMs = startMs
        var sampleIdx = 0L
        while (tMs < startMs + durationMs) {
            val lyricTimeMs = tMs + actualDriftMs
            val singing = lines.any { lyricTimeMs in it.ms..it.endMs }
            for (i in 0 until chunkSamples) {
                val sec = (sampleIdx + i).toDouble() / rate
                // Steady 110 Hz engine/AC rumble (~-26 dBFS)
                var v = 0.05 * sin(2.0 * PI * 110.0 * sec)
                // Singing formants (780 Hz + 1450 Hz) when vocalist sings
                if (singing) {
                    v += 0.24 * sin(2.0 * PI * 780.0 * sec) + 0.14 * sin(2.0 * PI * 1450.0 * sec)
                }
                buf[i] = (v.coerceIn(-0.98, 0.98) * 32767.0).toInt().toShort()
            }
            tracker.feed(buf, chunkSamples, tMs)
            sampleIdx += chunkSamples
            tMs += 100L
        }
        return tracker.snapshot()
    }

    @Test
    fun detectsLateLyricsEvenWithEngineRumble() {
        val lines = sampleLyrics()
        val (winStart, env) = synthesizeCabinAudio(lines, startMs = 0L, durationMs = 24_000L, actualDriftMs = +2_400L)
        val est = LyricsAutoSyncMath.estimateOffset(winStart, env, lines, currentOffsetMs = 0L, minCleanMs = 11_000L)
        assertNotNull("Expected late-lyrics drift to be detected", est)
        assertTrue("Expected offset near +2400ms, got ${est!!.offsetMs}ms", abs(est.offsetMs - 2_400L) <= 200L)
    }

    @Test
    fun detectsEarlyLyricsCleanly() {
        val lines = sampleLyrics()
        val (winStart, env) = synthesizeCabinAudio(lines, startMs = 0L, durationMs = 24_000L, actualDriftMs = -1_800L)
        val est = LyricsAutoSyncMath.estimateOffset(winStart, env, lines, currentOffsetMs = 0L, minCleanMs = 11_000L)
        assertNotNull("Expected early-lyrics drift to be detected", est)
        assertTrue("Expected offset near -1800ms, got ${est!!.offsetMs}ms", abs(est.offsetMs - (-1_800L)) <= 200L)
    }

    @Test
    fun alreadySyncedLyricsAreNotDisturbed() {
        val lines = sampleLyrics()
        val (winStart, env) = synthesizeCabinAudio(lines, startMs = 0L, durationMs = 24_000L, actualDriftMs = 0L)
        val est = LyricsAutoSyncMath.estimateOffset(winStart, env, lines, currentOffsetMs = 0L, minCleanMs = 11_000L)
        assertNull("Already-synced lyrics must not be shifted", est)
    }

    @Test
    fun pureCabinEngineNoiseProducesZeroFalsePositives() {
        val lines = sampleLyrics()
        val rate = 16_000
        val tracker = LyricsAutoSyncMath.VocalEnvelopeTracker(rate)
        val chunkSamples = rate / 10
        val buf = ShortArray(chunkSamples)
        for (bin in 0 until 220) {
            for (i in 0 until chunkSamples) {
                val sec = (bin * chunkSamples + i).toDouble() / rate
                val v = 0.08 * sin(2.0 * PI * 115.0 * sec) + 0.03 * sin(2.0 * PI * 210.0 * sec)
                buf[i] = (v * 32767.0).toInt().toShort()
            }
            tracker.feed(buf, chunkSamples, bin * 100L)
        }
        val (winStart, env) = tracker.snapshot()
        val est = LyricsAutoSyncMath.estimateOffset(winStart, env, lines, currentOffsetMs = 0L, minCleanMs = 11_000L)
        assertNull("Pure road/engine noise must return null", est)
    }

    @Test
    fun skipsNaghmCloudAlignedSource() {
        assertTrue(LyricsAutoSyncMath.isAlreadyAudioAligned("naghm-cloud"))
        assertTrue(LyricsAutoSyncMath.isAlreadyAudioAligned("aligned"))
        assertTrue(!LyricsAutoSyncMath.isAlreadyAudioAligned("lrclib"))
    }
}
