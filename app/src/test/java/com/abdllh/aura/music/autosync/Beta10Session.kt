package com.abdllh.aura.music.autosync

/**
 * beta.10's listening session (OnDeviceAudioSync at 531bffc) replayed over a case: a poll each second from 0.35 s
 * (the clock read there, the microphone's chunks stamped from it), the fast check at 12 s collected, the full one at
 * 22 s, the first estimate that passes is applied. beta.10 did not listen to a song whose offset was not 0 ([gated]).
 */
object Beta10Session {
    private const val RATE = 16_000

    fun run(c: HarnessCase, chunk: Int = 1600, gated: Boolean = true): HarnessResult {
        if (gated && c.curOffsetMs != 0L) return HarnessResult(c, false, null, 0.0, "skipped: the song has an offset")
        val tr = Beta10AutoSyncMath.VocalEnvelopeTracker(RATE)
        var fastDone = false
        var fullDone = false
        var pollI = 0
        var clockPos = -1L
        var clockAt = 0L
        var j = 0
        val buf = ShortArray(chunk)
        while (j + chunk <= c.pcm.size) {
            while (pollI < c.polls.size && c.polls[pollI].first <= j + chunk) {
                val (ps, ph) = c.polls[pollI]
                clockPos = ph
                clockAt = ps * 1000 / RATE
                pollI++
                val collected = tr.collectedMs
                val at = ps.toDouble() / RATE
                if (!fastDone && collected >= 12_000L) {
                    fastDone = true
                    val (ws, env) = tr.snapshot()
                    val est = Beta10AutoSyncMath.estimateOffset(ws, env, c.lines, c.curOffsetMs, minCleanMs = 11_000L)
                    if (est != null) return HarnessResult(c, true, est.offsetMs, at, "fast")
                } else if (!fullDone && collected >= 22_000L) {
                    fullDone = true
                    val (ws, env) = tr.snapshot()
                    val est = Beta10AutoSyncMath.estimateOffset(ws, env, c.lines, c.curOffsetMs, minCleanMs = 19_000L)
                    if (est != null) return HarnessResult(c, true, est.offsetMs, at, "full")
                    return HarnessResult(c, false, null, at, "full: none")
                } else if (collected >= 30_000L) {
                    return HarnessResult(c, false, null, at, "gave up")
                }
            }
            if (clockPos >= 0L) {
                val arrive = (j + chunk).toLong() * 1000 / RATE
                val elapsed = (arrive - clockAt).coerceIn(0L, 2500L)
                val dur = chunk * 1000L / RATE
                val start = (clockPos + elapsed - dur).coerceAtLeast(0L)
                System.arraycopy(c.pcm, j, buf, 0, chunk)
                tr.feed(buf, chunk, start)
            }
            j += chunk
        }
        return HarnessResult(c, false, null, c.pcm.size.toDouble() / RATE, "listened out")
    }
}
