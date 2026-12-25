package com.abdllh.aura.phone

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.InsetDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.abdllh.aura.R
import com.abdllh.aura.ui.ABtn
import com.abdllh.aura.ui.Fonts
import com.abdllh.aura.ui.IconButton
import com.abdllh.aura.ui.MATCH
import com.abdllh.aura.ui.Motion
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.PressGesture
import com.abdllh.aura.ui.Recolours
import com.abdllh.aura.ui.Spinner
import com.abdllh.aura.ui.Surface
import com.abdllh.aura.ui.SurfaceBackground
import com.abdllh.aura.ui.SurfaceCard
import com.abdllh.aura.ui.Tint
import com.abdllh.aura.ui.Tokens2
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.WRAP
import com.abdllh.aura.ui.anim
import com.abdllh.aura.ui.at
import com.abdllh.aura.ui.box
import com.abdllh.aura.ui.flp
import com.abdllh.aura.ui.glyph
import com.abdllh.aura.ui.label
import com.abdllh.aura.ui.lp
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The parts of the Phone screen (PhonePanel): the pad's keys and its field, a person's row and circle, the row of those called most, the index of letters and its bubble, and the words for a list that
 * is not there. Rows and keys draw themselves, one view each, so a list of a thousand names lays nothing out as it goes by.
 */

/** A role's text for a view that draws it itself: size, weight, and its real outlines. */
private fun textPaint(role: Type.Role, weight: Int = role.weight) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = role.sp
    typeface = Fonts.get(weight)
    Fonts.tune(this)
}

/** One key of the pad, of the glass the app's other small things on the room are made of: its digit, and under the 0 what a long press on it types. Placed with [Surface.at] of [Surface.PILL]. */
internal class KeyView(ctx: Context, @JvmField val key: Char) : View(ctx), Recolours {
    private val plate = SurfaceBackground(ctx, Surface.PILL)
    private val press = Tint(ctx, R.drawable.plate_18) { Palette.fillPress }
    private val gesture = PressGesture(this, PressGesture.CONTROL)
    private val ink = textPaint(Type.dialKey).apply { textAlign = Paint.Align.CENTER }
    private val sub = textPaint(Type.dialSub).apply { textAlign = Paint.Align.CENTER }
    private val word = key.toString()
    private val box = Rect().also { if (key == '*' || key == '#') ink.getTextBounds(word, 0, 1, it) }

    init {
        background = plate
        foreground = PressGesture.plate(press.drawable, OUT)
        isClickable = true
        isFocusable = true
        contentDescription = word
    }

    override fun onLook() {
        plate.recolour()
        press.recolour()
        invalidate()
    }

    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        val x = width / 2f
        ink.color = Palette.ink
        val role = Type.dialKey
        when {
            // (a star hangs from the top of its line: these two stand in the key's middle by what they look like)
            !box.isEmpty -> c.drawText(word, x, height / 2f - box.exactCenterY(), ink)
            key == '0' -> {
                val top = (height - role.line - Type.dialSub.line) / 2f
                sub.color = Palette.ink2
                c.drawText(word, x, top + role.baseline, ink)
                c.drawText("+", x, top + role.line + Type.dialSub.baseline - PLUS_UP, sub)
            }
            else -> c.drawText(word, x, (height - role.line) / 2f + role.baseline, ink)
        }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        // (the room its shadow takes lies over the keys beside it: a finger there is theirs)
        if (e.actionMasked == MotionEvent.ACTION_DOWN && (e.x < OUT || e.y < OUT || e.x >= width - OUT || e.y >= height - OUT)) return false
        gesture.onTouch(e)
        return super.dispatchTouchEvent(e)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean = gesture.tolerant(e) { super.onTouchEvent(it) }

    override fun onDetachedFromWindow() {
        gesture.reset()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val PLUS_UP = 3f
        val OUT = Surface.PILL.outset
    }
}

