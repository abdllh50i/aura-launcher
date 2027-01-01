package com.abdllh.aura.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.ParcelFileDescriptor
import android.util.Log
import com.abdllh.aura.util.Prefs
import java.util.concurrent.LinkedBlockingQueue

/**
 * The microphone's sound for the speech recogniser, so the request is written down from its first word, in one breath with the name, and AMRI keeps the microphone. Android's recognisers know this since 13
 * (RecognizerIntent.EXTRA_AUDIO_SOURCE); the Google app on this Android 10 is the same app, and whether it reads what it is given shows at the first request ([beingRead]). What it did is kept for that
 * version of it ([known]): one that does not read listens to the microphone itself, and gets it ([Amri]).
 */
internal class SpeechPipe {
    private val ends = ParcelFileDescriptor.createPipe()
    /** A second hold on the reading end, which tells how much lies in the pipe. */
    private val look = ParcelFileDescriptor.AutoCloseInputStream(ends[0].dup())
    private val queue = LinkedBlockingQueue<ByteArray>()
    /** All it was given, for [again]. */
    private val all = ArrayList<ByteArray>()
    private var ended = false
    /** He has finished: nothing more is coming. */
    val over: Boolean get() = ended
    /** So many bytes of it are the name; 0: there is none in it. */
    @Volatile var named = 0
    @Volatile private var given = 0L
    @Volatile private var written = 0L
    @Volatile private var closed = false

    private val writer = Thread({
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(ends[1]).use { out ->
                while (true) {
                    val b = queue.take()
                    if (b.isEmpty()) break
                    out.write(b)
                    written += b.size
                }
            }
        } catch (_: Throwable) { // (the recogniser closed its end)
        }
    }, "amri-pipe").apply { start() }

    /** What the recogniser's request needs to read from here. */
    fun into(i: Intent): Intent = i.putExtra("android.speech.extra.AUDIO_SOURCE", ends[0])
        .putExtra("android.speech.extra.AUDIO_SOURCE_CHANNEL_COUNT", 1)
        .putExtra("android.speech.extra.AUDIO_SOURCE_ENCODING", AudioFormat.ENCODING_PCM_16BIT)
        .putExtra("android.speech.extra.AUDIO_SOURCE_SAMPLING_RATE", Hearing.RATE)

    /** Any thread; [n] samples of [pcm], copied. */
    fun give(pcm: ShortArray, n: Int) {
        if (closed || n <= 0) return
        val b = ByteArray(n * 2)
        for (i in 0 until n) { b[2 * i] = pcm[i].toByte(); b[2 * i + 1] = (pcm[i].toInt() shr 8).toByte() }
        put(b)
    }

    private fun put(b: ByteArray) = synchronized(all) {
        all.add(b)
        given += b.size
        queue.add(b)
    }

    /** The same sound in a new one, for a recogniser that was not ready for this one, or has not answered; [unnamed]: from after the name. */
    fun again(unnamed: Boolean = false): SpeechPipe = SpeechPipe().also { n ->
        var skip = if (unnamed) named else 0
        if (!unnamed) n.named = named
        synchronized(all) {
            for (b in all) if (skip >= b.size) skip -= b.size else { n.put(if (skip == 0) b else b.copyOfRange(skip, b.size)); skip = 0 }
        }
        if (ended) n.end()
    }

    /** Has anything been taken out of the pipe? */
    fun beingRead(): Boolean = try { written > 0 && look.available() < written } catch (_: Throwable) { false }

    /** He has finished: the recogniser need not wait to find that out. */
    fun end() {
        if (closed) return
        ended = true
        closed = true
        queue.add(ByteArray(0))
    }

    fun close() {
        closed = true
        queue.add(ByteArray(0))
        for (f in listOf<java.io.Closeable>(look, ends[0])) try { f.close() } catch (_: Throwable) { }
        writer.interrupt()
    }

    companion object {
        private const val TAG = "AuraAmri"
        private const val KEY = "amriPipe"

        private fun version(c: Context): String = try {
            @Suppress("DEPRECATION") c.packageManager.getPackageInfo(VoiceSetup.GOOGLE_APP, 0).versionCode.toString()
        } catch (_: Throwable) { "0" }

        /** Does this version of the recogniser read it? Null: not tried yet. */
        fun known(c: Context): Boolean? {
            val v = Prefs.raw.getString(KEY, null) ?: return null
            return if (v.substringBefore(':') == version(c)) v.endsWith(":yes") else null
        }

        fun learnt(c: Context, reads: Boolean) {
            Log.i(TAG, "the recogniser ${if (reads) "reads" else "does not read"} the sound it is given")
            Prefs.raw.edit().putString(KEY, version(c) + if (reads) ":yes" else ":no").apply()
        }
    }
}
