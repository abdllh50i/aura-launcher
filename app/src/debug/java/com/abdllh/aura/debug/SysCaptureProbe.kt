package com.abdllh.aura.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.util.Log
import com.abdllh.aura.music.SystemAudio
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max

/**
 * Debug builds: the system's own sound (beta 11, [SystemAudio]) heard for a while with nothing else around it, to see
 * whether a player's sound comes through (AuraSysAudio in the log, files/diag/syscapture-probe.json).
 *   am broadcast -n com.abdllh.aura/.debug.SysCaptureProbe [--ei sec 10] [--ez click true [--ez mute true | --ef vol 0.0001]]
 * Per second: the level (dBFS, RMS and peak) of the copy; at the end what [SystemAudio.status] says. With click: AMRI
 * plays a click each second through its own AudioTrack, and each click's time in the copy (by the sink's timestamps)
 * is set against the time the track says it was presented: how far the copy lags (or leads) the output.
 */
class SysCaptureProbe : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext
        val sec = i.getIntExtra("sec", 10).coerceIn(1, 120)
        val click = i.getBooleanExtra("click", false)
        val mute = i.getBooleanExtra("mute", false)
        val vol = i.getFloatExtra("vol", 1f)
        val per = JSONArray()
        var sum = 0.0
        var peak = 0
        var n = 0
        var second = 0
        var count = 0L
        var lastHit = -1_000_000L
        val hits = ArrayList<Long>()   // capture time (ns) of each click heard
        var cap: SystemAudio.Capture? = null
        cap = SystemAudio.Capture(app) { buf, k ->
            val cp = cap!!
            for (j in 0 until k) {
                val v = buf[j].toInt()
                sum += v.toDouble() * v
                peak = max(peak, abs(v))
                val s = count + j
                if (click && abs(v) > 6000 && s - lastHit > 8000 && cp.tsFrame >= 0) {
                    lastHit = s
                    hits.add(cp.tsNanos + (s - cp.tsFrame) * 62_500L)
                }
            }
            count += k
            n += k
            if (n >= 16_000) {
                val rms = if (sum <= 0) -96.0 else 10 * log10(sum / n) - 20 * log10(32768.0)
                val pk = if (peak <= 0) -96.0 else 20 * log10(peak / 32768.0)
                second++
                Log.i("AuraSysAudio", "probe $second s: rms %.1f dBFS, peak %.1f dBFS".format(java.util.Locale.ROOT, rms, pk))
                per.put(JSONArray().put(Math.round(rms * 10) / 10.0).put(Math.round(pk * 10) / 10.0))
                sum = 0.0; peak = 0; n = 0
            }
        }
        // (the app is home: its process outlives the broadcast; no goAsync, whose 10 s would not do)
        Thread {
            cap.start()
            val presented = ArrayList<Long>()
            if (click) {
                Thread.sleep(1500)
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(16000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(32000).setTransferMode(AudioTrack.MODE_STREAM).build()
                val second1 = ShortArray(16000)
                for (j in 0 until 80) second1[j] = (if (j % 2 == 0) 16000 else -16000).toShort()
                // (mute: the track at volume 0 — is the copy taken before the volume, as the javadoc says?)
                if (mute) t.setVolume(0f) else if (vol < 1f) t.setVolume(vol)
                t.play()
                val ts = AudioTimestamp()
                val stamps = ArrayList<Pair<Long, Long>>()
                for (k in 0 until sec - 2) {
                    t.write(second1, 0, second1.size)
                    if (t.getTimestamp(ts)) stamps.add(ts.framePosition to ts.nanoTime)
                }
                Thread.sleep(1500)
                if (t.getTimestamp(ts)) stamps.add(ts.framePosition to ts.nanoTime)
                t.stop(); t.release()
                // each click (frame k * 16000) at the time the last stamp says it was presented
                stamps.lastOrNull()?.let { (f, tn) -> for (k in 0 until sec - 2) presented.add(tn + (k * 16000L - f) * 62_500L) }
            } else {
                try { Thread.sleep(sec * 1000L) } catch (_: InterruptedException) { }
            }
            cap.quit()
            try { cap.join(1000) } catch (_: InterruptedException) { }
            val lags = JSONArray()
            for (h in hits) {
                val p = presented.minByOrNull { abs(it - h) } ?: continue
                if (abs(p - h) < 1_000_000_000L) lags.put((h - p) / 1_000_000L)
            }
            val o = JSONObject().put("seconds", per).put("error", cap.error ?: JSONObject.NULL).put("started", cap.started)
                .put("outLatencyMs", cap.outLatencyMs).put("timestamps", cap.tsFrame >= 0)
                .put("clickLagMs", lags).put("status", SystemAudio.status(app))
            Log.i("AuraSysAudio", "probe done: $o")
            try { File(File(app.filesDir, "diag").apply { mkdirs() }, "syscapture-probe.json").writeText(o.toString(1)) } catch (_: Throwable) { }
        }.start()
    }
}
