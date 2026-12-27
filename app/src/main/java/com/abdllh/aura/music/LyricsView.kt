package com.abdllh.aura.music

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.text.PrecomputedText
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.abdllh.aura.R
import com.abdllh.aura.ui.AText
import com.abdllh.aura.ui.Fonts
import com.abdllh.aura.ui.MATCH
import com.abdllh.aura.ui.Motion
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.Recolours
import com.abdllh.aura.ui.Tokens2
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.WRAP
import com.abdllh.aura.ui.enter
import com.abdllh.aura.ui.exit
import com.abdllh.aura.ui.fadeTo
import com.abdllh.aura.ui.flp
import com.abdllh.aura.ui.iconView
import com.abdllh.aura.ui.label
import com.abdllh.aura.ui.lp
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * Apple Music / Naghm-style synced lyrics on the AMRI 2.0 Music panel (both side column and full-screen view).
 *
 * - With real word or syllable times (LyricsPlus Apple Music, BetterLyrics TTML, Enhanced LRC, LyricsServer, Naghm) a soft light runs through the words; a word rises a little as it is sung and stays,
 *   and a held note swells and glows. Never fakes word drift on line-only lyrics: a line with no words' times is lit whole.
 * - When the song goes on to another line the lines below follow one after the other, each on its own glide, instead of the list scrolling as a block; the line before stays lit until its last word is sung.
 * - Breathing 3-dot Apple Music interludes (`•••`) for instrumental intros and long breaks.
 * - Nothing is made in a frame and nothing is laid out when a line changes. When and how far everything moves is [SongClock], [WordLight], [LineTurns] and [Glide] (LyricMotion.kt).
 */
internal class LyricsView(c: Context, private val big: Boolean = false) : FrameLayout(c), Recolours {
    private val lineRole = if (big) Type.lyricFull else Type.lyric
    private val nowRole = if (big) Type.lyricFullNow else Type.lyricNow
    /** No line can be lit, beside the song: five lines to read and tap, closer together. */
    private val asList: Boolean get() = !big && (!synced || needSync)
    private val gap: Int get() = if (big) GAP_BIG else if (asList) GAP_LIST else GAP
    /** Where the first line's box lies in this view, and where the line being sung stands below it. */
    private val firstTop: Int get() = if (big) FIRST_TOP_BIG else if (asList) FIRST_TOP_LIST else FIRST_TOP
    private val slot = if (big) SLOT_BIG else 0
    private val lastBottom = if (big) LAST_BOTTOM_BIG else LAST_BOTTOM_LIST
    /** The side a song's lines start from: the song's own, not the screen's ([LyricsEngine.dominantRtl]). An English song on the Arabic screen stood with its lines ragged on the left up to 2.0.0-beta.16. */
    private var fromRight = Fonts.arabicUi
    /** A line at the smaller role is the larger one at this scale. */
    private val small = lineRole.px.toFloat() / nowRole.px
    private val rowPitch = nowRole.line + ROW_EXTRA
    private val ascent = nowRole.px * 1.085f
    private val smallDy = lineRole.baseline - ascent * small
    /** A row is laid out from the font's ascent, which is a little over what the role's line box leaves above the baseline. */
    private val litDy = kotlin.math.round(nowRole.baseline - ascent)