/** What has been typed, in the middle of its plate, with the key that takes it back at the end the digits grow towards, which is the right in every language. A long number grows smaller. */
internal class NumberField(ctx: Context) : FrameLayout(ctx), Recolours {
    private val plate = Tint(ctx, R.drawable.plate_18) { Palette.fill }
    private val text = ctx.label(Type.dialField, { Palette.ink }, gravity = Gravity.CENTER)
    private val hint = ctx.label(Type.stateBody, { Palette.ink3 }, gravity = Gravity.CENTER)
    val back = IconButton(ctx, R.drawable.ic_backspace, 30, SIDE, HEIGHT, token = { Palette.icon })
    private var shown: CharSequence = ""

    init {
        background = plate.drawable
        addView(text, flp(MATCH, Type.dialField.viewH, Gravity.CENTER_VERTICAL).apply { leftMargin = SIDE; rightMargin = SIDE })
        addView(hint, flp(MATCH, Type.stateBody.viewH, Gravity.CENTER_VERTICAL).apply { leftMargin = 12; rightMargin = 12 })
        addView(back, flp(SIDE, HEIGHT, Gravity.RIGHT))
        back.contentDescription = ctx.getString(R.string.phone_delete)
    }

    override fun onLook() = plate.recolour()

    /** [digits] go left to right and shrink to fit; a name ([isName]) keeps its own direction and is cut at its end. [canDelete]: there is something to take back. */
    fun show(digits: CharSequence, hintWord: CharSequence, isName: Boolean, canDelete: Boolean) {
        back.visibility = if (canDelete) VISIBLE else INVISIBLE
        hint.visibility = if (digits.isEmpty()) VISIBLE else INVISIBLE
        if (hint.text.toString() != hintWord.toString()) hint.text = hintWord
        if (shown.toString() == digits.toString()) return
        shown = digits
        text.textDirection = if (isName) TEXT_DIRECTION_FIRST_STRONG else TEXT_DIRECTION_LTR
        text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Type.dialField.sp)
        val room = width - 2 * SIDE
        val w = text.paint.measureText(digits.toString())
        if (!isName && room > 0 && w > room) text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, (Type.dialField.sp * room / w).coerceAtLeast(LEAST))
        text.text = digits
    }

    companion object {
        const val HEIGHT = 56
        private const val SIDE = 60
        private const val LEAST = 20f
    }
}

/**
 * The circle that stands for a person: the initial on one of six quiet colours, the same one for a name every time, or a figure on grey for a number nobody is known by. One for each size, shared by
 * every row. The colours are the same by day and by night: white stands on them at 4.5:1 and more, and a thin light rim sets them off the night's card.
 */
internal class Initials(ctx: Context, @JvmField val size: Int) {
    private val fills = Array(TOP.size) { i ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0f, 0f, size.toFloat(), TOP[i], BOTTOM[i], Shader.TileMode.CLAMP) }
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = RIM }
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size * INITIAL
        typeface = Fonts.get(500)
        color = WHITE
        Fonts.tune(this)
    }
    private val figure = ctx.getDrawable(R.drawable.ic_person)!!.mutate().apply {
        setTint(WHITE)
        val in_ = (size * (1f - FIGURE) / 2f).roundToInt()
        setBounds(in_, in_, size - in_, size - in_)
    }
    private val box = Rect()

    fun draw(c: Canvas, x: Float, y: Float, name: String) {
        val half = size / 2f
        val letter = Names.initial(name)
        c.save()
        c.translate(x, y)
        c.drawCircle(half, half, half, fills[if (letter.isEmpty()) TOP.size - 1 else Names.colour(name, TOP.size - 1)])
        c.drawCircle(half, half, half - 0.5f, rim)
        if (letter.isEmpty()) figure.draw(c)
        else {
            // (by what the letter looks like: Arabic's hang below their line or stand above it)
            ink.getTextBounds(letter, 0, letter.length, box)
            c.drawText(letter, half - box.exactCenterX(), half - box.exactCenterY(), ink)
        }
        c.restore()
    }

    private companion object {
        const val INITIAL = 0.46f
        const val FIGURE = 0.56f
        const val WHITE = 0xFFFFFFFF.toInt()
        const val RIM = 0x24FFFFFF

        // (blue, teal, violet, clay, green, rose; the last is the grey one)
        val TOP = intArrayOf(0xFF4C74BA.toInt(), 0xFF2F7F80.toInt(), 0xFF7568B8.toInt(), 0xFFA9654A.toInt(), 0xFF457F56.toInt(), 0xFFA65878.toInt(), 0xFF667080.toInt())
        val BOTTOM = intArrayOf(0xFF365894.toInt(), 0xFF215F62.toInt(), 0xFF574A96.toInt(), 0xFF854A34.toInt(), 0xFF31623F.toInt(), 0xFF823F5C.toInt(), 0xFF4B5462.toInt())
    }
}

