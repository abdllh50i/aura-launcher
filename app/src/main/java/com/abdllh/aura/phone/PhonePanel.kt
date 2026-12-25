package com.abdllh.aura.phone

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import com.abdllh.aura.R
import com.abdllh.aura.home.AppRepo
import com.abdllh.aura.home.HomeActivity
import com.abdllh.aura.home.Known
import com.abdllh.aura.home.Panel
import com.abdllh.aura.home.Screens
import com.abdllh.aura.ui.ABtn
import com.abdllh.aura.ui.IconButton
import com.abdllh.aura.ui.Look
import com.abdllh.aura.ui.Motion
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Segmented
import com.abdllh.aura.ui.Snack
import com.abdllh.aura.ui.Spinner
import com.abdllh.aura.ui.Surface
import com.abdllh.aura.ui.SurfaceCard
import com.abdllh.aura.ui.Tokens2
import com.abdllh.aura.ui.Tones
import com.abdllh.aura.ui.at
import com.abdllh.aura.ui.enter
import com.abdllh.aura.ui.exit
import com.abdllh.aura.ui.fadeEnds
import com.abdllh.aura.ui.fadeTo
import com.abdllh.aura.ui.surfaceImage

/**
 * The phone: on the driver's side the pad, on the other a card with the phone's names and its missed, received and dialled calls. A tap on somebody calls. What is typed on the pad narrows the names
 * to those whose number has it. The people called most stand over the names, and the letters along the card's edge take the list to a name.
 *
 * What it shows is [PhoneBook]'s, and the call is [Calls]': in a call the keys send tones, the green button is the red one that ends it, and [CallHead] over the card says who it is.
 * Nothing here depends on the names: with none, for whatever reason, the pad still calls; and the firmware's own phone app stays in Apps, offered here where a call did not come about.
 */
class PhonePanel(shell: HomeActivity) : Panel(shell, Screens.PHONE) {
    override val root = FrameLayout(this)
    override val opaque: Boolean get() = true
    override val keep: Boolean get() = true
    override val recolours: Boolean get() = true

    private val rtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    private var builtDark = Palette.dark
    private val main = Handler(Looper.getMainLooper())

    // ---- the pad
    private val field = NumberField(this)
    private val button = ABtn(this)

    // ---- the card
    private val card = SurfaceCard(this, Surface.CARD)
    private val callHead = CallHead(this) { Tones.tick(this); Calls.setMicMuted(!Calls.micMuted) }
    private val tabs = Segmented(this, listOf(R.string.phone_names, R.string.phone_missed, R.string.phone_received, R.string.phone_dialled).map { getString(it) }, equal = true, maxW = TABS_W) { tabPicked() }
    private val again = IconButton(this, R.drawable.ic_refresh, 26, LetterIndex.WIDTH, HEAD_H, token = { Palette.ink2 })
    private val againTurns = Spinner(this)
    private val list = ListView(this)
    private val index = LetterIndex(this)
    private val bubble = LetterBubble(this)
    private val note = StateNote(this)
    private val rowCircle = Initials(this, PersonRow.CIRCLE)
    private val mostCircle = Initials(this, MostRow.CIRCLE)

    // ---- what is on it
    /** The digits typed for a call. */
    private var typed = ""
    /** The keys pressed in the call that goes on. */
    private var tones = ""
    /** Who is being called, until the car says there is a call. */
    private var calling = ""
    private var people = People.NONE
    private var most: List<Person> = emptyList()
    private var names: List<Person> = emptyList()
    private var calls: List<CallLine> = emptyList()
    private var tab = NAMES
    private var narrowedBy = ""

    private enum class Mode { CALL, CALLING, ANSWER, ANSWERING, HANG }
    private var mode: Mode? = null
    private var modeAt = 0L

