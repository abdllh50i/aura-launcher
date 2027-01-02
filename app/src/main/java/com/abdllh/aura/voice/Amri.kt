package com.abdllh.aura.voice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.R
import com.abdllh.aura.media.MediaMonitor
import com.abdllh.aura.system.CarAudio
import com.abdllh.aura.system.Device
import com.abdllh.aura.system.Gear
import com.abdllh.aura.system.SystemProps
import com.abdllh.aura.util.LocaleHelper
import com.abdllh.aura.util.Prefs
import com.abdllh.aura.voice.VoiceLight.Hue
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

/**
 * The voice assistant. The owner says its name, the one of two that he chose ([CallName]; [AmriService] and [Hearing] listen for it on the unit itself, with nobody's voice to be learned first), or taps the microphone. A short
 * request in the same breath ("سندباد برّد", "غرندايزر قصّر الصوت") is understood by the ear too and done at once, without the internet. Anything else is written down by Android's speech recogniser (the Google app's, in Arabic: the
 * unit's firmware has none, the owner installs it from the Play Store): from the same sound where it reads it ([SpeechPipe]), else after a chime, from the microphone. [Command] tells what was asked; it is done
 * and answered with a line on screen ([AmriOverlay]), and in words where the answers are spoken. Music playing is paused while it listens and plays on afterwards.
 */
object Amri {
    private const val TAG = "AuraAmri"
    const val DEBUG_ACTION = "com.abdllh.aura.debug.AMRI" // emulator: --es say "ارفع الصوت الى 20" | --ez wake true
    /** "ودني ...": how long the internet's answer is waited for once the offline map has given one, and at most. */
    private const val PLACE_WAIT_MS = 2500L
    private const val PLACE_LIMIT_MS = 10_000L
    /** So many of the recogniser's guesses at a place's name are looked for. */
    private const val MOST_NAMES = 3
    /** A fault the card offers a way out of stays up for this long (ms). */
    private const val FAULT_MS = 6000
    /** How long a message read out may take, at most (ms). */
    private const val READ_MS = 6000L
    /** "كمان" goes on with what was done this long ago at most. */
    private const val STEP_MS = 120_000L
    /** A bigger number said of the air is a temperature. */
    private const val FAN_MOST = 8f
    /** A call is announced this long before it goes out: a tap on the card takes it back. */
    private const val CALL_MS = 1800L
    /** What was written down is whole when it has not changed for this long. */
    private const val STILL_MS = 650L
    /** A request that is done and not spoken about: the music comes back this long after. */
    private const val OVER_MS = 300L
    /** How long the recogniser may take for its answer once he has finished ([hurry]), and how long after the last of what it writes it is not done yet. */
    private const val ANSWER_MS = 2_500L
    private const val WRITES_MS = 900L
    /** So long talk without the name stands there, and is not taken back, until the assistant leaves it alone. */
    private const val STRANGE_MS = 500L
    private const val TRIES = 3
    /** SpeechRecognizer.ERROR_SERVER_DISCONNECTED (Android 12). */
    private const val SERVER_GONE = 11
    /** The chime in the cabin after it has ended. */
    private const val CHIME_ECHO_MS = 90
    /** So long at most to see whether a recogniser reads the sound it is given. */
    private const val PROBE_MS = 2500
    private const val READ_MS_PER_LETTER = 120L

    enum class State { IDLE, LISTENING, ANSWERING }

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    @Volatile var state = State.IDLE
        private set(v) {
            if (v == field) return
            field = v
            main.post { for (l in stateListeners) l() }
        }
    private val stateListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Told when [state] changes, on the main thread: the voice button's ring. */
    fun addStateListener(l: () -> Unit) { stateListeners.add(l) }
    fun removeStateListener(l: () -> Unit) { stateListeners.remove(l) }

    /** The voice's level, 0..1, while listening, as often as the recogniser tells (main thread). */
    @Volatile var onLevel: ((Float) -> Unit)? = null
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    /** The music this request paused, and which it was: that comes back ([WakeMusic]), nothing else starts. */
    private var paused: MediaMonitor.Paused? = null
    /** ...when a phone call came meanwhile, at its end. */
    private var afterCall: MediaMonitor.Paused? = null
    private var session = 0

    // ------------------------------------------------------------------------------------------ settings
    /** The name is listened for (once AMRI may use the microphone). On by default since 2.0.0-beta.23, whose ear needs no lessons; the old switch ("amriOn") belonged to the one that had to be taught. */
    var enabled: Boolean
        get() = Prefs.raw.getBoolean("amriName", true)
        set(v) { Prefs.raw.edit().putBoolean("amriName", v).apply(); app?.let { refresh(it) } }

    /** Answers are spoken (text to speech); otherwise only shown. Its switch went in 2.0.0-beta.3: as it was left (off on the owner's unit). */
    val spoken: Boolean get() = Prefs.raw.getBoolean("amriSpeak", true)

    /** What it is called. */
    var call: CallName
        get() = CallName.of(Prefs.raw.getString("amriCall", null))
        set(v) {
            if (v == call) return
            Prefs.raw.edit().putString("amriCall", v.key).apply()
            Hearing.retune()
            AmriService.renamed()
        }

    /** 0 strict, 1 normal, 2 relaxed: how sure of the name the ear must be ([CallName.limits]). */
    var sensitivity: Int
        get() = Prefs.raw.getInt("amriSens", 1)
        set(v) { Prefs.raw.edit().putInt("amriSens", v.coerceIn(0, 2)).apply(); Hearing.retune() }

    /** The microphone (an AudioDeviceInfo id; 0, or one that is gone: the system's choice). As it was left when its row went (2.0.0-beta.3). */
    val micId: Int get() = Prefs.raw.getInt("amriMic", 0)

    fun hasMicPermission(c: Context) = c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Is there a speech recogniser on this device (the Google app's once installed; none in the unit's firmware)? */
    fun canRecognize(c: Context) = try { SpeechRecognizer.isRecognitionAvailable(c) } catch (_: Throwable) { false }