/** The other side of a call: their circle as the lists have it, and a ring of green round it while it rings and while they talk. No pulse on a moving car. */
internal class CallFace(ctx: Context) : View(ctx), Recolours {
    private val circle = Initials(ctx, DISC)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }

    /** Their name; "" for a number nobody is known by. */
    var who = ""
        set(v) {
            if (v == field) return
            field = v
            invalidate()
        }

    var ring = false
        set(v) {
            if (v == field) return
            field = v
            invalidate()
        }

    init { onLook() }

    override fun onLook() {
        line.color = Palette.green
        invalidate()
    }

    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        val m = SIZE / 2f
        circle.draw(c, m - DISC / 2f, m - DISC / 2f, who)
        if (ring) c.drawCircle(m, m, m - 1f, line)
    }

    companion object {
        const val SIZE = 68
        /** A thin line of the card shows between it and the ring. */
        private const val DISC = 60
    }
}

/**
 * The call that goes on, over the Phone screen's card, where the other screens have its banner: who it is, how it stands, and Mute. Hanging up is the big button under the pad, and only that one.
 * It is laid out as the banner is, in both languages (the button on the driver's side, the face at the far end), so that nothing moves as he answers. [PhonePanel] brings it and
 * takes it away.
 */
internal class CallHead(ctx: Context, onMute: () -> Unit) : SurfaceCard(ctx, Surface.CARD) {
    private val face = CallFace(ctx)
    private val name = ctx.label(Type.callName, { Palette.ink }, gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL)
    private val sub = ctx.label(Type.callSub, { Palette.ink2 }, gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL)
    private val mute = ABtn(ctx)

    init {
        addView(face, at(FACE_X, (HEIGHT - CallFace.SIZE) / 2, CallFace.SIZE, CallFace.SIZE))
        addView(name, Type.callName.box(TEXT_X, 10, TEXT_W))
        addView(sub, Type.callSub.box(TEXT_X, 52, TEXT_W))
        mute.size = ABtn.Size.CALL
        mute.sidePad = 6
        mute.setText(R.string.call_mute)
        mute.icon(R.drawable.ic_mic_off, 26)
        mute.setOnClickListener { onMute() }
        addView(mute, at(EDGE, EDGE, MUTE_W, ABtn.Size.CALL.height))
    }

    fun bind() {
        val state = Calls.state
        val title = Calls.title(context)
        if (name.text.toString() != title) name.text = title
        face.who = Calls.who
        face.ring = state == Calls.State.TALKING
        sub.setText(when (state) {
            Calls.State.DIALING -> R.string.call_dialing
            Calls.State.TALKING -> R.string.call_sub_talking
            else -> R.string.call_ended
        })
        // (over: nothing left to press)
        mute.visibility = if (state == Calls.State.DIALING || state == Calls.State.TALKING) VISIBLE else INVISIBLE
        val kind = if (Calls.micMuted) ABtn.Kind.SELECTED else ABtn.Kind.TONAL
        if (mute.kind != kind) mute.kind = kind
    }

