package com.abdllh.aura.chrome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import com.abdllh.aura.R
import com.abdllh.aura.home.Screens
import com.abdllh.aura.media.MediaMonitor
import com.abdllh.aura.music.Backdrop
import com.abdllh.aura.system.CarAir
import com.abdllh.aura.system.CarClimate
import com.abdllh.aura.system.ClimateRule
import com.abdllh.aura.ui.AText
import com.abdllh.aura.ui.Asked
import com.abdllh.aura.ui.Capsule
import com.abdllh.aura.ui.Fonts
import com.abdllh.aura.ui.Palette
import com.abdllh.aura.ui.PlayPauseView
import com.abdllh.aura.ui.PressGesture
import com.abdllh.aura.ui.Recolours
import com.abdllh.aura.ui.Spring
import com.abdllh.aura.ui.Surface
import com.abdllh.aura.ui.SurfaceCard
import com.abdllh.aura.ui.Surfaces
import com.abdllh.aura.ui.Tint
import com.abdllh.aura.ui.Tokens2
import com.abdllh.aura.ui.Tones
import com.abdllh.aura.ui.Type
import com.abdllh.aura.ui.at
import com.abdllh.aura.ui.box
import com.abdllh.aura.ui.label
import com.abdllh.aura.ui.look

/**
 * The one bottom row, y 492..600 in its parent, the same on every screen: two capsules of glass and six colour tiles, seven with the climate's, nearest the driver first ([Asked.ORDER_NEAREST]), their cells filling the capsule
 * ([ChromeRules.tileX]). Bitmaps only, which [Look][com.abdllh.aura.ui.Look] swaps for the other theme's. Only the [Lens] on the tile of the screen he is on moves when the screen changes ([mark]).
 * The volume and the mic lie over the left capsule ([VolumeCluster], [VoiceButton]). Its own group has no layer, and a touch on its blank parts under y 516 stops here: it is not meant for the map under it.
 */
internal class Row(ctx: Context, open: (String) -> Unit) : FrameLayout(ctx) {
    private val names = Asked.ORDER_NEAREST.filter { it != ChromeRules.CLIMATE || CarAir.here(ctx) }
    private val tiles = names.map { panel -> Tile(ctx, panel, ChromeRules.tileW(names.size)).apply { setOnClickListener { open(panel) } } }

    /** Whether a tap on the tile of the screen he is on has something to do there now. */
    var again: (String) -> Boolean = { false }
        set(v) {
            field = v
            for (t in tiles) t.again = { v(t.panel) }
        }
    private val lens = Lens(ctx, tiles)

    init {
        addView(Capsule(ctx, "cap-left", CAP_ROOM), at(16 - CAP_ROOM, 0, 264 + 2 * CAP_ROOM, 128))
        addView(Capsule(ctx, "cap-dock", CAP_ROOM), at(292 - CAP_ROOM, 0, 716 + 2 * CAP_ROOM, 128))
        addView(lens, at(0, SOLID + Lens.CY - Lens.ART_H / 2, lens.artW, Lens.ART_H))
        for ((i, t) in tiles.withIndex()) addView(t, at(ChromeRules.tileX(i, tiles.size) - t.hit / 2, SOLID, t.hit, 84))
    }

    /** The screen he is on: its tile is marked, and a press on it does nothing but what [again] says. A panel with no tile: none. */
    fun mark(panel: String, animate: Boolean) {
        for (t in tiles) t.current = t.panel == panel
        val i = tiles.indexOfFirst { it.panel == panel }
        lens.goTo(if (i < 0) null else ChromeRules.tileX(i, tiles.size).toFloat(), animate)
    }

    private val climate = tiles.firstOrNull { it.panel == ChromeRules.CLIMATE }
    /** The degrees stand on the climate's tile while it runs, as far as the car says them ([CarClimate]). */
    private val onClimate: (Int) -> Unit = { climate?.number = CarClimate.temp?.takeIf { CarClimate.running != false }?.let { ClimateRule.label(it) } }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (climate == null) return
        CarClimate.addListener(onClimate)
        onClimate(0)
    }

    override fun onDetachedFromWindow() {
        CarClimate.removeListener(onClimate)
        super.onDetachedFromWindow()
    }

    override fun hasOverlappingRendering() = false

    override fun onTouchEvent(e: MotionEvent): Boolean = e.y >= SOLID || e.actionMasked != MotionEvent.ACTION_DOWN

    companion object {
        const val TOP = 492
        const val SOLID = 516 - TOP
        /** Round what shows of a capsule, for its shadow. */
        private const val CAP_ROOM = 28
    }
}

/**
 * A tile of the row: 60 x 60, its bitmap and white glyph, in a [hit] as wide as its cell with the row's centre at its own centre line. One view with no children, drawn in one go, so its alpha needs no layer.
 * [current]: the screen he is on is this one's, and a touch does nothing. [number]: what stands on it in the glyph's place, in the same white.
 */
