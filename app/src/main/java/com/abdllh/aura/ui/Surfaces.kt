package com.abdllh.aura.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.NinePatchDrawable
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.abdllh.aura.R

/**
 * The baked surfaces of SPEC.md section 4: every shadow, edge and rounded corner on screen is a bitmap, and no code reads a
 * shadow or a stroke. The same outsets in both themes, so a theme change swaps bitmaps and nothing is laid out. Glass since
 * 2.0.0-beta.15 (tools/glass/glass.py, [Glass]).
 */
enum class Surface(private val nightRes: Int, private val dayRes: Int, @JvmField val outset: Int, @JvmField val radius: Int) {
    /** Glass: what is under it comes through, blurred where that is the map. */
    CARD(R.drawable.card_night, R.drawable.card_day, 36, Tokens2.R_card),
    /** Search, chips, map buttons: glass, thinner. */
    PILL(R.drawable.pill_night, R.drawable.pill_day, 16, Tokens2.R_inner),
    /** Banners, sheets, dialogs, menus, which lie over words: opaque, with the glass's edge, or frosted glass on a picture of what is under ([Frost]). */
    OVERLAY(R.drawable.overlay_night, R.drawable.overlay_day, 44, Tokens2.R_card);

    val res: Int get() = if (Palette.dark) nightRes else dayRes

    fun drawable(ctx: Context): Drawable = ctx.getDrawable(res)!!

    /** Both themes' bitmaps in memory, for good ("kept always: chrome, 9-patches"), so a swap decodes nothing on the main thread. */
    internal fun warm(ctx: Context, keep: MutableList<Drawable>) {
        keep.add(ctx.getDrawable(nightRes)!!)
        keep.add(ctx.getDrawable(dayRes)!!)
        if (this == OVERLAY) for (r in intArrayOf(R.drawable.frost_night, R.drawable.frost_day)) keep.add(ctx.getDrawable(r)!!)
    }
}

/**
 * A view's background on a surface, whose 9-patch changes with the theme in place ([recolour]). `view.background = ` at a theme change would be
 * wrong: `View.setBackgroundDrawable` takes the padding of a 9-patch's guides over the view's own (a Modal's card, a Snack, a Menu lost theirs), and
 * asks for a layout.
 */
class SurfaceBackground(private val ctx: Context, private val surface: Surface) : DrawableWrapper(surface.drawable(ctx)), Glass.Pane {
    private var res = surface.res
    private val glass = surface != Surface.OVERLAY
    private val back: GlassBack? = if (glass) GlassBack(ctx, surface.radius, surface.outset) else null

    override val host: View? get() = callback as? View
    override val inset: Int get() = surface.outset
    override val radius: Float get() = surface.radius.toFloat()
    override val seen: Boolean get() = isVisible
    override var backed = false
        set(v) {
            if (v == field) return
            field = v
            invalidateSelf()
        }
    override var covered = false
        set(v) {
            if (v == field) return
            field = v
            invalidateSelf()
        }

    /** It lies over another app or another window, whose pixels nobody can blur: always on a body of its own. */
    var solid = false
        set(v) {
            field = v
            invalidateSelf()
        }

    /** What is under it, blurred, while it lies over words ([Frost]). Null: an overlay is opaque, a card or a pill lets what is under it through. */
    internal var ground: Frost.Ground? = null
        set(v) {
            if (v === field) return
            field = v
            if (!glass) drawable = if (v == null) surface.drawable(ctx) else ctx.getDrawable(if (Palette.dark) R.drawable.frost_night else R.drawable.frost_day)
            invalidateSelf()
        }

    init { if (glass) Glass.add(this) }

    fun recolour() {
        if (surface.res == res) return
        res = surface.res
        ground = null // (a picture of the other theme)
        drawable = surface.drawable(ctx)
        back?.recolour()
    }

    /** Stands on [shot] from now on, or on nothing. [winX], [winY]: where its window is on the screen, when it has one of its own. */
    fun frost(shot: Frost.Shot?, winX: Int = 0, winY: Int = 0) {
        ground = shot?.let { Frost.Ground(it, surface.radius, winX, winY) }
    }

    override fun draw(canvas: Canvas) {
        if (covered) return
        val g = ground
        if (g != null) g.draw(canvas, host, bounds, inset)
        else if (backed || solid) back?.draw(canvas, bounds, over = solid)
        super.draw(canvas)
    }
}

object Plates {
    /** The white plate of a visual radius: tint it with a [Tint]. Radii 12, 16, 18, 20, 23, 26 are baked. */
    fun res(radius: Int): Int = when {
        radius <= 12 -> R.drawable.plate_12
        radius <= 16 -> R.drawable.plate_16
        radius <= 18 -> R.drawable.plate_18
        radius <= 20 -> R.drawable.plate_20
        radius <= 23 -> R.drawable.plate_23
        else -> R.drawable.plate_26
    }
}

