package com.abdllh.aura.phone

/**
 * How far the phone's names and calls have come, and what the car's Bluetooth service is asked next. Every answer may fail to come, or come unasked, so this is a machine with nothing of Android in it
 * (PhoneKeeperTest): [ask] sends one question on its way, the answers come back through the functions below, all on one thread, and [tick] lets go of what stays silent.
 *
 * The way, for a phone that is linked: the names the service has put by ([Ask.STORE]); where there are none, the phone's own through the service ([Ask.NAMES]); then its call log ([Ask.CALLS]). One at
 * a time, because the service refuses the log while it loads names. No names at the end of it means that the phone does not allow it ([State.NOTHING]): the service says "done" then as well. Its log is
 * behind the same switch, and is not asked for then: the end of a log that brings nothing never reaches the service of the owner's unit, which waits for it and loads nothing else ([stuck]).
 */
internal class PhoneKeeper(private val now: () -> Long, private val ask: (Ask) -> Unit, private val changed: () -> Unit) {
    enum class State { NO_PHONE, LOADING, READY, NOTHING }

    /** LINK: which phone is linked. STORE: the names the service keeps. NAMES: every name, from the service or the phone. FRESH: the same, and from the phone whatever is kept. CALLS: the call log. */
    enum class Ask { LINK, STORE, NAMES, FRESH, CALLS }

    var state = State.LOADING
        private set

    /** What the phone has given, replaced as a whole and never changed. */
    var names: List<Pair<String, String>> = emptyList()
        private set
    var calls: List<LogCall> = emptyList()
        private set

    // [calls] is these two, the first ahead: the calls had since the log came (or since the phone was linked, where none comes), newest first; and what the log said
    private var had: List<LogCall> = emptyList()
    private var told: List<LogCall> = emptyList()

    /** The call log has been told, be it empty, or is not waited for any longer. */
    var callsKnown = false
        private set

    /** It could not be got, or not all of it: a list with nothing in it is then not the same as no calls. */
    var callsLost = false
        private set

    /** A log was asked for and its end never came. The service still waits for it: until the phone is linked anew it gives and loads nothing, and only drops the names it has put by when it is asked to. */
    var stuck = false
        private set

    /** Names that have come so far, while they come. */
    var came = 0
        private set

    /** The owner asked for the phone's names again: the ones there are stay until the new ones are here. */
    var refreshing = false
        private set

    // ---- for the report
    var source = ""
        private set
    var loads = 0
        private set
    var silent = 0
        private set
    var refused = 0
        private set
    var namesMs = 0L
        private set
    var callsMs = 0L
        private set

    private var linked = false
    private var address: String? = null
    private var waiting: Ask? = null
    private var askedAt = 0L
    private var until = 0L
    private var gotNames = ArrayList<Pair<String, String>>()
    private var gotCalls = ArrayList<LogCall>()
    /** The store is asked because names that were awaited did not come this way. */
    private var lastChance = false
    private var linkTries = 0
    private var callTries = 0
    private var linkDue = 0L
    private var freshDue = false
    private var callsDue = 0L
    private var nothingAt = 0L

    /** Something is on its way or due: [tick] is needed. */
    val busy: Boolean get() = waiting != null || linkDue > 0 || callsDue > 0 || freshDue

    /** The linked phone's address, where it is known. */
    val phone: String? get() = address

    /** The screen came up, or a phone was linked: what is there is looked at, and what is missing asked for. */
    fun look() {
        if (waiting != null) return
        linkTries = 0
        linkDue = 0L
        send(Ask.LINK, ANSWER_MS)
    }

    /** The phone is gone: its names and calls are nobody's business here any more. */
    fun gone() {
        forget()
        linked = false
        address = null
        waiting = null
        linkDue = 0L
        set(State.NO_PHONE)
    }

    /** The owner wants the names from the phone again: a number saved on it later does not come by itself. False: not before the phone is linked anew. */
    fun refresh(): Boolean {
        if (!linked) { look(); return true }
        if (waiting == Ask.NAMES || waiting == Ask.FRESH) return true
        if (stuck) return false
        refreshing = names.isNotEmpty()
        if (!refreshing) state = State.LOADING
        freshDue = true
        next()
        changed()
        return true
    }

    /** A call that was had here, whoever began it: it is in its list at once, and stays where the phone tells no log. */
    fun happened(call: LogCall) {
        if (!linked) return
        had = (listOf(call) + had).take(HAD_MOST)
        calls = had + told
        changed()
    }