internal class Tile(ctx: Context, val panel: String, val hit: Int) : View(ctx), Recolours {
    private val art: Bitmap? = Surfaces.res(ctx, when (panel) {
        Screens.HOME -> R.drawable.tile_home
        Screens.MAPS -> R.drawable.tile_map
        Screens.MUSIC -> R.drawable.tile_music
        ChromeRules.CLIMATE -> R.drawable.tile_climate
        Screens.PHONE -> R.drawable.tile_phone
        Screens.APPS -> R.drawable.tile_apps
        else -> R.drawable.tile_settings
    })
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val gesture = PressGesture(this, PressGesture.ICON)
    private var bare: Bitmap? = null
    private var figures: Paint? = null

    internal var number: String? = null
        set(v) {
            if (v == field) return
            field = v
            contentDescription = if (v == null) context.getString(ChromeWords.nameOf(panel)) else context.getString(R.string.climate_says, v)
            if (v != null) {
                if (bare == null) bare = Surfaces.res(context, R.drawable.tile_climate_bare)
                val p = figures ?: Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textAlign = Paint.Align.CENTER
                    Fonts.tune(this)
                    typeface = Fonts.of(NUMBER)
                    color = 0xFFFFFFFF.toInt()
                    setShadowLayer(4f, 0f, 1.5f, 0x8C04465F.toInt()) // (the glyphs' own: tools/icons/tiles.mjs)
                }.also { figures = it }
                p.textSize = NUMBER.sp
                val wide = p.measureText(v)
                if (wide > NUMBER_W) p.textSize = NUMBER.sp * NUMBER_W / wide
            }
            invalidate()
        }

    /** How large it is drawn, while the [Lens] goes over it: 1 at rest, on whole pixels. */
    internal var swell = 1f
        set(v) {
            if (v == field) return
            field = v
            invalidate()
        }

    var current = false
        set(v) {
            if (v == field) return
            field = v
            if (v) {
                gesture.reset() // (the press that brought him here, if the finger is still on it)
                isPressed = false
                heard = false
            }
        }

    internal var again: () -> Boolean = { false }
    private var heard = false // the touch that is on it is meant for it

    init {
        isClickable = true
        contentDescription = ctx.getString(ChromeWords.nameOf(panel))
        pivotX = hit / 2f
        pivotY = CY
    }

    override fun onLook() = invalidate()

    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        if (swell != 1f) c.scale(swell, swell, hit / 2f, CY)
        val n = number
        ((if (n != null) bare else null) ?: art)?.let { c.drawBitmap(it, (hit - ART) / 2f, 10f, paint) }
        if (n != null) figures?.let { c.drawText(n, hit / 2f, CY + it.textSize * .36f, it) }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) heard = !current || again()
        if (!heard) return true
        gesture.onTouch(e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) Tones.tick(context)
        return super.dispatchTouchEvent(e)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean = gesture.tolerant(e) { super.onTouchEvent(it) }

    override fun onDetachedFromWindow() {
        gesture.reset()
        super.onDetachedFromWindow()
    }

    private companion object {
        private const val ART = 60
        /** The row's centre line, y 556, in a view from y 516. */
        private const val CY = 40f
        private const val NUMBER_W = 50f
        private val NUMBER = Type.Role("tileNumber", 27, 600, 32, 27)
    }
}

/**
 * The lens on the tile of the screen he is on: a drop of clearer glass in the row's glass, under the tile. One for the whole row: it runs from tile to tile with the screens, its front ahead of its back, so it draws out on the
 * way, thinner as it gets longer, and gathers under the new one; the tiles it goes over grow under it and settle. It moves by its own transform only, and at rest nothing is drawn for it.
 */
internal class Lens(ctx: Context, private val tiles: List<Tile>) : ImageView(ctx), Recolours {
    private val left = Spring(0f, BACK, 1f, .05f) { step() }
    private val right = Spring(0f, BACK, 1f, .05f) { step() }
    /** Seven tiles stand closer: a lens as wide as for six would lie under the next one. */
    private val narrow = tiles.size > 6
    private val w = if (narrow) 88f else 104f
    /** Its bitmap, with room for its shadow: tools/glass/glass.py. */
    val artW = if (narrow) 108 else 124

    init {
        scaleType = ScaleType.FIT_XY
        visibility = INVISIBLE
        onLook()
    }

    /** On the tile whose centre is [x]: on its way there ([animate]), or there at once, as when it was not on the screen before. Null: gone. */
    fun goTo(x: Float?, animate: Boolean) {
        val was = isShown
        visibility = if (x == null) INVISIBLE else VISIBLE
        if (x == null) return
        val l = x - w / 2
        val r = x + w / 2
        if (!was || !animate) { left.snapTo(l); right.snapTo(r); return }
        val on = l > left.value
        left.stiffness = if (on) BACK else FRONT
        right.stiffness = if (on) FRONT else BACK
        left.animateTo(l)
        right.animateTo(r)
    }