/**
 * Bitmaps that are not 9-patches. The big ones of assets/surfaces (the room, the capsules; kept out of aapt2's recompression) are
 * decoded [Bitmap.Config.HARDWARE], so they are not held twice, kept here while a screen wants them, at most one theme's at rest. The small
 * ones of res ([res]) are ordinary bitmaps: a hardware bitmap costs a buffer of its own and a trip through a GL context of the uploader's, on the
 * calling thread, to save 10 KB (one second each on the emulator, with several running; a page of 16 held its first frame for 17 s).
 */
object Surfaces {
    private val kept = HashMap<String, Bitmap>()
    private val warm = ArrayList<Drawable>()

    /** A file in assets/surfaces, by its generated name: `room-night`, `cap-left-night`. */
    @Synchronized
    fun asset(ctx: Context, name: String): Bitmap? = kept[name] ?: decodeAsset(ctx, name, hardware = true)?.also { kept[name] = it }

    /** `room` for this theme: `room-night` or `room-day`. Home's wall in the light it has ([RoomLight]): `wall-hole-dusk-night`. */
    fun themed(ctx: Context, stem: String, night: Boolean = Palette.dark): Bitmap? = asset(ctx, (if (stem in WALL) stem + RoomLight.of(night).part else stem) + if (night) "-night" else "-day")

    /** What of Home changes with the light: the wall, and the piece of it under the car. */
    private val WALL = arrayOf("wall-hole", "wall-gl")

    /** Off the main thread, before the light changes: its walls; after it, the old one's go. */
    fun prepareWall(ctx: Context, h: RoomLight.Hour, night: Boolean) { for (s in WALL) asset(ctx, s + h.part + if (night) "-night" else "-day") }

    @Synchronized
    fun freeWall(h: RoomLight.Hour, night: Boolean) { for (s in WALL) kept.remove(s + h.part + if (night) "-night" else "-day") }

    /** What a software Canvas must read ([com.abdllh.aura.music.Backdrop]'s masks and frames). Not kept. */
    fun software(ctx: Context, name: String): Bitmap? = decodeAsset(ctx, name, hardware = false)

    /** A plain bitmap of res/drawable-nodpi (tile_music, scrim_top_night...), one per file, kept. */
    @Synchronized
    fun res(ctx: Context, id: Int): Bitmap? {
        val key = "res:$id"
        kept[key]?.let { return it }
        val b = try { BitmapFactory.decodeResource(ctx.resources, id, BitmapFactory.Options().apply { inScaled = false }) } catch (_: Throwable) { null }
        if (b != null) kept[key] = b
        return b
    }

    /** Lets go of one theme's, when it has gone from the screen (section 8, step 5). */
    @Synchronized
    fun free(night: Boolean) {
        val tail = if (night) "-night" else "-day"
        kept.keys.filter { it.endsWith(tail) }.forEach { kept.remove(it) }
    }

    /** Off the main thread, before a theme change: what the other theme needs, so nothing decodes in the frame of the swap. */
    fun prepare(ctx: Context, night: Boolean) {
        synchronized(warm) {
            if (warm.isEmpty()) for (s in Surface.values()) s.warm(ctx, warm)
        }
        for (stem in arrayOf("room", "cap-left", "cap-dock", "lens", "lens7", "cover-shadow", "wall-hole", "wall-gl")) themed(ctx, stem, night)
    }

    private fun decodeAsset(ctx: Context, name: String, hardware: Boolean): Bitmap? = try {
        ctx.assets.open("surfaces/$name.png").use { input ->
            val o = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = if (hardware) Bitmap.Config.HARDWARE else Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeStream(input, null, o)
        }
    } catch (t: Throwable) {
        Log.w("AuraSurfaces", "$name: $t")
        null
    }
}

/**
 * The base of cards, pills and overlays. A surface's bounds are the visible rect plus the outset, and its padding (from the
 * 9-patch's guides) is the visible rect, so bounds overlap: outside the padding rect a touch is rejected and falls through to
 * what is under; inside it the card consumes it, so a tap on a card's blank area never pans the map. Children lay out in the
 * visible rect. Always give it an exact size: a 9-patch's minimum is its whole bitmap, so WRAP_CONTENT would give 156 px.
 */
open class SurfaceCard(ctx: Context, @JvmField val surface: Surface = Surface.CARD) : FrameLayout(ctx), Recolours {
    private val plate = SurfaceBackground(ctx, surface)
    private var kept = false

    /** [SurfaceBackground.solid]. */
    var solid: Boolean
        get() = plate.solid
        set(v) { plate.solid = v }

    init {
        background = plate
    }

    /** Takes the new theme's bitmap: same outset, same size, so nothing is laid out again. */
    override fun onLook() = plate.recolour()

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val o = surface.outset
            kept = e.x >= o && e.y >= o && e.x < width - o && e.y < height - o
        }
        if (!kept) return false
        return super.dispatchTouchEvent(e) || e.actionMasked == MotionEvent.ACTION_DOWN
    }

    override fun onTouchEvent(e: MotionEvent): Boolean = super.onTouchEvent(e) || kept
}

/**
 * [SurfaceCard] as a column whose height comes from what is in it, and at most [maxH] high where a sheet or a dialog says so: the
 * height to fit of SPEC.md section 5. Touches in the outset are not its own, so they reach what is under: a scrim that closes, the
 * card above.
 */