    companion object {
        const val HEIGHT = 98
        private const val EDGE = 13
        private const val MUTE_W = 138
        private const val FACE_X = Tokens2.FREE_W - 14 - CallFace.SIZE
        private const val TEXT_X = EDGE + MUTE_W + 14
        private const val TEXT_W = FACE_X - 12 - TEXT_X
    }
}

/** Somebody in a list: the circle, the name over the number, and a green handset at the far end that says what a tap does. The whole row is the button. */
internal class PersonRow(ctx: Context, private val rtl: Boolean, private val initials: Initials) : View(ctx), Recolours {
    private val nameInk = textPaint(Type.resultTitle)
    private val numberInk = textPaint(Type.rowHint)
    private val plate = Tint(ctx, R.drawable.plate_16) { Palette.fill }
    private val press = Tint(ctx, R.drawable.plate_18) { Palette.fillPress }
    private val handset = Tint(ctx, R.drawable.ic_phone) { Palette.green }
    private var seenDark = Palette.dark

    var name = ""
        private set
    var number = ""
        private set
    private var shown = ""
    private var mark: IntRange? = null
    private var times = 1
    private var end = -1
    private var cut = ""
    private var cutRoom = -1f

    init {
        layoutParams = AbsListView.LayoutParams(MATCH, HEIGHT)
        isClickable = true
        isFocusable = true
    }

    /** [shown]: the number in its groups, [mark] what was typed of it. [end]: the room left free at the far side, where the index lies. */
    fun bind(name: String, number: String, shown: String, mark: IntRange?, times: Int, end: Int) {
        if (seenDark != Palette.dark) onLook()
        this.name = name
        this.number = number
        this.shown = shown
        this.mark = mark
        this.times = times
        if (end != this.end) {
            this.end = end
            val far = (end - 4).coerceAtLeast(EDGE)
            foreground = PressGesture.plate(InsetDrawable(press.drawable, if (rtl) far else EDGE, 2, if (rtl) EDGE else far, 2))
        }
        cutRoom = -1f
        isClickable = number.isNotEmpty() // (a hidden number cannot be called)
        contentDescription = if (name.isEmpty()) shown else "$name $shown"
        invalidate()
    }

    override fun onLook() {
        seenDark = Palette.dark
        plate.recolour()
        press.recolour()
        handset.recolour()
        invalidate()
    }

    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val mid = height / 2f
        initials.draw(c, if (rtl) w - START - initials.size else START, mid - initials.size / 2f, name)

        val callable = number.isNotEmpty()
        val far = end.toFloat()
        if (callable) {
            val left = (if (rtl) far else w - far - PLATE).roundToInt()
            val top = (mid - PLATE / 2f).roundToInt()
            plate.drawable.setBounds(left, top, left + PLATE, top + PLATE)
            plate.drawable.draw(c)
            val in_ = (PLATE - HANDSET) / 2
            handset.drawable.setBounds(left + in_, top + in_, left + in_ + HANDSET, top + in_ + HANDSET)
            handset.drawable.draw(c)
        }

