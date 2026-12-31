package com.abdllh.aura.music

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.database.ContentObserver
import android.graphics.Bitmap
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.abdllh.aura.BuildConfig
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Music from a phone over Bluetooth. On this firmware Bluetooth is not Android's stack: an AIC8800 module driven by
 * the GOC service package com.bt.bc03 plays the A2DP audio itself and exposes it through its exported binder
 * service (descriptor com.bt.BTFeature) and plain broadcasts — the same interface the stock "BT Music" app uses.
 *  - track:   broadcast com.bt.ACTION_AVRCP_MUSIC_ID3 (extra_avrcp_id3_title / _artist); query with code 60
 *  - state:   com.bt.ACTION_BT_MUSIC_PLAY / _PAUSE, Settings.System key_bt_a2dp_state (0 off .. 2 connected, 3 streaming)
 *  - control: playControl(int) code 23: 0 toggle, 1 pause, 2 next, 3 previous, 4 play
 *  - audio:   the service is muted whenever the unit comes on, and again when any app of it begins to sound; setBtMusicMute(false) (code 39) unmutes it, and then bit 4 of Settings.System
 *             nwd_arm_volume_type stands. Asked for by the owner ([activate], which takes the source too, app id 15), or let out by itself when it may be ([BtSound])
 *  - progress: BTPIMCallback.onGetA2dpProgress(totalSec, posSec) (code 4), from the module's "MQ" report
 * No album art, album name or seeking is available from this module: the cover is looked up online ([CoverSearch]).
 *
 * Where the song is: this unit's stack (the GOC one for the AIC8800, UartConfig bt_module=0) does not report it — the
 * stock BT music app shows its progress bar only with an RTL8761 module (persist.sys.bt.rtl8761, false here). So a
 * clock of its own: a song that follows another starts at 0 when its title arrives; pause and play stop and restart
 * the clock; "previous" after a few seconds restarts the same song (no new title then). The first song after
 * connecting (or after this process started) may already be half way: its position is unknown until the owner taps
 * the line being sung in the lyrics ([syncTo]) or the next song starts. Its length comes from the phone when the
 * module reports one, else from the catalogue the cover was found in or from the lyrics ([offerDuration]).
 */
object BtMusic {
    private const val TAG = "AuraBt"
    const val PKG = "com.bt.bc03"
    private const val ACTION_SERVICE = "com.bt.ACTION_START_SERVICE"
    private const val DESCRIPTOR = "com.bt.BTFeature"
    private const val CALLBACK = "com.bt.BTPIMCallback"
    private const val TX_PLAY_CONTROL = 23
    private const val TX_IS_PLAYING = 24
    private const val TX_REGISTER_PIM = 33
    private const val TX_IS_A2DP = 36
    private const val TX_SET_MUTE = 39
    private const val TX_QUERY_ID3 = 60
    private const val BT_MUSIC_APP_ID = 15
    /** The bits of the firmware's that say what sounds; [ARM_BT]: the phone's music, let out by the module's service. */
    private const val ARM_VOLUME = "nwd_arm_volume_type"
    private const val ARM_BT = 4
    private const val SOURCE = "mcu_current_source"
    private const val CALL = "key_bt_state" // 0 off, 1 no phone, 2 a phone, more: a call
    private const val ACTION_NET_CALL = "com.nwd.action.VOIP_CALL_STATE" // (state 1: a call of an app of the unit's; the module mutes itself for it)
    /** The firmware's own watch over Android's music stream: 1 from an app's first tone until some seconds after its last one; and whose tone it was, by its process. */
    private const val ARM_SOUND = "arm_sound"
    private const val SOUNDS_BY = "sys.nwd.cur.music.stream.proc"
    /** A thing that changes is looked at when what came with it has come too... */
    private const val SOUND_SETTLE_MS = 300L
    /** ...and an opened sound once more: did it open? */
    private const val SOUND_CHECK_MS = 2_000L
    /** Where a song that just started is when its title arrives (the module asks the phone for it after the change). */
    private const val START_MS = 250L
    private const val REPEAT_SLACK_MS = 3000L
    /** "Previous" pressed: no new title within this long means the phone restarted the same song... */
    private const val PREV_CHECK_MS = 2500L
    /** ...about this long after the press. */
    private const val PREV_LAG_MS = 300L
    /** Debug builds: a progress report as the module would send it (the emulator has no module). */
    private const val ACTION_DEBUG_PROGRESS = "com.abdllh.aura.debug.BT_PROGRESS"

