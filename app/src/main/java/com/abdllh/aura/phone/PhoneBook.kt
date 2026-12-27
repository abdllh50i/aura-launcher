package com.abdllh.aura.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.telephony.PhoneNumberUtils
import android.util.Log
import com.abdllh.aura.music.BtMusic
import com.abdllh.aura.ui.Fonts
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The linked phone's people, for [PhonePanel]. They are the car's Bluetooth service's (com.bt.bc03): the names it keeps are read from its provider, and what it does not keep it is asked for through
 * [BtMusic], which owns the binding and the callback. Which question comes when is [PhoneKeeper]'s; this carries them, and sorts what comes. The call log is never asked for, see there.
 *
 * In memory only: nothing is written anywhere, no name and no number goes into a log line, and [report] is counts and times. Another phone, or none, and all of it is gone.
 */
object PhoneBook {
    private const val TAG = "AuraPhone"
    private const val BT = "com.bt.ACTION_BT_"
    private const val PERMISSION = "com.nwd.bt.PHONEBOOK_READ"
    private val STORE = Uri.parse("content://com.nwd.bt.provider/phonebook")

    /** What there is to show, replaced as a whole. */
    internal class Shown(
        @JvmField val state: PhoneKeeper.State,
        @JvmField val people: People,
        /** Names that have come so far, while they come. */
        @JvmField val came: Int,
        @JvmField val refreshing: Boolean
    )

    /** Who is asked: the car's service, or what a debug build puts in its place ([com.abdllh.aura.debug] on an emulator). The names themselves come to [onContact]. */
    internal interface Source {
        val there: Boolean

        /** Null: it cannot be asked now. Off the main thread, as [store] is. */
        fun link(): Link?
        fun store(c: Context, mac: String): List<Pair<String, String>>?
        fun names(fresh: Boolean): Boolean
        fun dial(c: Context, number: String): Boolean
        fun tone(key: Char)
    }

    internal class Link(val on: Boolean, val mac: String?)

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    // (two, so a service that does not answer never holds up the sorting)
    private val asking = Executors.newSingleThreadExecutor { r -> Thread(r, "phone-ask").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }
    private val sorting = Executors.newSingleThreadExecutor { r -> Thread(r, "phone-sort").apply { priority = Thread.NORM_PRIORITY - 1; isDaemon = true } }
    private var app: Context? = null

    internal var source: Source = Service
        private set

    private var keeper = newKeeper()

    internal var shown = empty(PhoneKeeper.State.LOADING)
        private set

    /** The screen is up: a phone linked now is looked at sooner. */
    private var watched = false

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun init(ctx: Context) {
        if (app != null) return
        val c = ctx.applicationContext
        app = c
        Calls.addListener { callChanged() }
        try {
            c.registerReceiver(receiver, IntentFilter().apply {
                for (a in listOf("PIM_SYNC_FINISH", "HFP_ESTABLISHED", "HFP_RELEASE", "CONNECTION_CHANGE")) addAction(BT + a)
            })
        } catch (t: Throwable) {
            Log.w(TAG, "receiver: ${t.javaClass.simpleName}")
        }
        // (a phone that was linked before this process started, once the start has settled)
        if (source.there) main.postDelayed(look, START_MS)
    }

    /** The Phone screen came up. */
    fun open() {
        watched = true
        main.removeCallbacks(look)
        look.run()
        publish() // (the language may have changed, and the order of the names with it)
    }

    fun close() { watched = false }

    /** Who is on the phone: the name in the book, else what the car's service calls them, "" where that is only the number or a word for it. */
    internal fun nameOf(number: String, told: String): String = shown.people.nameOf(told, number)

    /** The names again, from the phone. */
    fun refresh() {
        keeper.refresh()
        pump()
    }