        val from = START + initials.size + GAP
        val x = if (rtl) w - from else from
        val many = if (times > 1) "($times)" else ""
        val manyW = if (many.isEmpty()) 0f else numberInk.measureText(many) + MANY_GAP
        val room = w - from - far - PLATE - GAP - manyW
        if (room != cutRoom) {
            cutRoom = room
            cut = TextUtils.ellipsize(name.ifEmpty { shown.ifEmpty { context.getString(R.string.phone_hidden) } }, nameInk, room, TextUtils.TruncateAt.END).toString()
        }
        val two = name.isNotEmpty() && shown.isNotEmpty()
        val top = (height - Type.resultTitle.line - Type.rowHint.line + LINES_IN) / 2f
        val y = if (two) top + Type.resultTitle.baseline else mid + 0.335f * nameInk.textSize
        nameInk.color = Palette.ink
        nameInk.textAlign = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(cut, x, y, nameInk)
        numberInk.color = Palette.ink2
        if (many.isNotEmpty()) {
            val nameW = nameInk.measureText(cut) + MANY_GAP
            c.drawText(many, if (rtl) x - nameW - (manyW - MANY_GAP) else x + nameW, y, numberInk)
        }
        if (two) drawNumber(c, x, top + Type.resultTitle.line - LINES_IN + Type.rowHint.baseline)
    }

    /** Left to right in every language, from its own left edge, the typed digits in the accent's ink. */
    private fun drawNumber(c: Canvas, x: Float, y: Float) {
        var at = if (rtl) x - numberInk.measureText(shown) else x
        val m = mark
        if (m == null) { c.drawText(shown, at, y, numberInk); return }
        for ((i, part) in listOf(shown.substring(0, m.first), shown.substring(m.first, m.last + 1), shown.substring(m.last + 1)).withIndex()) {
            if (part.isEmpty()) continue
            numberInk.color = if (i == 1) Palette.accentInk else Palette.ink2
            c.drawText(part, at, y, numberInk)
            at += numberInk.measureText(part)
        }
    }

    companion object {
        const val HEIGHT = 68
        const val CIRCLE = 48
        private const val START = 18f
        private const val GAP = 14f
        private const val EDGE = 8
        private const val PLATE = 48
        private const val HANDSET = 26
        private const val MANY_GAP = 8f
        /** The two line boxes lie into each other by this much: the number belongs to the name over it. */
        private const val LINES_IN = 2
    }
}

/** The people called most, as circles over the list: a tap calls. They come from the call lists by themselves, there is nothing to set up. */
internal class MostRow(ctx: Context, private val rtl: Boolean, initials: Initials, pick: (Person) -> Unit) : ViewGroup(ctx) {
    private inner class Cell(ctx: Context, private val initials: Initials) : View(ctx), Recolours {
        private val ink = textPaint(Type.gridLabel).apply { textAlign = Paint.Align.CENTER }
        private val gesture = PressGesture(this, PressGesture.ICON)
        private var word = ""
        var person: Person? = null
            set(v) {
                field = v
                visibility = if (v == null) INVISIBLE else VISIBLE
                contentDescription = v?.name
                cutWord()
                invalidate()
            }

        init { isClickable = true }

        override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) = cutWord()

        private fun cutWord() {
            val name = person?.name ?: return
            val room = width - 8f
            if (room <= 0) return
            word = if (ink.measureText(name) <= room) name else TextUtils.ellipsize(Names.short(name), ink, room, TextUtils.TruncateAt.END).toString()
        }

        override fun onLook() = invalidate()

        override fun hasOverlappingRendering() = false

        override fun onDraw(c: Canvas) {
            val p = person ?: return
            initials.draw(c, (width - initials.size) / 2f, TOP, p.name)
            ink.color = Palette.ink
            c.drawText(word, width / 2f, TOP + initials.size + WORD_GAP + Type.gridLabel.baseline, ink)
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            gesture.onTouch(e)
            return super.dispatchTouchEvent(e)
        }

