package com.abdllh.aura.phone

/**
 * How far the phone's names have come, and what the car's Bluetooth service is asked next. Every answer may fail to come, or come unasked, so this is a machine with nothing of Android in it
 * (PhoneKeeperTest): [ask] sends one question on its way, the answers come back through the functions below, all on one thread, and [tick] lets go of what stays silent.
 *
 * The way, for a phone that is linked: the names the service has put by ([Ask.STORE]); where there are none, the phone's own through the service ([Ask.NAMES]). No names at the end of it means that the
 * phone does not allow it ([State.NOTHING]): the service says "done" then as well.
 *
 * The phone's call log is never asked for. The owner does not want it, and the end of a log that brings nothing never reaches the service of his unit, which waits for it and gives no names either until
 * the phone is linked anew (docs/DEV.md, "The Phone screen").
 */
internal class PhoneKeeper(private val now: () -> Long, private val ask: (Ask) -> Unit, private val changed: () -> Unit) {
    enum class State { NO_PHONE, LOADING, READY, NOTHING }

    /** LINK: which phone is linked. STORE: the names the service keeps. NAMES: every name, from the service or the phone. FRESH: the same, and from the phone whatever is kept. */
    enum class Ask { LINK, STORE, NAMES, FRESH }

    var state = State.LOADING
        private set

    /** What the phone has given, replaced as a whole and never changed. */
    var names: List<Pair<String, String>> = emptyList()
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
    var namesMs = 0L
        private set

    private var linked = false
    private var address: String? = null
    private var waiting: Ask? = null
    private var askedAt = 0L
    private var until = 0L
    private var gotNames = ArrayList<Pair<String, String>>()
    /** The store is asked because names that were awaited did not come this way. */
    private var lastChance = false
    private var linkTries = 0
    private var linkDue = 0L
    private var freshDue = false
    private var nothingAt = 0L

    /** Something is on its way or due: [tick] is needed. */
    val busy: Boolean get() = waiting != null || linkDue > 0 || freshDue

    /** The linked phone's address, where it is known. */
    val phone: String? get() = address

    /** The screen came up, or a phone was linked: what is there is looked at, and what is missing asked for. */
    fun look() {
        if (waiting != null) return
        linkTries = 0
        linkDue = 0L
        send(Ask.LINK, ANSWER_MS)
    }

    /** The phone is gone: its names are nobody's business here any more. */
    fun gone() {
        forget()
        linked = false
        address = null
        waiting = null
        linkDue = 0L
        set(State.NO_PHONE)
    }

    /** The owner wants the names from the phone again: a number saved on it later does not come by itself. */
    fun refresh() {
        if (!linked) { look(); return }
        if (waiting == Ask.NAMES || waiting == Ask.FRESH) return
        refreshing = names.isNotEmpty()
        if (!refreshing) state = State.LOADING
        freshDue = true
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

    /** The service's "done": 1 names, 0 when there was no phone to ask; 3 is the call log, which only another app can have asked for. */
    fun finished(what: Int) {
        when {
            waiting == Ask.NAMES || waiting == Ask.FRESH -> if (what == DONE_NAMES || what == DONE_NOTHING) takeNames()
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

    private fun nothing() {
        nothingAt = now()
        done(State.NOTHING)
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
            }
            return
        }
        next()
    }

    /** What is due and may go now that nothing is awaited. */
    private fun next() {
        if (waiting != null) return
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
        }
    }

    private fun done(s: State) {
        refreshing = false
        came = 0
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
        gotNames = ArrayList()
        came = 0
        refreshing = false
        freshDue = false
        lastChance = false
        nothingAt = 0L
        source = ""
    }

    companion object {
        const val DONE_NOTHING = 0
        const val DONE_NAMES = 1
        /** An answer that is only looked up. */
        const val ANSWER_MS = 10_000L
        /** To the first name from the phone. The service gives the phone 50 s when everything is loaded anew. */
        const val FIRST_MS = 25_000L
        const val FRESH_MS = 55_000L
        /** Between two of them: an error in the service ends in silence. */
        const val QUIET_MS = 8_000L
        const val LINK_AGAIN_MS = 2_000L
        const val LINK_TRIES = 5
        const val ASK_AGAIN_MS = 60_000L
    }
}