    /** A call is over, or the service has written one down: the log is asked for again. */
    fun callEnded(inMs: Long = AFTER_CALL_MS) {
        if (!linked || state == State.NOTHING) return
        callTries = 0
        callsDue = now() + inMs
    }

    /** The owner wants the calls asked for again. */
    fun callsAgain() {
        if (!linked) return
        if (state == State.NOTHING) { refresh(); return }
        callsKnown = false
        callsLost = false
        callTries = 0
        callsDue = now()
        next()
        changed()
    }

    // ---------------------------------------------------------------------------------------------- the answers
    /** [known] false: the service could not be asked (it is not bound yet). [on]: a phone is linked, [mac] its address where that is known. */
    fun link(known: Boolean, on: Boolean, mac: String?) {
        if (waiting != Ask.LINK) return
        waiting = null
        if (!known) {
            if (++linkTries < LINK_TRIES) linkDue = now() + LINK_AGAIN_MS
            else if (!linked) set(State.NO_PHONE)
            return
        }
        if (!on) { gone(); return }
        val same = linked && mac == address
        if (!same) forget()
        linked = true
        address = mac
        when {
            !same -> { set(State.LOADING); begin() }
            state == State.LOADING || state == State.NO_PHONE -> { set(State.LOADING); begin() }
            // (nothing came the last time: perhaps it has been allowed since)
            state == State.NOTHING -> if (now() - nothingAt > ASK_AGAIN_MS) refresh()
            !callsKnown -> callEnded(0L)
        }
        next()
    }

    private fun begin() {
        lastChance = false
        if (address != null) send(Ask.STORE, ANSWER_MS) else awaitNames()
    }

    private fun awaitNames() {
        gotNames = ArrayList()
        came = 0
        send(Ask.NAMES, FIRST_MS)
    }

    /** What the service keeps for this phone; null when it could not be read. */
    fun store(rows: List<Pair<String, String>>?) {
        if (waiting != Ask.STORE) return
        waiting = null
        val last = lastChance
        lastChance = false
        when {
            !rows.isNullOrEmpty() -> { names = rows; source = "store"; done(State.READY) }
            names.isNotEmpty() -> done(State.READY) // (a refresh that brought nothing: the ones there are stay)
            last -> nothing()
            else -> { awaitNames(); return }
        }
        next()
    }

    fun contact(batch: List<Pair<String, String>>) {
        if (waiting != Ask.NAMES && waiting != Ask.FRESH) return // (another app asked for them)
        gotNames.addAll(batch)
        came = gotNames.size
        until = now() + QUIET_MS
        changed()
    }

    fun call(batch: List<LogCall>) {
        if (waiting != Ask.CALLS) return
        gotCalls.addAll(batch)
        until = now() + QUIET_MS
    }

    /** The service would not give the log now: it was loading something. */
    fun callsRefused() {
        if (waiting != Ask.CALLS) return
        waiting = null
        refused++
        if (!stuck && ++callTries < CALL_TRIES) callsDue = now() + CALLS_AGAIN_MS else noCalls()
    }

    /** The service's "done": 1 names, 3 calls, 0 when there was no phone to ask. */
    fun finished(what: Int) {
        when {
            what == DONE_CALLS -> {
                val late = stuck
                stuck = false
                // (the end came after all: the service has the whole of it now, and gives it at once)
                if (waiting == Ask.CALLS) takeCalls(true) else if (late) { callTries = 0; callsDue = now(); next() }
            }
            waiting == Ask.NAMES || waiting == Ask.FRESH -> if (what == DONE_NAMES || what == DONE_NOTHING) takeNames()
            waiting == Ask.CALLS -> if (what == DONE_NOTHING) takeCalls(false)
            // (somebody else had them loaded, the firmware's own phone app: what it keeps has changed)
            what == DONE_NAMES && linked && waiting == null && address != null -> { lastChance = state != State.READY; send(Ask.STORE, ANSWER_MS) }
        }
    }

    private fun takeNames() {
        namesMs = now() - askedAt
        waiting = null
        if (gotNames.isNotEmpty()) {
            names = gotNames
            gotNames = ArrayList()
            source = "phone"
            loads++
            done(State.READY)
            next()
        } else if (address != null) {
            // (each name is put by as it comes, also when it does not come this way)
            lastChance = true
            send(Ask.STORE, ANSWER_MS)
        } else {
            lastChance = false
            if (names.isEmpty()) nothing() else done(State.READY)
            next()
        }
    }