    fun init(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        refresh(ctx)
        try {
            ctx.applicationContext.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val now = SystemClock.elapsedRealtime()
                    callUntil = when (i.action) {
                        "com.bt.ACTION_BT_END_CALL" -> 0L
                        "com.bt.ACTION_BT_BEGIN_CALL_ONLINE" -> now + 60 * 60_000L
                        else -> maxOf(callUntil, now + 2 * 60_000L) // ringing, dialling
                    }
                    if (callUntil > now && state == State.LISTENING) cancel(c)
                    AmriService.resumeMic() // off the microphone for the call, on again after it
                    if (callUntil == 0L) afterCall?.let { p ->
                        afterCall = null
                        // (the moment the player waits for its own music after a call)
                        main.postDelayed({ if (!somethingElsePlays(p)) MediaMonitor.playAgain(c.applicationContext, p) }, 1200L)
                    }
                }
            }, IntentFilter().apply {
                addAction("com.bt.ACTION_BT_INCOMING_CALL")
                addAction("com.bt.ACTION_BT_OUTGOING_NUMBER")
                addAction("com.bt.ACTION_BT_BEGIN_CALL_ONLINE")
                addAction("com.bt.ACTION_BT_END_CALL")
            })
        } catch (t: Throwable) {
            Log.w(TAG, "calls: $t")
        }
        if (BuildConfig.DEBUG) try {
            ctx.applicationContext.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    i.getStringExtra("say")?.let { written(LocaleHelper.wrap(c.applicationContext), listOf(it), simulated = true); return }
                    i.getStringExtra("card")?.let { debugCard(LocaleHelper.wrap(c.applicationContext), it, i.getStringExtra("text")); return }
                    if (i.getBooleanExtra("wake", false)) wake(c)
                    i.getStringExtra("call")?.let { call = CallName.of(it) } // what it is called from now on: --es call grendizer
                    // a recording (16 kHz mono WAV in the app's files) heard as if the microphone gave it: --es hear x.wav
                    i.getStringExtra("hear")?.let { f -> DebugWav.hear(c.applicationContext, f) }
                    if (i.getBooleanExtra("endwake", false)) cancel(c)
                    if (i.getBooleanExtra("miclevel", false)) DebugWav.micLevel(c.applicationContext)
                    // what the microphone gives the app: --es rec name --ei ms 10000 -> files/name.wav
                    i.getStringExtra("rec")?.let { name -> DebugWav.record(c.applicationContext, name, i.getIntExtra("ms", 10_000)) }
                }
            }, IntentFilter(DEBUG_ACTION))
        } catch (_: Throwable) { }
    }

    /** Can this unit hear the name at all ([Ear])? */
    fun canHearName(c: Context) = Hearing.able(c)

    /** Settings tries whether it hears its name ([com.abdllh.aura.settings.NameTest]): each time it does, [then] runs and nothing wakes; null: as always again. False: it does not listen now. */
    fun tryName(then: (() -> Unit)?): Boolean {
        if (then != null && !Hearing.running) return false
        trying = then
        return true
    }
    private var trying: (() -> Unit)? = null

    /** Starts or stops listening for the name to match the settings. */
    fun refresh(ctx: Context) {
        val c = ctx.applicationContext
        if (shouldRun(c)) AmriService.start(c) else AmriService.stop(c)
    }

    /**
     * Should the name be listened for: switched on, with the microphone, on a unit the ear runs on, and AMRI not
     * switched off (after repeated crashes the stock launcher is home again; a restarted service must not listen).
     */
    fun shouldRun(ctx: Context): Boolean {
        val c = ctx.applicationContext
        return enabled && hasMicPermission(c) && Hearing.able(c) && SystemProps.get(Device.DISABLED_PROP) != "1"
    }

    // ------------------------------------------------------------------------------------------ when not
    /**
     * A phone call through the unit's own Bluetooth module (com.bt.*; the Android audio mode does not change for those
     * calls on this firmware, the music player knows them the same way): no assistant and no listening for its name
     * (who talks to somebody else is not calling it). Until the call ends, or at most two minutes of ringing or an hour of talking
     * should the end never be announced.
     */
    @Volatile private var callUntil = 0L
    val inCall: Boolean get() = SystemClock.elapsedRealtime() < callUntil

    /** Reversing: the camera is on the screen, and nothing may cover it. */
    val reversing: Boolean get() = Gear.current == Gear.Pos.R

    // ------------------------------------------------------------------------------------------ a request
    private var wokeAt = 0L
    /** This session was woken by its name, not by a finger on the microphone. */
    private var byName = false
    /** ...and nobody has shown yet whether it was meant. */
    private var unjudged: WakeDiary.Wake? = null
    /** Somebody has started speaking to this session. */
    @Volatile private var speechBegun = false
    /** The ear has said what came after the name. */
    private var followed = false
    /** What played when the assistant was called, before it paused the music ("what's playing" answers about it). */
    private var playingAtWake: com.abdllh.aura.media.NowPlaying? = null
    /** The recogniser has the microphone: the ear is off it ([AmriService]). */
    @Volatile var micGiven = false
        private set

    /** The microphone tapped (the home screen's button, Settings): listen for a request. */
    fun wake(ctx: Context) = begin(ctx, named = false)

    private fun begin(ctx: Context, named: Boolean) {
        val c = LocaleHelper.wrap(ctx.applicationContext) // the app's language, also for the answers
        // called while it still answers: it stops, and listens
        if (state == State.ANSWERING && !inCall && !reversing && (saying || !named)) drop()
        if (state != State.IDLE || inCall || reversing) { if (named && state == State.IDLE) Hearing.forName(); return }
        if (!hasMicPermission(c)) {
            AmriOverlay.show(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_no_permission, c.getString(call.label)), FAULT_MS, actions = settingsChip(c))
            return
        }
        state = State.LISTENING
        val s = ++session
        byName = named
        followed = false
        asked = 0
        again = 0
        bare = false
        unjudged = if (named) WakeDiary.Wake(Hearing.score, call) else null
        speechBegun = false
        wokeAt = SystemClock.elapsedRealtime()
        playingAtWake = MediaMonitor.current
        calling++ // (a call it has just announced waits for what he says now)
        // (what the request before this one paused is still to play on after this one)
        paused = MediaMonitor.pauseNow(c) ?: paused
        AmriOverlay.show(c, AmriOverlay.Mode.LISTEN, c.getString(R.string.amri_listening))
        if (!named) { ask(c, s); return }
        VoiceTurn.take(VoiceTurn.Who.AMRI)
        // the ear says what comes next ([heard]); should it not, the chime does not wait for it
        main.postDelayed({ if (session == s && state == State.LISTENING && !followed) ask(c, s) }, 1200L)
    }

    /** It is saying its answer now. */
    private var saying = false

    /** Whatever it was at, answering: no more of it. What it paused stays paused. */
    private fun drop() {
        if (placeSearching) { placeSearching = false; placeSearch++ }
        session++
        saying = false
        try { tts?.stop() } catch (_: Throwable) { }
        AmriOverlay.endAsk()
        state = State.IDLE
    }

    /** What the ear has heard (main thread). */
    internal fun heard(e: EarRules.Event) {
        val ctx = app ?: return
        if (e == EarRules.Event.Name) {
            Log.i(TAG, "the name: %.1f".format(Locale.ROOT, Hearing.score))
            trying?.let { it(); Hearing.forName(); return }
            begin(ctx, named = true)
            return
        }
        if (state != State.LISTENING) return
        val c = LocaleHelper.wrap(ctx)
        val s = session
        followed = true
        when (e) {
            // in one breath: who can write down what was said gets it from the name on; the ear listens along, and may know it first
            EarRules.Event.GoesOn -> {
                speechBegun = true
                if (recognizer == null && canRecognize(c) && online(c) && SpeechPipe.known(c) == true) listen(c, s, SpeechPipe().also { Hearing.into(it, named = true) })
            }
            EarRules.Event.Silence -> ask(c, s)
            is EarRules.Event.Ask -> {
                speechBegun = true
                Log.i(TAG, "the ear: ${e.which}")
                release()
                act(c, listOf(EarRules.LOCAL[e.which]), null)
            }
            EarRules.Event.Ended -> {
                speechBegun = true
                val p = pipe
                when {
                    p != null -> { p.end(); AmriOverlay.waiting(); hurry(c, s, p) }
                    recognizer != null -> {}
                    // he spoke on after the name, and only the recogniser would know what it was: once more, after the chime (without the internet that would end the same way)
                    asked == 0 && online(c) -> ask(c, s)
                    // (nobody else to ask: what the ear made of it changes nothing, and says how things stand)
                    Hearing.doubted != null -> { val k = Hearing.doubted!!; release(); act(c, listOf(k), null) }
                    else -> finish(c, AmriOverlay.Mode.ERROR, c.getString(if (online(c)) R.string.amri_not_understood else R.string.amri_offline_short), null)
                }
            }
            // nobody spoke after the chime. A wake by the name was a mistake, then: everything as it was, without a word
            EarRules.Event.Nothing -> if (byName) leave(c, "nothing said") else { release(); finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_not_heard), null) }
            EarRules.Event.Name -> {}
        }
    }

    /** Called by its name, as the ear thinks, and it is not sure: what the recogniser makes of the same sound decides then. */
    private val doubtful: Boolean get() = byName && !Hearing.sure

    /** Nobody called it: everything as it was, without a word. */
    private fun leave(c: Context, why: String) {
        unmeant(c, why)
        session++
        release()
        AmriOverlay.hide()
        requestOver(c, null)
    }

    /** How often this session has sounded the chime. */
    private var asked = 0

    /** The chime, and then the request: written down by the recogniser where there is one and the internet, else by the ear alone, which knows the short ones. */
    private fun ask(c: Context, s: Int) {
        asked++
        AmriOverlay.show(c, AmriOverlay.Mode.LISTEN, c.getString(R.string.amri_listening))
        // (a navigation prompt being said ends first: its words must not reach the recogniser)
        VoiceTurn.whenFree(VoiceTurn.Who.AMRI) {
            if (session != s || state != State.LISTENING) return@whenFree
            val google = canRecognize(c)
            when {
                google && online(c) -> if (Hearing.able(c) && SpeechPipe.known(c) != false) piped(c, s) else given(c, s)
                Hearing.able(c) -> byEar(c, s)
                !google -> finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_no_recognizer), null)
                else -> finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_offline_none, c.getString(call.label)), null)
            }
        }
    }

    /** The ear on the microphone for this request: it is there already while the name is listened for. */
    private fun ears(c: Context, s: Int): Boolean {
        if (!Hearing.running) Hearing.start(c, AmriService.device(c, micId), onStarted = {}) { err ->
            Log.w(TAG, "the ear: $err")
            if (session == s && state == State.LISTENING) { release(); finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_not_heard), null) }
        }
        return Hearing.running
    }

    /** Without the internet, or a recogniser: the short requests. */
    private fun byEar(c: Context, s: Int) {
        if (!ears(c, s)) return
        Hearing.forRequest(Chime.MS + CHIME_ECHO_MS)
        Chime.play { }
        main.postDelayed({
            if (session == s && state == State.LISTENING && recognizer == null) {
                if (!speechBegun) unmeant(c, "nothing said")
                finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_not_heard), null)
            }
        }, 8_000L)
    }

    /** The recogniser reads what the ear hears. The first time with a version of it: does it? The chime waits until that is known, so nothing said is lost either way. */
    private fun piped(c: Context, s: Int) {
        if (!ears(c, s)) return
        val p = SpeechPipe()
        if (SpeechPipe.known(c) == true) {
            Hearing.forRequest(Chime.MS + CHIME_ECHO_MS)
            Hearing.into(p, named = false)
            listen(c, s, p)
            Chime.play { }
            return
        }
        Hearing.forRequest(PROBE_MS)
        Hearing.into(p, named = false)
        listen(c, s, p)
        val from = SystemClock.elapsedRealtime()
        main.postDelayed(object : Runnable {
            override fun run() {
                if (session != s || state != State.LISTENING || pipe !== p) return
                val now = SystemClock.elapsedRealtime()
                when {
                    p.beingRead() -> { Hearing.forRequest(Chime.MS + CHIME_ECHO_MS); Chime.play { } }
                    (readyAt > from && now - readyAt > 400L) || now - from > PROBE_MS -> {
                        SpeechPipe.learnt(c, false)
                        release()
                        given(c, s)
                    }
                    else -> main.postDelayed(this, 50L)
                }
            }
        }, 50L)
    }

    /** The recogniser gets the microphone. The chime ends about when it is ready to hear: what is said after it is heard from its first letter. */
    private fun given(c: Context, s: Int) {
        micGiven = true
        Hearing.stop()
        listen(c, s, null)
        main.postDelayed({ if (session == s && state == State.LISTENING) Chime.play { } }, (readyMs - Chime.MS).coerceAtLeast(0L))
    }

    /** Another source plays by now: what [p] paused does not take the speakers from it. (A broadcast counts only if it said it plays: [com.abdllh.aura.media.NowPlayingRule.broadcastPlaying].) */
    private fun somethingElsePlays(p: MediaMonitor.Paused) = MediaMonitor.current?.let { it.playing && it.sourcePkg != p.source } == true

    /** Is there internet now (a validated network that the car's Wi-Fi watchdog does not know to be down)? */
    private fun online(c: Context): Boolean = try {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true &&
            com.abdllh.aura.system.WifiKeeper.state != com.abdllh.aura.system.WifiKeeper.State.OFFLINE
    } catch (_: Throwable) {
        true
    }

    /** The owner did not mean the wake (nothing was asked, he tapped it away, he said "خلاص"): the ear is harder of hearing for a while ([WakeGuard]). Once a session, wakes by the name only. */
    private fun unmeant(c: Context, why: String) {
        val w = unjudged ?: return
        unjudged = null
        Log.i(TAG, "wake not meant ($why)")
        Hearing.unmeant()
        WakeDiary.keep(w, false)
    }

    /** The owner meant it: a request followed, and was done. */
    private fun meant(c: Context) {
        val w = unjudged ?: return
        unjudged = null
        Hearing.meant()
        WakeDiary.keep(w, true)
    }

    /**
     * The recogniser to ask: the Google app's when it is there; else the one the system names (a head unit's setting
     * may be unset, or name an engine that is gone); else any there is (Speech Services by Google may bring one).
     */
    private fun recognizerService(c: Context): ComponentName? = try {
        val all = c.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        val named = android.provider.Settings.Secure.getString(c.contentResolver, "voice_recognition_service")
            ?.let { ComponentName.unflattenFromString(it) }
        all.firstOrNull { it.packageName == VoiceSetup.GOOGLE_APP } ?: named?.takeIf { it in all } ?: all.firstOrNull()
    } catch (_: Throwable) {
        null
    }

    /** What the recogniser reads the request from; null: it has the microphone, or nobody is asked. */
    private var pipe: SpeechPipe? = null
    /** When the recogniser last said that it was ready to hear, and how long it takes until then (ms, learned as it goes). */
    private var readyAt = 0L
    private var readyMs = 350L
    /** Counts what the recogniser has written so far, to know when it has stood still; what that is, and when it came. */
    private var partial = 0
    private var soFar: String? = null
    private var soFarAt = 0L

    /**
     * He has finished, and the recogniser has it all: its answer takes a second. Should none come (a weak net), what it wrote so far counts; if that is nothing, it gets the same sound once more; and then it
     * is the internet.
     */
    private fun hurry(c: Context, s: Int, p: SpeechPipe) {
        main.postDelayed(object : Runnable {
            override fun run() {
                if (session != s || state != State.LISTENING || pipe !== p) return
                val text = soFar
                val still = SystemClock.elapsedRealtime() - soFarAt
                if (text != null && still < WRITES_MS) { main.postDelayed(this, WRITES_MS - still); return }
                Log.i(TAG, "the recogniser does not answer")
                if (text == null && again < TRIES) {
                    again = TRIES
                    val q = Hearing.again(p)
                    onceMore(c, s, q) { hurry(c, s, q) }
                    return
                }
                release()
                if (text != null) written(c, listOf(text), simulated = false, named = p.named > 0) else finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_no_network), null)
            }
        }, ANSWER_MS)
    }

    /** The next try, on [q], the same sound: the recogniser that was just let go needs a moment before another can be had (asked at once, its service is "gone"). */
    private fun onceMore(c: Context, s: Int, q: SpeechPipe?, then: () -> Unit = {}) {
        release()
        pipe = q
        main.postDelayed({ if (session == s && state == State.LISTENING && recognizer == null) { listen(c, s, q); then() } else q?.close() }, 250L)
    }

    /** The recogniser on this request: it reads [p]; without one it listens to the microphone itself. */
    private fun listen(c: Context, s: Int, p: SpeechPipe?) {
        val r = try { SpeechRecognizer.createSpeechRecognizer(c, recognizerService(c)) } catch (t: Throwable) {
            finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_no_recognizer), null); return
        }
        recognizer = r
        pipe = p
        soFar = null
        val began = SystemClock.elapsedRealtime()
        r.setRecognitionListener(object : RecognitionListener {
            /** Since when what it writes is other people's talk. */
            private var strange = 0L

            /** He spoke, and it could write nothing: the name before it is no word to every recogniser. Once more, from after the name. */
            private fun unnamed(): Boolean {
                if (p == null || p.named == 0 || !speechBegun || state != State.LISTENING || again >= TRIES) return false
                again = TRIES
                bare = true
                Log.i(TAG, "once more, without the name")
                val q = Hearing.again(p, unnamed = true)
                onceMore(c, s, q) { if (q.over) hurry(c, s, q) }
                return true
            }

            override fun onReadyForSpeech(params: Bundle?) {
                readyAt = SystemClock.elapsedRealtime()
                if (p == null) readyMs = (readyMs * 2 + (readyAt - began).coerceIn(50L, 1500L)) / 3
            }
            override fun onBeginningOfSpeech() { if (p == null) speechBegun = true }
            override fun onRmsChanged(rmsdB: Float) { if (p == null) AmriOverlay.level(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { AmriOverlay.level(0f) }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(b: Bundle?) {
                val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank() || session != s || state != State.LISTENING) return
                if (BuildConfig.DEBUG) Log.d(TAG, "so far: $text")
                soFar = text
                soFarAt = SystemClock.elapsedRealtime()
                // it has the name's own sound too, and the talk goes on without one: a second opinion, and the better one
                val asks = doubtful && p != null && p.named > 0
                if (!asks || !Command.talk(text)) strange = 0L
                else if (strange == 0L) strange = soFarAt
                else if (soFarAt - strange > STRANGE_MS) { leave(c, "no name in it"); return }
                // (talk that the name is not in is not the card's to show)
                if (!asks || Command.called(listOf(text))) Command.withoutName(text).let { if (it.isNotEmpty()) AmriOverlay.text(it) }
                // a whole request that has stood still for a moment: nothing more is coming, and the recogniser takes a second to say so
                val n = ++partial
                val cmds = if (' ' in text.trim()) Command.parseAll(listOf(text)) else emptyList()
                val talk = p != null && p.named > 0 && (if (asks) Command.strange(listOf(text)) else Command.passing(listOf(text)))
                if (cmds.isNotEmpty() && cmds.all { it.closed } && !talk) main.postDelayed({
                    if (n == partial && session == s && state == State.LISTENING && !Hearing.speech && EarRules.enough(Command.withoutName(text), Hearing.talked)) {
                        Log.i(TAG, "heard so far, and no more: ${forLog(cmds, text)}")
                        release()
                        act(c, cmds, text)
                    }
                }, STILL_MS)
            }
            override fun onResults(b: Bundle?) {
                if (session != s) return
                // (some end with an empty line after they wrote the sentence: what stood there last counts)
                val guesses = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }.ifEmpty { listOfNotNull(soFar) }
                if (p != null && guesses.any { it.isNotBlank() }) { deafPipes = 0; if (SpeechPipe.known(c) != true) SpeechPipe.learnt(c, true) }
                if (guesses.isEmpty() && unnamed()) return
                release()
                written(c, guesses, simulated = false, named = p != null && p.named > 0)
            }
            override fun onError(error: Int) {
                if (session != s) return
                Log.i(TAG, "recogniser error $error${if (p != null) " (given the sound)" else ""}")
                // still busy with the one before, or just coming up: a moment, and once more, from the first word
                if (state == State.LISTENING && (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SERVER_GONE) && SystemClock.elapsedRealtime() - began < 1_500L && again < TRIES) {
                    again++
                    onceMore(c, s, p?.let { Hearing.again(it) })
                    return
                }
                if (error == SpeechRecognizer.ERROR_NO_MATCH && unnamed()) return
                release()
                if (state != State.LISTENING) return
                val nothing = error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH
                // it was given the sound, and could not use it: the microphone then, from now on if it goes on like that (a film or a song taken for the name says nothing about that, nor does a service that
                // was not there)
                if (p != null && !(nothing && !speechBegun)) {
                    val refused = error == SpeechRecognizer.ERROR_AUDIO || error == SpeechRecognizer.ERROR_CLIENT
                    if ((refused || !doubtful) && error != SERVER_GONE && (SpeechPipe.known(c) != true || ++deafPipes >= 3)) { deafPipes = 0; SpeechPipe.learnt(c, false) }
                    if (refused) { ask(c, s); return }
                }
                // no internet after all: the short requests, by the ear
                val net = error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT || error == SpeechRecognizer.ERROR_SERVER
                if (net && Hearing.able(c)) {
                    micGiven = false
                    AmriOverlay.show(c, AmriOverlay.Mode.LISTEN, c.getString(R.string.amri_offline_again))
                    byEar(c, s)
                    return
                }
                // not a word of it, with the name or without: a film, a song (who answered the chime is told that he was not understood)
                if (doubtful && (nothing && (p != null || !speechBegun) || error == SERVER_GONE && bare)) { leave(c, "nothing to write"); return }
                // nothing said after the chime: the wake was probably not meant
                if (nothing) unmeant(c, "recogniser $error")
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> R.string.amri_no_network
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> if (speechBegun) R.string.amri_not_understood else R.string.amri_not_heard
                    // the recogniser's own app without the microphone (AMRI has it: it got this far)
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.amri_recognizer_no_mic
                    else -> R.string.amri_not_heard
                }
                finish(c, AmriOverlay.Mode.ERROR, c.getString(msg), null, actions = if (msg == R.string.amri_recognizer_no_mic) settingsChip(c) else emptyList())
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-SA")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, c.packageName)
        }
        try { r.startListening(p?.into(i) ?: i) } catch (t: Throwable) {
            release()
            finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_no_recognizer), null)
            return
        }
        // a recogniser that never answers must not keep the assistant (and the music) waiting
        main.postDelayed({
            // (the recogniser still listening: not when it gave way to the ear)
            if (session == s && state == State.LISTENING && recognizer === r) {
                release()
                if (!speechBegun) unmeant(c, "no answer in 15 s")
                finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_not_heard), null)
            }
        }, 15_000L)
    }

    /** How often this session has had to ask a recogniser that was not ready yet. */
    private var again = 0
    /** ...and it has been asked once more, for what came after the name alone. */
    private var bare = false

    /** Requests one after another that were given to the recogniser as sound, were spoken, and came to nothing. */
    private var deafPipes = 0

    /**
     * Stop listening (or just take the answer away): the owner tapped the pill ([byOwner]), or a call came. A tap within
     * a few seconds of a wake by voice says it was not meant.
     */
    fun cancel(ctx: Context, byOwner: Boolean = false) {
        val c = LocaleHelper.wrap(ctx.applicationContext)
        calling++ // (a call that was announced does not go out)
        if (state == State.LISTENING) {
            if (byOwner && SystemClock.elapsedRealtime() - wokeAt < 6_000L) unmeant(c, "tapped away")
            session++
            release()
            finish(c, AmriOverlay.Mode.DONE, c.getString(R.string.amri_cancel), null, speak = false, cmd = Command.Cancel)
        } else if (placeSearching) {
            // a place still being looked for ("ودني ..."): nothing starts now, and the answer it waited for is this one
            placeSearching = false
            placeSearch++
            session++
            finish(c, AmriOverlay.Mode.DONE, c.getString(R.string.amri_cancel), null, speak = false, cmd = Command.Cancel)
        } else {
            try { if (saying) tts?.stop() } catch (_: Throwable) { } // (and [requestOver] comes as after any answer)
            com.abdllh.aura.link.PlaceInbox.dropVoice()
            AmriOverlay.endAsk()
            AmriOverlay.hide()
        }
    }

    /**
     * `اسمعها` on a message: said in Amri's voice, the music waiting for it as for any answer. Nothing shows on the voice card: a moving car shows no message's words. Not while it is busy with a
     * request, nor in a call.
     */
    fun readOut(ctx: Context, text: String) {
        val c = LocaleHelper.wrap(ctx.applicationContext)
        if (state != State.IDLE || inCall) return
        state = State.ANSWERING
        val s = ++session
        unjudged = null
        byName = false
        Hearing.rest() // (its own voice is nobody calling)
        paused = MediaMonitor.pauseNow(c)
        var ended = false
        val done = {
            if (!ended && session == s) {
                ended = true
                requestOver(c, null)
            }
        }
        val limit = READ_MS + READ_MS_PER_LETTER * text.length
        VoiceTurn.whenFree(VoiceTurn.Who.AMRI) { if (session == s && state == State.ANSWERING) say(c, text, limit, done) else done() }
        main.postDelayed({ done() }, limit + 2_000L) // (a voice that never finishes must not leave it deaf)
    }

    /** What the card offers when the microphone or the recogniser is the fault. */
    private fun settingsChip(c: Context) = listOf(AmriOverlay.Action(c.getString(R.string.dock_settings), primary = false) {
        com.abdllh.aura.home.Screens.settings(c, com.abdllh.aura.settings.SettingsActivity.PAGE_VOICE)
    })

    /** Debug builds: a state of the card in the mockups' words, --es card listen|hear|look|answer|go|yesno|error|long [--es text "..."]. */
    private fun debugCard(c: Context, what: String, text: String?) {
        fun words(ar: String, en: String) = text ?: if (arabic) ar else en
        when (what) {
            "listen" -> AmriOverlay.show(c, AmriOverlay.Mode.LISTEN, c.getString(R.string.amri_listening))
            "hear" -> AmriOverlay.show(c, AmriOverlay.Mode.LISTEN, words("ودني كورنيش الدمام", "Take me to Dammam Corniche"))
            "look" -> AmriOverlay.show(c, AmriOverlay.Mode.WAIT, c.getString(R.string.amri_song_looking, words("كورنيش الدمام", "Dammam Corniche")))
            "answer" -> AmriOverlay.show(c, AmriOverlay.Mode.DONE, words("الساعة 7:20", "It is 7:20"), 6000, tile = tile(c, Command.Time, AmriOverlay.Mode.DONE, ""))
            "air" -> AmriOverlay.show(c, AmriOverlay.Mode.DONE, c.getString(R.string.amri_air_colder), 6000, tile = tile(c, Command.Air(Command.AirAsk.COLDER), AmriOverlay.Mode.DONE, ""))
            "what" -> AmriOverlay.show(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_not_understood), 6000, tile = tile(c, null, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_not_understood)))
            "go" -> AmriOverlay.ask(c, words("كورنيش الدمام · 21.8 كم", "Dammam Corniche · 21.8 km"), listOf(AmriOverlay.Action(c.getString(R.string.amri_go), R.drawable.ic_nav) { }), 20_000L, onTimeout = null)
            "yesno" -> AmriOverlay.ask(c, words("تبدّل رحلتك؟", "Change your trip?"), listOf(AmriOverlay.Action(c.getString(R.string.link_replace)) { }, AmriOverlay.Action(c.getString(R.string.link_keep), primary = false) { }), 20_000L, onTimeout = null)
            "error" -> AmriOverlay.show(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_recognizer_no_mic), 20_000, actions = settingsChip(c))
            "long" -> AmriOverlay.show(c, AmriOverlay.Mode.DONE, c.getString(R.string.amri_offline_none, c.getString(call.label)), 20_000)
            else -> { AmriOverlay.endAsk(); AmriOverlay.hide() }
        }
    }

    /**
     * A turn prompt that cannot wait, while the assistant holds the car's voice. False wakes on bumps are common, and a wake holds the
     * voice for up to 15 s, half a kilometre at motorway speed, in which an exit would pass unspoken: a wake by voice that nobody has
     * spoken into gives way, as not meant. Not once he is speaking, and not a tap on the microphone. True when the voice is free now.
     */
    fun giveWayToPrompt(): Boolean {
        val c = app ?: return false
        if (!WakeTurn.givesWay(state == State.LISTENING, byName, speechBegun, SystemClock.elapsedRealtime() - wokeAt)) return false
        Log.i(TAG, "a turn prompt comes first: nothing was said to this wake")
        val w = LocaleHelper.wrap(c)
        leave(w, "a turn prompt")
        return true
    }

    private fun release() {
        partial++
        pipe?.close()
        pipe = null
        val r = recognizer ?: return
        recognizer = null
        try { r.cancel() } catch (_: Throwable) { }
        try { r.destroy() } catch (_: Throwable) { }
    }

    /** What the recogniser has written: its guesses, the best first (or, in debug builds, a typed request); [named]: of a sound with the name in it. */
    private fun written(c: Context, guesses: List<String>, simulated: Boolean, named: Boolean = false) {
        Log.i(TAG, "heard: ${forLog(Command.parseAll(guesses), guesses)}")
        if (simulated && state == State.IDLE) { state = State.LISTENING; session++; byName = false; unjudged = null; VoiceTurn.take(VoiceTurn.Who.AMRI) }
        val said = guesses.firstOrNull().orEmpty()
        // only called again: he still waits to be asked
        if (!simulated && asked < 2 && Command.onlyName(guesses)) { ask(c, session); return }
        val cmds = Command.parseAll(guesses)
        if (named && (if (doubtful) Command.strange(guesses) else Command.passing(guesses))) { leave(c, "no name in it"); return }
        if (cmds.isEmpty()) {
            finish(c, AmriOverlay.Mode.ERROR, c.getString(R.string.amri_not_understood), said.ifBlank { null })
            return
        }
        otherNames = if (cmds.any { it is Command.SearchPlace }) guesses.mapNotNull { (Command.parse(it) as? Command.SearchPlace)?.query } else emptyList()
        act(c, cmds, said)
    }

    /** What of a request may be in the log: of a call only that it was one, not whom. */
    private fun forLog(cmds: List<Command>, words: Any): Any = if (!BuildConfig.DEBUG && cmds.any { it is Command.Call }) "a call" else words

    /** Does what was asked, one thing or several, and answers it; [said]: as it was written down. */
    private fun act(c: Context, cmds: List<Command>, said: String?) {
        state = State.ANSWERING
        Hearing.rest()
        // (a music it stops or changes counts for all of them: [requestOver])
        val cmd = cmds.firstOrNull { it == Command.Pause || it == Command.Mute } ?: cmds.last()
        // "خلاص" right after the chime: called by mistake; any other request: meant
        if (cmd == Command.Cancel) unmeant(c, "cancelled") else meant(c)
        val answer = if (cmds.size == 1) run(c, cmds[0]) else together(cmds.map { run(c, it) })
        val what = cmds.joinToString(" + ") { k -> k.toString().let { if ('@' in it) k::class.java.simpleName else it } } // (a data class says its values)
        Log.i(TAG, "request ${forLog(cmds, "$what -> ${answer.text}")}")
        val later = answer.later
        if (later == null) {
            finish(c, if (answer.error) AmriOverlay.Mode.ERROR else AmriOverlay.Mode.DONE, answer.text, said, answer.speak, cmd)
            return
        }
        // an answer that takes a moment (a search on the internet): its first words meanwhile, the answer when it comes
        val s = session
        AmriOverlay.show(c, AmriOverlay.Mode.WAIT, answer.text)
        var given = false
        val give = { a: Answer ->
            if (!given && session == s) {
                given = true
                Log.i(TAG, "request ${forLog(cmds, "$what -> ${a.text}")}")
                finish(c, if (a.error) AmriOverlay.Mode.ERROR else AmriOverlay.Mode.DONE, a.text, said, a.speak, cmd)
            }
        }
        main.postDelayed({ give(Answer(c.getString(R.string.amri_slow), error = true)) }, 12_000L)
        later { a -> main.post { give(a) } }
    }

    /**
     * What to show and say. [error]: shown as a failure (and not said). [later]: the answer comes later (searches
     * on the internet); [text] is shown meanwhile and [later] is given what to answer when it is known.
     */
    private class Answer(val text: String, val speak: Boolean = true, val error: Boolean = false,
                         val later: (((Answer) -> Unit) -> Unit)? = null)

    /** Several answers as one, in the order they were asked for; what takes a moment one after the other, so that "شغّل المكيف ونزّل الحرارة" is done in that order too. */
    private fun together(all: List<Answer>): Answer {
        fun whole(of: List<Answer>, later: (((Answer) -> Unit) -> Unit)? = null) = Answer(of.map { it.text }.distinct().joinToString(" · "), of.any { it.speak }, of.all { it.error }, later)
        if (all.none { it.later != null }) return whole(all)
        return whole(all) { give ->
            val done = all.toMutableList()
            fun on(i: Int) {
                val wait = (all.getOrNull(i) ?: return give(whole(done))).later ?: return on(i + 1)
                var given = false
                wait { a -> main.post { if (!given) { given = true; done[i] = a; on(i + 1) } } }
            }
            on(0)
        }
    }

    /** Does [cmd]; the answer to show (and to say). */
    private fun run(c: Context, cmd: Command): Answer {
        fun s(id: Int, vararg a: Any) = digits(c, id, *a)
        if (cmd is Command.Air && turned(cmd.ask, true) != turned(cmd.ask, false) || cmd is Command.VolumeStep || cmd is Command.Brightness && cmd.level == null) { lastStep = cmd; lastStepAt = SystemClock.elapsedRealtime() }
        if (cmd is Command.Air || cmd is Command.VolumeStep || cmd is Command.VolumeSet || cmd is Command.Brightness) { lastThing = cmd; lastThingAt = SystemClock.elapsedRealtime() }
        return when (cmd) {
            Command.Next -> { media(c, MediaMonitor.Key.NEXT); Answer(s(R.string.amri_next)) }
            Command.Previous -> { media(c, MediaMonitor.Key.PREV); Answer(s(R.string.amri_previous)) }
            Command.Pause -> { paused = null; Answer(s(R.string.amri_paused)) } // paused when it started listening
            Command.Play -> {
                val p = paused
                when {
                    p != null -> { paused = null; MediaMonitor.playAgain(c, p) }
                    MediaMonitor.current?.playing == true -> {}
                    MediaMonitor.playable -> MediaMonitor.play(c)
                    else -> openMusic(c, false)
                }
                Answer(s(R.string.amri_playing))
            }
            // on the level's scale, 0..50 on his unit: above the firmware's 40 the boost (CarAudio.level)
            is Command.VolumeStep -> {
                CarAudio.setMuted(false)
                Answer(s(R.string.amri_volume_now, CarAudio.stepLevel(if (cmd.up) cmd.by else -cmd.by)))
            }
            is Command.VolumeSet -> {
                CarAudio.setMuted(false)
                Answer(s(R.string.amri_volume_now, CarAudio.setLevel(cmd.level)))
            }
            Command.VolumeMax -> { CarAudio.setMuted(false); CarAudio.setLevel(CarAudio.maxLevel()); Answer(s(R.string.amri_volume_max)) }
            Command.Mute -> { CarAudio.setMuted(true); Answer(s(R.string.amri_muted), speak = false) }
            Command.Unmute -> { CarAudio.setMuted(false); Answer(s(R.string.amri_unmuted)) }
            Command.OpenMusic -> { openMusic(c, false); Answer(s(R.string.amri_music)) }
            Command.BluetoothMusic -> { openMusic(c, true); Answer(s(R.string.amri_bt_music)) }
            Command.OpenMaps -> { com.abdllh.aura.home.Actions.nav(c); Answer(s(R.string.amri_maps)) }
            is Command.Navigate -> {
                com.abdllh.aura.home.Screens.mapsGo(c, if (cmd.home) "home" else "work")
                Answer(s(if (cmd.home) R.string.amri_go_home else R.string.amri_go_work))
            }
            Command.HomeScreen -> {
                com.abdllh.aura.home.Screens.home(c, "voice")
                Answer(s(R.string.amri_home_screen), speak = false)
            }
            Command.Time -> {
                val now = Calendar.getInstance()
                Answer(s(R.string.amri_time, now.get(Calendar.HOUR).let { if (it == 0) 12 else it }, now.get(Calendar.MINUTE)))
            }
            Command.Cancel -> Answer(s(R.string.amri_cancel), speak = false)
            Command.NowPlaying -> {
                // what played when it was called (the pause since may have handed the screen to an older source)
                val np = (playingAtWake ?: MediaMonitor.current)?.takeIf { it.title.isNotBlank() }
                when {
                    np == null -> Answer(s(R.string.amri_nothing_playing), error = true)
                    np.artist.isBlank() -> Answer(s(R.string.amri_now_playing_title, np.title))
                    else -> Answer(s(R.string.amri_now_playing, np.title, np.artist))
                }
            }
            Command.Eta -> eta(c)
            Command.Date -> Answer(s(R.string.amri_date, today()))
            is Command.Brightness -> brightness(c, cmd)
            Command.ScreenOn -> { com.abdllh.aura.home.Actions.screenOn(c); Answer(s(R.string.amri_cancel), speak = false) }
            Command.ScreenOff -> { com.abdllh.aura.home.Actions.screenOff(c); Answer(s(R.string.amri_cancel), speak = false) }
            is Command.Nearby -> nearby(c, cmd.place, cmd.go)
            is Command.SearchPlace -> searchPlace(c, cmd)
            Command.StopTrip -> {
                if (com.abdllh.aura.link.PlaceInbox.stop("voice")) Answer(s(R.string.amri_trip_stopped))
                else Answer(s(R.string.amri_eta_none), error = true)
            }
            is Command.OpenApp -> openApp(c, cmd.name)
            is Command.PlaySong -> playSong(c, cmd.query)
            Command.Thanks -> Answer(s(R.string.amri_thanks))
            is Command.Hello -> Answer(s(cmd.how.answer))
            Command.Who -> Answer(c.getString(R.string.amri_who, c.getString(call.label)))
            is Command.Air -> air(c, cmd)
            is Command.Call -> call(c, cmd.who)
            is Command.PrayerTime -> prayer(c, cmd.which)
            Command.Speed -> com.abdllh.aura.system.CarSpeed.shown.let { if (it == null) Answer(s(R.string.amri_speed_none), error = true) else Answer(s(R.string.amri_speed, it)) }
            Command.Fuel -> com.abdllh.aura.car.CarNews.fuel(com.abdllh.aura.system.CarLink.fuel).let { if (it == null) Answer(s(R.string.amri_fuel_none), error = true) else Answer(s(R.string.amri_fuel, it)) }
            Command.Doors -> com.abdllh.aura.system.CarLink.open.let {
                if (it == null) Answer(s(R.string.amri_doors_none), error = true) else Answer(com.abdllh.aura.car.CarNews.open(c, it) ?: s(R.string.amri_doors_shut))
            }
            is Command.DayNight -> {
                Prefs.theme = when (cmd.dark) { true -> com.abdllh.aura.ui.Theme.DARK; false -> com.abdllh.aura.ui.Theme.LIGHT; null -> com.abdllh.aura.ui.Theme.AUTO }
                com.abdllh.aura.home.HomeActivity.current?.let { if (it.panels.top.recolours) com.abdllh.aura.ui.ThemeSwap.run(it) else it.panels.top.onLook() }
                Answer(s(when (cmd.dark) { true -> R.string.amri_look_dark; false -> R.string.amri_look_light; null -> R.string.amri_look_auto }), speak = false)
            }
            is Command.Open -> {
                when (cmd.what) {
                    Command.Panel.SETTINGS -> com.abdllh.aura.home.Screens.settings(c)
                    Command.Panel.APPS -> com.abdllh.aura.home.Screens.apps(c)
                    Command.Panel.PHONE -> com.abdllh.aura.home.Screens.phone(c)
                }
                Answer(s(R.string.amri_cancel), speak = false)
            }
            is Command.Again -> if (cmd.to != null) setTo(c, cmd.to) else again(c, cmd.up)
            Command.Help -> Answer(s(R.string.amri_help), speak = false)
            Command.NotYet -> Answer(s(R.string.amri_not_yet), error = true)
        }
    }

    /** The last thing that went up or down, for "كمان" ([Command.Again]), and when; and the last one that can be set to a number, for "خله على 22". */
    private var lastStep: Command? = null
    private var lastStepAt = 0L
    private var lastThing: Command? = null
    private var lastThingAt = 0L

    /** What was spoken of a moment ago, set to [to]. Nothing of the kind: a temperature is the air's. */
    private fun setTo(c: Context, to: Float): Answer {
        val cmd = when (lastThing?.takeIf { SystemClock.elapsedRealtime() - lastThingAt < STEP_MS }) {
            is Command.VolumeStep, is Command.VolumeSet -> Command.VolumeSet(to.toInt())
            is Command.Brightness -> Command.Brightness(true, level = to.toInt().coerceIn(0, 100))
            is Command.Air -> if (to > FAN_MOST) Command.Air(Command.AirAsk.SET, to = to) else Command.Air(Command.AirAsk.FAN_SET, to = to)
            else -> if (to in 16f..30f && com.abdllh.aura.system.CarAir.here(c)) Command.Air(Command.AirAsk.SET, to = to) else return Answer(c.getString(R.string.amri_not_understood), error = true)
        }
        return run(c, cmd)
    }

    /** The same step once more; "زود" and "نزّل" alone turn it the way they say. Nothing of the kind a moment ago: the sound. */
    private fun again(c: Context, up: Boolean?): Answer {
        val last = lastStep?.takeIf { SystemClock.elapsedRealtime() - lastStepAt < STEP_MS }
        val cmd = when (last) {
            is Command.Air -> if (up == null && last.to != null) return Answer(c.getString(R.string.amri_not_understood), error = true) // ("كمان" after "على 22")
                else Command.Air(if (up == null) last.ask else turned(last.ask, up), if (last.to != null) 1 else last.times)
            is Command.Brightness -> Command.Brightness(up ?: last.up, last.by)
            is Command.VolumeStep -> Command.VolumeStep(up ?: last.up, last.by)
            else -> if (up == null) return Answer(c.getString(R.string.amri_not_understood), error = true) else Command.VolumeStep(up)
        }
        return run(c, cmd)
    }

    private fun turned(a: Command.AirAsk, up: Boolean): Command.AirAsk = when (a) {
        Command.AirAsk.WARMER, Command.AirAsk.COLDER, Command.AirAsk.SET -> if (up) Command.AirAsk.WARMER else Command.AirAsk.COLDER
        Command.AirAsk.FAN_UP, Command.AirAsk.FAN_DOWN, Command.AirAsk.FAN_SET -> if (up) Command.AirAsk.FAN_UP else Command.AirAsk.FAN_DOWN
        else -> a
    }

    /** The car's air ([ClimateTalk]). */
    private fun air(c: Context, cmd: Command.Air): Answer {
        if (!com.abdllh.aura.system.CarAir.here(c)) return Answer(c.getString(R.string.amri_air_none), error = true)
        if (!com.abdllh.aura.system.CarClimate.open) return ClimateTalk.blind(c, cmd).let { (text, no) -> Answer(text, error = no) }
        if (cmd.ask == Command.AirAsk.ASK) { // (known, and said at once)
            var now = Answer("")
            ClimateTalk.ask(c, cmd) { text, no -> now = Answer(text, error = no) }
            return now
        }
        return Answer(c.getString(R.string.amri_air_doing)) { give -> ClimateTalk.ask(c, cmd) { text, no -> give(Answer(text, error = no)) } }
    }

    /** A call the card has announced and that has not gone out yet ([CALL_MS] to take it back). */
    private var calling = 0

    private fun call(c: Context, who: String): Answer {
        val book = com.abdllh.aura.phone.PhoneBook
        val found = Callee.find(who, book.shown.people)
        if (found.isEmpty()) {
            com.abdllh.aura.home.Screens.phone(c)
            val none = book.shown.state == com.abdllh.aura.phone.PhoneKeeper.State.NO_PHONE
            return Answer(if (none) c.getString(R.string.amri_call_no_phone) else c.getString(R.string.amri_call_none, who), error = true)
        }
        fun ring(p: com.abdllh.aura.phone.Person) = book.dial(p.number) { AmriOverlay.show(c, AmriOverlay.Mode.ERROR, c.getString(R.string.phone_no_call), 3200) }
        if (found.size > 1) {
            if (found.size > 2) com.abdllh.aura.home.Screens.phone(c)
            main.post { AmriOverlay.ask(c, c.getString(R.string.amri_call_which), found.take(2).map { p -> AmriOverlay.Action(p.name, primary = false) { ring(p) } }, 15_000L, VoiceLight.Tile(R.drawable.ic_phone, Hue.GREEN), null) }
            return Answer(c.getString(R.string.amri_call_which))
        }
        val p = found[0]
        val mine = ++calling
        main.postDelayed({ if (mine == calling) ring(p) }, CALL_MS)
        return Answer(c.getString(R.string.amri_call, p.name.ifEmpty { "\u2066${book.pretty(p.number)}\u2069" }), speak = false)
    }

    private fun prayer(c: Context, which: Command.Salah?): Answer {
        val now = System.currentTimeMillis()
        val next = com.abdllh.aura.system.Prayer.next(now)
        val p = which?.let { com.abdllh.aura.system.PrayerTimes.Prayer.values()[it.ordinal] } ?: next.prayer
        val name = c.getString(com.abdllh.aura.chrome.ChromeWords.prayer(p))
        val at = com.abdllh.aura.system.Prayer.time(p, now)
        val clock = com.abdllh.aura.nav.Units.arrival((at - now) / 1000.0, Prefs.clock24, arabic)
        val left = ((at - now + 59_999) / 60_000).toInt()
        return Answer(if (left <= 0) c.getString(R.string.amri_prayer_past, name, clock) else c.getString(R.string.amri_prayer, name, clock, com.abdllh.aura.system.Prayer.formatCountdown(left, arabic)))
    }

    private val arabic get() = Locale.getDefault().language == "ar"

    /** An answer with its numbers in Western digits, the app's rule everywhere (%d alone gives ١٢ in Arabic, beside 12 on the dock). */
    private fun digits(c: Context, id: Int, vararg a: Any): String = String.format(Locale.ROOT, c.getString(id), *a)

    /** What is left of the route. */
    private fun eta(c: Context): Answer {
        val nav = com.abdllh.aura.nav.NavSession
        val none = c.getString(R.string.amri_eta_none)
        if (nav.state != com.abdllh.aura.nav.NavSession.State.NAVIGATING) return Answer(none, error = true)
        // (no progress yet just after the start, before a fix: the whole route)
        val p = nav.progress
        val m = p?.remaining ?: nav.route?.distance ?: return Answer(none, error = true)
        val sec = p?.timeLeft ?: nav.route?.duration ?: 0.0
        val units = com.abdllh.aura.nav.Units
        return Answer(c.getString(R.string.amri_eta, units.spokenDistance(m, arabic),
            units.arrival(sec, com.abdllh.aura.util.Prefs.clock24, arabic)))
    }

    /** The day and date ("السبت 18 أكتوبر"), and the Hijri date in Arabic (Umm al-Qura, as the Kingdom counts it). */
    private fun today(): String {
        val loc = Locale.getDefault()
        val day = java.text.SimpleDateFormat("EEEE d MMMM", loc).format(java.util.Date())
        if (!arabic) return day
        return try {
            val f = android.icu.text.SimpleDateFormat("d MMMM", android.icu.util.ULocale("ar_SA@calendar=islamic-umalqura;numbers=latn"))
            "$day، ${f.format(java.util.Date())}"
        } catch (_: Throwable) {
            day
        }
    }

    /** The screen brighter or dimmer (Android's brightness: AMRI needs "modify system settings" for it). */
    private fun brightness(c: Context, cmd: Command.Brightness): Answer {
        val ctl = com.abdllh.aura.system.Controls
        val now = ctl.brightnessPercent(c)
        val to = (cmd.level ?: (now + if (cmd.up) cmd.by else -cmd.by)).coerceIn(5, 100)
        if (!ctl.setBrightnessPercent(c, to)) {
            ctl.requestWriteSettings(c)
            return Answer(c.getString(R.string.amri_brightness_permission), error = true)
        }
        val id = when {
            cmd.level != null -> R.string.amri_brightness_now
            cmd.up -> R.string.amri_brighter
            else -> R.string.amri_dimmer
        }
        return Answer(digits(c, id, to))
    }

    /**
     * The nearest place of a kind: searched near the car and the nearest one said, then the map's search opened on it; [go]: "ودني أقرب محطة", and the trip to it starts.
     */
    private fun nearby(c: Context, place: Command.Place, go: Boolean): Answer {
        val kind = c.getString(place.label)
        val query = if (arabic) place.ar else place.en
        val car = com.abdllh.aura.nav.CarLocation.lastKnown()
        if (car == null) { // no position yet: the map's search, around where the map is
            openMapSearch(c, query)
            return Answer(c.getString(R.string.amri_nearby_map, kind))
        }
        return Answer(c.getString(R.string.amri_nearby_looking, kind)) { give ->
            var best: com.abdllh.aura.nav.Place? = null
            var told = false
            fun tell() {
                if (told) return
                told = true
                val b = best
                if (b == null) give(Answer(c.getString(R.string.amri_nearby_none, kind), error = true))
                else if (go) voiceTrip(c, b, car, give)
                else {
                    openMapSearch(c, query)
                    val far = com.abdllh.aura.nav.Units.spokenDistance(com.abdllh.aura.nav.Geo.distance(car, b.pos), arabic)
                    give(Answer(c.getString(R.string.amri_nearby_found, kind, b.name, far)))
                }
            }
            // the offline map's answer may come first and the internet's later (the list grows): the nearest of all
            // that came within a moment of the first
            com.abdllh.aura.nav.Places.lookup(query, car, arabic) { list, _ ->
                if (told) return@lookup
                if (list == null) { tell(); return@lookup }
                list.minByOrNull { com.abdllh.aura.nav.Geo.distance(car, it.pos) }?.let { p ->
                    val b = best
                    if (b == null || com.abdllh.aura.nav.Geo.distance(car, p.pos) < com.abdllh.aura.nav.Geo.distance(car, b.pos)) best = p
                }
                main.postDelayed({ tell() }, 1500)
            }
        }
    }

    /** A place being looked for by voice, until it is chosen or its asker cancels (a tap on the pill). */
    private var placeSearch = 0
    private var placeSearching = false

    /**
     * "ودني المطار": the search runs here, and when it gives one clear place ([com.abdllh.aura.nav.Places.
     * clearWinner]) the trip to it starts: it says what it chose, the card offers to cancel ([com.abdllh.aura.link.PlaceInbox],
     * during another trip as well). A weak or an ambiguous answer, or no position to judge it from: the map's search on it, as it always was.
     * When the recogniser's first guess names no place, its next ones are looked for ([otherNames]).
     */
    private fun searchPlace(c: Context, asked: Command.SearchPlace): Answer {
        val query = asked.query
        val places = com.abdllh.aura.nav.Places
        val near = com.abdllh.aura.nav.CarLocation.lastKnown()
        if (near == null) {
            openMapSearch(c, query)
            return Answer(c.getString(R.string.amri_search_place, query))
        }
        val ask = ++placeSearch
        placeSearching = true
        val names = (listOf(query) + otherNames).distinct().take(MOST_NAMES)
        val from = SystemClock.elapsedRealtime()
        return Answer(c.getString(R.string.amri_song_looking, query)) { give ->
            fun look(i: Int) {
                var latest: List<com.abdllh.aura.nav.Place>? = null
                var decided = false
                val decide = decide@{
                    if (decided || ask != placeSearch) return@decide
                    decided = true
                    val winner = latest?.let { places.clearWinner(names[i], it, near, asked.near) }
                    Log.i(TAG, "place '${names[i]}'${if (asked.near) " (nearest)" else ""}: ${winner?.name ?: "no clear one"} of ${latest?.size ?: -1}")
                    val more = winner == null && i + 1 < names.size && SystemClock.elapsedRealtime() - from < PLACE_LIMIT_MS - PLACE_WAIT_MS
                    if (more) { look(i + 1); return@decide }
                    placeSearching = false
                    if (winner != null) voiceTrip(c, winner, near, give)
                    else {
                        openMapSearch(c, query)
                        give(Answer(c.getString(R.string.amri_search_place, query)))
                    }
                }
                places.lookup(names[i], near, arabic) { list, last ->
                    latest = list
                    // the offline map answers first: the internet's answer gets a moment before it is decided on that
                    if (last) decide() else main.postDelayed({ decide() }, PLACE_WAIT_MS)
                }
                // (before the 12 s "that took too long": a late answer must not start a trip after that was said)
                main.postDelayed({ decide() }, PLACE_LIMIT_MS - (SystemClock.elapsedRealtime() - from))
            }
            look(0)
        }
    }

    /** What the recogniser's other guesses at the request just heard call the place. */
    private var otherNames = emptyList<String>()

    /** The trip to [to], which was asked for by voice: said, and on its way in a moment unless he takes it back on the card. */
    private fun voiceTrip(c: Context, to: com.abdllh.aura.nav.Place, from: com.abdllh.aura.nav.LatLon, give: (Answer) -> Unit) {
        val far = com.abdllh.aura.nav.Units.spokenDistance(com.abdllh.aura.nav.Geo.distance(from, to.pos), arabic)
        com.abdllh.aura.link.PlaceInbox.receive(c, com.abdllh.aura.link.PlaceInbox.Incoming("voice-${++trips}", to, com.abdllh.aura.nav.Trips.VOICE, null, true, "", ask = false, voice = true) { step ->
            when (step) {
                "chosen", "routing", "waiting_fix" -> give(Answer(c.getString(R.string.amri_place_chosen, to.name, far)))
                "card", "held" -> give(Answer(c.getString(R.string.amri_place_card, to.name)))
                "failed" -> give(Answer(c.getString(R.string.link_failed, to.name), error = true))
            }
        })
    }

    private var trips = 0

    /** AMRI Maps with its search open on [query] and its results showing (MapsActivity's "q"). */
    private fun openMapSearch(c: Context, query: String) {
        com.abdllh.aura.home.Screens.mapsSearch(c, query)
    }

    /** An app by its name: the installed app whose label is closest (Arabic or Latin: "يوتيوب" finds YouTube). */
    private fun openApp(c: Context, name: String): Answer {
        val repo = com.abdllh.aura.home.AppRepo
        val apps = repo.cached ?: try { repo.load(c) } catch (_: Throwable) { emptyList() }
        val best = apps.maxByOrNull { com.abdllh.aura.util.TextMatch.score(name, it.label) }
        if (best == null || com.abdllh.aura.util.TextMatch.score(name, best.label) < 0.8 || !repo.launch(c, best.pkg)) {
            return Answer(c.getString(R.string.amri_app_missing, name), error = true)
        }
        paused = null // another app in front: the music stays as the owner left it
        return Answer(c.getString(R.string.amri_open_app, best.label))
    }

    /**
     * A song by name: YouTube Music's search, and its first song goes to Naghm on the phone when Naghm is linked (it
     * plays it itself and says so; the phone's Bluetooth then is the source), else to the YouTube Music app on the unit
     * (AMRI Music's source).
     */
    private fun playSong(c: Context, query: String): Answer {
        val yt = com.abdllh.aura.music.YtMusic
        val naghm = com.abdllh.aura.music.PhoneLink
        if (naghm.connected) {
            if (!online(c)) return Answer(c.getString(R.string.amri_song_offline), error = true)
            return Answer(c.getString(R.string.amri_song_looking, query)) { give ->
                yt.search(query) { songs ->
                    val song = songs?.firstOrNull()
                    when {
                        songs == null -> give(Answer(c.getString(R.string.amri_song_offline), error = true))
                        song == null -> give(Answer(c.getString(R.string.amri_song_none, query), error = true))
                        else -> naghm.playSong(song) { took ->
                            if (took) {
                                openMusic(c, true)
                                give(Answer(if (song.artist.isBlank()) c.getString(R.string.amri_now_playing_title, song.title)
                                    else c.getString(R.string.amri_song_playing, song.title, song.artist)))
                            } else {
                                give(Answer(c.getString(R.string.amri_song_naghm_silent), error = true))
                            }
                        }
                    }
                }
            }
        }
        if (yt.player(c) == null) { yt.openStore(c); return Answer(c.getString(R.string.amri_song_no_app), error = true) }
        if (!online(c)) return Answer(c.getString(R.string.amri_song_offline), error = true)
        return Answer(c.getString(R.string.amri_song_looking, query)) { give ->
            yt.search(query) { songs ->
                val song = songs?.firstOrNull()
                when {
                    songs == null -> give(Answer(c.getString(R.string.amri_song_offline), error = true))
                    song == null -> give(Answer(c.getString(R.string.amri_song_none, query), error = true))
                    !yt.play(c, song) { com.abdllh.aura.home.Screens.music(c) } ->
                        give(Answer(c.getString(R.string.amri_song_no_app), error = true))
                    else -> {
                        paused = null // it plays on its own; the music paused for the request stays paused
                        give(Answer(if (song.artist.isBlank()) c.getString(R.string.amri_now_playing_title, song.title)
                            else c.getString(R.string.amri_song_playing, song.title, song.artist)))
                    }
                }
            }
        }
    }

    /** Next / previous: music the assistant paused plays on with the next song. */
    private fun media(c: Context, key: MediaMonitor.Key) {
        val p = paused
        if (p != null) {
            paused = null
            MediaMonitor.playAgain(c, p)
            main.postDelayed({ MediaMonitor.send(c, key) }, 250)
        } else {
            MediaMonitor.send(c, key)
        }
    }

    /** The music screen on that source, playing (as the stock music key does). */
    private fun openMusic(c: Context, bt: Boolean) {
        paused = null // it plays itself
        com.abdllh.aura.home.Screens.musicOn(c, bt)
    }

    /** Shows (and says) the outcome, then lets the music play on and listens for the wake word again. */
    private fun finish(c: Context, mode: AmriOverlay.Mode, text: String, said: String?, speak: Boolean = true, cmd: Command? = null, actions: List<AmriOverlay.Action> = emptyList()) {
        state = State.ANSWERING
        val s = session
        AmriOverlay.show(c, mode, text, hideAfterMs = if (actions.isNotEmpty()) FAULT_MS else if (mode == AmriOverlay.Mode.DONE) 2600 else 3200, actions = actions, tile = tile(c, cmd, mode, text))
        var ended = false
        val done = {
            if (!ended && session == s) {
                ended = true
                saying = false
                requestOver(c, cmd)
            }
        }
        if (speak && spoken && mode == AmriOverlay.Mode.DONE) {
            saying = true
            if (c.getString(call.label) !in text) Hearing.forName() // (he may call it meanwhile; its own voice must not)
            say(c, text, then = done)
        } else main.postDelayed({ done() }, OVER_MS)
        main.postDelayed({ done() }, 8000) // a voice that never finishes must not leave it deaf
    }

    /** The sign beside an answer: what it was about, in the colour that screen has on the row; of what failed, on a quiet plate. */
    private fun tile(c: Context, cmd: Command?, mode: AmriOverlay.Mode, text: String): VoiceLight.Tile? {
        val t = when (cmd) {
            null -> if (text == c.getString(R.string.amri_not_understood) || text == c.getString(R.string.amri_not_heard) || text == c.getString(R.string.amri_offline_short)) VoiceLight.Tile(R.drawable.ic_mic, Hue.QUIET) else return null
            is Command.Air -> VoiceLight.Tile(when (cmd.ask) {
                Command.AirAsk.COLDER, Command.AirAsk.COOL -> R.drawable.ic_snow
                Command.AirAsk.WARMER, Command.AirAsk.SET, Command.AirAsk.ASK -> R.drawable.ic_therm
                Command.AirAsk.FAN_UP, Command.AirAsk.FAN_DOWN, Command.AirAsk.FAN_SET, Command.AirAsk.ON -> R.drawable.ic_fan
                Command.AirAsk.OFF -> R.drawable.ic_power
                Command.AirAsk.INSIDE -> R.drawable.ic_inside_air
                Command.AirAsk.FRONT -> R.drawable.ic_defrost
                Command.AirAsk.WAY -> R.drawable.ic_airway
            }, Hue.ICE)
            is Command.VolumeStep -> VoiceLight.Tile(if (cmd.up) R.drawable.ic_vol else R.drawable.ic_vol_low, Hue.BLUE)
            is Command.VolumeSet, Command.VolumeMax, Command.Unmute -> VoiceLight.Tile(R.drawable.ic_vol, Hue.BLUE)
            Command.Mute -> VoiceLight.Tile(R.drawable.ic_vol_mute, Hue.BLUE)
            Command.Next -> VoiceLight.Tile(R.drawable.ic_next, Hue.RED)
            Command.Previous -> VoiceLight.Tile(R.drawable.ic_prev, Hue.RED)
            Command.Pause -> VoiceLight.Tile(R.drawable.ic_pause, Hue.RED)
            Command.Play -> VoiceLight.Tile(R.drawable.ic_play, Hue.RED)
            Command.OpenMusic, Command.NowPlaying, is Command.PlaySong -> VoiceLight.Tile(R.drawable.ic_music, Hue.RED)
            Command.BluetoothMusic -> VoiceLight.Tile(R.drawable.ic_bluetooth, Hue.RED)
            is Command.Navigate -> VoiceLight.Tile(if (cmd.home) R.drawable.ic_home else R.drawable.ic_work, Hue.BLUE)
            Command.OpenMaps -> VoiceLight.Tile(R.drawable.ic_map, Hue.BLUE)
            Command.Eta, is Command.SearchPlace, is Command.Nearby -> VoiceLight.Tile(R.drawable.ic_nav, Hue.BLUE)
            Command.StopTrip -> VoiceLight.Tile(R.drawable.ic_close, Hue.BLUE)
            is Command.Call -> VoiceLight.Tile(R.drawable.ic_phone, Hue.GREEN)
            is Command.PrayerTime -> VoiceLight.Tile(R.drawable.ic_worship, Hue.VIOLET)
            Command.Time, Command.Date -> VoiceLight.Tile(R.drawable.ic_clock, Hue.VIOLET)
            Command.Speed, Command.Doors -> VoiceLight.Tile(R.drawable.ic_car, Hue.GREY)
            Command.Fuel -> VoiceLight.Tile(R.drawable.ic_fuel, Hue.GREY)
            is Command.Brightness -> VoiceLight.Tile(R.drawable.ic_sun, Hue.BLUE)
            is Command.DayNight -> VoiceLight.Tile(if (cmd.dark == null) R.drawable.ic_auto else R.drawable.ic_sun, Hue.BLUE)
            is Command.Open, is Command.OpenApp, Command.HomeScreen -> VoiceLight.Tile(R.drawable.ic_apps, Hue.BLUE)
            Command.Thanks, Command.Who, Command.Help, is Command.Hello -> VoiceLight.Tile(R.drawable.ic_mic, Hue.VIOLET)
            else -> return null
        }
        return if (mode == AmriOverlay.Mode.ERROR) VoiceLight.Tile(t.icon, Hue.QUIET) else t
    }

    /** One of the things he could say, another one each time, for the card while nobody has spoken yet. */
    fun hint(c: Context): String? {
        val all = c.resources.getStringArray(R.array.amri_hints)
        val from = if (com.abdllh.aura.system.CarAir.here(c)) 0 else 2 // (the first two are the air's)
        return all.getOrNull(from + session % (all.size - from))
    }

    /** The request is over: the music the assistant paused plays on, unless the owner wanted it stopped or changed, and the car's voice and the microphone are free. */
    private fun requestOver(c: Context, cmd: Command?) {
        val p = paused
        paused = null
        when (WakeMusic.after(p != null, cmd == Command.Pause || cmd == Command.Mute, p != null && somethingElsePlays(p), inCall)) {
            WakeMusic.Then.PLAY -> MediaMonitor.playAgain(c, p!!)
            WakeMusic.Then.AFTER_CALL -> afterCall = p
            WakeMusic.Then.LEAVE -> {}
        }
        unjudged?.let { WakeDiary.keep(it, null) }
        unjudged = null
        state = State.IDLE
        micGiven = false
        VoiceTurn.forget(VoiceTurn.Who.AMRI)
        VoiceTurn.release(VoiceTurn.Who.AMRI)
        Hearing.forName()
        if (!AmriService.on) Hearing.stop() // (the ear was there for this request alone)
        AmriService.resumeMic()
    }

    // ------------------------------------------------------------------------------------------ voice
    private val speechAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var ttsStarting = false

    /** Google's voice when it is there (it speaks Arabic; the unit's default engine may not); else the default. */
    private fun ttsEngine(c: Context): String? = try {
        c.packageManager.getPackageInfo(VoiceSetup.GOOGLE_TTS, 0)
        VoiceSetup.GOOGLE_TTS
    } catch (_: Throwable) {
        null
    }

    /**
     * Says [text] in the app's language (an Arabic voice for Arabic, when the device has one: Speech Services by Google),
     * then [then] on the main thread. Without a voice for it the answer is only shown.
     */
    private fun say(c: Context, text: String, limitMs: Long = 6000L, then: () -> Unit) {
        val t = tts
        if (t == null) {
            if (ttsStarting) { main.postDelayed(then, 900); return } // still starting: this answer is only shown
            ttsStarting = true
            val made = arrayOfNulls<TextToSpeech>(1)
            made[0] = TextToSpeech(c, { status ->
                // posted: the engine can report from inside its constructor, before it is in [made]
                main.post {
                    ttsStarting = false
                    val e = made[0]
                    if (status == TextToSpeech.SUCCESS && e != null) {
                        e.setAudioAttributes(speechAttrs)
                        tts = e
                        say(c, text, limitMs, then)
                    } else {
                        try { e?.shutdown() } catch (_: Throwable) { }
                        then() // without a voice this time (tried again with the next answer)
                    }
                }
            }, ttsEngine(c))
            return
        }
        val lang = if (Locale.getDefault().language == "ar") Locale("ar") else Locale.US
        ttsReady = try { t.isLanguageAvailable(lang) >= TextToSpeech.LANG_AVAILABLE } catch (_: Throwable) { false }
        if (ttsReady && t.language?.language != lang.language) t.language = lang
        if (!ttsReady) { main.postDelayed(then, 900); return }
        val id = "amri-${SystemClock.elapsedRealtime()}"
        var called = false
        val once = { if (!called) { called = true; main.post(then) } }
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { if (utteranceId == id) once() }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == id) once() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { if (utteranceId == id) once() }
        })
        if (t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) once()
        main.postDelayed({ once() }, limitMs) // whatever happens, never stay silent and deaf
    }
}