open class SurfaceColumn(ctx: Context, @JvmField val surface: Surface = Surface.CARD, private val maxH: Int = 0) : LinearLayout(ctx), Recolours {
    private val plate = SurfaceBackground(ctx, surface)
    private var kept = false

    /** [SurfaceBackground.frost]. */
    fun frost(shot: Frost.Shot?, winX: Int = 0, winY: Int = 0) = plate.frost(shot, winX, winY)

    init {
        orientation = VERTICAL
        background = plate
    }

    override fun onLook() = plate.recolour()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var h = heightMeasureSpec
        if (maxH > 0) {
            val most = maxH + 2 * surface.outset
            if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED || MeasureSpec.getSize(h) > most) h = MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST)
        }
        super.onMeasure(widthMeasureSpec, h)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val o = surface.outset
            kept = e.x >= o && e.y >= o && e.x < width - o && e.y < height - o
        }
        if (!kept) return false
        return super.dispatchTouchEvent(e) || e.actionMasked == MotionEvent.ACTION_DOWN
    }

    override fun onTouchEvent(e: MotionEvent): Boolean = super.onTouchEvent(e) || kept
}

/**
 * Where a surface goes in a FrameLayout, from its visible rect in the parent's coordinates: from the left in every language,
 * because cards do not swap sides with it (SPEC.md section 1).
 */
fun Surface.at(x: Int, y: Int, w: Int, h: Int): FrameLayout.LayoutParams =
    FrameLayout.LayoutParams(w + 2 * outset, h + 2 * outset, Gravity.LEFT or Gravity.TOP).apply {
        leftMargin = x - outset
        topMargin = y - outset
    }

/** A plain view's rect in a FrameLayout, from the left in every language. */
fun at(x: Int, y: Int, w: Int, h: Int): FrameLayout.LayoutParams =
    FrameLayout.LayoutParams(w, h, Gravity.LEFT or Gravity.TOP).apply {
        leftMargin = x
        topMargin = y
    }

/**
 * A one-line label's rect from its line box, as the layout tables give it: the view is 1.5 em tall and centred on the box, so
 * it may overlap its neighbour, which is harmless because a label draws nothing outside its glyphs.
 */
fun Type.Role.box(x: Int, lineTop: Int, w: Int): FrameLayout.LayoutParams = at(x, lineTop + viewTop, w, viewH)

/** A plate of a visual radius in one colour token as a plain view, recoloured in place. [lit]: a button on glass, with [EdgeLight]. */
fun Context.plateView(radius: Int, lit: Boolean = false, token: () -> Int): View = object : View(this) {
    override fun hasOverlappingRendering() = false
}.apply {
    val t = Tint(context, Plates.res(radius), token)
    val l = if (lit) EdgeLight(context, radius) else null
    background = if (l == null) t.drawable else LayerDrawable(arrayOf(t.drawable, l))
    look {
        t.recolour()
        l?.recolour()
    }
}

/** The light on the edge of a small plate that is a button on glass: bright where it faces the lamp of every surface, at the top left. It lies over the plate; baked for the radii 16, 18 and 20 (tools/glass/glass.py). */
class EdgeLight(private val ctx: Context, private val radius: Int) : DrawableWrapper(ctx.getDrawable(res(radius))) {
    private var night = Palette.dark

    fun recolour() {
        if (Palette.dark == night) return
        night = Palette.dark
        drawable = ctx.getDrawable(res(radius))
    }

    private companion object {
        fun res(radius: Int): Int = when {
            radius <= 16 -> if (Palette.dark) R.drawable.light_16_night else R.drawable.light_16_day
            radius <= 18 -> if (Palette.dark) R.drawable.light_18_night else R.drawable.light_18_day
            else -> if (Palette.dark) R.drawable.light_20_night else R.drawable.light_20_day
        }
    }
}

/** A bitmap of assets/surfaces in a plain view, in this theme, and in the next one when it changes. */
fun Context.surfaceImage(stem: String): ImageView = ImageView(this).apply {
    scaleType = ImageView.ScaleType.FIT_XY
    look { setImageBitmap(Surfaces.themed(context, stem)) }
}

/** A plain bitmap of res/drawable-nodpi that has a night and a day file. */
fun Context.surfaceImage(night: Int, day: Int): ImageView = ImageView(this).apply {
    scaleType = ImageView.ScaleType.FIT_XY
    look { setImageBitmap(Surfaces.res(context, if (Palette.dark) night else day)) }
}

/** The ends of a list that scrolls on glass go out into whatever is under it, on the side where there is more: there is no one color a baked strip could have. The framework's own edge, which draws [px] at each such end by way of a small layer. */
fun View.fadeEnds(px: Int = 28) {
    isVerticalFadingEdgeEnabled = true
    setFadingEdgeLength(px)
}

/** Whether a drawable is a real 9-patch once it is out of aapt2: its guides were kept (the gallery checks). */
fun Drawable.isNinePatch(): Boolean = this is NinePatchDrawable