    private fun step() {
        val l = left.value
        val r = right.value
        val long = ((r - l) / w).coerceAtLeast(.5f)
        translationX = (l + r) / 2f - artW / 2f
        scaleX = long
        scaleY = 1f / (1f + THINS * (long - 1f).coerceAtLeast(0f))
        // (by its speed, so nothing jumps when it sets off, and nothing is left when it has come)
        val go = (kotlin.math.abs(left.velocity + right.velocity) / 2f / FAST).coerceIn(0f, 1f)
        for ((i, t) in tiles.withIndex()) {
            val x = ChromeRules.tileX(i, tiles.size)
            val over = ((minOf(r, x + TILE / 2f) - maxOf(l, x - TILE / 2f)) / TILE).coerceIn(0f, 1f)
            t.swell = if (go < .01f) 1f else 1f + GROWS * go * over
        }
    }

    override fun onLook() = setImageBitmap(Surfaces.themed(context, if (narrow) "lens7" else "lens"))

    override fun hasOverlappingRendering() = false

    override fun onDetachedFromWindow() {
        left.snapTo(left.target)
        right.snapTo(right.target)
        super.onDetachedFromWindow()
    }

    companion object {
        /** The row's centre line, from its solid part. */
        const val CY = 40
        const val ART_H = 84
        private const val TILE = 60f
        private const val FRONT = 760f
        private const val BACK = 340f
        private const val THINS = .22f
        private const val GROWS = .1f
        private const val FAST = 700f
    }
}

/**
 * The song, on Maps only: a small floating card at the top right, under the time, x 708..1008, y 48..108. The cover at the far end, the title, and pause at the driver's side of it; anywhere else on the card opens
 * Music. Everywhere else he has the Music tile or Home's widget, so nothing there. In the same pixels in both languages, only the words change.
 */
internal class SongCard(ctx: Context) : SurfaceCard(ctx, Surface.PILL) {
    private val cover = ImageView(ctx)
    private val title: AText = ctx.label(Type.miniSub, { Palette.ink }, moving = true).apply {
        gravity = (if (Fonts.arabicUi) Gravity.RIGHT else Gravity.LEFT) or Gravity.TOP
        textAlignment = TEXT_ALIGNMENT_GRAVITY
    }
    private val play = PlayPauseView(ctx).apply {
        glyphPx = 34
        token = { Palette.ink }
    }
    private var coverOf: Bitmap? = null
    private var hasSong = false

    /** A tap on the card. */
    var onOpen: () -> Unit = {}

    init {
        alpha = 0f
        visibility = INVISIBLE
        val press = Tint(ctx, R.drawable.plate_18) { Palette.fillPress }
        addView(View(ctx).apply {
            background = PressGesture.plate(press.drawable)
            isClickable = true
            setOnClickListener { onOpen() }
        }, at(0, 0, W, H))
        addView(cover, at(W - 6 - COVER, 6, COVER, COVER))
        addView(title, Type.miniSub.box(if (Fonts.arabicUi) 60 else 68, 15, TITLE_W))
        play.isClickable = true
        play.contentDescription = ctx.getString(R.string.media_play)
        play.setOnClickListener { MediaMonitor.send(context, MediaMonitor.Key.PLAY_PAUSE) }
        val g = PressGesture(play, PressGesture.ICON)
        play.setOnTouchListener { _, e -> g.onTouch(e); false }
        addView(play, at(0, 0, 56, H))
        look { press.recolour() }
        dimCover()
    }

    // (the plate with no cover is of one theme, and a cover is dimmed at night)
    override fun onLook() {
        super.onLook()
        dimCover()
        if (hasSong && coverOf == null) cover.setImageDrawable(Backdrop.noArt(context, COVER, Tokens2.R_coverMini))
    }

    private fun dimCover() {
        cover.alpha = if (Palette.dark) NIGHT_COVER else 1f
    }

    /** The song, whether it shows or not. The cover is rounded once per song on [Backdrop]'s worker. */
    fun setSong(title: CharSequence, cover: Bitmap?, playing: Boolean, animate: Boolean) {
        if (title != this.title.text) this.title.text = title
        play.setPlaying(playing, animate && visibility == VISIBLE)
        if (cover !== coverOf || !hasSong) {
            hasSong = true
            coverOf = cover
            if (cover != null) Backdrop.roundAsync(context, cover, COVER, Tokens2.R_coverMini) { if (coverOf === cover) this.cover.setImageBitmap(it) }
            else this.cover.setImageDrawable(Backdrop.noArt(context, COVER, Tokens2.R_coverMini))
        }
    }

    companion object {
        const val X = 1008 - 300
        const val Y = 48
        const val W = 300
        const val H = 60
        private const val COVER = 48
        private const val TITLE_W = W - 126
        private const val NIGHT_COVER = .8f
    }
}
