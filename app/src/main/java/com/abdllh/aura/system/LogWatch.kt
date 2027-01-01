package com.abdllh.aura.system

import kotlin.math.min

/**
 * Does the CAN app's log still reach AMRI? A reader of it can stay open and never hand out another line, and nothing tells that from an app with nothing to say. So the app is asked: it answers its debug
 * switch with a line in that log. Once as the log opens, and again whenever it goes on talking over its binder while the log says nothing. Times are one clock's, in ms; any thread. No Android in this
 * file: it runs in the unit tests.
 */
internal class LogWatch {
    private var heardAt = 0L
    private var frames = 0
    private var patience = PATIENCE_MS

    /** Nothing has come since [asked]: if that is [ANSWER_MS] ago, nothing will. */
    @get:Synchronized var due = false
        private set

    /** The app was sent its switch. */
    @Synchronized fun asked(now: Long) {
        due = true
        frames = 0
        heardAt = now
    }

    /** The log had something; [box]: a message of the box. */
    @Synchronized fun line(now: Long, box: Boolean) {
        due = false
        frames = 0
        heardAt = now
        if (box) patience = PATIENCE_MS
    }

    /** The app said something over its binder. True: about time to ask it. (The longer between two questions, the more often its log was only quiet.) */
    @Synchronized fun frame(now: Long): Boolean {
        if (due || ++frames < FRAMES || now - heardAt < patience) return false
        patience = min(patience * 2, MOST_MS)
        return true
    }

    companion object {
        /** The app's answer takes some milliseconds; an app that is only just starting needs longer. */
        const val ANSWER_MS = 3_000L
        /** So many frames, and so long without a line. (The box's messages are in the log before the frames that are made of them.) */
        const val FRAMES = 5
        const val PATIENCE_MS = 8_000L
        const val MOST_MS = 120_000L
    }
}
