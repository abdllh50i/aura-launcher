package com.abdllh.aura.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.abdllh.aura.nav.MapGlass
import java.lang.ref.WeakReference

/**
 * The window's glass (docs/DEV.md, "Liquid glass"). A surface of [Surface.CARD] or [Surface.PILL] and the row's two capsules are baked bodies that let what is under them through. Over a room, the wall or a song's colours that
 * is all there is to it. Over the live map, [MapGlass] blurs and bends the map under each: [gather] tells it where they stand, before every frame of the window, so a card that rises or fades takes its glass along and nobody
 * else has to know. Where there is a map without that (no map yet, a picture in its place, a unit that refused it), a surface puts a body of its own under itself ([Pane.backed]), or a street's name would run through its words.
 */
object Glass {
    /** What a glass surface says of itself. */
    interface Pane {
        /** The view it is the ground of, if it is one's now. */
        val host: View?
        /** From the view's edge to the visible one. */
        val inset: Int
        val radius: Float
        /** Its view and all above it are to be drawn. */
        val seen: Boolean
        /** It stands over a map that is not blurred for it. */
        var backed: Boolean
        /** All of it lies under a side sheet at rest: it is not drawn, or its tighter corner would look out behind the sheet's. */
        var covered: Boolean
            get() = false
            set(_) { }
    }

    private val all = ArrayList<WeakReference<Pane>>()

    /** Main thread. It is forgotten when nobody else holds it. */
    fun add(p: Pane) {
        all.removeAll { it.get() == null }
        all.add(WeakReference(p))
    }

    /**
     * Every pane of the window under [top] that has the map under it, as it stands now, into [out]. [hole]: the only part of the map that can be seen (Home's card), null when all of it can. [live]: the map is blurred under them.
     * [lid]: what a side sheet at rest hides of the layers under its own, [lidLayer].
     */
    internal fun gather(top: ViewGroup, hole: Rect?, live: Boolean, out: MutableList<MapGlass.Pane>, lid: Rect? = null, lidLayer: View? = null) {
        val below = if (lidLayer == null) 0 else top.indexOfChild(lidLayer)
        for (i in all.indices) {
            val p = all[i].get() ?: continue
            val v = p.host ?: continue
            if (!p.seen || !v.isAttachedToWindow) continue
            val m = place(v, p, top)
            p.covered = m != null && lid != null && m.x >= lid.left && m.y >= lid.top && m.x + m.w <= lid.right && m.y + m.h <= lid.bottom && top.indexOfChild(layer) < below
            if (m == null || p.covered) continue
            val over = hole == null || (m.x < hole.right && m.y < hole.bottom && m.x + m.w > hole.left && m.y + m.h > hole.top)
            p.backed = over && !live
            if (over) out.add(m)
        }
    }

    /** The map is covered: every pane has a room, a wall or a song's colours under it. */
    fun offMap() {
        for (i in all.indices) all[i].get()?.let { it.backed = false; it.covered = false }
    }

    /** The child of the window's root that [place] came to last. */
    private var layer: View? = null

    /** Where [p] stands in [top]'s px: through every view above it (they move, scale and fade; none turns). Null when it cannot be seen. */
    private fun place(v: View, p: Pane, top: View): MapGlass.Pane? {
        var x = p.inset.toFloat()
        var y = p.inset.toFloat()
        var w = (v.width - 2 * p.inset).toFloat()
        var h = (v.height - 2 * p.inset).toFloat()
        var r = p.radius
        var a = 1f
        var at = v
        while (at !== top) {
            layer = at
            if (at.visibility != View.VISIBLE) return null
            a *= at.alpha
            if (a < .02f || w <= 0f || h <= 0f) return null
            val sx = at.scaleX
            val sy = at.scaleY
            x = at.left + at.translationX + at.pivotX + (x - at.pivotX) * sx
            y = at.top + at.translationY + at.pivotY + (y - at.pivotY) * sy
            w *= sx
            h *= sy
            r *= sx
            val up = at.parent as? View ?: return null // (another window's)
            x -= up.scrollX
            y -= up.scrollY
            at = up
        }
        return MapGlass.Pane(x, y, w, h, r, a)
    }
}

/** The body a glass surface stands on when what is under it is not blurred: the visible shape in the theme's flat card colour, a street's name faint through it ([Glass.Pane.backed]) or, [over] a row's words, nothing at all. */
internal class GlassBack(ctx: Context, radius: Int, private val inset: Int) {
    private val plate = Tint(ctx, Plates.res(radius)) { Palette.cardFlat }

    fun recolour() = plate.recolour()

    fun draw(c: Canvas, b: Rect, over: Boolean = false) {
        plate.drawable.setBounds(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
        plate.drawable.alpha = if (over) 255 else THIN
        plate.drawable.draw(c)
    }

    private companion object {
        const val THIN = 194
    }
}

/** One of the row's capsules: its bitmap ([stem] of assets/surfaces) with [inset] px of room round what shows. */
internal class Capsule(ctx: Context, private val stem: String, override val inset: Int) : ImageView(ctx), Glass.Pane, Recolours {
    private val back = GlassBack(ctx, Tokens2.R_card, inset)
    private val all = Rect()

    override val host: View get() = this
    override val radius: Float get() = Tokens2.R_card.toFloat()
    override val seen: Boolean get() = true
    override var backed = false
        set(v) {
            if (v == field) return
            field = v
            invalidate()
        }

    init {
        scaleType = ScaleType.FIT_XY
        setImageBitmap(Surfaces.themed(ctx, stem))
        Glass.add(this)
    }

    override fun onLook() {
        back.recolour()
        setImageBitmap(Surfaces.themed(context, stem))
    }

    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        if (backed) {
            all.set(0, 0, width, height)
            back.draw(c, all)
        }
        super.onDraw(c)
    }
}
