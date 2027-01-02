package com.abdllh.aura.voice

/**
 * What the ear's numbers mean ([Ear]): a row every 80 ms, first one number for each of the two names it can be called by ([CallName]; only the chosen one counts, [said]), then which of the short requests was just
 * said and has ended ([LOCAL], after the number for none of them), and last whether somebody speaks now. It waits for the name; once that was said, for what follows it: nothing, and he waits for an answer, or the
 * request in the same breath.
 * No Android in it (EarRulesTest).
 */
internal class EarRules(
    /** Does the car stand so already that this one of [LOCAL] would change nothing? Who asks for it most likely said its opposite, which sounds much the same. */
    private val already: (Command) -> Boolean = { false },
    /** How sure of the name it must be (before the sigmoid). */
    private val limit: () -> Float
) {
    sealed class Event {
        /** The name. */
        object Name : Event()
        /** ...and he speaks on. */
        object GoesOn : Event()
        /** ...and nothing more. */
        object Silence : Event()
        /** One of [LOCAL], said to its end. */
        data class Ask(val which: Int) : Event()
        /** He has finished, and it was none of those. */
        object Ended : Event()
        /** He was waited for, and nobody spoke. */
        object Nothing : Event()
    }

    private enum class Mode { NAME, AFTER, REQUEST, OFF }

    private var mode = Mode.NAME
    private var t = 0L
    private var at = 0L             // the step the name was heard at, or the listening began
    private var last = -APART
    private var spoke = false
    private var quiet = 0
    private var deaf = 0
    private var from = 0L           // his first word after the name, or after the chime
    private var till = 0L           // his last one so far

    /** How long he has spoken, in ms: from his first word after the name, or after the chime, to his last. */
    val talked: Int get() = ((till - from) * STEP_MS).toInt().coerceAtLeast(0)

    /** Somebody is speaking now, or was less than a quarter of a second ago. */
    val speech: Boolean get() = mode == Mode.REQUEST && spoke && quiet < 3

    /** What it took him to ask for in this turn, and would have changed nothing: nobody acted on it ([already]). */
    @JvmField var doubted: Command? = null

    /** The name's number in the row it was last heard in, for the log. */
    @JvmField var score = 0f

    /** ...and the highest it came to in the half second after that. */
    private var peak = 0f
    /** Was that the name, beyond doubt? */
    val sure: Boolean get() = peak >= SURELY

    /** Which of the names it waits for ([CallName.out]). The other one is a word like any other. */
    @JvmField var said = 0

    /** Waits for the name again. */
    fun name() { mode = Mode.NAME }

    /** Waits for a request, after [deafMs] in which the chime sounds. */
    fun request(deafMs: Int) {
        mode = Mode.REQUEST
        at = t
        doubted = null
        spoke = false
        quiet = 0
        deaf = deafMs / STEP_MS + if (deafMs > 0) 1 else 0
        from = t
        till = t
    }

    fun off() { mode = Mode.OFF }

    /** The next row, at [o] in [r]. */
    fun row(r: FloatArray, o: Int = 0): Event? {
        t++
        if (t - last <= TOP) peak = maxOf(peak, r[o + said])
        when (mode) {
            Mode.OFF -> return null
            Mode.NAME -> {
                if (r[o + said] < limit() || t - last < APART) return null
                score = r[o + said]
                peak = score
                last = t
                at = t
                mode = Mode.AFTER
                doubted = null
                return Event.Name
            }
            Mode.AFTER -> {
                // (the name's own end is still in the first of them; a word as short as "stop" straight after it is over by then, so a loud yes counts there)
                val n = (t - at).toInt()
                if (n >= OWN) asked(r, o)?.let { return it }
                if (voice(r, o) > ON[minOf(n, ON.size) - 1]) { mode = Mode.REQUEST; spoke = true; quiet = 0; from = at; till = t; return Event.GoesOn }
                if (n >= WAIT) { request(0); return Event.Silence }
                return null
            }
            Mode.REQUEST -> {
                if (deaf > 0) { deaf--; return null }
                asked(r, o)?.let { return it }
                if (speaks(r, o)) {
                    if (!spoke) from = t - 1
                    till = t
                    spoke = true
                    quiet = 0
                } else quiet++
                if (spoke && quiet >= OVER || spoke && t - at > LONGEST) { mode = Mode.OFF; return Event.Ended }
                if (!spoke && quiet >= PATIENCE) { mode = Mode.OFF; return Event.Nothing }
                return null
            }
        }
    }

    private fun voice(r: FloatArray, o: Int) = r[o + NONE + LOCAL.size + 1]

    private fun speaks(r: FloatArray, o: Int) = voice(r, o) > 0f

    private fun asked(r: FloatArray, o: Int): Event? {
        // the likeliest of them and how likely it is, among all of them and none
        var sum = 0.0
        var best = 0
        var top = Float.NEGATIVE_INFINITY
        for (i in 0..LOCAL.size) {
            val v = r[o + NONE + i]
            if (v > top) { top = v; best = i }
        }
        if (best == 0) return null
        for (i in 0..LOCAL.size) sum += Math.exp((r[o + NONE + i] - top).toDouble())
        if (1.0 / sum < SURE) return null
        // ("turn it on" for "turn it off" while it is off: the recogniser, who gets the same sound, decides)
        LOCAL[best - 1].let { if (already(it)) { doubted = it; return null } }
        mode = Mode.OFF
        return Event.Ask(best - 1)
    }

    companion object {
        const val STEP_MS = 80
        /** 1.5 s between two names. */
        private const val APART = 19L
        private const val OWN = 3
        private const val WAIT = 5
        /** How sure it must be in each step after the name that he speaks on. Measured: 99.4 of 100 such noticed (98.1 with a plain yes from the third on), one in 200 imagined, which costs a second. */
        private val ON = floatArrayOf(2f, 0f, -1f, -1f, -1f)
        /** From here on a name is a name. Below it the recogniser is asked too ([Command.strange]): of a hundred real calls five are there, and two in three of the false ones. */
        private const val SURELY = 2.5f
        /** The number is at its highest within so many steps. */
        private const val TOP = 5
        /** So long after the last of his voice he has finished: a short request has been told by then. */
        private const val OVER = 9
        /** 5 s: who called it by mistake says nothing, and the music waits. */
        private const val PATIENCE = 62
        /** 10 s: nobody asks for that long. */
        private const val LONGEST = 125L
        private const val SURE = 0.8
        /** After the names' numbers. */
        private const val NONE = 2

        /**
         * Can [words] be all that he said in [talked] ms? A recogniser writes what it has made out so far, and is often behind: "colder" stands there, and "...and turn it up" comes a second later. People say
         * eight letters a second and more; who speaks slower waits for the recogniser's own end, which is the worst that happens.
         */
        fun enough(words: String, talked: Int): Boolean {
            val letters = words.sumOf { c -> if (c.isDigit()) 3.toInt() else if (c.isLetter()) 1.toInt() else 0.toInt() }
            return (letters + 2) * 1000 / 8 >= talked
        }

        /** The short requests, in the order of the network's numbers (asks.py). */
        val LOCAL: List<Command> = listOf(
            Command.Air(Command.AirAsk.ON), Command.Air(Command.AirAsk.OFF), Command.Air(Command.AirAsk.COLDER, 2), Command.Air(Command.AirAsk.WARMER, 2), Command.Air(Command.AirAsk.FAN_UP, 2),
            Command.Air(Command.AirAsk.FAN_DOWN, 2), Command.Air(Command.AirAsk.INSIDE, to = 1f), Command.Air(Command.AirAsk.FRONT, to = 1f), Command.Air(Command.AirAsk.WAY), Command.Next, Command.Previous, Command.Pause,
            Command.Play, Command.VolumeStep(true), Command.VolumeStep(false), Command.Mute, Command.Navigate(true), Command.Navigate(false), Command.Nearby(Command.Place.FUEL), Command.StopTrip, Command.OpenMaps,
            Command.ScreenOff, Command.HomeScreen, Command.Time, Command.NowPlaying, Command.Cancel
        )

        /** All the numbers of a row. */
        val OUTS = NONE + 1 + LOCAL.size + 1
    }
}

/** Wakes that nobody meant make it harder of hearing for a while: what woke it (a name on the radio, a child's word) often comes again at once. Times in ms. No Android in it. */
internal class WakeGuard {
    private var extra = 0f
    private var since = 0L

    fun unmeant(now: Long) { extra = minOf(more(now) + STEP, MOST); since = now }

    /** He did call: back to normal. */
    fun meant() { extra = 0f }

    /** What is added to the limit at [now]. */
    fun more(now: Long): Float = maxOf(0f, extra - STEP * (now - since) / FADES_MS)

    private companion object {
        const val STEP = 0.8f
        const val MOST = 2.4f
        const val FADES_MS = 10 * 60_000f
    }
}