    const val TOGGLE = 0
    const val PAUSE = 1
    const val NEXT = 2
    const val PREVIOUS = 3
    const val PLAY = 4

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var app: Context? = null
    @Volatile private var service: IBinder? = null
    private var binding = false

    var available = false
        private set
    var connected = false
        private set
    var playing = false
        private set
    var title = ""
        private set
    var artist = ""
        private set
    var phone = ""
        private set
    /** The song's length, 0 while unknown. */
    var durationSec = 0
        private set
    /** The length came from the phone (believed over a catalogue's or the lyrics'). */
    private var durationFromPhone = false
    /**
     * Where a length not from the phone came from ([FROM_CATALOGUE] … [FROM_SERVICE]; 0 none): YouTube Music's own
     * catalogue (what the phone plays from) is believed over the recording the lyrics were timed on, and that over
     * another catalogue's match.
     */
    private var durationFrom = 0
    /** The clock follows the song: its start was seen, the phone said where it is, or the owner set it ([syncTo]). */
    var positionKnown = false
        private set
    // the clock: the song was at [basePosMs] at [baseAt] (elapsedRealtime: a wall clock set by GPS would jump)
    private var basePosMs = 0L
    private var baseAt = 0L
    private var running = false
    /** The song before in this connection: "" right after connecting or starting (the next title is no seen start). */
    private var lastSong = ""
    private var prevSentAt = 0L
    private var prevSong = ""
    /** Cover of the current song (found online by title + artist), or null. */
    var art: Bitmap? = null
        private set
    private var artKey = ""

    private val song get() = "$title|$artist"

    /** The length the phone itself told (0 when none): a catalogue's guess must not steer the lyrics' search. */
    val phoneDurationSec get() = if (durationFromPhone) durationSec else 0

    /** Where the song is, in milliseconds (meaningful while [positionKnown]). */
    fun positionMs(): Long {
        val now = SystemClock.elapsedRealtime()
        var p = if (running) basePosMs + (now - baseAt) else basePosMs
        val d = durationSec * 1000L
        if (d > 0 && p > d) {
            if (durationFromPhone && running && p > d + REPEAT_SLACK_MS) {
                // played on past the phone's own length with no new title: the same song again (repeat one)
                basePosMs = p - d
                baseAt = now
                p = basePosMs
            } else p = d
        }
        return p.coerceAtLeast(0L)
    }

    private fun clockSet(ms: Long, known: Boolean) {
        basePosMs = ms
        baseAt = SystemClock.elapsedRealtime()
        positionKnown = known
    }

    /** Playing or not: the clock stops and goes on with it. */
    private fun setPlaying(p: Boolean) {
        if (p != running) {
            val now = SystemClock.elapsedRealtime()
            if (p) baseAt = now else basePosMs += now - baseAt
            running = p
            if (p) { sound.began(now); soundSoon() }
        }
        playing = p
    }

    /** A new connection (or none): the next song's start is not seen, nor is where the current one is. */
    private fun forgetClock() {
        lastSong = ""
        positionKnown = false
        phoneOwned = false // (Naghm's next word takes the song again)
    }

    /** The owner tapped the line sung at [ms]: that is where the song is now. */
    fun syncTo(ms: Long) {
        clockSet(ms.coerceAtLeast(0L), true)
        changed()
    }

    const val FROM_CATALOGUE = 1 // a music catalogue's match (it may be another recording, a live one...)
    const val FROM_LYRICS = 2    // the recording the lyrics were timed on (what the lines follow)
    const val FROM_SERVICE = 3   // YouTube Music's own catalogue: the song as the phone plays it

