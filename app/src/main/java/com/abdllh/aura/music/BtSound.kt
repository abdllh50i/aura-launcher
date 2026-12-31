package com.abdllh.aura.music

/**
 * When the phone's sound is let out of the car's speakers with nobody asking for it. The Bluetooth module's service is shut whenever the unit comes on, and the firmware shuts it again for the
 * radio and for every app of the unit that begins to sound; but for the screen that shows the phone's music nothing ever opened it. A song or a clip started on the phone after that was silent
 * until the owner had been in AMRI Music ("جربت اشغل مقطع بالبلوتوث وماطلع صوت", 2026-12-31; seen on the car the same evening).
 *
 *  - Bluetooth is the source he chose: opened ahead, once nothing here has sounded for [QUIET_MS]. A clip on the phone has no player and no word of it ever comes: it has to find the sound open.
 *    Not while the app that sounded last is still on the screen: a video that loads is as still as one that is over, and would stop for good.
 *  - Another source is: opened when the phone begins to play while nothing here does. Not ahead: while it is open the wheel's keys are the phone's.
 *
 * To open it is to take the audio focus from whoever has it. So never over what plays, and not in the moments after AMRI itself gave the speakers away ([gave]) or somebody else shut it: a song
 * that is still loading would lose them again, or the radio, for which the firmware mutes before its source says radio. And never for ever: what shuts it each time it is opened wins ([TRIES]).
 *
 * No Android in this file. [BtMusic] says what is so and does what comes of it.
 */
internal class BtSound {
    /**
     * What is so now. [open]: the module lets the sound out already. [chosen]: Bluetooth is the source he chose. [playing]: the phone plays. [other]: something here does. [held]: the speakers are
     * somebody's here who is still for the moment: AMRI's own player with a paused song (the wheel's keys are its), the app on the screen that sounded last. [source]: the unit's own, 0 for
     * Android. [call]: a phone call (the module opens by itself after it).
     */
    class Now(val connected: Boolean, val open: Boolean, val chosen: Boolean, val playing: Boolean, val other: Boolean, val held: Boolean, val source: Int, val call: Boolean)

    private var loudAt = NEVER
    private var gaveAt = NEVER
    private var beganAt = NEVER
    private var shutAt = NEVER
    private var wasOpen = false
    private var wasTaken = false
    private val tries = ArrayDeque<Long>()

    /** Why it was opened last ("chosen", "played"), and how often: for the Screen check. */
    var why = ""
        private set
    var times = 0
        private set

    /** The phone began to play. */
    fun began(at: Long) { beganAt = at }

    /** AMRI gave the speakers to something else: its own player, YouTube's app. */
    fun gave(at: Long) { gaveAt = at }

    /** The owner asked for the phone's music, or a phone came: what shut it before counts no more. */
    fun fresh() { tries.clear() }

    /** [OPEN]: open it now. [NOTHING]: not until something of [n] changes. Else look again after so many ms. [at]: any clock that only goes forward, in ms. */
    fun look(n: Now, at: Long): Long {
        val taken = n.other || n.source != 0
        val shut = wasOpen && !n.open
        wasOpen = n.open
        if (shut) shutAt = at
        // (from the first look after its end on: nobody looks while something plays. And the very first look counts as sound too: who plays is not known yet when AMRI has only just started)
        if (taken || wasTaken || shut || loudAt == NEVER) loudAt = at
        wasTaken = taken
        if (!n.connected || n.open || taken || n.call) return NOTHING
        val lost = maxOf(gaveAt, shutAt)
        val played = if (n.playing && beganAt > lost) left(lost, GAVE_MS, at) else NOTHING
        val ahead = if (n.chosen && !n.held) maxOf(left(loudAt, QUIET_MS, at), left(gaveAt, GAVE_QUIET_MS, at)) else NOTHING
        val wait = when {
            played == NOTHING -> ahead
            ahead == NOTHING -> played
            else -> minOf(played, ahead)
        }
        if (wait != OPEN) return wait
        while (tries.isNotEmpty() && at - tries.first() > TRIES_MS) tries.removeFirst()
        if (tries.size >= TRIES) return NOTHING
        tries.addLast(at)
        why = if (played == OPEN) "played" else "chosen"
        times++
        return OPEN
    }

    private fun left(since: Long, ms: Long, at: Long): Long = if (since == NEVER) 0L else (ms - (at - since)).coerceAtLeast(0L)

    companion object {
        const val OPEN = 0L
        const val NOTHING = -1L
        private const val NEVER = Long.MIN_VALUE
        /** Nothing here has sounded for so long. Short: the firmware's own word for "an app sounds" holds for some seconds after the last tone, over the gap between two songs. */
        const val QUIET_MS = 3_000L
        /** What AMRI gave the speakers to has begun by then, or never will. */
        const val GAVE_QUIET_MS = 15_000L
        /** The phone goes on for a moment after it was told to pause: that is not him starting it. */
        const val GAVE_MS = 2_500L
        /** So many times in [TRIES_MS]; then whoever shuts it is left alone, until he asks or a phone comes. */
        const val TRIES = 4
        const val TRIES_MS = 60_000L
    }
}