    /** What stands in the card when there is no list: a figure (none: a spinner), what is the matter, what to do about it, and the button that does it. */
    private enum class Word(@JvmField val icon: Int, @JvmField val title: Int, @JvmField val how: Int = 0, @JvmField val act: Int = 0) {
        NO_PHONE(R.drawable.ic_iphone_off, R.string.phone_none, R.string.phone_none_how, R.string.phone_pair),
        NAMES_COME(0, R.string.phone_loading),
        CALLS_COME(0, R.string.phone_loading_calls),
        NO_NAMES(R.drawable.ic_person, R.string.phone_nothing, R.string.phone_nothing_how, R.string.browse_retry),
        /** Neither names nor calls: the phone allows neither, and the way is the same. */
        NO_CALLS_EITHER(R.drawable.ic_phone, R.string.phone_nothing_calls, R.string.phone_nothing_how, R.string.browse_retry),
        NO_CALLS(R.drawable.ic_phone, R.string.phone_nothing_calls, 0, R.string.browse_retry),
        NO_MATCH(R.drawable.ic_person, R.string.phone_no_match),
        NO_MISSED(R.drawable.ic_phone, R.string.phone_no_missed),
        NO_RECEIVED(R.drawable.ic_phone, R.string.phone_no_received),
        NO_DIALLED(R.drawable.ic_phone, R.string.phone_no_dialled)
    }
    private var word: Word? = null