    /** The phone gave no name, so it is not asked for its log either. */
    private fun nothing() {
        nothingAt = now()
        callsDue = 0L
        callsKnown = true
        callsLost = true
        done(State.NOTHING)
    }

    /** [whole]: with its "done". One that went quiet has told some of its three lists and not the others: those that came take the place of the old. */
    private fun takeCalls(whole: Boolean) {
        callsMs = now() - askedAt
        waiting = null
        val came = gotCalls
        gotCalls = ArrayList()
        told = if (whole) came else came + told.filter { old -> came.none { it.type == old.type } }
        // (what was had here and is in the log by now)
        had = had.filter { h -> came.none { it.type == h.type && PhoneDigits.tail(it.number) == PhoneDigits.tail(h.number) } }
        calls = had + told
        callsKnown = true
        callsLost = !whole
        changed()
        next()
    }

    private fun noCalls() {
        callsLost = callsLost || !callsKnown // (after a call the lists that are there stay)
        callsKnown = true
        changed()
        next()
    }

    /** Once a second or so while [busy]. */
    fun tick() {
        val t = now()
        val w = waiting
        if (w != null) {
            if (t < until) return
            silent++
            when (w) {
                Ask.LINK -> link(known = false, on = false, mac = null)
                Ask.STORE -> store(null)
                Ask.NAMES, Ask.FRESH -> takeNames() // (what came before it went quiet is worth having)
                Ask.CALLS -> {
                    stuck = true
                    if (gotCalls.isNotEmpty()) takeCalls(false) else { waiting = null; noCalls() }
                }
            }
            return
        }
        next()
    }

    /** What is due and may go now that nothing is awaited. */
    private fun next() {
        if (waiting != null) return
        // (asked for while the log was awaited, which has left the service [stuck])
        if (freshDue && stuck) { freshDue = false; refreshing = false; changed() }
        val t = now()
        when {
            linkDue in 1..t -> { linkDue = 0L; send(Ask.LINK, ANSWER_MS) }
            freshDue -> {
                freshDue = false
                refreshing = names.isNotEmpty()
                gotNames = ArrayList()
                came = 0
                send(Ask.FRESH, FRESH_MS)
            }
            callsDue in 1..t -> { callsDue = 0L; gotCalls = ArrayList(); send(Ask.CALLS, FIRST_MS) }
        }
    }

    private fun done(s: State) {
        refreshing = false
        came = 0
        // (names are here: so may the log be that was not to be had before)
        if (s == State.READY && callsLost && !stuck) { callsKnown = false; callsLost = false; callTries = 0 }
        if (!callsKnown && callsDue == 0L) callsDue = now()
        set(s)
    }

    private fun send(a: Ask, ms: Long) {
        waiting = a
        askedAt = now()
        until = askedAt + ms
        ask(a)
    }

    private fun set(s: State) {
        state = s
        changed()
    }

    private fun forget() {
        names = emptyList()
        calls = emptyList()
        had = emptyList()
        told = emptyList()
        callsKnown = false
        callsLost = false
        stuck = false
        gotNames = ArrayList()
        gotCalls = ArrayList()
        came = 0
        refreshing = false
        freshDue = false
        lastChance = false
        callsDue = 0L
        callTries = 0
        nothingAt = 0L
        source = ""
    }

    companion object {
        const val DONE_NOTHING = 0
        const val DONE_NAMES = 1
        const val DONE_CALLS = 3
        /** An answer that is only looked up. */
        const val ANSWER_MS = 10_000L
        /** To the first name or call from the phone. The service gives the phone 50 s when everything is loaded anew. */
        const val FIRST_MS = 25_000L
        const val FRESH_MS = 55_000L
        /** Between two of them: an error in the service ends in silence. */
        const val QUIET_MS = 8_000L
        const val LINK_AGAIN_MS = 2_000L
        const val LINK_TRIES = 5
        const val CALLS_AGAIN_MS = 6_000L
        const val CALL_TRIES = 4
        const val AFTER_CALL_MS = 3_000L
        const val ASK_AGAIN_MS = 60_000L
        private const val HAD_MOST = 30
    }
}