    // ---------------------------------------------------------------------------------------------- calling
    /** A number has been given to the phone, and no call has been heard of yet. */
    var dialing = false
        private set
    private var dialledAt = 0L
    private var nothing: (() -> Unit)? = null
    private var dialsAsked = 0
    private var dialsHeard = 0
    private var dialMs = 0L

    /** The number called last, from here or from the phone, since AMRI started: what Call brings back when nothing is typed. "" when there was none. */
    var last = ""
        private set
    /** The phone it was called on: another one's owner is not shown it. */
    private var lastOn: String? = null

    /** Calls [number]. When the car has said nothing of a call after [DIAL_MS], [none] is told: then neither the phone nor the service took it. */
    fun dial(number: String, none: () -> Unit) {
        val c = app ?: return
        val n = PhoneDigits.clean(number)
        if (n.isEmpty() || dialing || calling) return
        dialsAsked++
        last = n
        dialledAt = SystemClock.elapsedRealtime()
        dialing = true
        nothing = none
        val told = source.dial(c, n)
        Log.i(TAG, "dial, told the service: $told")
        main.removeCallbacks(unheard)
        main.postDelayed(unheard, DIAL_MS)
        tell()
    }

    /** One key of a call that goes on, for a voice that asks for a number. */
    fun tone(key: Char) = source.tone(key)

    /** A call is going on, whoever shows it: the firmware's own window has it while AMRI's card may not. */
    internal val calling: Boolean get() = Calls.busy || try { Settings.System.getInt(app?.contentResolver, "key_bt_state", 0) in 3..5 } catch (_: Throwable) { false }

    private val unheard = Runnable {
        if (!dialing) return@Runnable
        if (calling) { heard(); return@Runnable }
        dialing = false
        val f = nothing
        nothing = null
        Log.w(TAG, "dial: no call after $DIAL_MS ms")
        tell()
        f?.invoke()
    }

    private fun heard() {
        if (!dialing) return
        dialing = false
        nothing = null
        dialsHeard++
        dialMs = SystemClock.elapsedRealtime() - dialledAt
        main.removeCallbacks(unheard)
        tell()
    }

    private var wasBusy = false

    private fun callChanged() {
        if (Calls.state == Calls.State.DIALING && Calls.number.isNotEmpty()) last = PhoneDigits.clean(Calls.number)
        val b = Calls.busy
        if (b == wasBusy) return
        wasBusy = b
        if (b) heard()
    }