    /** A length for the song [forTitle]/[forArtist], used while the phone tells none; the better source wins ([from]). */
    fun offerDuration(sec: Int, forTitle: String, forArtist: String, from: Int) {
        if (durationFromPhone || sec !in 20..3600 || forTitle != title || forArtist != artist) return
        if (from < durationFrom) return
        durationFrom = from
        if (sec == durationSec) return
        durationSec = sec
        changed()
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = main.post { for (l in listeners) l() }

    fun init(ctx: Context) {
        if (app != null) return
        val c = ctx.applicationContext
        app = c
        PhoneLink.addListener { adoptPhone() }
        // (the firmware keeps the source across a restart: so does the music screen's choice)
        sourceActive = com.abdllh.aura.util.Prefs.raw.getString("musicSource", "local") == "bt"
        available = try { c.packageManager.getApplicationInfo(PKG, 0); true } catch (_: Throwable) { false }
        if (!available && !BuildConfig.DEBUG) return
        val f = IntentFilter().apply {
            addAction("com.bt.ACTION_AVRCP_MUSIC_ID3")
            addAction("com.bt.ACTION_BT_MUSIC_PLAY")
            addAction("com.bt.ACTION_BT_MUSIC_PAUSE")
            addAction("com.bt.ACTION_A2DP_ESTABLISHED")
            addAction("com.bt.ACTION_A2DP_RELEASE")
            addAction("com.bt.ACTION_AVRCP_ESTABLISHED")
            addAction("com.bt.ACTION_AVRCP_RELEASE")
            addAction("com.bt.ACTION_BT_CONNECTION_CHANGE")
            addAction("com.nwd.action.ACTION_KEY_VALUE")
            addAction(ACTION_NET_CALL)
            if (BuildConfig.DEBUG) addAction(ACTION_DEBUG_PROGRESS)
        }
        try { c.registerReceiver(receiver, f) } catch (t: Throwable) { Log.w(TAG, "receiver: $t") }
        if (!available) return // debug build without the module (the emulator): test broadcasts only
        try {
            c.contentResolver.registerContentObserver(Settings.System.getUriFor("key_bt_a2dp_state"), false, object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) = readState()
            })
            val o = object : ContentObserver(main) { override fun onChange(selfChange: Boolean) = soundSoon() }
            for (k in listOf(ARM_VOLUME, ARM_SOUND, SOURCE, CALL)) c.contentResolver.registerContentObserver(Settings.System.getUriFor(k), false, o)
        } catch (_: Throwable) {
        }
        com.abdllh.aura.media.MediaMonitor.observe {
            val s = (if (somethingPlays()) 1 else 0) + (if (held()) 2 else 0)
            if (s != soundHere) { soundHere = s; soundSoon() }
        }
        com.abdllh.aura.system.Front.addListener { soundSoon() }
        readState()
        bind()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try {
                when (i.action) {
                    "com.bt.ACTION_AVRCP_MUSIC_ID3" -> {
                        if (BuildConfig.DEBUG && i.getBooleanExtra("sim", false)) {
                            available = true; connected = true
                            if (i.getBooleanExtra("sim_first", false)) forgetClock() // as if just connected
                            setPlaying(true)
                        }
                        val t = i.getStringExtra("extra_avrcp_id3_title").orEmpty()
                        val a = i.getStringExtra("extra_avrcp_id3_artist").orEmpty()
                        if (viaNaghm && sameSong(t, PhoneLink.title)) {
                            // the song Naghm already told about (its names, length and clock stay)
                        } else if (t != title || a != artist) { // (the module repeats the same song's info now and then)
                            phoneOwned = false // another app on the phone, or Naghm's next song before its own word
                            // a song that follows another one starts now; the first one after connecting may be half way
                            val start = lastSong.isNotEmpty() && t.isNotBlank()
                            title = t
                            artist = a
                            durationSec = 0 // unknown until told (not the song before's)
                            durationFromPhone = false
                            durationFrom = 0
                            clockSet(if (start) START_MS else 0L, start)
                            if (t.isNotBlank()) lastSong = song
                        } else if (t.isNotBlank() && lastSong.isEmpty()) {
                            // the same song again after reconnecting: not its start, but the next title will be one
                            lastSong = song
                        }
                        findArt()
                    }
                    "com.nwd.action.ACTION_KEY_VALUE" -> {
                        // the steering wheel's or the panel's "previous" while the phone's music is the source goes
                        // straight to the module (its A2DPManager: keys 6 and 17): the same check as our own button
                        val k = (i.extras?.get("extra_key_value") as? Number)?.toInt() ?: return // (a byte; any number)
                        if ((k == 6 || k == 17) && sourceActive && connected) armPrevCheck()
                        return
                    }
                    ACTION_NET_CALL -> { netCall = i.getIntExtra("state", 0) == 1; soundSoon() }
                    "com.bt.ACTION_BT_MUSIC_PLAY" -> setPlaying(true)
                    "com.bt.ACTION_BT_MUSIC_PAUSE" -> setPlaying(false)
                    "com.bt.ACTION_A2DP_RELEASE" -> { connected = false; setPlaying(false); forgetClock() }
                    "com.bt.ACTION_A2DP_ESTABLISHED" -> { if (!connected) forgetClock(); connected = true; sound.fresh(); soundSoon() }
                    "com.bt.ACTION_BT_CONNECTION_CHANGE" -> {
                        if (i.getIntExtra("extra_bt_connection_event", 0) == 1) phone = i.getStringExtra("extra_bt_device_name").orEmpty()
                        else { connected = false; setPlaying(false); forgetClock(); title = ""; artist = ""; findArt() }
                    }
                    ACTION_DEBUG_PROGRESS -> if (BuildConfig.DEBUG) { // (the emulator: a progress report as the module would send)
                        progress(i.getIntExtra("total", 0), i.getIntExtra("pos", 0))
                        return
                    }
                }
            } catch (_: Throwable) {
            }
            changed()
        }
    }

    /**
     * Looks up the current song's cover and length, once per song (the module itself never sends either) — again a
     * little later when nothing could be asked (the phone's internet comes up after the car starts: the first song
     * would otherwise go without).
     */
    private fun findArt() {
        val key = "$artist|$title"
        if (key == artKey) return
        artKey = key
        art = null
        main.removeCallbacks(artAgain)
        artTries = 0
        if (title.isBlank()) return
        lookUp(key)
    }

    private var artTries = 0
    private val artAgain = Runnable { if (artKey == "$artist|$title" && art == null) lookUp(artKey) }

    private fun lookUp(key: String) {
        val c = app ?: return
        val t = title
        val a = artist
        CoverSearch.find(c, t, a) { b, sec, yt, failed ->
            if (artKey != key) return@find
            // (Naghm's own cover is the song's; a catalogue's match is only a guess)
            art = if (viaNaghm && PhoneLink.art != null) PhoneLink.art else b
            // (the catalogue's length, while nothing better; YouTube Music's is the song's own)
            if (sec > 0) offerDuration(sec, t, a, if (yt) FROM_SERVICE else FROM_CATALOGUE)
            if (b == null && failed && ++artTries <= 3) main.postDelayed(artAgain, 15_000L * artTries)
            changed()
        }
    }

    private fun readState() {
        val cr = app?.contentResolver ?: return
        val st = try { Settings.System.getInt(cr, "key_bt_a2dp_state", 0) } catch (_: Throwable) { 0 }
        if (st < 2 && connected) forgetClock()
        connected = st >= 2
        if (st == 3) setPlaying(true) else if (st < 2) setPlaying(false)
        phone = try { Settings.System.getString(cr, "bt_phone_name") } catch (_: Throwable) { null } ?: phone
        soundSoon()
        changed()
    }

    // ------------------------------------------------------------------------------------------ control
    /**
     * "Previous" was pressed: a phone restarts the song when it has played a few seconds (the same title: no news from
     * the module), else it goes to the song before (a new title: a seen start). Checked [PREV_CHECK_MS] later.
     */
    private fun armPrevCheck() {
        if (title.isBlank()) return
        prevSentAt = SystemClock.elapsedRealtime()
        prevSong = song
        main.removeCallbacks(prevCheck)
        main.postDelayed(prevCheck, PREV_CHECK_MS)
    }

    fun control(cmd: Int) {
        if (viaNaghm) {
            // Naghm takes the command itself: exact, and no guessing whether "previous" restarted the song
            PhoneLink.control(when (cmd) { TOGGLE -> "toggle"; PAUSE -> "pause"; NEXT -> "next"; PREVIOUS -> "previous"; else -> "play" })
            return
        }
        if (cmd == PREVIOUS) armPrevCheck()
        if (!transact(TX_PLAY_CONTROL) { it.writeInt(cmd) }) {
            // the firmware's broadcast uses its own numbering: 1 toggle, 2 pause, 3 next, 4 previous, 5 play
            val b = when (cmd) { TOGGLE -> 1; PAUSE -> 2; NEXT -> 3; PREVIOUS -> 4; else -> 5 }
            app?.sendBroadcast(Intent("com.nwd.ACTION_A2DP_CONTROL_COMMAND").putExtra("extra_command", b))
        }
    }

    private val prevCheck = Runnable {
        if (song != prevSong || title.isBlank()) return@Runnable // another song came: its start was seen
        val since = SystemClock.elapsedRealtime() - prevSentAt
        clockSet(if (running) (since - PREV_LAG_MS).coerceAtLeast(0L) else 0L, true)
        changed()
    }

    /**
     * The module's report of the phone's position (whole seconds). A clock that is already right within a second and a
     * half keeps running as it is: reports every second would make the lines jitter by half a second.
     */
    private fun progress(totalSec: Int, posSec: Int) {
        if (viaNaghm) return // (Naghm's milliseconds over the module's whole seconds)
        if (totalSec > 0) { durationSec = totalSec; durationFromPhone = true }
        val reported = posSec * 1000L + 500L // (somewhere in that second: its middle)
        if (!positionKnown || kotlin.math.abs(positionMs() - reported) > 1500L) clockSet(reported, true)
        changed()
    }

    /** The phone's music is the source AMRI chose (the panel's and the wheel's keys then go to the module). */
    private var sourceActive = false

    /** Makes the phone's music audible: take the Bluetooth music source (app id 15) and unmute the module. */
    fun activate() {
        val c = app ?: return
        sourceActive = true
        sound.fresh()
        netCall = false
        try {
            c.sendBroadcast(Intent("com.nwd.action.ACTION_APP_IN_OUT").putExtra("extra_app_id", BT_MUSIC_APP_ID)
                .putExtra("extra_app_operation", 1).putExtra("extra_app_event", 0))
            c.sendBroadcast(Intent("com.nwd.ACTION_MEDIA_PLAY").putExtra("extra_app_id", BT_MUSIC_APP_ID)
                .putExtra(com.abdllh.aura.media.MediaMonitor.EXTRA_SELF, true)) // not the stock screen (MusicKeys)
        } catch (_: Throwable) {
        }
        Player.pauseForOtherSource()
        transact(TX_SET_MUTE) { it.writeInt(0) }
        transact(TX_QUERY_ID3) { }
        if (connected && !playing) control(PLAY)
        soundSoon(SOUND_CHECK_MS)
    }

    /** Leaves the Bluetooth source (local music takes over): pause the phone and mute the module. */
    fun deactivate() {
        sourceActive = false
        gaveSpeakers()
        if (!available) return
        if (playing) control(PAUSE)
        transact(TX_SET_MUTE) { it.writeInt(1) }
    }

    // ------------------------------------------------------------------------------------------ let out by itself
    private val sound = BtSound()
    /** What there was on this side: something plays (1), somebody holds the speakers (2). */
    private var soundHere = 0
    private var netCall = false
    private var soundDue = 0L
    private val soundLook = Runnable { soundDue = 0L; lookAtSound() }

    /** AMRI gives the speakers to something else (its own player, YouTube's app). */
    fun gaveSpeakers() = sound.gave(SystemClock.elapsedRealtime())

    /** An app of the unit's sounds that may have no media session to say so (not every video app has one). Kept until the firmware says all is still: a tick of AMRI's own puts AMRI's name there meanwhile. */
    private var appSounds = false
    /** That app, also when it is still again. */
    private var soundedBy = ""

    private fun somethingPlays(): Boolean {
        if (setting(ARM_SOUND) == 1) {
            val by = com.abdllh.aura.system.SystemProps.get(SOUNDS_BY).substringBefore(':')
            if (by != PKG && by != app?.packageName) { appSounds = true; soundedBy = by }
        } else appSounds = false
        return appSounds || Player.playing || com.abdllh.aura.media.MediaMonitor.othersPlay || com.abdllh.aura.system.ZLinkGuard.inSession
    }

    private fun held() = Player.holds || (soundedBy.isNotEmpty() && soundedBy == com.abdllh.aura.system.Front.pkg)

    private fun soundSoon(ms: Long = SOUND_SETTLE_MS) {
        if (!available) return
        val at = SystemClock.uptimeMillis() + ms
        if (soundDue != 0L && soundDue <= at) return
        main.removeCallbacks(soundLook)
        soundDue = at
        main.postDelayed(soundLook, ms)
    }

    private fun setting(key: String): Int = try { app?.let { Settings.System.getInt(it.contentResolver, key, 0) } ?: 0 } catch (_: Throwable) { 0 }
    private val soundOpen get() = setting(ARM_VOLUME) and ARM_BT != 0
    private val chosen get() = com.abdllh.aura.util.Prefs.raw.getString("musicSource", "local") == "bt"

    private fun lookAtSound() {
        // (the firmware's own screens are on: then this is the firmware's to say)
        if (service == null || com.abdllh.aura.system.SystemProps.get(com.abdllh.aura.system.Device.DISABLED_PROP) == "1") return
        val now = BtSound.Now(connected, soundOpen, chosen, playing, somethingPlays(), held(), setting(SOURCE), setting(CALL) > 2 || netCall)
        when (val ms = sound.look(now, SystemClock.elapsedRealtime())) {
            BtSound.OPEN -> {
                Log.i(TAG, "the phone's sound is let out (${sound.why})")
                sourceActive = true
                transact(TX_SET_MUTE) { it.writeInt(0) }
                transact(TX_QUERY_ID3) { }
                soundSoon(SOUND_CHECK_MS)
            }
            BtSound.NOTHING -> { }
            else -> soundSoon(ms)
        }
    }

    /** For the Screen check: is it open, and what [BtSound] did about it. */
    fun soundReport(): org.json.JSONObject = org.json.JSONObject().put("open", soundOpen).put("chosen", chosen).put("connected", connected).put("playing", playing)
        .put("source", setting(SOURCE)).put("somethingPlays", soundHere).put("letOut", sound.times).put("why", sound.why)

    // ------------------------------------------------------------------------------------------ the sound's delay
    /**
     * 1.18 / 2.0-beta.9: how late the phone's sound comes out of the car's speakers (ms).
     * When the owner has not set a manual value, [effectiveDelayMs] automatically combines iPhone's live
     * `AVAudioSession.outputLatency` (over [PhoneLink]) with this K2501 `gocsdk_8800` A2DP sink buffer (~280 ms).
     */
    var delayMs: Long
        get() = com.abdllh.aura.util.Prefs.raw.getInt(DELAY_KEY, 0).toLong()
        set(v) { com.abdllh.aura.util.Prefs.raw.edit().putInt(DELAY_KEY, v.coerceIn(0L, DELAY_MAX_MS).toInt()).apply() }
    /** The owner has set a manual Bluetooth delay at least once. */
    val delaySet: Boolean get() = com.abdllh.aura.util.Prefs.raw.contains(DELAY_KEY)
    /** Removes manual delay override so [effectiveDelayMs] returns to automatic latency measurement. */
    fun clearDelay() { com.abdllh.aura.util.Prefs.raw.edit().remove(DELAY_KEY).remove(DELAY_SRC_KEY).apply() }

    /**
     * Who set the delay (beta 13): [SRC_EAR] the unit, by listening ([BtCalibration]); [SRC_OWNER] the owner's slider
     * since beta 13 (the unit then leaves it as it is); "" automatic, or set before beta 13 (the unit may refine it:
     * he asked for the unit to tell the Bluetooth delay from the lyrics' own).
     */
    val delaySource: String get() = com.abdllh.aura.util.Prefs.raw.getString(DELAY_SRC_KEY, "") ?: ""
    /** The delay heard by the unit ([BtCalibration]). */
    fun setDelayByEar(ms: Long) {
        com.abdllh.aura.util.Prefs.raw.edit().putInt(DELAY_KEY, ms.coerceIn(0L, DELAY_MAX_MS).toInt()).putString(DELAY_SRC_KEY, SRC_EAR).apply()
    }
    /** The owner's own delay (the slider in Settings). */
    fun setDelayByOwner(ms: Long) {
        com.abdllh.aura.util.Prefs.raw.edit().putInt(DELAY_KEY, ms.coerceIn(0L, DELAY_MAX_MS).toInt()).putString(DELAY_SRC_KEY, SRC_OWNER).apply()
    }
    const val SRC_EAR = "ear"
    const val SRC_OWNER = "owner"
    private const val DELAY_SRC_KEY = "btDelaySrc"

    /**
     * Effective Bluetooth speaker delay (ms): manual owner setting when explicitly set, otherwise automatic
     * compensation (`PhoneLink.outputLatencyMs + K2501 A2DP sink buffer`) so lyrics never start ahead of speakers.
     */
    val effectiveDelayMs: Long get() = when {
        delaySet -> delayMs
        PhoneLink.active -> (PhoneLink.outputLatencyMs + DEFAULT_BT_SINK_BUFFER_MS).coerceIn(220L, DELAY_MAX_MS)
        else -> DEFAULT_GENERIC_BT_DELAY_MS
    }

    const val DELAY_MAX_MS = 2000L
    const val DELAY_STEP_MS = 50L
    private const val DEFAULT_BT_SINK_BUFFER_MS = 280L
    private const val DEFAULT_GENERIC_BT_DELAY_MS = 350L
    private const val DELAY_KEY = "btDelayMs"

    // ------------------------------------------------------------------------------------------ Naghm
    /** The song is Naghm's, the phone app that says where its song is ([PhoneLink]): its word is believed. */
    private var phoneOwned = false
    /** What plays comes through Naghm: the real position and length, and seeking. */
    val viaNaghm get() = phoneOwned && PhoneLink.active
    /**
     * The song can be moved from here: Naghm is linked and plays what the module names (1.19: also in the moment the
     * module's word about the title has taken the song from Naghm, before Naghm's next word takes it back).
     */
    val canSeek get() = PhoneLink.active && connected && (phoneOwned || title.isBlank() || sameSong(title, PhoneLink.title))

    /**
     * Naghm said something. While the phone's Bluetooth audio is up and Naghm plays (or holds the song the module
     * names), its names, length, position and cover replace this module's guesses; another app on the phone keeps
     * the module's.
     */
    private fun adoptPhone() {
        val l = PhoneLink
        val ours = l.active && connected && (l.playing || title.isBlank() || sameSong(title, l.title))
        if (!ours) {
            if (phoneOwned) { phoneOwned = false; changed() }
            return
        }
        phoneOwned = true
        if (l.title != title || l.artist != artist) {
            title = l.title
            artist = l.artist
            lastSong = song
            durationFrom = FROM_SERVICE
            artKey = "$artist|$title" // (no catalogue lookup: Naghm sends the cover)
            main.removeCallbacks(artAgain)
            art = l.art
        } else if (l.art != null && art !== l.art) art = l.art
        if (l.durationMs > 0) { durationSec = ((l.durationMs + 500) / 1000).toInt(); durationFromPhone = true }
        val at = l.positionMs()
        if (!positionKnown || kotlin.math.abs(positionMs() - at) > 120L) clockSet(at, true)
        setPlaying(l.playing)
        changed()
    }

    /** Moves the phone's song to [ms] (Naghm only: the module cannot seek). False when nothing here can move it. */
    fun seekTo(ms: Long): Boolean {
        if (!canSeek) return false
        PhoneLink.seek(ms)
        clockSet(ms.coerceAtLeast(0L), true)
        changed()
        return true
    }

    /** The same song in the module's words and Naghm's (the module may cut a long title). */
    fun sameSong(a: String, b: String): Boolean = SyncOrigin.sameTitle(a, b)

    // ------------------------------------------------------------------------------------------ phone calls
    /**
     * The same service holds the phone side (see phone/Calls): BTFeature.answerCall is 14, cancelCall 15 — which
     * declines a call that rings and ends one that is dialled or talked on. False when the service could not be told.
     */
    fun answerCall(): Boolean = transact(14) { }
    fun cancelCall(): Boolean = transact(15) { }

    /** The microphone in a call: BTFeature.setMute is 58 (DEV.md, "Facts about the firmware"). Not tried on the unit. */
    fun setCallMicMuted(on: Boolean): Boolean = transact(58) { it.writeInt(if (on) 1 else 0) }

    // the Phone screen's (phone/PhoneBook; DEV.md, "The Phone screen"). None of it tried on the unit.
    /** BTFeature.dial_BC. */
    fun dial(number: String): Boolean = transact(13) { it.writeString(number) }

    /** BTFeature.sendDTMF(char): a key of the call that goes on. */
    fun sendTone(key: Char): Boolean = transact(22) { it.writeInt(key.code) }

    /** getContact_CB, or loadContactFromPhone, which lets go of the names the service keeps and has them from the phone again. They come through the callback. */
    fun askContacts(fresh: Boolean): Boolean = transact(if (fresh) 62 else 25) { }

    /** isConnectHFP: a phone is linked for calls. */
    fun phoneLinked(): Boolean? = query(35)

    /** The address of the linked phone, the first thing in the BTDevice of getConnectDevice; null when it cannot be told. */
    fun phoneAddress(): String? {
        val b = service ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            b.transact(38, data, reply, 0)
            reply.readException()
            if (reply.readInt() == 0) null else reply.readString()?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    // ------------------------------------------------------------------------------------------ binder
    private val pimCallback = object : Binder() {
        init { attachInterface(null, CALLBACK) }
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) { reply?.writeString(CALLBACK); return true }
            return try {
                data.enforceInterface(CALLBACK)
                when (code) {
                    1 -> com.abdllh.aura.phone.PhoneBook.onContact(data.readString(), data.readString()) // onGetContact(name, number)
                    // (2, onGetCallLog, is not listened to: the log is never asked for, and must not be, see phone/PhoneKeeper)
                    3 -> { // onGetSMS(String sender, String content, int type)
                        val sender = data.readString()
                        val content = data.readString()
                        val type = data.readInt()
                        main.post { com.abdllh.aura.phone.BtMessages.onBinderSms(app, sender, content, type) }
                    }
                    4 -> { // onGetA2dpProgress(totalSec, posSec)
                        val total = data.readInt()
                        val pos = data.readInt()
                        main.post { progress(total, pos) }
                    }
                }
                reply?.writeNoException()
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, b: IBinder?) {
            binding = false
            service = b
            transact(TX_REGISTER_PIM, oneway = false) { it.writeStrongBinder(pimCallback) }
            val a2dp = query(TX_IS_A2DP)
            if (a2dp != null) connected = a2dp
            query(TX_IS_PLAYING)?.let { setPlaying(it) }
            transact(TX_QUERY_ID3) { }
            soundSoon()
            changed()
        }
        override fun onServiceDisconnected(name: ComponentName?) { service = null }
        override fun onBindingDied(name: ComponentName?) {
            service = null
            binding = false
            try { app?.unbindService(this) } catch (_: Throwable) { }
            main.postDelayed({ bind() }, 3000)
        }
    }

    private fun bind() {
        val c = app ?: return
        if (service != null || binding) return
        val i = Intent(ACTION_SERVICE).setPackage(PKG)
        try { c.startService(i) } catch (_: Throwable) { }
        binding = try { c.bindService(i, conn, Context.BIND_AUTO_CREATE) } catch (t: Throwable) { Log.w(TAG, "bind: $t"); false }
    }

    private fun query(code: Int): Boolean? {
        val b = service ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            b.transact(code, data, reply, 0)
            reply.readException()
            reply.readInt() != 0
        } catch (_: Throwable) {
            null
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    /**
     * A void call. One-way by default: the result is not needed, and the module's service does slow work (UART,
     * audio focus) before it would answer, which must not stall the screen. Calls to one binder keep their order.
     */
    private fun transact(code: Int, oneway: Boolean = true, write: (Parcel) -> Unit): Boolean {
        val b = service ?: run { bind(); return false }
        val data = Parcel.obtain()
        val reply = if (oneway) null else Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            write(data)
            b.transact(code, data, reply, if (oneway) IBinder.FLAG_ONEWAY else 0)
            reply?.readException()
            true
        } catch (t: Throwable) {
            Log.w(TAG, "transact $code: $t")
            if (!b.isBinderAlive) { service = null; bind() }
            false
        } finally {
            data.recycle(); reply?.recycle()
        }
    }
}