    private val scroll = ScrollView(c).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(if (big) 60 else 48)
    }
    private val list = LineList(c)
    private val statusBox: LinearLayout
    private val status = c.label(if (big) Type.stateTitle else Type.stateBody, { Palette.ink2 }, lines = 2)
    /** While the song is listened to for its timing: a quiet note at the column's foot. */
    private val note: LinearLayout
    private val noteIcon: ImageView
    private val noteText: AText
    /** Underlying lyrics lines from [Lyrics.Result] (kept intact for [timeLines] comparisons and tap callbacks). */
    private var sourceLines: List<Lyrics.Line> = emptyList()
    /** Optional 1:1 Arabic translations keyed by index inside [sourceLines]. */
    private var translations: Map<Int, String> = emptyMap()
    /** Display rows shown in [list], including synthesized breathing interludes (`•••`). */
    private var displayRows: List<LyricsEngine.DisplayRow> = emptyList()
    private var views: List<Line> = emptyList()
    private var synced = false
    private var current = -1
    private var touchedAt = 0L
    /** Distance-based windowing: off while a hand is on the list, and until it follows again. */
    private var windowOn = true
    /** Brief window after a line change where the wave transition starts, so the 1s seek tick yields one frame. */
    private var waveBusyUntil = 0L

    var onLineTap: ((Lyrics.Line) -> Unit)? = null
    /**
     * A timed line held down (1.15: the music screen offers to forget a saved timing; 1.18: on Naghm's song it measures
     * the Bluetooth sound's delay with it); true when it did something.
     */
    var onLineHold: ((Lyrics.Line) -> Boolean)? = null

    // ---- the song's clock
    /** Word by word: the owner's setting (Settings → Music). Off: whole lines. */
    var wordsOn = true
        set(v) {
            if (v == field) return
            field = v
            setTurns()
            relight()
        }
    private val clock = SongClock()
    private val songPlaying get() = clock.running
    /** When each display row takes over (song ms). */
    private var turnsAt = LongArray(0)
    /** How many lines are lit though another has taken over ([Line.over]). */
    private var overs = 0

    /** The soft edge of the light, from a sung letter's ink to that of one not yet sung ([EDGE] of the letters' size): one for words that read to the right, one for the others. */
    private val soft = nowRole.px * EDGE
    private lateinit var edgeRight: LinearGradient
    private lateinit var edgeLeft: LinearGradient

    private fun makeEdges() {
        val ink = Palette.lyricLit
        val dim = Palette.withAlpha(ink, UNSUNG)
        edgeRight = LinearGradient(0f, 0f, soft, 0f, ink, dim, Shader.TileMode.CLAMP)
        edgeLeft = LinearGradient(0f, 0f, -soft, 0f, ink, dim, Shader.TileMode.CLAMP)
    }

    /** Unknown position: no line lit, all of them there to be read and tapped (Bluetooth: until a line is tapped or the next song starts). */
    var needSync = false
        set(v) {
            if (v == field) return
            field = v
            windowOn = true
            pad()
            if (v) {
                allOff()
                current = -1
                place(animate = true, to = 0)
            }
        }

    init {
        makeEdges()
        scroll.addView(list, LayoutParams(MATCH, WRAP))
        addView(scroll, flp(MATCH, MATCH))
        scroll.setOnTouchListener { _, e ->
            touchedAt = SystemClock.elapsedRealtime()
            removeCallbacks(followAgain)
            if (windowOn && e.actionMasked == MotionEvent.ACTION_MOVE) { windowOn = false; place(animate = true) }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) postDelayed(followAgain, FOLLOW_AFTER_TOUCH_MS)
            false
        }

        statusBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.START; visibility = View.GONE }
        status.alignStart = true
        statusBox.addView(status, lp(MATCH, WRAP))
        addView(statusBox, flp(MATCH, WRAP, Gravity.TOP).apply { setMargins(SIDE, (if (big) FIRST_TOP_BIG else STATUS_TOP) + STATUS_DY, SIDE, 0) })

        noteIcon = c.iconView(R.drawable.ic_mic, 24) { Palette.ink3 }
        noteText = c.label(Type.rowHint, { Palette.ink3 })
        note = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            addView(noteIcon, lp(24, 24))
            addView(noteText, lp(WRAP, Type.rowHint.viewH).apply { marginStart = 8 })
        }
        addView(note, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.START).apply { setMargins(SIDE, 0, SIDE, NOTE_BOTTOM) })
    }

    /** The song's accent hue from [Backdrop], used for subtle luminous glow accents in Day theme. */
    fun wordColours(pill: Int, ink: Int) {
        wordFill = pill
        wordInk = ink
        views.getOrNull(current)?.invalidate()
    }

    private var wordFill = Palette.wordPill
    private var wordInk = Palette.wordPillInk

    /**
     * Briefly true right as a line-transition wave starts so the 1-second seek tick waits a beat and does not compete
     * with the cascade. Never stalls continuously during 60 fps word sweeps.
     */
    val pillMoving: Boolean get() = SystemClock.uptimeMillis() < waveBusyUntil

    private var noteShown = false

    /**
     * The timing by listening at work ([text]: what it does, with how much is timed; [icon]: the microphone while it
     * listens), or nothing (null). It comes and goes; a new text replaces the old in place.
     */
    fun note(text: CharSequence?, icon: Int = R.drawable.ic_mic) {
        val want = text != null
        if (want) { noteText.text = text; noteIcon.setImageResource(icon) }
        if (want == noteShown) return
        noteShown = want
        if (want) note.enter(dy = 6f) else note.exit(dy = 4f) { if (!noteShown) note.visibility = View.GONE }
    }

    override fun onLook() {
        makeEdges()
        for (v in views) {
            v.setTextColor(Palette.lyricLit)
            v.invalidate()
        }
        place(animate = false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pad()
    }

    /** Room above the first line and below the last, so that the last can stand in the slot. */
    private fun pad() {
        val h = height
        if (h == 0) return
        val bottom = (h - firstTop - slot).coerceAtLeast(0)
        if (list.paddingTop == firstTop && list.paddingBottom == bottom) return
        list.setPadding(0, firstTop, 0, bottom)
        centerOnLayout = true
    }

    /** A message instead of lyrics (still looking), at the top line's place; nothing at all with an empty one. */
    fun showStatus(text: String) {
        drop()
        sourceLines = emptyList(); displayRows = emptyList(); views = emptyList(); current = -1
        list.removeAllViews()
        status.text = text
        statusBox.animate().cancel()
        if (statusBox.visibility != View.VISIBLE) statusBox.alpha = 0f
        statusBox.visibility = View.VISIBLE
        if (isShown) statusBox.fadeTo(1f, Motion.SHORT) else statusBox.alpha = 1f
        scroll.visibility = View.GONE
    }

    /**
     * Another song is being looked up: what shows steps back, still there, until the answer replaces it, instead of a
     * "looking" line flashing between two songs that both have lyrics (the cached answer comes a moment later).
     */
    fun dim() {
        if (scroll.visibility == View.VISIBLE && list.childCount > 0) {
            for (v in views) { v.isClickable = false; v.isLongClickable = false }
            allOff()
            sourceLines = emptyList(); displayRows = emptyList(); views = emptyList(); current = -1
            scroll.fadeTo(0.25f)
        } else if (statusBox.visibility == View.VISIBLE) statusBox.fadeTo(0.25f)
    }

    // ---- making the lines
    private var pending: Lyrics.Result? = null
    private var pendingRows: List<LyricsEngine.DisplayRow>? = null
    private var texts: List<CharSequence>? = null
    private var times: List<LongArray?>? = null
    private var made = ArrayList<Line>()
    private var gen = 0
    private var centerOnLayout = false

    private fun drop() {
        gen++
        pending = null; pendingRows = null; texts = null; times = null; made = ArrayList()
        onLaid = null
        removeCallbacks(buildStep); removeCallbacks(idleBuild); removeCallbacks(letGoLater); removeCallbacks(readyNext)
        overs = 0
    }

    private var onLaid: (() -> Unit)? = null

    fun whenLaid(f: () -> Unit) {
        if (pending == null && (views.isEmpty() || (!centerOnLayout && list.laidFor(views.size)))) { onLaid = null; f() } else onLaid = f
    }

    fun show(r: Lyrics.Result) {
        drop()
        val g = gen
        sourceLines = r.lines
        translations = emptyMap()
        val rows = LyricsEngine.buildDisplayRows(r.lines, r.synced)
        displayRows = rows
        fromRight = LyricsEngine.dominantRtl(r.lines, Fonts.arabicUi)
        synced = r.synced
        current = -1
        windowOn = true
        views = emptyList()
        turnsAt = if (r.synced) LineTurns.of(rows, LongArray(rows.size) { -1L }) else LongArray(0) // (until the lines are made and their words' ends known)
        pending = r
        pendingRows = rows
        pad()
        val plain = rows.map { if (it.isInterlude) BLANK else it.line.text.ifBlank { BLANK } }
        val params = if (Build.VERSION.SDK_INT >= 28) template().textMetricsParams else null
        worker.execute {
            val out: List<CharSequence> = if (params == null || Build.VERSION.SDK_INT < 28) plain
                else plain.map { t -> try { PrecomputedText.create(t, params) } catch (_: Throwable) { t } }
            val wt = if (r.synced) rows.map { row ->
                if (!row.isInterlude && row.sourceIndex in r.lines.indices) Words.times(r.lines, row.sourceIndex) else null
            } else null
            post {
                if (g != gen) return@post
                texts = out
                times = wt
                if (isShown) buildStep.run() else postDelayed(idleBuild, IDLE_BUILD_MS)
            }
        }
    }

    private val buildStep = object : Runnable {
        override fun run() {
            val rows = pendingRows ?: return
            val t = texts ?: return
            val end = minOf(made.size + LINES_PER_FRAME, rows.size)
            for (k in made.size until end) made.add(line(rows[k], t[k], times?.getOrNull(k)))
            if (made.size < rows.size) postOnAnimation(this) else attach()
        }
    }

    private val idleBuild = Runnable { if (pending != null && texts != null) buildStep.run() }

    private fun finishNow() {
        val r = pending ?: return
        val rows = pendingRows ?: return
        removeCallbacks(buildStep); removeCallbacks(idleBuild)
        val t = texts ?: rows.map { if (it.isInterlude) BLANK else it.line.text.ifBlank { BLANK } }
        val wt = times ?: if (r.synced) rows.map { row ->
            if (!row.isInterlude && row.sourceIndex in r.lines.indices) Words.times(r.lines, row.sourceIndex) else null
        } else null
        for (k in made.size until rows.size) made.add(line(rows[k], t[k], wt?.getOrNull(k)))
        attach()
    }

    /** On the screen: nothing runs for a list nobody sees (beside the song and alone on the screen there are two, told the same things). */
    private var inSight = false

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        inSight = isVisible
        if (isVisible) for (v in views) if (v.activeLine) v.syncFrame()
        if (isVisible && pending != null && texts != null) { removeCallbacks(idleBuild); removeCallbacks(buildStep); post(buildStep) }
    }

    private fun attach() {
        pending = null
        pendingRows = null
        list.removeAllViews()
        views = made
        made = ArrayList()
        for (v in views) list.addView(v)
        setTurns()
        views.getOrNull(current)?.let { light(it, wash = false) } // (the song was in it before it was made)
        statusBox.animate().cancel()
        statusBox.visibility = View.GONE
        scroll.visibility = View.VISIBLE
        centerOnLayout = true
        if (isShown && onLaid == null) { scroll.animate().cancel(); scroll.alpha = 0f; scroll.fadeTo(1f, Motion.SHORT) }
        else { scroll.animate().cancel(); scroll.alpha = 1f }
    }

    private fun style(v: Line) {
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, nowRole.sp)
        v.typeface = Fonts.of(nowRole)
        v.setTextColor(Palette.lyricLit)
        v.alignStart = true
        v.layoutDirection = if (fromRight) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        v.textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
        v.setLineSpacing(rowPitch - nowRole.viewH.toFloat(), 1f)
        v.hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        if (Build.VERSION.SDK_INT >= 28) v.isFallbackLineSpacing = false
        v.setPadding(SIDE, PILL_ROOM_TOP, SIDE, PILL_ROOM_BOTTOM)
    }

    private var templateLine: Line? = null

    private fun template(): Line = templateLine ?: Line(context, this).also { style(it); templateLine = it }

    /** Shows or clears 1:1 Arabic translations underneath each lyric line without disturbing word timings. */
    fun setTranslations(map: Map<Int, String>?) {
        val next = map ?: emptyMap()
        if (next == translations) return
        translations = next
        if (views.isEmpty()) return
        for ((k, v) in views.withIndex()) {
            val row = displayRows.getOrNull(k)
            val tr = if (row != null && !row.isInterlude && row.sourceIndex >= 0) translations[row.sourceIndex] else null
            v.setTranslationText(tr)
        }
        centerOnLayout = true
        list.requestLayout()
    }

    private fun line(row: LyricsEngine.DisplayRow, text: CharSequence, wordTimes: LongArray?): Line = Line(context, this).apply {
        style(this)
        try { setText(text) } catch (_: IllegalArgumentException) { setText(text.toString()) }
        note = row.isInterlude
        if (!row.isInterlude) {
            words(wordTimes, row.line)
            if (row.sourceIndex >= 0) setTranslationText(translations[row.sourceIndex])
        }
        if (synced) takeTaps(this)
        wantAlpha = -1f
    }

    private fun takeTaps(v: Line) {
        v.isClickable = true
        v.setOnClickListener(tapLine)
        v.setOnLongClickListener(holdLine)
    }

    private val tapLine = View.OnClickListener { v ->
        if (v.alpha > 0.05f) {
            val row = displayRows.getOrNull(views.indexOf(v)) ?: return@OnClickListener
            val target = if (row.sourceIndex in sourceLines.indices) sourceLines[row.sourceIndex] else row.line
            onLineTap?.invoke(target)
        }
    }
    private val holdLine = View.OnLongClickListener { v ->
        val row = displayRows.getOrNull(views.indexOf(v)) ?: return@OnLongClickListener false
        if (row.sourceIndex in sourceLines.indices) onLineHold?.invoke(sourceLines[row.sourceIndex]) ?: false else false
    }

    /**
     * Times (or newly arrived real word/syllable timings) for the lines already shown: updates word/syllable timings
     * in place with zero layout jump whenever the same lines are already displayed. Line times that are others too
     * (beta 16: another source's) take the breaks between the lines with them; where those fall elsewhere, the lines go up anew.
     */
    fun timeLines(r: Lyrics.Result) {
        if (!r.synced) return
        val same = pending == null && sourceLines.size == r.lines.size && views.size == displayRows.size &&
            r.lines.indices.all { Words.sameText(sourceLines[it].text, r.lines[it].text) }
        if (!same || !synced) { show(r); return }
        val moved = !Lyrics.sameTiming(sourceLines, r.lines)
        val fresh = if (moved) LyricsEngine.buildDisplayRows(r.lines, true) else emptyList()
        if (moved && (fresh.size != displayRows.size || fresh.indices.any { fresh[it].isInterlude != displayRows[it].isInterlude || fresh[it].sourceIndex != displayRows[it].sourceIndex })) {
            // (the same words: what is written under them stays)
            val under = translations
            show(r)
            translations = under
            return
        }
        sourceLines = r.lines
        val updatedRows = ArrayList<LyricsEngine.DisplayRow>(displayRows.size)
        for ((k, row) in displayRows.withIndex()) {
            val v = views[k]
            if (moved) {
                val n = fresh[k]
                updatedRows.add(n)
                if (!n.isInterlude) v.words(Words.times(r.lines, n.sourceIndex), n.line)
            } else if (!row.isInterlude && row.sourceIndex in r.lines.indices) {
                val srcLine = r.lines[row.sourceIndex]
                val nextMs = r.lines.getOrNull(row.sourceIndex + 1)?.ms ?: (srcLine.ms + 4500L)
                val endMs = if (srcLine.endMs > srcLine.ms) srcLine.endMs else nextMs
                updatedRows.add(LyricsEngine.DisplayRow(row.sourceIndex, srcLine.ms, endMs, srcLine, false))
                v.words(Words.times(r.lines, row.sourceIndex), srcLine)
            } else {
                updatedRows.add(row)
            }
        }
        displayRows = updatedRows
        setTurns()
        relight()
    }

    // ---- following the song
    /** When each row takes over and until when it stays lit: anew when the lines are made, when their times change and when the words' light is switched on or off. */
    private fun setTurns() {
        val rows = displayRows
        if (!synced || views.size != rows.size) return
        val ends = LongArray(rows.size) { if (wordsOn) views[it].light?.end ?: -1L else -1L }
        turnsAt = LineTurns.of(rows, ends)
        for ((k, v) in views.withIndex()) {
            v.litUntil = LineTurns.litUntil(rows, ends, k)
            v.dotsFrom = turnsAt[k]
            v.dotsTo = if (k + 1 < rows.size) turnsAt[k + 1] else rows[k].endMs
        }
    }

    /** The lit lines word by word or whole, as their times and the setting say now. */
    private fun relight() {
        for (v in views) if (v.activeLine) v.karaoke = wordsOn && !v.note && v.light != null
    }

    /**
     * The song is at [ms]. [reading]: that is only what its player says now and then, and the clock leans towards it ([SongClock]); else the song was moved or its timing set, and the lyrics are there at once.
     */
    fun at(ms: Long, playing: Boolean = songPlaying, reading: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        val moved = clock.say(ms, playing, now, exact = !reading)
        if (moved) for (v in views) if (v.activeLine) v.syncFrame()
        if (!synced || displayRows.isEmpty() || needSync) return
        val t = clock.at(now)
        val i = LineTurns.rowAt(turnsAt, t)
        if (i != current) turn(i, t, moved) else if (overs > 0) letGo()
    }

    /** Row [i] takes over. The one before it stays lit until its last word is sung, and with a second voice both are ([Line.over]); not when the song was [moved]. */
    private fun turn(i: Int, t: Double, moved: Boolean) {
        val before = views.getOrNull(current)
        val next = i == current + 1 && !moved
        if (!next) allOff()
        else if (before != null) {
            if (t < before.litUntil) {
                before.over = true
                before.both = before.litUntil - t > BOTH_MS
                overs++
            } else unlight(before)
        }
        val near = current >= 0 && abs(i - current) <= NEAR_LINES
        current = i
        val live = isShown
        views.getOrNull(i)?.let { light(it, wash = live) }
        if (live) {
            waveBusyUntil = SystemClock.uptimeMillis() + WAVE_BUSY_MS
            if (list.laidFor(views.size) && scroll.height > 0) place(animate = true, to = followTo(), turn = near)
            else { centerOnLayout = true; place(animate = false) }
            removeCallbacks(readyNext)
            postDelayed(readyNext, (msToNext() / 2).coerceIn(0L, READY_MS))
        } else settleScroll()
        if (overs > 0) letGo()
    }

    /** The next line is made ready for its turn while this one is sung: the frame in which it takes over has enough to do. */
    private val readyNext = Runnable { if (wordsOn && synced && !needSync) { views.getOrNull(current)?.ready(); views.getOrNull(current + 1)?.ready() } }

    /** Where the list goes with the song; null: it stays, a hand was on it a moment ago. */
    private fun followTo(): Int? = if (SystemClock.elapsedRealtime() - touchedAt > FOLLOW_AFTER_TOUCH_MS) targetOf(current) else null

    private fun light(v: Line, wash: Boolean) {
        v.karaoke = wordsOn && !v.note && v.light != null // (first: a line lit word by word has no glow of the whole)
        if (v.karaoke) v.wash(wash)
        v.activeLine = true
        v.syncFrame()
    }

    private fun unlight(v: Line) {
        // (its words stand a little higher than it will: it comes down on its way)
        if (v.karaoke && isShown) v.glide.add(-v.risen(), AnimationUtils.currentAnimationTimeMillis())
        if (v.over) { v.over = false; v.both = false; overs-- }
        v.activeLine = false
        v.karaoke = false
        v.atRest()
    }

    private fun allOff() {
        for (v in views) if (v.activeLine || v.over) {
            // (left in the middle: its words not yet sung do not flash up)
            if (v.karaoke) v.alpha = v.brightness()
            unlight(v)
        }
        removeCallbacks(letGoLater)
    }

    private val letGoLater = Runnable { letGo() }

    /** The lines still lit though another has taken over: each goes when its time is up. */
    private fun letGo() {
        removeCallbacks(letGoLater)
        val t = clock.at(SystemClock.uptimeMillis())
        var wait = Long.MAX_VALUE
        var gone = false
        for (v in views) if (v.over) {
            if (t >= v.litUntil) { unlight(v); gone = true } else wait = minOf(wait, ceil(v.litUntil - t).toLong())
        }
        if (gone) { if (isShown && list.laidFor(views.size)) place(animate = true, to = followTo()) else settleScroll() }
        if (overs > 0 && songPlaying) postDelayed(letGoLater, wait.coerceIn(8L, 250L))
    }

    /**
     * How long until the next line takes over: lets [MusicPanel] schedule its tick right on the beat.
     */
    fun msToNext(): Long {
        if (!synced || needSync || current + 1 !in turnsAt.indices) return Long.MAX_VALUE
        return ceil(turnsAt[current + 1] - clock.at(SystemClock.uptimeMillis())).toLong()
    }

    /** Brought into sight: the lines are made if they were not yet, and the line being sung stands in its slot at once. */
    fun settle() {
        finishNow()
        windowOn = true
        settleScroll()
        for (v in views) if (v.activeLine) v.syncFrame()
        post(readyNext)
    }

    private fun extraOf(k: Int): Float {
        val r = list.rowsOf(k)
        val tr = list.transOf(k)
        return (litHeight(r, tr) - plainHeight(r, tr)).toFloat()
    }

    private fun plainHeight(rows: Int, transPx: Int = 0) =
        lineRole.line + ((rows - 1) * rowPitch * small).toInt() + (transPx * small).toInt()

    private fun litHeight(rows: Int, transPx: Int = 0) =
        (if (rows <= 1) nowRole.line else rows * rowPitch) + transPx

    /**
     * Where every line stands and how it looks: the one being sung (and one that is still lit, [Line.over]) in full, the others smaller, and fainter the further they are. [to]: the list goes there too.
     * [animate]: the list is there at once, every line is put back to where it was and glides to its place; [turn]: one after the other, from the one being sung down.
     */
    private fun place(animate: Boolean, to: Int? = null, turn: Boolean = false) {
        val from = scroll.scrollY
        if (to != null && to != from) scroll.scrollTo(0, to)
        val vs = views
        if (vs.isEmpty()) return
        val by = scroll.scrollY - from
        // (another part of the song: what lies between is not flown over, the lines there come from close by)
        val far = animate && abs(by) > height * FAR
        val now = AnimationUtils.currentAnimationTimeMillis()
        val dark = Palette.dark
        val browseA = if (dark) 0.80f else 0.86f
        val up1A = if (dark) 0.56f else 0.62f
        val up2A = if (dark) 0.34f else 0.40f
        val up3A = if (dark) 0.19f else 0.24f
        val past1A = if (dark) 0.32f else 0.38f
        val past2A = if (dark) 0.16f else 0.22f
        val past3A = if (dark) 0.08f else 0.12f

        val top = if (synced && !needSync && windowOn) targetOf(current) else 0
        val laid = list.laidFor(vs.size)
        var room = 0f // (what the lit lines above take more than they would small)

        for (k in vs.indices) {
            val v = vs[k]
            val lit = k == current || v.over
            val dist = if (current >= 0) abs(k - current) else k
            val s = if (lit) 1f else small
            val y = room + if (lit) litDy - (if (v.note) 0f else ACTIVE_LIFT_PX) else smallDy
            val a = when {
                lit -> 1f
                windowOn && laid && !inWindow(k, top, room) -> 0f
                !windowOn -> browseA
                !synced || needSync || current < 0 -> up1A
                k < current -> when (dist) { 1 -> past1A; 2 -> past2A; else -> past3A }
                else -> when (dist) { 1 -> up1A; 2 -> up2A; else -> up3A }
            }
            if (laid && lit && (k == current || v.both)) room += extraOf(k)

            val was = v.wantAlpha
            val wasScale = v.wantScale
            val way = v.wantY - y + by
            v.wantAlpha = a; v.wantScale = s; v.wantY = y

            if (!animate || was < 0f || (was == 0f && a == 0f)) {
                v.animate().cancel()
                v.glide.clear()
                v.alpha = a; v.scaleX = s; v.scaleY = s; v.translationY = y
                continue
            }
            val wait = if (turn && k > current) min(Glide.STAGGERED, k - current) * Glide.STAGGER_MS else 0L
            if (far) {
                v.animate().cancel()
                v.glide.clear()
                v.glide.add(sign(way) * FROM_PX, now)
                v.scaleX = s; v.scaleY = s
                if (!v.karaoke) v.alpha = 0f
                fade(v, a, s, 0L)
            } else {
                if (abs(way) >= 0.5f) v.glide.add(way, now + wait)
                if (a != was || s != wasScale) fade(v, a, s, wait)
            }
            v.translationY = y + v.glide.left(now)
        }
        if (!gliding) glideOn()
    }

    /** A frame of the lines on their way ([Glide]). */
    private val glideFrame = Runnable {
        gliding = false
        val now = AnimationUtils.currentAnimationTimeMillis()
        val vs = views
        for (k in vs.indices) { val v = vs[k]; if (v.glide.moving) v.translationY = v.wantY + v.glide.left(now) }
        glideOn()
    }
    private var gliding = false

    private fun glideOn() {
        val vs = views
        for (k in vs.indices) if (vs[k].glide.moving) { gliding = true; postOnAnimation(glideFrame); return }
    }

    /** Whether line [k] fits cleanly inside the visible bounds (allowing smooth entry/exit through the soft vertical fading edges). */
    private fun inWindow(k: Int, top: Int, room: Float): Boolean {
        val t = list.baseOf(k) + room - top
        val b = t + plainHeight(list.rowsOf(k), list.transOf(k))
        if (!big && !asList) {
            val viewH = if (height > 0) height else HEIGHT
            return b >= -24f && t <= viewH + 24f
        }
        return b >= firstTop - 28 && t <= lastBottom + 28
    }

    /**
     * Takes a line to [alpha] and [scale]. Uses a hardware layer whenever [scale] changes so the GPU scales
     * a single texture instead of re-rasterizing text glyphs each frame.
     */
    private fun fade(v: View, alpha: Float, scale: Float, wait: Long) {
        v.animate().cancel()
        val a = v.animate().alpha(alpha).setStartDelay(wait)
        if (v.scaleX != scale) a.scaleX(scale).scaleY(scale).setDuration(SIZE_MS).setInterpolator(TURN).withLayer()
        else a.setDuration(FADE_MS).setInterpolator(FADE)
        a.start()
    }

    private fun targetOf(k: Int): Int {
        if (k < 0 || !list.laidFor(views.size)) return 0
        val rise = if (big) 0 else (list.rowsOf(k) - 1) * rowPitch / 2
        var room = 0f // (a second voice above it, lit as well)
        if (overs > 0) for (i in 0 until k) if (views[i].both) room += extraOf(i)
        return (list.baseOf(k) + room.roundToInt() - firstTop - slot + rise).coerceIn(0, (list.height - scroll.height).coerceAtLeast(0))
    }

    private fun settleScroll() {
        if (list.height == 0 || scroll.height == 0) { centerOnLayout = true; place(animate = false); return }
        place(animate = false, to = targetOf(current))
    }

    private val followAgain = Runnable {
        if (!isShown || !synced || needSync) return@Runnable
        windowOn = true
        place(animate = true, to = targetOf(current))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (centerOnLayout && views.isNotEmpty() && list.laidFor(views.size)) {
            centerOnLayout = false
            place(animate = false, to = if (synced && !needSync) followTo() else if (followTo() == null) null else 0)
            post(readyNext)
        }
        val f = onLaid
        if (f != null && pending == null && !centerOnLayout && views.isNotEmpty() && list.laidFor(views.size)) { onLaid = null; post { f() } }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(followAgain); removeCallbacks(buildStep); removeCallbacks(idleBuild); removeCallbacks(letGoLater); removeCallbacks(readyNext); removeCallbacks(glideFrame)
        gliding = false
        super.onDetachedFromWindow()
    }

    /**
     * One lyric line (or breathing interlude row). Draws Apple Music feathered liquid word sweeps (when real word or
     * syllable timings exist), full-line luminous bloom (when line-synced only), or animated 3-dot interludes (`•••`)
     * with zero per-frame object allocations.
     */
    private class Line(c: Context, private val owner: LyricsView) : AText(c) {
        override fun hasOverlappingRendering() = false
        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            (parent as? LineList)?.pressed(this, pressed)
        }

        var wantAlpha = -1f
        var wantScale = -1f
        var wantY = Float.NaN
        /** The way it still has to go to [wantY]. */
        val glide = Glide()

        /** Instrumental interlude line rendered as 3 breathing Apple Music dots (`•••`). */
        var note = false
        /** From when to when the dots fill (song ms): their turn. */
        var dotsFrom = 0L
        var dotsTo = 0L

        /** It is lit though another line has taken over, until [litUntil] (song ms; -1: it goes when that one comes). [both]: for so long that the lines below make room for it, as for a second voice. */
        var over = false
        var both = false
        var litUntil = -1L

        /** Smooth 0..1 luminous bloom factor for line-only active transitions. */
        private var glowK = 0f
        private var glowAnim: ValueAnimator? = null

        /** True while this row is the currently singing row (word-timed, line-only, or interlude). */
        var activeLine = false
            set(v) {
                if (v == field) return
                field = v
                if (!v) stopLoop()
                animateGlow(if (v) 1f else 0f)
                invalidate()
                if (v && note) syncFrame()
            }

        private fun animateGlow(target: Float) {
            glowAnim?.cancel()
            if (!isAttachedToWindow || !owner.isShown || karaoke || note) {
                glowK = target
                return
            }
            glowAnim = ValueAnimator.ofFloat(glowK, target).apply {
                duration = if (target > glowK) 280L else 220L
                interpolator = WAVE_EXIT
                addUpdateListener {
                    glowK = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        /** The light through its words; null: they have no times, and the line is lit whole. */
        var light: WordLight? = null
            private set
        private var plain = ""

        /** How much higher than its place it is drawn now: its words have risen as they were sung. */
        fun risen(): Float = light?.let { LIFT_PX * it.lift(it.size - 1, owner.clock.at(SystemClock.uptimeMillis()) + LineTurns.WORD_LEAD_MS) } ?: 0f

        /** Its words come from the brightness the whole line had to that of words not yet sung ([dimAt]), while the view is at its full one at once: a sung word is never dimmed by the line's own coming. */
        private var washFrom = 0f
        private var washAt = 0L

        fun wash(on: Boolean) {
            washFrom = alpha
            washAt = if (on) AnimationUtils.currentAnimationTimeMillis() else 0L
            animate().cancel()
            alpha = 1f
        }

        private fun washed(now: Long): Float = if (washAt == 0L) 1f else WASH.at((now - washAt) / FADE_MS.toFloat())

        /** How bright the line is over all its words. */
        fun brightness(): Float {
            val w = light ?: return 1f
            val ms = owner.clock.at(SystemClock.uptimeMillis()) + LineTurns.WORD_LEAD_MS
            var sung = 0f
            for (j in 0 until w.size) sung += w.lit(j, ms)
            return UNSUNG + (1f - UNSUNG) * sung / w.size
        }

        /** The brightness of a word not yet sung. */
        private fun dimAt(now: Long): Float = UNSUNG + (washFrom - UNSUNG).coerceAtLeast(0f) * (1f - washed(now))

        /** Active line with real word timings and word-by-word setting enabled. */
        var karaoke = false
            set(v) {
                if (v == field) return
                field = v
                if (!v) stopLoop()
                invalidate()
                if (v) syncFrame()
            }

        private var n = 0
        private var starts = NO_INTS
        private var ends = NO_INTS
        /** Each word's box in this view (left, top, right, bottom), its row, and whether it reads right to left. */
        private var box = NO_FLOATS
        private var row = NO_INTS
        private var rtl = NO_BOOLS
        /** The word reads one way from end to end, and so does the whole row it is in: then its text is drawn as it is, and that of its neighbours with it. Else only the layout knows the order of its letters. */
        private var plainWord = NO_BOOLS
        private var plainRow = NO_BOOLS
        /** Each row's baseline in this view. */
        private var base = NO_FLOATS
        /** The glow of each held note (half its size). */
        private var glows: Array<Bitmap?> = NO_GLOWS
        private var boxesOf: android.text.Layout? = null
        private var boxesH = -1
        private var boxesBad = false

        private val glowPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var looping = false
        private var transText: String? = null
        private var transLayout: android.text.StaticLayout? = null
        private var transAvailW = -1
        private val transPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = (owner.nowRole.sp * 0.58f).coerceIn(16f, 24f)
            typeface = Fonts.get(500)
            Fonts.tune(this)
        }

        val transExtraPx: Int get() = transLayout?.let { it.height + TRANS_GAP_PX } ?: 0

        fun setTranslationText(tr: String?) {
            val clean = tr?.trim()?.takeIf { it.isNotEmpty() }
            if (clean == transText) return
            transText = clean
            transLayout = null
            transAvailW = -1
            requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val tr = transText
            if (tr == null) {
                transLayout = null
                transAvailW = -1
                return
            }
            val availW = (measuredWidth - totalPaddingLeft - totalPaddingRight).coerceAtLeast(1)
            if (transLayout == null || transAvailW != availW) {
                transAvailW = availW
                // (Arabic, under a line that may start at the left: it stands under that line's start)
                val align = if (owner.fromRight) android.text.Layout.Alignment.ALIGN_NORMAL else android.text.Layout.Alignment.ALIGN_OPPOSITE
                transLayout = android.text.StaticLayout.Builder.obtain(tr, 0, tr.length, transPaint, availW)
                    .setAlignment(align)
                    .setTextDirection(android.text.TextDirectionHeuristics.RTL)
                    .setLineSpacing(2f, 1f)
                    .setIncludePad(false)
                    .build()
            }
            val extra = transExtraPx
            if (extra > 0) setMeasuredDimension(measuredWidth, measuredHeight + extra)
        }

        /** The times of its words: [t] of [from]'s ([Words.times]), and where they end and what is known inside them. */
        fun words(t: LongArray?, from: Lyrics.Line) {
            val text = text
            val cnt = if (t == null) 0 else Words.count(text)
            if (t == null || cnt == 0 || t.size != cnt + 1) {
                light = null; n = 0; invalidate(); return
            }
            if (starts.size < cnt) {
                starts = IntArray(cnt); ends = IntArray(cnt); row = IntArray(cnt); rtl = BooleanArray(cnt); plainWord = BooleanArray(cnt)
                box = FloatArray(4 * cnt)
            }
            Words.bounds(text, starts, ends)
            n = cnt
            plain = text.toString()
            light = WordLight(t, from.ends?.takeIf { it.size == cnt }, from.syllables?.takeIf { it.size == cnt }, from.steps?.takeIf { it.size == cnt })
            boxesOf = null
            if (karaoke) syncFrame() else invalidate()
        }

        private val frameTick = Runnable {
            looping = false
            invalidate()
            scheduleNext()
        }
        private val wakeTick = Runnable { scheduleNext() }

        private fun stopLoop() {
            looping = false
            removeCallbacks(frameTick)
            removeCallbacks(wakeTick)
        }

        /** Triggers an immediate redraw and arms the 60 fps animation loop only while actively singing or pulsing. */
        fun syncFrame() {
            stopLoop()
            invalidate()
            scheduleNext()
        }

        private fun scheduleNext() {
            if (!isAttachedToWindow || !owner.inSight) return
            val now = AnimationUtils.currentAnimationTimeMillis()
            val t = owner.clock.at(now)
            if (note) {
                if (activeLine && owner.songPlaying && t <= dotsTo + 120.0) {
                    looping = true
                    postOnAnimation(frameTick)
                }
                return
            }
            val w = light ?: return
            if (!karaoke) return
            // A frame after the other while anything of the line moves; sleep cleanly through silent pauses
            val ms = t + LineTurns.WORD_LEAD_MS
            if (washed(now) < 1f || owner.songPlaying && w.moving(ms)) {
                looping = true
                postOnAnimation(frameTick)
            } else if (owner.songPlaying) {
                val next = w.next(ms)
                // (looked at again within a fifth of a second: the clock may lean the other way meanwhile)
                if (next != Long.MAX_VALUE) postDelayed(wakeTick, (next - ms - 40.0).toLong().coerceIn(16L, 200L))
            }
        }

        /**
         * Everything that drawing the line word by word needs, ahead of its turn ([readyNext]) so that no frame makes anything: each word's exact box, from a plain-text StaticLayout copy that breaks the
         * lines as Android 10's PrecomputedText does, each row's baseline, and the glow of the held notes.
         */
        fun ready() {
            val l = layout ?: return
            val w = light ?: return
            if (l === boxesOf && height == boxesH) return
            boxesOf = l
            boxesH = height
            boxesBad = !measureWords(l)
            glows = NO_GLOWS
            if (!boxesBad) for (j in 0 until n) if (w.held(j) && plainWord[j]) {
                if (glows.size != n) glows = arrayOfNulls(n)
                glows[j] = try { glowOf(j) } catch (_: Throwable) { null }
            }
        }

        /** It is no longer sung: what only that needed goes. */
        fun atRest() {
            glows = NO_GLOWS
            boxesOf = null
        }

        private fun measureWords(l: android.text.Layout): Boolean {
            val s = plain
            val m = try {
                android.text.StaticLayout.Builder.obtain(s, 0, s.length, paint, l.width)
                    .setAlignment(l.alignment)
                    .setTextDirection(if (Build.VERSION.SDK_INT >= 29) textDirectionHeuristic else android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR)
                    .setLineSpacing(lineSpacingExtra, lineSpacingMultiplier)
                    .setIncludePad(includeFontPadding)
                    .setBreakStrategy(breakStrategy)
                    .setHyphenationFrequency(hyphenationFrequency)
                    .setJustificationMode(justificationMode)
                    .build()
            } catch (_: Throwable) { null }
            if (m == null || m.lineCount != l.lineCount) return false
            for (r in 0 until m.lineCount) if (m.getLineEnd(r) != l.getLineEnd(r)) return false
            val px = totalPaddingLeft.toFloat()
            val py = totalPaddingTop.toFloat()
            val last = l.lineCount - 1
            if (base.size <= last) { base = FloatArray(last + 1); plainRow = BooleanArray(last + 1) }
            for (r in 0..last) { base[r] = py + l.getLineBaseline(r); plainRow[r] = true }
            for (j in 0 until n) {
                m.getSelectionPath(starts[j], ends[j], TMP_PATH)
                TMP_PATH.computeBounds(TMP_RECT, true)
                val r = m.getLineForOffset(starts[j])
                if (m.getLineForOffset(ends[j] - 1) != r) return false // (longer than a row, and broken in two)
                row[j] = r
                rtl[j] = m.isRtlCharAt(starts[j])
                var left = TMP_RECT.left
                var right = TMP_RECT.right
                if (right <= left) {
                    val a = m.getPrimaryHorizontal(starts[j]); val b = m.getPrimaryHorizontal(ends[j])
                    left = minOf(a, b); right = maxOf(a, b)
                }
                box[4 * j] = px + left
                box[4 * j + 1] = if (r == 0) 0f else py + l.getLineTop(r)
                box[4 * j + 2] = px + right
                box[4 * j + 3] = if (r >= last) (py + l.height + 6f).coerceAtMost(height.toFloat()) else py + l.getLineBottom(r)
                plainWord[j] = (starts[j] until ends[j]).all { m.isRtlCharAt(it) == rtl[j] }
                if (!plainWord[j] || j > 0 && row[j - 1] == r && rtl[j - 1] != rtl[j]) plainRow[r] = false
            }
            return true
        }

        private fun wide(j: Int) = (box[4 * j + 2] - box[4 * j]).coerceAtLeast(4f)

        /** The glow of word [j] alone, made once at half its size: drawn as a picture it costs a frame nothing. */
        private fun glowOf(j: Int): Bitmap {
            val b = Bitmap.createBitmap(ceil(wide(j) / 2f).toInt() + 2 * GLOW_ROOM, ceil(textSize * 0.9f).toInt() + 2 * GLOW_ROOM, Bitmap.Config.ALPHA_8)
            val p = android.text.TextPaint(paint)
            p.shader = null
            p.clearShadowLayer()
            p.color = Color.WHITE
            p.maskFilter = BlurMaskFilter(GLOW_PX / 2f, BlurMaskFilter.Blur.NORMAL)
            val c = Canvas(b)
            c.scale(0.5f, 0.5f)
            c.drawTextRun(plain, starts[j], ends[j], starts[j], ends[j], 2f * GLOW_ROOM, 2f * GLOW_ROOM + textSize * GLOW_BASE, rtl[j], p)
            return b
        }

        private fun drawTranslation(c: Canvas, l: android.text.Layout?) {
            val tl = transLayout ?: return
            if (l == null) return
            // (it is as bright under a line being sung as under the others, and comes with its line: no step when that is lit)
            val k = if (karaoke) washed(AnimationUtils.currentAnimationTimeMillis()) else 1f
            transPaint.color = Palette.withAlpha(Palette.lyricLit, TRANS_A * (washFrom + (1f - washFrom) * k))
            val save = c.save()
            c.translate(totalPaddingLeft.toFloat(), totalPaddingTop + l.height + TRANS_GAP_PX.toFloat())
            tl.draw(c)
            c.restoreToCount(save)
        }

        override fun onDraw(c: Canvas) {
            if (note) { drawInterludeDots(c); return }
            val w = light
            val l = layout
            if (!karaoke || w == null || l == null || n == 0) {
                drawLineOnly(c)
                drawTranslation(c, l)
                return
            }
            ready()
            if (boxesBad) {
                drawLineOnly(c)
                drawTranslation(c, l)
                return
            }
            drawWords(c, l, w)
            drawTranslation(c, l)
        }

        /** Line-synced mode (or inactive line): full active line blooms smoothly with luminous Apple Music glow. */
        private fun drawLineOnly(c: Canvas) {
            val lit = currentTextColor
            paint.shader = null
            val g = if (activeLine) glowK.coerceAtLeast(0.05f) else glowK
            if (g > 0.01f) {
                val glowColor = if (Palette.dark) Palette.withAlpha(Color.WHITE, 0.46f * g)
                    else Palette.withAlpha(owner.wordFill, 0.22f * g)
                paint.setShadowLayer((if (Palette.dark) 14f else 8f) * g, 0f, 0f, glowColor)
                super.onDraw(c)
                paint.clearShadowLayer()
            } else super.onDraw(c)
            paint.color = lit
        }

        /**
         * The line word by word: those not yet sung dim, the light on its way through the one being sung with a soft edge in its own direction (Arabic from the right), those sung bright and a little
         * higher. A held note swells and glows meanwhile. Whatever a word does begins and ends at nothing, so there is no step at either end of it ([WordLight]). Words of a row that look the same are
         * drawn in one go. Nothing is made here ([ready]).
         */
        private fun drawWords(c: Canvas, l: android.text.Layout, w: WordLight) {
            val ink = currentTextColor
            val now = AnimationUtils.currentAnimationTimeMillis()
            val ms = owner.clock.at(now) + LineTurns.WORD_LEAD_MS
            val dim = dimAt(now)
            paint.shader = null // (and no shadow: [drawLineOnly] takes its own away, and even taking none away makes an object)
            var j = 0
            while (j < n) {
                val look = lookOf(w, j, ms)
                var last = j
                if (look != MOVING && plainRow[row[j]]) while (last + 1 < n && row[last + 1] == row[j] && lookOf(w, last + 1, ms) == look) last++
                when (look) {
                    DIM -> { paint.color = Palette.withAlpha(ink, dim); drawRun(c, l, j, last, 0f, 0f) }
                    LIT -> { paint.color = ink; drawRun(c, l, j, last, 0f, -LIFT_PX) }
                    else -> drawMoving(c, l, w, j, ms, ink, dim)
                }
                j = last + 1
            }
            paint.color = ink
        }

        private fun lookOf(w: WordLight, j: Int, ms: Double): Int = when {
            ms <= w.from(j) -> DIM
            ms >= w.to(j) && w.lift(j, ms) >= 1f -> LIT
            else -> MOVING
        }

        /** Words [a] to [b] of a row (only one, where the row reads both ways), so far from their place. */
        private fun drawRun(c: Canvas, l: android.text.Layout, a: Int, b: Int, dx: Float, dy: Float) {
            if (plainWord[a]) {
                c.drawTextRun(plain, starts[a], ends[b], starts[a], ends[b], dx + box[4 * (if (rtl[a]) b else a)], dy + base[row[a]], rtl[a], paint)
                return
            }
            val e0 = wordEdge(a, start = true)
            val e1 = wordEdge(a, start = false)
            val save = c.save()
            c.translate(dx, dy)
            c.clipRect(minOf(e0, e1), box[4 * a + 1], maxOf(e0, e1), box[4 * a + 3])
            c.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
            l.draw(c)
            c.restoreToCount(save)
        }

        /** The word being sung, or one that has been and still rises. The canvas is moved to where the light's edge begins, and the word back: so the edge itself stays as it was made. */
        private fun drawMoving(c: Canvas, l: android.text.Layout, w: WordLight, j: Int, ms: Double, ink: Int, dim: Float) {
            val p = w.lit(j, ms)
            val swell = w.swell(j, ms)
            val way = p * (wide(j) + owner.soft) - owner.soft
            val x = if (rtl[j]) box[4 * j + 2] - way else box[4 * j] + way
            val save = c.save()
            c.translate(0f, -LIFT_PX * w.lift(j, ms))
            if (swell > 0f) {
                // (in steps: the letters of a size are made once, not in every frame)
                val s = 1f + SWELL * (swell * SWELL_STEPS).roundToInt() / SWELL_STEPS
                c.scale(s, s, (box[4 * j] + box[4 * j + 2]) * 0.5f, base[row[j]] - textSize * 0.3f)
                val glow = glows.getOrNull(j)
                if (glow != null) {
                    val top = base[row[j]] - textSize * GLOW_BASE - 2f * GLOW_ROOM
                    val left = box[4 * j] - 2f * GLOW_ROOM
                    TMP_RECT.set(left, top, left + 2f * glow.width, top + 2f * glow.height)
                    glowPaint.color = if (Palette.dark) Palette.withAlpha(Color.WHITE, 0.55f * swell) else Palette.withAlpha(owner.wordFill, 0.32f * swell)
                    c.drawBitmap(glow, null, TMP_RECT, glowPaint)
                }
            }
            c.translate(x, 0f)
            if (!plainWord[j]) {
                // (as a whole, from dim to bright: where its letters are only the layout knows)
                paint.color = Palette.withAlpha(ink, dim + (1f - dim) * p)
                drawRun(c, l, j, j, -x, 0f)
            } else {
                // (letters on a canvas that is straight stand on whole pixels, and would go up in three steps: a tilt nobody sees sets them free)
                c.skew(0f, FREE)
                paint.color = ink
                if (p < 1f) paint.shader = if (rtl[j]) owner.edgeLeft else owner.edgeRight
                drawRun(c, l, j, j, -x, 0f)
                paint.shader = null
                if (p < 1f && dim > UNSUNG + 0.004f) { // (the line is still coming, [wash])
                    paint.color = Palette.withAlpha(ink, (dim - UNSUNG) / (1f - UNSUNG))
                    drawRun(c, l, j, j, -x, 0f)
                }
            }
            c.restoreToCount(save)
        }

        /**
         * Where word [j]'s part of its row begins or ends, in its reading direction: half way through the space to its
         * neighbour so overhanging glyphs/diacritics stay with their word.
         */
        private fun wordEdge(j: Int, start: Boolean): Float {
            val own = if (rtl[j] == start) box[4 * j + 2] else box[4 * j]
            val k = if (start) j - 1 else j + 1
            if (k !in 0 until n || row[k] != row[j]) return if (rtl[j] == start) width.toFloat() else 0f
            val other = if (rtl[k] == !start) box[4 * k + 2] else box[4 * k]
            return (own + other) / 2f
        }

        /**
         * Breathing Apple Music 3-dot interlude (`•••`): fills sequentially in the song's reading direction with subtle
         * vertical phase-shifted waves and a gentle shrink right before the next sung line arrives.
         */
        private fun drawInterludeDots(c: Canvas) {
            val lit = Palette.lyricLit
            val dark = Palette.dark
            val radius = (textSize * 0.165f).coerceIn(5.5f, 8f)
            val step = radius * 3.5f
            val cy = totalPaddingTop + owner.nowRole.viewH * 0.52f
            val anchorX = if (owner.fromRight) width - totalPaddingRight - radius - 2f else totalPaddingLeft + radius + 2f
            val dir = if (owner.fromRight) -1f else 1f

            val active = activeLine
            val now = AnimationUtils.currentAnimationTimeMillis()
            val progress = if (active) ((owner.clock.at(now) - dotsFrom) / maxOf(600L, dotsTo - dotsFrom)).toFloat().coerceIn(0f, 1f) else 0f
            val exitScale = if (active && progress > 0.92f) (1f - (progress - 0.92f) * 2.5f).coerceIn(0.45f, 1f) else 1f
            val breathSec = now / 1000.0

            for (slot in 0..2) {
                val fill = if (active) (progress * 3f - slot).coerceIn(0f, 1f) else 0f
                val wave = if (active && owner.songPlaying) sin(breathSec * 2.8 - slot * 0.65).toFloat() else 0f
                val scale = (if (active) (0.82f + 0.24f * fill + 0.08f * wave) * exitScale else 0.84f).coerceAtLeast(0.45f)
                val alpha = if (active) (0.28f + 0.72f * fill) else 0.42f
                val dy = if (active) -2.6f * wave else 0f
                val cx = anchorX + dir * slot * step

                dotPaint.color = Palette.withAlpha(lit, alpha)
                if (active && dark && fill > 0.08f) {
                    dotPaint.setShadowLayer(8f, 0f, 0f, Palette.withAlpha(Color.WHITE, 0.48f * fill))
                } else {
                    dotPaint.clearShadowLayer()
                }
                c.drawCircle(cx, cy + dy, radius * scale, dotPaint)
            }
            dotPaint.clearShadowLayer()
            if (active && owner.songPlaying && !looping && progress < 1f) scheduleNext()
        }

        override fun onDetachedFromWindow() {
            glowAnim?.cancel()
            stopLoop()
            super.onDetachedFromWindow()
        }
    }

    /**
     * The lines, each where it lies with none lit (the line being sung and those after it are moved by a transform, [place]),
     * and behind the one under the finger a press tint.
     */
    private inner class LineList(c: Context) : ViewGroup(c) {
        private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        private var lit: View? = null
        private var litAlpha = 0f
        private var letGo: ValueAnimator? = null
        private var bases = IntArray(0)
        private var rows = IntArray(0)
        private var transH = IntArray(0)
        private var laid = 0

        fun rowsOf(k: Int) = rows.getOrElse(k) { 1 }

        fun transOf(k: Int) = transH.getOrElse(k) { 0 }

        fun baseOf(k: Int) = bases.getOrElse(k) { 0 }

        fun laidFor(count: Int) = laid == count && count > 0 && isLaidOut && !isLayoutRequested

        override fun onMeasure(w: Int, h: Int) {
            val width = MeasureSpec.getSize(w)
            val count = childCount
            if (bases.size < count) { bases = IntArray(count); rows = IntArray(count); transH = IntArray(count) }
            val cw = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
            val ch = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var y = paddingTop
            for (k in 0 until count) {
                val v = getChildAt(k)
                v.measure(cw, ch)
                val n = (v as TextView).lineCount.coerceAtLeast(1)
                val tr = (v as? Line)?.transExtraPx ?: 0
                bases[k] = y
                rows[k] = n
                transH[k] = tr
                y += plainHeight(n, tr) + gap
            }
            laid = count
            setMeasuredDimension(width, y + paddingBottom + (nowRole.line - lineRole.line))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, right: Int, b: Int) {
            for (k in 0 until childCount) {
                val v = getChildAt(k)
                val top = bases[k] - PILL_ROOM_TOP
                v.layout(0, top, v.measuredWidth, top + v.measuredHeight)
                v.pivotX = if (fromRight) v.measuredWidth - SIDE.toFloat() else SIDE.toFloat()
                v.pivotY = PILL_ROOM_TOP.toFloat()
            }
        }

        fun pressed(v: View, on: Boolean) {
            if (on) {
                letGo?.cancel()
                lit = v
                litAlpha = 1f
                invalidate()
            } else if (lit === v && litAlpha > 0f) {
                letGo?.cancel()
                letGo = ValueAnimator.ofFloat(litAlpha, 0f).apply {
                    duration = Motion.SHORT
                    interpolator = Motion.STANDARD
                    addUpdateListener { litAlpha = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
        }

        override fun dispatchDraw(c: Canvas) {
            val v = lit
            if (v != null && litAlpha > 0f && v.parent === this) {
                val y = v.top + v.translationY + PILL_ROOM_TOP
                r.set(SIDE / 2f, y - 4f, width - SIDE / 2f, y + (v.height - PILL_ROOM_TOP - PILL_ROOM_BOTTOM) * v.scaleY + 4f)
                tint.color = Palette.fillPress
                tint.alpha = (Color.alpha(Palette.fillPress) * litAlpha).toInt()
                val rad = Tokens2.R_mid.toFloat()
                c.drawRoundRect(r, rad, rad, tint)
            }
            super.dispatchDraw(c)
        }

        override fun onDetachedFromWindow() {
            letGo?.cancel()
            super.onDetachedFromWindow()
        }
    }

    companion object {
        const val TOP = 44
        const val HEIGHT = 464
        const val SIDE = 16
        const val TOP_BIG = 72
        const val HEIGHT_BIG = 380
        private const val FIRST_TOP = 243 - TOP
        private const val GAP = 28
        private const val FIRST_TOP_LIST = 118 - TOP
        private const val LAST_BOTTOM_LIST = 450 - TOP
        private const val GAP_LIST = 14
        private const val FIRST_TOP_BIG = 86 - TOP_BIG
        private const val SLOT_BIG = 234 - 86
        private const val LAST_BOTTOM_BIG = 450 - TOP_BIG
        private const val GAP_BIG = 22
        private const val ROW_EXTRA = 8
        /** Vertical headroom inside each Line view for upward micro-lift (-4 px) and luminous glow halos. */
        private const val PILL_ROOM_TOP = 10
        private const val PILL_ROOM_BOTTOM = 10
        /** Gap between main lyric text and its optional Arabic translation line underneath. */
        private const val TRANS_GAP_PX = 4
        private const val STATUS_TOP = 163 - TOP
        private const val STATUS_DY = 8
        private const val NOTE_BOTTOM = 16
        private const val BLANK = " "

        /** Subtle upward float on the active line (px). */
        private const val ACTIVE_LIFT_PX = 4f
        /** A line's size goes with its glide ([Glide.CURVE], a little shorter), its brightness by itself. */
        private val TURN: TimeInterpolator = PathInterpolator(0.24f, 0.92f, 0.28f, 1f)
        private val FADE: TimeInterpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
        private val WASH = Ease(0.25f, 0.1f, 0.25f, 1f)
        private val WAVE_EXIT: TimeInterpolator = PathInterpolator(0.23f, 1.0f, 0.32f, 1.0f)
        private const val SIZE_MS = 620L
        private const val FADE_MS = 420L
        /** So many lines on or back the song goes from one to the other; further it was moved, and the lines come together. */
        private const val NEAR_LINES = 4
        /** More than so many heights of the list away is another part of the song: the lines come from [FROM_PX] away, and fade in. */
        private const val FAR = 1.5f
        private const val FROM_PX = 64f
        /** A line that stays lit so long after its turn is a second voice: the lines below make room for it. */
        private const val BOTH_MS = 300.0
        private const val WAVE_BUSY_MS = 180L

        const val FOLLOW_AFTER_TOUCH_MS = 4000L
        const val LINES_PER_FRAME = 12
        const val IDLE_BUILD_MS = 1500L
        val worker = Executors.newSingleThreadExecutor()

        /** What a word looks like: not yet sung, sung and at rest, or anything between. */
        private const val DIM = 0
        private const val LIT = 1
        private const val MOVING = 2
        /** So much a sung word stands higher (.055 of its size on the owner's site, whole pixels here). */
        private const val LIFT_PX = 3f
        /** A held note at its largest, reached in so many steps, and how far its glow goes. */
        private const val SWELL = 0.045f
        private const val SWELL_STEPS = 12f
        private const val GLOW_PX = 12f
        /** Room round a glow's picture, and where the letters stand in it (a part of their size). */
        private const val GLOW_ROOM = 13
        private const val GLOW_BASE = 1.05f
        /** The brightness of a word not yet sung, and the light's soft edge (a part of the letters' size). */
        private const val UNSUNG = 0.31f
        private const val EDGE = 0.55f
        private const val FREE = 0.0006f
        /** The next line is made ready so long after a turn at the latest: when the lines have come to rest. */
        private const val READY_MS = 800L
        /** The translation under a line, of the line's own brightness. */
        private const val TRANS_A = 0.74f

        val TMP_PATH = android.graphics.Path()
        val TMP_RECT = RectF()
        val NO_INTS = IntArray(0)
        val NO_FLOATS = FloatArray(0)
        val NO_BOOLS = BooleanArray(0)
        private val NO_GLOWS = arrayOfNulls<Bitmap>(0)
    }
}
