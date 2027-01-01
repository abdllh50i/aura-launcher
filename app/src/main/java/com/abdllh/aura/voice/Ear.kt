package com.abdllh.aura.voice

import android.content.Context
import android.util.Log

/**
 * The ear: a small neural network that hears the assistant's two names, and the short requests after them, in the microphone's sound, on the unit itself (tools/ear: the engine in C, and how the network came about). It gives a
 * row of [outs] numbers every 80 ms; what they mean is [EarRules]'s. For one thread at a time.
 */
internal class Ear private constructor(private var h: Long, @JvmField val outs: Int) {
    /** The rows of the last [feed], one after another. */
    @JvmField val rows = FloatArray(outs * MAX_ROWS)

    /** Hears [n] samples (16 kHz, one channel); gives how many [rows] came of them. */
    fun feed(pcm: ShortArray, n: Int): Int = if (h == 0L) 0 else feed(h, pcm, n, rows)

    /** What it has heard so far is forgotten: what comes next is another recording. */
    fun reset() { if (h != 0L) reset(h) }

    fun close() {
        if (h != 0L) free(h)
        h = 0L
    }

    companion object {
        private const val TAG = "AuraAmri"
        private const val FILE = "voice/amri.ear"
        /** Rows at most of one block of the microphone's. */
        private const val MAX_ROWS = 8

        private val loaded: Boolean by lazy {
            try { System.loadLibrary("aura-ear"); true } catch (t: Throwable) { Log.w(TAG, "ear: $t"); false }
        }

        /** Null: this unit cannot run it (another processor), or its file is not in the app. */
        fun open(c: Context): Ear? {
            if (!loaded) return null
            return try {
                val h = make(c.assets.open(FILE).use { it.readBytes() })
                if (h == 0L) null else Ear(h, outs(h))
            } catch (t: Throwable) {
                Log.w(TAG, "ear: $t")
                null
            }
        }

        @JvmStatic private external fun make(file: ByteArray): Long
        @JvmStatic private external fun free(h: Long)
        @JvmStatic private external fun outs(h: Long): Int
        @JvmStatic private external fun reset(h: Long)
        @JvmStatic private external fun feed(h: Long, pcm: ShortArray, n: Int, out: FloatArray): Int
    }
}