        override fun onDetachedFromWindow() {
            gesture.reset()
            super.onDetachedFromWindow()
        }
    }

    private val cells = List(People.MOST) { Cell(ctx, initials).apply { setOnClickListener { person?.let(pick) } } }

    /** The room left free at the far side, as the rows have it. */
    private var end = 0
    private var seenDark = Palette.dark

    init {
        layoutParams = AbsListView.LayoutParams(MATCH, HEIGHT)
        for (c in cells) addView(c)
    }

    fun bind(people: List<Person>, end: Int) {
        if (seenDark != Palette.dark) { seenDark = Palette.dark; for (c in cells) c.invalidate() } // (scrolled away while the theme changed)
        for ((i, c) in cells.withIndex()) if (c.person !== people.getOrNull(i)) c.person = people.getOrNull(i)
        if (end != this.end) { this.end = end; requestLayout() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), HEIGHT)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val room = r - l - SIDE - end
        val w = room / cells.size
        for ((i, c) in cells.withIndex()) {
            val x = SIDE + i * w
            val left = if (rtl) r - l - x - w else x
            c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(HEIGHT, MeasureSpec.EXACTLY))
            c.layout(left, 0, left + w, HEIGHT)
        }
    }

    override fun hasOverlappingRendering() = false

    companion object {
        const val HEIGHT = 112
        const val CIRCLE = 60
        private const val SIDE = 4
        private const val TOP = 8f
        private const val WORD_GAP = 4f
    }
}

/**
 * The letters along the card's far edge, only those there are names under. A finger on them takes the list to a letter at once, wherever along them it lands and moves; [onHeld] tells which, and
 * [onLetGo] that it is over. Where there are more letters than room, every other place is a dot, and the finger still finds each.
 */
internal class LetterIndex(ctx: Context) : View(ctx), Recolours {
    private val ink = textPaint(Type.rowHint, 500).apply { textAlign = Paint.Align.CENTER }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val plate = Tint(ctx, R.drawable.plate_18) { Palette.fill }
    private var letters = ""
    private var places = 0
    private var pitch = 0f
    private var first = 0f
    private var at = -1
    var onHeld: ((letter: Int, y: Float) -> Unit)? = null
    var onLetGo: (() -> Unit)? = null

    fun set(s: String) {
        if (s == letters) return
        letters = s
        arrange()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) = arrange()

    private fun arrange() {
        val n = letters.length
        if (n == 0 || height == 0) { places = 0; return }
        val tall = height - 2 * EDGE // (what hangs from the last letter has to show)
        val room = tall / LEAST
        places = if (n <= room) n else room - (1 - room % 2) // (an odd number: a letter at both ends)
        pitch = min(tall.toFloat() / places, MOST)
        first = (height - places * pitch) / 2f
    }

    /** Which letter stands at a place. */
    private fun letterAt(place: Int) = if (places == letters.length) place else (place * (letters.length - 1f) / (places - 1)).roundToInt()

    override fun onLook() {
        plate.recolour()
        invalidate()
    }

    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        if (places == 0) return
        val x = width / 2f
        val all = places == letters.length
        if (at >= 0) {
            plate.drawable.setBounds(((width - PLATE) / 2f).roundToInt(), first.roundToInt(), ((width + PLATE) / 2f).roundToInt(), (first + places * pitch).roundToInt())
            plate.drawable.draw(c)
        }
        // (the letter under the finger, or the dot it is behind)
        var near = at
        if (at >= 0 && !all) {
            near = 0
            while (near + 2 < places && letterAt(near + 2) <= at) near += 2
            if (letterAt(near) != at) near++
        }
        for (i in 0 until places) {
            val y = first + (i + 0.5f) * pitch
            val color = if (i == near) Palette.accentInk else Palette.ink2
            if (!all && i % 2 == 1) {
                dot.color = if (i == near) color else Palette.ink3
                c.drawCircle(x, y, if (i == near) 3.5f else 2f, dot)
            } else {
                val n = letterAt(i)
                ink.color = color
                c.drawText(letters, n, n + 1, x, y + 0.335f * ink.textSize, ink)
            }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (places == 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val n = ((e.y - first) / (places * pitch) * letters.length).toInt().coerceIn(0, letters.length - 1)
                if (n != at) { at = n; invalidate() }
                onHeld?.invoke(n, e.y.coerceIn(first, first + places * pitch))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> letGo()
        }
        return true
    }