    private val adapter = object : BaseAdapter() {
        override fun getCount() = (if (tab == NAMES) names.size else calls.size) + head
        override fun getItem(i: Int): Any? = null
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (i < head) 1 else 0

        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            if (i < head) return (old as? MostRow ?: MostRow(this@PhonePanel, rtl, mostCircle) { call(it.number, it.name) }).apply { bind(most, end) }
            val row = old as? PersonRow ?: PersonRow(this@PhonePanel, rtl, rowCircle).apply { setOnClickListener { if (number.isNotEmpty()) call(number, name) } }
            if (tab == NAMES) {
                val p = names[i - head]
                val s = PhoneBook.pretty(p.number)
                row.bind(p.name, p.number, s, if (typed.isEmpty()) null else PhoneDigits.mark(s, typed), 1, end)
            } else {
                val l = calls[i - head]
                row.bind(l.name, l.number, PhoneBook.pretty(l.number), null, l.times, end)
            }
            return row
        }
    }

    /** The row of circles over the names. */
    private val head: Int get() = if (tab == NAMES && most.isNotEmpty()) 1 else 0

    /** The room at the rows' far side: for the index, or only an edge. */
    private val end: Int get() = if (index.visibility == View.VISIBLE) LetterIndex.WIDTH else ROW_END

    private val onBook: () -> Unit = { sync() }
    private val onCall: () -> Unit = { sync() }

    init {
        root.addView(surfaceImage("room"), at(0, 0, 1024, 600))

        root.addView(field, at(PAD_X, TOP, PAD_W, NumberField.HEIGHT))
        field.back.setOnClickListener {
            Tones.tick(this)
            typed = typed.dropLast(1)
            sync()
        }
        field.back.setOnLongClickListener { typed = ""; sync(); true }
        for ((i, key) in KEYS.withIndex()) {
            val k = KeyView(this, key)
            k.setOnClickListener { press(key) }
            if (key == '0') k.setOnLongClickListener { press(if (typed.isEmpty() && !talking) '+' else '0'); true }
            // (the pad stands the same way in both languages, as on a phone)
            root.addView(k, Surface.PILL.at(PAD_X + (i % 3) * (KEY_W + GAP), KEYS_Y + (i / 3) * (KEY_H + GAP), KEY_W, KEY_H))
        }
        button.size = ABtn.Size.CALL
        button.setOnClickListener { big() }
        root.addView(button, at(PAD_X, CALL_Y, PAD_W, ABtn.Size.CALL.height))

        root.addView(callHead, Surface.CARD.at(CARD_X, TOP, CARD_W, CallHead.HEIGHT))
        callHead.visibility = View.INVISIBLE
        root.addView(card, Surface.CARD.at(CARD_X, TOP, CARD_W, CARD_H))
        card.addView(tabs, at(fromStart(INSET, TABS_W), INSET, TABS_W, HEAD_H))
        // (it stands over the index, in one line with the letters)
        card.addView(again, at(fromStart(CARD_W - LetterIndex.WIDTH, LetterIndex.WIDTH), INSET, LetterIndex.WIDTH, HEAD_H))
        card.addView(againTurns, at(fromStart(CARD_W - (LetterIndex.WIDTH + SPINNER) / 2, SPINNER), INSET + (HEAD_H - SPINNER) / 2, SPINNER, SPINNER))
        again.contentDescription = getString(R.string.phone_refresh)
        again.setOnClickListener { Tones.tick(this); refresh() }

        list.adapter = adapter
        list.selector = ColorDrawable(0)
        list.divider = null
        list.isVerticalScrollBarEnabled = false
        list.overScrollMode = View.OVER_SCROLL_NEVER
        list.clipToPadding = false
        list.setPadding(0, 0, 0, LIST_FOOT)
        list.fadeEnds()
        // (these three reach down to the card's foot, wherever that is: [settleCard])
        card.addView(list, at(0, LIST_Y, CARD_W, CARD_H - LIST_Y))
        card.addView(index, at(fromStart(CARD_W - LetterIndex.WIDTH, LetterIndex.WIDTH), LIST_Y, LetterIndex.WIDTH, CARD_H - LIST_Y - INSET))
        card.addView(bubble, at(fromStart(CARD_W - LetterIndex.WIDTH - BUBBLE_GAP - LetterBubble.SIZE, LetterBubble.SIZE), 0, LetterBubble.SIZE, LetterBubble.SIZE))
        index.onHeld = { i, y -> toLetter(i, y) }
        index.onLetGo = { letterAt = -1; bubble.hide() }
        note.visibility = View.INVISIBLE
        card.addView(note, at(0, LIST_Y, CARD_W, CARD_H - LIST_Y - INSET))
        // (what it shows is filled in when it comes up, [onShow]: not here, where half of this class has no value yet)
    }

    /** A place in the card counted from where reading starts. */
    private fun fromStart(x: Int, w: Int) = if (rtl) CARD_W - x - w else x

    override fun onShow(args: Bundle?) {
        if (Palette.dark != builtDark) { Look.apply(root); builtDark = Palette.dark }
        PhoneBook.removeListener(onBook)
        Calls.removeListener(onCall)
        PhoneBook.addListener(onBook)
        Calls.addListener(onCall)
        PhoneBook.open()
        sync()
        arrived = true
    }

    override fun onHide() {
        arrived = false
        PhoneBook.removeListener(onBook)
        Calls.removeListener(onCall)
        PhoneBook.close()
        if (cardMove != null) settleCard()
    }

    /** The next visit starts at the names' top with nothing typed. */
    override fun onOff() {
        typed = ""
        tones = ""
        tabs.select(NAMES, false)
        sync()
        list.setSelection(0)
    }

    override fun onLook() {
        if (Palette.dark != builtDark) { Look.apply(root); builtDark = Palette.dark }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        onHide()
    }

    // ---------------------------------------------------------------------------------------------- what is done
    /** A call is dialled or talked on: the pad belongs to it. */
    private val talking: Boolean get() = Calls.busy && Calls.state != Calls.State.RINGING

    private fun press(key: Char) {
        Tones.tick(this)
        if (talking) {
            if (key == '+') return
            tones = (tones + key).takeLast(MOST_DIGITS)
            PhoneBook.tone(key)
        } else {
            if (PhoneBook.dialing || typed.length >= MOST_DIGITS) return
            typed += key
        }
        sync()
    }

    private fun big() {
        // (green and red change places by themselves: a finger already on its way to the one must not meet the other)
        if (SystemClock.uptimeMillis() - modeAt < Tokens2.MS_endGuard) return
        when (mode) {
            Mode.HANG -> Calls.hangUp()
            Mode.ANSWER -> Calls.answer()
            // (nothing typed: the number called last comes back, as on a phone, and the next tap calls it)
            Mode.CALL -> if (typed.isEmpty()) { typed = PhoneBook.last; sync() } else call(typed, people.who(typed)?.name.orEmpty())
            else -> {}
        }
    }

    private fun call(number: String, name: String) {
        if (PhoneBook.calling) { Snack.show(this, R.string.phone_in_call); return }
        if (PhoneBook.dialing) return
        Tones.tick(this)
        calling = name.ifEmpty { PhoneBook.pretty(number) }
        PhoneBook.dial(number) {
            if (isGone) return@dial
            // (it is tried all the same: that no phone is linked is only what the car's service says)
            val why = if (PhoneBook.shown.state == PhoneKeeper.State.NO_PHONE) R.string.phone_none else R.string.phone_no_call
            Snack.show(this, getString(why), long = true, icon = R.drawable.ic_phone, action = getString(R.string.phone_stock), onAction = { stock() })
        }
    }

    /** The firmware's phone app: where a phone is linked, and the way that is always there. */
    private fun stock() {
        if (!AppRepo.launch(this, Known.PHONE)) Snack.show(this, R.string.err_app_missing)
    }

    /** The names from the phone again. What came of it is said at the end: the list may look the same. */
    private fun refresh() {
        refreshed = people
        if (!PhoneBook.refresh()) { refreshed = null; Snack.show(this, R.string.phone_refresh_later) }
    }

    private var refreshed: People? = null

    /** It stands there: from now on what changes may be seen to change. */
    private var arrived = false

    private fun tabPicked() {
        Tones.tick(this)
        // (another list: what was typed belonged to the names)
        if (tabs.selected != NAMES) typed = ""
        sync()
    }

    private fun toLetter(i: Int, y: Float) {
        val letter = people.letters.getOrNull(i) ?: return
        bubble.show(letter, (LIST_Y + y - LetterBubble.SIZE / 2f).coerceIn(INSET.toFloat(), (LIST_Y + index.height - LetterBubble.SIZE).toFloat()))
        if (i == letterAt) return
        letterAt = i
        list.smoothScrollBy(0, 0) // (a fling still running)
        list.setSelectionFromTop(people.starts[i] + head, LETTER_DOWN)
    }

    private var letterAt = -1

    // ---------------------------------------------------------------------------------------------- what shows
    /** Everything on the screen, from what is known now. What has not changed is left alone. */
    private fun sync() {
        val s = PhoneBook.shown
        heading()
        makeRoom()
        pad()
        list(s)
        words(s)
        val some = s.state != PhoneKeeper.State.NO_PHONE
        tabs.visibility = if (some) View.VISIBLE else View.INVISIBLE
        // (without the tabs the words stand in the middle of the whole card)
        noteUp = if (some) 0f else (LIST_Y - INSET) / 2f
        note.translationY = (cardTo - cardY) / 2f - noteUp
        val turning = s.refreshing
        again.visibility = if (s.state == PhoneKeeper.State.READY && !turning) View.VISIBLE else View.INVISIBLE
        againTurns.visibility = if (some && turning) View.VISIBLE else View.INVISIBLE
        if (!turning && refreshed != null && s.state == PhoneKeeper.State.READY) {
            if (isTop) Snack.show(this, if (s.people === refreshed) R.string.phone_refresh_none else R.string.phone_refreshed)
            refreshed = null
        }
    }

    private var lowered = false
    private var headUp = false

    /** The call that goes on, over the card; one that rings has the banner all screens have ([CallBanner]), in the same place. */
    private fun heading() {
        val up = when (Calls.state) {
            Calls.State.DIALING, Calls.State.TALKING -> true
            Calls.State.ENDED -> headUp // (for its last word)
            else -> false
        }
        if (up) callHead.bind()
        if (up == headUp) return
        headUp = up
        callHead.animate().cancel()
        if (!arrived) {
            callHead.alpha = 1f
            callHead.translationY = 0f
            callHead.visibility = if (up) View.VISIBLE else View.INVISIBLE
        } else if (up) callHead.enter(dy = -HEAD_DY, dur = Tokens2.MS_banner)
        else callHead.exit(dur = Tokens2.MS_bannerOut) { callHead.visibility = View.INVISIBLE }
    }

    /** While there is a call the card stands under it, so that its tabs can be reached, and comes back after it. */
    private fun makeRoom() {
        val low = Calls.state != Calls.State.IDLE
        if (low == lowered) return
        lowered = low
        cardTo = if (low) LOW_Y else TOP
        stopCard()
        if (!arrived || !card.isLaidOut) { settleCard(); return }
        // (on the way the list is as long as in the whole card, and cut where the card ends; the letters are set anew when it stands)
        tall(list, CARD_H - LIST_Y)
        tall(note, Tokens2.CONTENT_BOTTOM - cardTo - LIST_Y - INSET)
        index.animate().cancel()
        index.alpha = 0f
        val a = ValueAnimator.ofInt(cardY, cardTo)
        a.duration = Motion.MEDIUM
        a.interpolator = Motion.MOVE
        a.addUpdateListener { placeCard(it.animatedValue as Int) }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { if (cardMove === animation) settleCard() }
        })
        cardMove = a
        a.start()
    }

    private var cardY = TOP
    private var cardTo = TOP
    private var cardMove: ValueAnimator? = null
    private var noteUp = 0f

    /** The card's upper edge at [y], and its foot where it always is. It is told to the layout as well, so that one on the way changes nothing; none is asked for. */
    private fun placeCard(y: Int) {
        cardY = y
        val out = Surface.CARD.outset
        (card.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = y - out
            height = Tokens2.CONTENT_BOTTOM - y + 2 * out
        }
        if (card.isLaidOut) card.top = y - out
        list.clipBounds = Rect(0, 0, CARD_W, Tokens2.CONTENT_BOTTOM - y - LIST_Y)
        note.translationY = (cardTo - y) / 2f - noteUp
    }

    private fun stopCard() {
        val a = cardMove
        cardMove = null
        a?.cancel()
    }

    private fun settleCard() {
        stopCard()
        placeCard(cardTo)
        list.clipBounds = null
        val h = Tokens2.CONTENT_BOTTOM - cardTo - LIST_Y
        tall(list, h)
        tall(index, h - INSET)
        tall(note, h - INSET)
        if (index.alpha < 1f) index.fadeTo(1f, Tokens2.MS_pageSwap)
    }

    private fun tall(v: View, h: Int) {
        val lp = v.layoutParams
        if (lp.height == h) return
        lp.height = h
        v.layoutParams = lp
    }

    private var wasTalking = false

    private fun pad() {
        val t = talking
        if (t != wasTalking) {
            // (what was typed has been dialled, and a call's tones are over with it)
            wasTalking = t
            typed = ""
            tones = ""
        }
        val dialing = PhoneBook.dialing
        if (!dialing) calling = ""
        val m = when {
            Calls.state == Calls.State.RINGING -> if (Calls.answering) Mode.ANSWERING else Mode.ANSWER
            t -> Mode.HANG
            dialing -> Mode.CALLING
            else -> Mode.CALL
        }
        if (m != mode) {
            val red = m == Mode.HANG
            if (mode != null && red != (mode == Mode.HANG)) modeAt = SystemClock.uptimeMillis()
            mode = m
            button.kind = if (red) ABtn.Kind.DANGER_FILLED else ABtn.Kind.ANSWER
            button.icon(if (red) R.drawable.ic_hang else R.drawable.ic_phone, 30)
            button.setText(when (m) {
                Mode.CALL -> R.string.phone_call
                Mode.CALLING -> R.string.call_dialing
                Mode.ANSWER -> R.string.call_answer
                Mode.ANSWERING -> R.string.call_answering
                Mode.HANG -> R.string.call_hang
            })
            button.loading = m == Mode.CALLING || m == Mode.ANSWERING
        }
        when {
            t -> field.show(tones, getString(R.string.phone_tones), isName = false, canDelete = false)
            calling.isNotEmpty() -> field.show(calling, "", isName = calling.any { it.isLetter() }, canDelete = false)
            else -> field.show(PhoneDigits.typed(typed), getString(R.string.phone_enter), isName = false, canDelete = typed.isNotEmpty())
        }
    }

    private fun list(s: PhoneBook.Shown) {
        if (typed.isNotEmpty() && tabs.selected != NAMES) tabs.select(NAMES)
        val t = tabs.selected
        val other = t != tab
        val nextMost = if (t == NAMES && typed.isEmpty() && s.most.size >= LEAST_MOST) s.most else emptyList()
        val nextCalls = when (t) { MISSED -> s.missed; RECEIVED -> s.received; DIALLED -> s.dialled; else -> emptyList() }
        val narrowed = typed != narrowedBy
        if (!other && !narrowed && s.people === people && nextMost === most && nextCalls === calls) return
        if (narrowed || s.people !== people) names = if (typed.isEmpty()) s.people.all else s.people.narrow(typed)
        tab = t
        people = s.people
        most = nextMost
        calls = nextCalls
        narrowedBy = typed
        index.set(people.letters)
        index.visibility = if (t == NAMES && typed.isEmpty() && people.letters.length >= LEAST_LETTERS && people.all.size >= LEAST_INDEXED) View.VISIBLE else View.INVISIBLE
        adapter.notifyDataSetChanged()
        if (other || narrowed) list.setSelection(0)
        if (other && isTop) {
            list.alpha = 0f
            list.fadeTo(1f, Tokens2.MS_pageSwap)
        }
    }

    private fun words(s: PhoneBook.Shown) {
        val none = if (tab == NAMES) names.isEmpty() else calls.isEmpty()
        val w = when {
            s.state == PhoneKeeper.State.NO_PHONE -> Word.NO_PHONE
            !none -> null
            tab == NAMES -> when (s.state) {
                PhoneKeeper.State.LOADING -> Word.NAMES_COME
                PhoneKeeper.State.NOTHING -> Word.NO_NAMES
                else -> Word.NO_MATCH
            }
            // (they are asked for after the names)
            s.state == PhoneKeeper.State.LOADING || !s.callsKnown -> Word.CALLS_COME
            s.state == PhoneKeeper.State.NOTHING && s.missed.isEmpty() && s.received.isEmpty() && s.dialled.isEmpty() -> Word.NO_CALLS_EITHER
            s.callsLost -> Word.NO_CALLS
            tab == MISSED -> Word.NO_MISSED
            tab == RECEIVED -> Word.NO_RECEIVED
            else -> Word.NO_DIALLED
        }
        if (w == Word.NAMES_COME) came(s.came)
        if (w == word) return
        word = w
        main.removeCallbacks(say)
        // (an answer that is only looked up is here before anybody has read that it is awaited)
        if (w != null && w.icon == 0) { note.visibility = View.INVISIBLE; main.postDelayed(say, WAIT_MS) } else say.run()
    }

    private fun came(n: Int) = note.count(if (n > 0) getString(R.string.phone_came, n.toString()) else "")

    private val say = Runnable {
        val w = word
        if (w == null) { note.visibility = View.INVISIBLE; return@Runnable }
        note.set(w.icon, getString(w.title), if (w.how == 0) "" else getString(w.how), if (w.act == 0) null else getString(w.act)) {
            when (w) {
                Word.NO_PHONE -> stock()
                Word.NO_CALLS -> PhoneBook.callsAgain()
                else -> refresh()
            }
        }
        if (w == Word.NAMES_COME) came(PhoneBook.shown.came)
        if (note.visibility != View.VISIBLE) {
            note.visibility = View.VISIBLE
            note.alpha = 0f
            note.fadeTo(1f, Tokens2.MS_pageSwap)
        }
    }

    private companion object {
        const val NAMES = 0
        const val MISSED = 1
        const val RECEIVED = 2
        const val DIALLED = 3

        const val KEYS = "123456789*0#"
        const val MOST_DIGITS = 20
        const val GAP = 8
        const val TOP = Tokens2.CONTENT_TOP
        const val PAD_X = Tokens2.COLUMN_X
        const val PAD_W = Tokens2.COLUMN_W
        const val KEY_W = (PAD_W - 2 * GAP) / 3
        const val KEY_H = 72
        const val KEYS_Y = TOP + NumberField.HEIGHT + GAP
        const val CALL_Y = KEYS_Y + 4 * (KEY_H + GAP)

        const val CARD_X = Tokens2.FREE_X
        const val CARD_W = Tokens2.FREE_W
        /** Under a call: y 48..146, and the gap that cards have between them. */
        const val LOW_Y = TOP + CallHead.HEIGHT + 12
        const val HEAD_DY = 24f
        const val CARD_H = Tokens2.CONTENT_BOTTOM - TOP
        const val INSET = 12
        const val HEAD_H = 60
        const val SPINNER = 24
        const val TABS_W = CARD_W - INSET - GAP - LetterIndex.WIDTH
        const val LIST_Y = INSET + HEAD_H + GAP
        const val LIST_FOOT = 12
        const val BUBBLE_GAP = 20

        const val ROW_END = 18

        /** Fewer circles than this look like a mistake, and a list this short needs no index. */
        const val LEAST_MOST = 3
        const val LEAST_LETTERS = 4
        const val LEAST_INDEXED = 15
        const val WAIT_MS = 400L
        /** A letter's first name stands clear of the fade at the list's top; over it there is only the air under the name before. */
        const val LETTER_DOWN = 10
    }
}