/** The "I am listening" sound: two soft rising notes (generated, so nothing to ship). */
internal object Chime {
    private const val RATE = 22050
    /** How long it sounds. */
    const val MS = 220
    private val pcm: ShortArray by lazy {
        val notes = listOf(880.0 to 0.09, 1318.5 to 0.13)
        val out = ArrayList<Short>()
        for ((f, len) in notes) {
            val n = (RATE * len).toInt()
            for (i in 0 until n) {
                val env = minOf(1.0, i / (RATE * 0.008)) * minOf(1.0, (n - i) / (RATE * 0.04)) // short attack, soft release
                out.add((sin(2 * PI * f * i / RATE) * env * 0.32 * Short.MAX_VALUE).toInt().toShort())
            }
        }
        out.toShortArray()
    }

    fun play(then: () -> Unit) {
        val main = Handler(Looper.getMainLooper())
        try {
            val data = pcm
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(data.size * 2)
                .build()
            track.write(data, 0, data.size)
            track.play()
            val ms = data.size * 1000L / RATE
            main.postDelayed({ try { track.release() } catch (_: Throwable) { } }, ms + 300)
            main.postDelayed(then, ms + 60) // listen once the chime is over (the recogniser must not hear it)
        } catch (_: Throwable) {
            main.post(then)
        }
    }
}