    private fun letGo() {
        if (at < 0) return
        at = -1
        invalidate()
        onLetGo?.invoke()
    }

    override fun onDetachedFromWindow() {
        letGo()
        super.onDetachedFromWindow()
    }

    companion object {
        const val WIDTH = 56
        private const val PLATE = 36
        private const val EDGE = 6
        /** Between two letters: at least, and at most. */
        private const val LEAST = 23
        private const val MOST = 28f
    }
}

/** The letter under the finger, large, beside it. */
internal class LetterBubble(ctx: Context) : View(ctx), Recolours {
    private val plate = Tint(ctx, R.drawable.plate_23) { Palette.accent }
    private val ink = textPaint(Type.dialKey)
    private val box = Rect()
    private var letter = ""
    private var up = false

    init {
        background = plate.drawable
        visibility = INVISIBLE
        alpha = 0f
    }

    override fun onLook() {
        plate.recolour()
        invalidate()
    }

    fun show(c: Char, y: Float) {
        translationY = y
        if (letter != c.toString()) {
            letter = c.toString()
            ink.getTextBounds(letter, 0, 1, box)
            invalidate()
        }
        if (up) return // (a finger that keeps moving must not start its fade over and over)
        up = true
        visibility = VISIBLE
        anim(Motion.XSHORT, Motion.ENTER).alpha(1f).withEndAction(null).start()
    }

    fun hide() {
        if (!up) return
        up = false
        anim(Tokens2.MS_release, Motion.EXIT).alpha(0f).withEndAction { visibility = INVISIBLE }.start()
    }

    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        ink.color = Palette.onAccent
        c.drawText(letter, width / 2f - box.exactCenterX(), height / 2f - box.exactCenterY(), ink)
    }

    companion object { const val SIZE = 76 }
}

/** The middle of the card when there is no list to show: what is the matter in a few words, what to do about it, and the button that does it. */
internal class StateNote(ctx: Context) : LinearLayout(ctx) {
    private val picture = ImageView(ctx).glyph { Palette.ink3 }
    private val spinner = Spinner(ctx, 36)
    private val title = ctx.label(Type.stateTitle, { Palette.ink }, gravity = Gravity.CENTER)
    private val body = ctx.label(Type.stateBody, { Palette.ink2 }, lines = 3, gravity = Gravity.CENTER)
    private val button = ABtn(ctx)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        addView(picture, lp(ICON, ICON).apply { bottomMargin = 14 })
        addView(spinner, lp(36, 36).apply { bottomMargin = 18 })
        addView(title, lp(MATCH, Type.stateTitle.viewH))
        addView(body, lp(TEXT_W, WRAP).apply { topMargin = 6 })
        addView(button, lp(WRAP, WRAP).apply { topMargin = 22 })
        button.kind = ABtn.Kind.PRIMARY
        button.minWidth = 220
    }

    /** [icon] 0: something is on its way, and a spinner says so. No [act], no button. */
    fun set(icon: Int, titleWord: CharSequence, bodyWord: CharSequence, act: CharSequence?, onAct: () -> Unit) {
        picture.visibility = if (icon == 0) GONE else VISIBLE
        spinner.visibility = if (icon == 0) VISIBLE else GONE
        if (icon != 0) picture.setImageResource(icon)
        title.text = titleWord
        body.visibility = if (bodyWord.isEmpty()) GONE else VISIBLE
        body.text = bodyWord
        button.visibility = if (act == null) GONE else VISIBLE
        if (act != null) {
            button.text = act
            button.setOnClickListener { onAct() }
        }
    }

    /** Only the words under the title: the count, while names come. */
    fun count(word: CharSequence) {
        body.visibility = if (word.isEmpty()) GONE else VISIBLE
        if (body.text.toString() != word.toString()) body.text = word
    }

    private companion object {
        const val ICON = 52
        const val TEXT_W = 500
    }
}
