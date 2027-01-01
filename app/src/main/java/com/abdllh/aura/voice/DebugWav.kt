package com.abdllh.aura.voice

import android.content.Context
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Debug builds: recordings in the microphone's place, and the microphone into a recording, to try the assistant where nobody can speak to it. WAV files, 16 kHz, 16-bit, one channel. */
internal object DebugWav {
    private const val TAG = "AuraAmri"
    private const val RATE = Hearing.RATE

    /** The samples of a WAV file's "data" chunk, or null. */
    private fun read(path: String): ShortArray? {
        val b = try { File(path).readBytes() } catch (t: Throwable) { Log.i(TAG, "wav $path: $t"); return null }
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        var p = 12
        while (p + 8 <= b.size) {
            val id = String(b, p, 4, Charsets.US_ASCII)
            val len = bb.getInt(p + 4)
            if (id == "data") {
                val n = minOf(len, b.size - p - 8) / 2
                return ShortArray(n) { bb.getShort(p + 8 + it * 2) }
            }
            p += 8 + len + (len and 1)
        }
        return null
    }

    /** [file] (a path, or a name in the app's files) heard as if the microphone gave it, then silence; "off": the microphone again. */
    fun hear(c: Context, file: String) {
        val pcm = if (file == "off") null else read(if ('/' in file) file else File(c.filesDir, file).path) ?: return
        Hearing.stop()
        Hearing.fake = pcm
        Log.i(TAG, "hear: ${pcm?.let { "${it.size / RATE} s of $file" } ?: "the microphone"}")
        AmriService.resumeMic()
    }

    /** 1.5 s from the microphone: its level (all zeros: no sound reaches the app, e.g. an emulator without host audio). */
    fun micLevel(c: Context) = record(c, null, 1500)

    /** [ms] of the microphone as the assistant hears it (which is off it meanwhile): its level in the log and, with a [name], files/[name].wav. */
    fun record(c: Context, name: String?, ms: Int) {
        AmriService.held = true
        Hearing.stop()
        val pcm = ShortArray(RATE / 1000 * ms)
        var got = 0
        lateinit var loop: MicLoop
        fun over() {
            loop.quit()
            android.os.Handler(android.os.Looper.getMainLooper()).post { AmriService.held = false; AmriService.resumeMic() }
            var peak = 0
            var sum = 0.0
            for (i in 0 until got) { val v = pcm[i].toInt(); peak = maxOf(peak, kotlin.math.abs(v)); sum += v.toDouble() * v }
            val rms = if (got > 0) kotlin.math.sqrt(sum / got) else 0.0
            Log.i(TAG, "mic: $got samples, peak $peak, rms %.1f (%.1f dBFS)".format(Locale.ROOT, rms, 20 * kotlin.math.log10(rms / 32768 + 1e-9)))
            if (name == null) return
            val out = ByteBuffer.allocate(44 + got * 2).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray()).putInt(36 + got * 2).put("WAVE".toByteArray())
            out.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            out.put("data".toByteArray()).putInt(got * 2)
            for (i in 0 until got) out.putShort(pcm[i])
            try { File(c.filesDir, "$name.wav").also { it.writeBytes(out.array()); Log.i(TAG, "rec: $it") } } catch (t: Throwable) { Log.i(TAG, "rec: $t") }
        }
        loop = MicLoop(AmriService.device(c, Amri.micId), { b, n ->
            if (got < pcm.size) {
                val k = minOf(n, pcm.size - got)
                System.arraycopy(b, 0, pcm, got, k)
                got += k
                if (got == pcm.size) over()
            }
        }) { Log.i(TAG, "mic: $it"); over() }
        loop.start()
    }
}