    // ---------------------------------------------------------------------------------------------- what comes
    private val look = Runnable { keeper.look(); pump() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try { // (anything can send these)
                when (i.action) {
                    BT + "PIM_SYNC_FINISH" -> {
                        take() // (what was told before this is ahead of it)
                        keeper.finished(i.getIntExtra("extra_pim_sync_result", PhoneKeeper.DONE_NOTHING))
                    }
                    BT + "HFP_ESTABLISHED" -> later(if (watched) SOON_MS else LINKED_MS)
                    BT + "HFP_RELEASE" -> { main.removeCallbacks(look); keeper.gone() }
                    BT + "CONNECTION_CHANGE" -> later(if (watched || i.getIntExtra("extra_bt_connection_event", 0) != 1) SOON_MS else LINKED_MS)
                }
                pump()
            } catch (t: Throwable) {
                Log.w(TAG, "receive: ${t.javaClass.simpleName}")
            }
        }
    }

    private fun later(ms: Long) {
        main.removeCallbacks(look)
        main.postDelayed(look, ms)
    }

    private val inbox = Any()
    private var names = ArrayList<Pair<String, String>>()
    private val posted = AtomicBoolean(false)
    private val drain = Runnable { take(); pump() }

    /** One name of the phone's book, as the service tells it: on a thread of the binder's, a thousand in a row. */
    internal fun onContact(name: String?, number: String?) {
        if (number.isNullOrBlank()) return
        synchronized(inbox) { names.add(name.orEmpty() to number) }
        if (posted.compareAndSet(false, true)) main.postDelayed(drain, DRAIN_MS)
    }

    private fun take() {
        posted.set(false)
        val n: List<Pair<String, String>>
        synchronized(inbox) {
            n = names
            if (n.isNotEmpty()) names = ArrayList()
        }
        if (n.isNotEmpty()) keeper.contact(n)
    }

    // ---------------------------------------------------------------------------------------------- what is asked
    private fun newKeeper() = PhoneKeeper(SystemClock::elapsedRealtime, ::ask, ::publish)

    private fun ask(a: PhoneKeeper.Ask) {
        val c = app ?: return
        val k = keeper
        val s = source
        fun later(f: () -> Unit) = main.post { if (k === keeper) { f(); pump() } }
        // (an answer that is not known yet when this returns: the keeper has not finished its own step)
        when (a) {
            PhoneKeeper.Ask.LINK -> work(asking) {
                val l = s.link()
                later {
                    if (l?.mac != null) { if (lastOn != null && l.mac != lastOn) last = ""; lastOn = l.mac }
                    k.link(l != null, l?.on == true, l?.mac)
                }
            }
            PhoneKeeper.Ask.STORE -> {
                val mac = k.phone.orEmpty()
                work(asking) {
                    val rows = s.store(c, mac)
                    later { if (k.phone == mac) k.store(rows) }
                }
            }
            PhoneKeeper.Ask.NAMES, PhoneKeeper.Ask.FRESH -> work(asking) {
                if (!s.names(a == PhoneKeeper.Ask.FRESH)) later { k.finished(PhoneKeeper.DONE_NOTHING) }
            }
        }
    }

    private fun work(on: Executor, f: () -> Unit) = on.execute {
        try { f() } catch (t: Throwable) { Log.w(TAG, "ask: ${t.javaClass.simpleName}") }
    }

    private val tick = Runnable { keeper.tick(); pump() }

    /** The keeper's clock runs while it waits for something. */
    private fun pump() {
        main.removeCallbacks(tick)
        if (keeper.busy) main.postDelayed(tick, TICK_MS)
    }

    // ---------------------------------------------------------------------------------------------- what shows
    private var builtNames: List<Pair<String, String>>? = null
    private var builtArabic = false
    private var building = false
    private var again = false
    private var sortMs = 0L

    /** The keeper has something new. Names are sorted off the main thread, and shown together with the state they came with. */
    private fun publish() {
        if (building) { again = true; return }
        val k = keeper
        val n = k.names
        val arabic = Fonts.arabicUi
        if (n.isEmpty()) {
            builtNames = null
            foreign.clear()
            shown = empty(k.state)
            tell()
            return
        }
        if (n === builtNames && arabic == builtArabic) {
            shown = Shown(k.state, shown.people, k.came, k.refreshing)
            tell()
            return
        }
        building = true
        work(sorting) {
            val t0 = SystemClock.elapsedRealtime()
            val people = try { People.of(n, arabic) } catch (t: Throwable) { Log.w(TAG, "sort: ${t.javaClass.simpleName}"); People.NONE }
            // (the first number from abroad has the system read its table of the world's numbers)
            for (p in people.all) pretty(p.number)
            val took = SystemClock.elapsedRealtime() - t0
            main.post {
                building = false
                if (k === keeper) {
                    sortMs = took
                    builtNames = n
                    builtArabic = arabic
                    shown = Shown(k.state, people, k.came, k.refreshing)
                    if (!again) tell()
                }
                if (again || k !== keeper) { again = false; publish() }
            }
        }
    }

    private val foreign = ConcurrentHashMap<String, String>()

    /** A number as it is read: in groups, one from abroad as the system writes it. */
    internal fun pretty(number: String): String = PhoneDigits.show(number) { n ->
        foreign.getOrPut(n) { try { PhoneNumberUtils.formatNumber(n, "SA") } catch (_: Throwable) { null } ?: n }
    }

    private fun empty(s: PhoneKeeper.State) = Shown(s, People.NONE, keeper.came, keeper.refreshing)

    private fun tell() { for (l in listeners) l() }

    // ---------------------------------------------------------------------------------------------- the car's service
    private var storeError = ""

    /** What was read out of the firmware's service (docs/DEV.md, "The Phone screen"); its binder calls are [BtMusic]'s. */
    private object Service : Source {
        override val there: Boolean get() = BtMusic.available

        override fun link(): Link? {
            val on = BtMusic.phoneLinked() ?: return null
            return Link(on, if (on) BtMusic.phoneAddress() else null)
        }

        /** The rows of every phone there ever was are in one table. Written the same way by the same service, but a table without this phone's exact spelling is read once more by the digits of it. */
        override fun store(c: Context, mac: String): List<Pair<String, String>>? {
            storeError = ""
            val exact = rows(c, "phonebook_mac=?", arrayOf(mac)) { true }
            if (exact == null || exact.isNotEmpty()) return exact
            val hex = bare(mac)
            return rows(c, null, null) { bare(it) == hex }
        }

        private fun bare(mac: String?) = mac.orEmpty().filter { it.isLetterOrDigit() }.uppercase(java.util.Locale.ROOT)

        private fun rows(c: Context, where: String?, args: Array<String>?, mine: (String?) -> Boolean): List<Pair<String, String>>? = try {
            c.contentResolver.query(STORE, arrayOf("phonebook_name", "phonebook_number", "phonebook_mac"), where, args, null)?.use { q ->
                val out = ArrayList<Pair<String, String>>(q.count)
                while (q.moveToNext()) {
                    val number = q.getString(1)
                    if (!number.isNullOrBlank() && mine(q.getString(2))) out.add(q.getString(0).orEmpty() to number)
                }
                out
            }
        } catch (t: Throwable) { // (no such provider, no leave to read it)
            storeError = t.javaClass.simpleName
            null
        }

        override fun names(fresh: Boolean): Boolean = BtMusic.askContacts(fresh)

        /** Where the binding is down, the service's own broadcast for other apps does it, as it answers and hangs up ([Calls]). */
        override fun dial(c: Context, number: String): Boolean {
            if (BtMusic.dial(number)) return true
            return try {
                c.sendBroadcast(Intent("com.nwd.bluetooth.hfp.operation").setPackage(BtMusic.PKG).putExtra("extra_hfp_operation", 1).putExtra("extra_hfp_callnum", number))
                false
            } catch (_: Throwable) {
                false
            }
        }

        override fun tone(key: Char) { BtMusic.sendTone(key) }
    }

    /** Debug builds: [s] stands in for the car's service from now on, with a phone that was just linked. */
    internal fun standIn(s: Source) {
        if (!com.abdllh.aura.BuildConfig.DEBUG) return
        source = s
        synchronized(inbox) { names = ArrayList() }
        keeper = newKeeper()
        look.run()
    }

    /** For the Screen check: how it went on the unit, in counts and milliseconds. Never a name or a number. */
    fun report(): JSONObject {
        val k = keeper
        val s = shown
        return JSONObject()
            .put("service", source.there)
            .put("mayRead", app?.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED)
            .put("state", k.state.name)
            .put("addressKnown", k.phone != null)
            .put("from", k.source)
            .put("storeError", storeError)
            .put("names", s.people.all.size)
            .put("nameless", s.people.all.count { it.name.isEmpty() })
            .put("loads", k.loads)
            .put("namesMs", k.namesMs)
            .put("sortMs", sortMs)
            .put("silent", k.silent)
            .put("dials", dialsAsked)
            .put("dialsHeard", dialsHeard)
            .put("dialMs", dialMs)
    }

    private const val START_MS = 15_000L
    private const val LINKED_MS = 8_000L
    private const val SOON_MS = 1_500L
    private const val DRAIN_MS = 200L
    private const val TICK_MS = 1_000L
    private const val DIAL_MS = 4_000L
}
