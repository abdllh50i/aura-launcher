package com.abdllh.aura.nav

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.abdllh.aura.BuildConfig
import com.abdllh.aura.system.SystemProps
import com.mapbox.mapboxsdk.maps.MapView
import com.mapbox.mapboxsdk.maps.MapboxMap
import com.mapbox.mapboxsdk.maps.renderer.MapRenderer
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Liquid glass over the live map (docs/DEV.md, "Liquid glass"). The window's glass surfaces let what is under them through ([com.abdllh.aura.ui.Glass]); where that is the map, this blurs it under them and bends it at
 * their rims, on the GPU, in the map's own surface. The library calls its frame counter on its GL thread when a frame is drawn and before it is shown: that is where this draws, so the glass is of the same frame as the map
 * round it, and a map at rest costs nothing.
 *
 * Per frame, for the panes only: the map under them is copied, brought down to a quarter and an eighth and up again (that is the blur), then each pane is drawn from it, its inside plain and its rim through the lens. All of the
 * library's GL state is put back after, because it keeps its own idea of it.
 *
 * It can be off for three reasons, and the surfaces then stand on a body of their own: the driver refused something ([fail]), the process went down twice in its first seconds ([State]), or the map could not keep up with it on a
 * trip ([rest]). Before that last one it does less: the blur made anew only every second or fourth frame ([every]), which nobody sees under a frosted pane.
 */
internal class MapGlass private constructor(private val app: Context, private val view: MapView, private val renderer: MapRenderer) : MapboxMap.OnFpsChangedListener {
    /** One surface as it stands in the window, in px: its visible rect, the radius its corners read as, and how much of it is there (0..1). */
    class Pane(@JvmField val x: Float, @JvmField val y: Float, @JvmField val w: Float, @JvmField val h: Float, @JvmField val r: Float, @JvmField val k: Float) {
        fun like(o: Pane) = near(x, o.x) && near(y, o.y) && near(w, o.w) && near(h, o.h) && near(k * 40f, o.k * 40f)

        private fun near(a: Float, b: Float) = kotlin.math.abs(a - b) < .3f
    }

    private class Scene(val panes: Array<Pane>, val copies: IntArray, val dark: Boolean, val w: Int, val h: Int)

    private val main = Handler(Looper.getMainLooper())
    private val state = State(app)

    @Volatile private var scene: Scene? = null
    @Volatile private var off = state.refused || (BuildConfig.DEBUG && SystemProps.get("debug.aura.glass") == "0")
    /** The map cannot keep up with it on this trip ([AuraMap]): not drawn, until it is told otherwise. */
    @Volatile var rest = false
        set(v) {
            if (v == field) return
            field = v
            changed()
        }
    @Volatile private var drew = false
    /** How many frames of a moving map one copy and its blur are used for; what the panes show of it is up to that much behind the map. */
    @Volatile var every = 1

    /** It is on the map now: the surfaces over it need no body of their own. */
    val live: Boolean get() = drew && !off && !rest

    /** [live] may have changed. Main thread. */
    var onLive: (() -> Unit)? = null

    private fun changed() {
        main.post { onLive?.invoke() }
        ask()
    }

    private fun ask() = try { renderer.requestRender() } catch (_: Throwable) { }

    /** The panes of the window now, bottom first, or none. Main thread, before a frame of the window is drawn: the map is asked for a frame only when they are not the ones it has. */
    fun set(panes: List<Pane>, dark: Boolean) {
        if (off) return
        val w = view.width
        val h = view.height
        val was = scene
        if (w == 0 || h == 0) return
        if (was != null && was.dark == dark && was.w == w && was.h == h && was.panes.size == panes.size && was.panes.indices.all { was.panes[it].like(panes[it]) }) return
        if (was == null && panes.isEmpty()) return
        scene = Scene(panes.toTypedArray(), copies(panes, w, h), dark, w, h)
        ask()
    }

    // ------------------------------------------------------------------------------------------ the GL thread
    override fun onFpsChanged(fps: Double) {
        val s = scene
        if (off || rest || s == null || s.panes.isEmpty()) return
        val timed = clock
        if (timed != null) GLES20.glFinish() // (the map's own work done first: what follows is the glass alone)
        val from = System.nanoTime()
        try {
            if (!state.proven) state.trying()
            if (!draw(s)) return
        } catch (t: Throwable) {
            fail(t.toString())
            return
        }
        if (timed != null) GLES20.glFinish()
        val took = System.nanoTime() - from
        frames++
        spentNs += took
        timed?.add(took / 1e6)
        if (!drew) {
            drew = true
            main.post { onLive?.invoke() }
            // (by the clock, not by frames: a map at rest draws a handful in an hour, and a mark left for that long says nothing of the driver)
            if (!state.proven) main.postDelayed({ if (!off) state.good() }, PROVEN_MS)
        }
    }

    /** For the screen check: while it is there, every pass is waited for and its whole time, ms, is written down here (GL thread). */
    @Volatile var clock: MutableList<Double>? = null

    private var madeIn: EGLContext? = null
    private var copied: Scene? = null
    private var since = 0
    private var texW = 0
    private var texH = 0
    private var frames = 0
    private var spentNs = 0L
    private val tex = IntArray(4) // the map, a quarter of it, an eighth, and the quarter made of that: the blur
    private val fbo = IntArray(3)
    private val box = IntArray(1)
    private var attr = 0
    private lateinit var down: Prog
    private lateinit var up: Prog
    private lateinit var flat: Prog
    private lateinit var rim: Prog

    private val keep = IntArray(16)
    private val mask = BooleanArray(4)
    private val was = BooleanArray(CAPS.size)

    private fun draw(s: Scene): Boolean {
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, keep, 4)
        if (keep[6] != s.w || keep[7] != s.h) return false // (a size on its way: the next frame)
        if (!state.proven) for (i in 0 until 8) if (GLES20.glGetError() == GLES20.GL_NO_ERROR) break
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, keep, 0)
        GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE, keep, 1)
        GLES20.glGetIntegerv(GLES20.GL_ARRAY_BUFFER_BINDING, keep, 2)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, keep, 3)
        GLES20.glGetBooleanv(GLES20.GL_COLOR_WRITEMASK, mask, 0)
        for (i in CAPS.indices) {
            was[i] = GLES20.glIsEnabled(CAPS[i])
            if (was[i]) GLES20.glDisable(CAPS[i])
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, keep, 12)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, keep, 9)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, keep, 8)
        GLES20.glColorMask(true, true, true, true)
        try {
            val now = EGL14.eglGetCurrentContext()
            if (now != madeIn) { make(); madeIn = now; texW = 0 }
            if (texW != s.w || texH != s.h) { size(s.w, s.h); copied = null }
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, box[0])
            GLES20.glEnableVertexAttribArray(attr)
            GLES20.glVertexAttribPointer(attr, 2, GLES20.GL_FLOAT, false, 8, 0)
            paint(s)
        } finally {
            GLES20.glDisableVertexAttribArray(attr)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, keep[3])
            GLES20.glViewport(keep[4], keep[5], keep[6], keep[7])
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, keep[12])
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, keep[9])
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, keep[8])
            GLES20.glActiveTexture(keep[1])
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, keep[2])
            GLES20.glUseProgram(keep[0])
            GLES20.glColorMask(mask[0], mask[1], mask[2], mask[3])
            for (i in CAPS.indices) if (was[i]) GLES20.glEnable(CAPS[i])
        }
        if (!state.proven) {
            val e = GLES20.glGetError()
            if (e != GLES20.GL_NO_ERROR) throw IllegalStateException("GL error 0x${Integer.toHexString(e)}")
        }
        return true
    }

    private fun paint(s: Scene) {
        val w = s.w
        val h = s.h
        val c = s.copies
        if (copied !== s || ++since >= every) {
            copied = s
            since = 0
            // the map under the panes, as drawn (rows go up in GL)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            for (i in c.indices step 4) GLES20.glCopyTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, c[i], c[i + 1], c[i], c[i + 1], c[i + 2], c[i + 3])
            // the blur: down to a quarter, to an eighth, and up to a quarter again
            pass(down, 1, w, h, 1f / w, 1f / h, c)
            pass(down, 2, w, h, 4f / w, 4f / h, c)
            pass(up, 3, w, h, 4f / w, 4f / h, c)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, keep[3])
            GLES20.glViewport(0, 0, w, h)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[1])
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[3])
        val l = if (s.dark) NIGHT else DAY
        for (p in s.panes) {
            if (p.k <= 0f) continue
            val inX = maxOf(BAND, p.r * CORNER_K)
            val split = p.k > .995f && p.w > 2 * inX + 8f && p.h > 2 * BAND + 8f
            GLES20.glUseProgram(rim.id)
            GLES20.glUniform1i(rim.u("b"), 0)
            GLES20.glUniform1i(rim.u("s"), 1)
            GLES20.glUniform1i(rim.u("m"), 2)
            GLES20.glUniform2f(rim.u("size"), w.toFloat(), h.toFloat())
            GLES20.glUniform4f(rim.u("box"), p.x + p.w / 2f, p.y + p.h / 2f, p.w / 2f, p.h / 2f)
            GLES20.glUniform4f(rim.u("o"), p.r * CORNER_K, BAND, BEND, p.k)
            GLES20.glUniform4f(rim.u("c"), l[0], l[1], l[2], SHARP)
            if (!split) {
                quad(rim, s, p.x - 1f, p.y - 1f, p.w + 2f, p.h + 2f)
                continue
            }
            // the rim goes through the lens, the inside is the blur alone: half the work of a wide pane
            quad(rim, s, p.x - 1f, p.y - 1f, p.w + 2f, BAND + 1f)
            quad(rim, s, p.x - 1f, p.y + p.h - BAND, p.w + 2f, BAND + 1f)
            quad(rim, s, p.x - 1f, p.y + BAND, inX + 1f, p.h - 2 * BAND)
            quad(rim, s, p.x + p.w - inX, p.y + BAND, inX + 1f, p.h - 2 * BAND)
            GLES20.glUseProgram(flat.id)
            GLES20.glUniform1i(flat.u("b"), 0)
            GLES20.glUniform2f(flat.u("size"), w.toFloat(), h.toFloat())
            GLES20.glUniform3f(flat.u("c"), l[0], l[1], l[2])
            quad(flat, s, p.x + inX, p.y + BAND, p.w - 2 * inX, p.h - 2 * BAND)
        }
    }

    /** One step of the blur, over the copied parts only: into [to] from the texture before it. [dx], [dy]: how far apart it reads. */
    private fun pass(p: Prog, to: Int, w: Int, h: Int, dx: Float, dy: Float, c: IntArray) {
        val n = small(to)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[to - 1])
        GLES20.glViewport(0, 0, part(w, n), part(h, n))
        GLES20.glUseProgram(p.id)
        GLES20.glUniform1i(p.u("t"), 0)
        GLES20.glUniform2f(p.u("px"), dx, dy)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[to - 1])
        for (i in c.indices step 4) {
            val x = c[i].toFloat() / w
            val y = c[i + 1].toFloat() / h
            val cw = c[i + 2].toFloat() / w
            val ch = c[i + 3].toFloat() / h
            GLES20.glUniform4f(p.u("to"), x * 2f - 1f, y * 2f - 1f, cw * 2f, ch * 2f)
            GLES20.glUniform4f(p.u("uv"), x, y, cw, ch)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    /** A rect of the window: `v` runs over its px, down. */
    private fun quad(p: Prog, s: Scene, x: Float, y: Float, w: Float, h: Float) {
        GLES20.glUniform4f(p.u("to"), x / s.w * 2f - 1f, 1f - y / s.h * 2f, w / s.w * 2f, -h / s.h * 2f)
        GLES20.glUniform4f(p.u("uv"), x, y, w, h)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun make() {
        GLES20.glGetIntegerv(GLES20.GL_MAX_VERTEX_ATTRIBS, keep, 10)
        attr = keep[10] - 1 // (the last one, which the map's own layers never reach: theirs stay as they are)
        down = Prog(VERTEX, DOWN, attr)
        up = Prog(VERTEX, UP, attr)
        flat = Prog(VERTEX, FLAT, attr)
        rim = Prog(VERTEX, RIM, attr)
        GLES20.glGenBuffers(1, box, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, box[0])
        val b = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0) }
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, 32, b, GLES20.GL_STATIC_DRAW)
        GLES20.glGenTextures(4, tex, 0)
        GLES20.glGenFramebuffers(3, fbo, 0)
    }

    private fun size(w: Int, h: Int) {
        GLES20.glGetIntegerv(GLES20.GL_ALPHA_BITS, keep, 11)
        // (as the screen's own format, whatever that is: a copy into another could go through the CPU)
        plain(tex[0])
        GLES20.glCopyTexImage2D(GLES20.GL_TEXTURE_2D, 0, if (keep[11] > 0) GLES20.GL_RGBA else GLES20.GL_RGB, 0, 0, w, h, 0)
        for (i in 0..2) {
            val n = small(i + 1)
            plain(tex[i + 1])
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, part(w, n), part(h, n), 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[i])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[i + 1], 0)
            val ok = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            if (ok != GLES20.GL_FRAMEBUFFER_COMPLETE) throw IllegalStateException("framebuffer 0x${Integer.toHexString(ok)}")
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, keep[3])
        texW = w
        texH = h
    }

    private fun plain(t: Int) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun fail(why: String) {
        off = true
        Log.w(TAG, "off: $why")
        state.bad(why)
        main.post { onLive?.invoke() }
    }

    /** For the screen check. */
    fun report(): JSONObject = JSONObject().put("live", live).put("frames", frames).put("cpuMsPerFrame", if (frames > 0) Math.round(spentNs / 1e4 / frames) / 100.0 else 0.0)
        .put("panes", scene?.panes?.size ?: 0).put("every", every).put("rest", rest).put("blamed", state.blamed).put("judged", state.judged).put("refused", state.why ?: "")

    private class Prog(vs: String, fs: String, attr: Int) {
        val id = GLES20.glCreateProgram()
        private val at = HashMap<String, Int>()

        init {
            GLES20.glAttachShader(id, shader(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(id, shader(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glBindAttribLocation(id, attr, "a")
            GLES20.glLinkProgram(id)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("link: ${GLES20.glGetProgramInfoLog(id)}")
        }

        fun u(name: String): Int = at.getOrPut(name) { GLES20.glGetUniformLocation(id, name) }

        private fun shader(kind: Int, src: String): Int {
            val s = GLES20.glCreateShader(kind)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("shader: ${GLES20.glGetShaderInfoLog(s)}")
            return s
        }
    }

    /**
     * What this install knows of the glass on this unit. A driver that brings the process down with it must not do so at every start, so the first seconds of drawing are marked; a mark that is still there at a start was a
     * process that went away in them. Twice is a refusal, for this install only: an update or a power cut can leave one.
     */
    private class State(c: Context) {
        private val p = c.getSharedPreferences("aura_glass", Context.MODE_PRIVATE)
        private val install = try { c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime } catch (_: Throwable) { 0L }
        private val mine = p.getLong("install", -1L) == install
        private val lost = if (mine) p.getInt("trying", 0) else 0
        private var marked = false

        @Volatile var proven = mine && p.getBoolean("good", false)
            private set
        var why: String? = if (mine) p.getString("why", null) else null
            private set
        val refused: Boolean

        init {
            if (!mine) p.edit().clear().putLong("install", install).apply()
            else if (why == null && !proven && lost >= LOST_MOST) bad("the process went down $lost times in its first seconds")
            refused = why != null
        }

        fun trying() {
            if (marked) return
            marked = true
            p.edit().putInt("trying", lost + 1).commit() // (written before the first GL call, or it says nothing)
        }

        fun good() {
            proven = true
            p.edit().putBoolean("good", true).remove("trying").apply()
        }

        fun bad(w: String) {
            why = w.take(200)
            p.edit().putString("why", why).remove("trying").apply()
        }

        /** What the map drew on trips with it and without it, fps, the last few times it was looked at: "44>57 51>53". */
        var judged: String
            get() = p.getString("judged", "").orEmpty()
            set(v) = p.edit().putString("judged", v).apply()

        /** The trips on which the map drew better without it. */
        var blamed: Int
            get() = p.getInt("blamed", 0)
            set(v) = p.edit().putInt("blamed", v).apply()
    }

    /** Trips start without it: the map drew better without on two of them, since one can be a bad moment. */
    val tripsWithout: Boolean get() = state.blamed >= BLAMED_MOST

    /** On a trip the map drew [with] fps with it and [without] without: [worth] going without for the rest of it. */
    fun judged(with: Double, without: Double, worth: Boolean) {
        state.judged = (state.judged.split(' ').filter { it.isNotEmpty() } + "${Math.round(with)}>${Math.round(without)}").takeLast(8).joinToString(" ")
        if (worth) state.blamed++
    }

    companion object {
        private const val TAG = "AuraGlass"
        private const val PROVEN_MS = 5_000L
        private const val LOST_MOST = 2
        private const val BLAMED_MOST = 2
        /** The rim that bends, px from the edge in, how far at the edge, and how much of the map there is in it that is only softened: enough for a road, too little for its name, which would stand on its head there. */
        private const val BAND = 16f
        private const val BEND = 22f
        private const val SHARP = .8f
        /** The corners of every surface: tools/glass/glass.py. */
        private const val CORNER_K = 1.32f
        /** Saturation, gain, lift. */
        private val NIGHT = floatArrayOf(1.35f, 1.12f, .024f)
        private val DAY = floatArrayOf(1.5f, 1f, 0f)
        private val CAPS = intArrayOf(GLES20.GL_BLEND, GLES20.GL_DEPTH_TEST, GLES20.GL_STENCIL_TEST, GLES20.GL_SCISSOR_TEST, GLES20.GL_CULL_FACE)

        /** The glass of [view], or null when this build of the library hides its renderer. */
        fun of(app: Context, view: MapView): MapGlass? = try {
            val f = MapView::class.java.declaredFields.first { MapRenderer::class.java.isAssignableFrom(it.type) }
            f.isAccessible = true
            val r = f.get(view) as MapRenderer
            MapGlass(app.applicationContext, view, r).also { r.setOnFpsChangedListener(it) }
        } catch (t: Throwable) {
            Log.w(TAG, "none: $t")
            null
        }

        private fun part(v: Int, n: Int) = (v + n - 1) / n

        /** How much smaller than the map the texture [i] is. */
        private fun small(i: Int) = if (i == 2) 8 else 4

        /** What the blur of [panes] reads, as rects in GL's px (x, y from the bottom, w, h): with room for its reach, on whole texels of the smallest step, and near ones as one. */
        internal fun copies(panes: List<Pane>, w: Int, h: Int): IntArray {
            val out = ArrayList<IntArray>() // left, top, right, bottom, down
            for (p in panes) {
                if (p.k <= 0f) continue
                val l = (Math.floorDiv((p.x - REACH).toInt(), STEP) * STEP).coerceIn(0, w)
                val r = ((Math.floorDiv((p.x + p.w + REACH).toInt(), STEP) + 1) * STEP).coerceIn(0, w)
                // (whole texels from the bottom, where GL counts from)
                val low = (Math.floorDiv((h - (p.y + p.h) - REACH).toInt(), STEP) * STEP).coerceIn(0, h)
                val high = ((Math.floorDiv((h - p.y + REACH).toInt(), STEP) + 1) * STEP).coerceIn(0, h)
                if (r > l && high > low) out.add(intArrayOf(l, low, r, high))
            }
            var again = true
            while (again) {
                again = false
                loop@ for (i in out.indices) for (j in i + 1 until out.size) {
                    val a = out[i]
                    val b = out[j]
                    val u = intArrayOf(minOf(a[0], b[0]), minOf(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3]))
                    if (area(u) <= (area(a) + area(b)) * 1.1f) {
                        out[i] = u
                        out.removeAt(j)
                        again = true
                        break@loop
                    }
                }
            }
            val c = IntArray(out.size * 4)
            for ((i, r) in out.withIndex()) {
                c[i * 4] = r[0]
                c[i * 4 + 1] = r[1]
                c[i * 4 + 2] = r[2] - r[0]
                c[i * 4 + 3] = r[3] - r[1]
            }
            return c
        }

        private fun area(r: IntArray) = (r[2] - r[0]).toFloat() * (r[3] - r[1])

        private const val REACH = 24f
        private const val STEP = 8

        private const val VERTEX = "attribute vec2 a; uniform vec4 to; uniform vec4 uv; varying highp vec2 v;" +
            "void main() { v = uv.xy + a * uv.zw; gl_Position = vec4(to.xy + a * to.zw, 0., 1.); }"

        /** To a quarter, then to half of that: four reads, each of four texels. */
        private const val DOWN = "precision mediump float; varying highp vec2 v; uniform sampler2D t; uniform highp vec2 px;" +
            "void main() { gl_FragColor = .25 * (texture2D(t, v - px) + texture2D(t, v + px) + texture2D(t, v + vec2(px.x, -px.y)) + texture2D(t, v + vec2(-px.x, px.y))); }"

        /** Up again through a tent, so the eighth's texels do not show. */
        private const val UP = "precision mediump float; varying highp vec2 v; uniform sampler2D t; uniform highp vec2 px;" +
            "void main() { highp vec2 q = px * 2.;" +
            "vec4 s = texture2D(t, v + vec2(-q.x, 0.)) + texture2D(t, v + vec2(q.x, 0.)) + texture2D(t, v + vec2(0., -q.y)) + texture2D(t, v + vec2(0., q.y));" +
            "s += 2. * (texture2D(t, v - px) + texture2D(t, v + px) + texture2D(t, v + vec2(px.x, -px.y)) + texture2D(t, v + vec2(-px.x, px.y)));" +
            "gl_FragColor = s / 12.; }"

        private const val FLAT = "precision mediump float; varying highp vec2 v; uniform sampler2D b; uniform highp vec2 size; uniform vec3 c;" +
            "void main() { vec3 x = texture2D(b, vec2(v.x / size.x, 1. - v.y / size.y)).rgb; float y = dot(x, vec3(.3, .59, .11));" +
            "gl_FragColor = vec4((y + (x - y) * c.x) * c.y + c.z, 1.); }"

        /**
         * One pane. `d` is how far a pixel is from its outline (negative inside), whose corners are superellipses of exponent 3 as the window's bitmaps have them; `n` points out of it. In the band inside the edge the map is
         * read from further in, more the nearer the edge, which is what a thick rounded rim does to what lies under it.
         */
        private const val RIM = "precision highp float; varying highp vec2 v; uniform sampler2D b; uniform sampler2D s; uniform sampler2D m; uniform vec2 size; uniform vec4 box; uniform vec4 o; uniform vec4 c;" +
            "vec2 at(vec2 p) { return vec2(p.x / size.x, 1. - p.y / size.y); }" +
            "void main() {" +
            " vec2 p = v - box.xy; vec2 q = abs(p) - box.zw + o.x;" +
            " vec2 e = max(q, 0.) / o.x; vec2 e2 = e * e;" +
            " float l = pow(e2.x * e.x + e2.y * e.y, .33333);" +
            " float d = min(max(q.x, q.y), 0.) + (l - 1.) * o.x;" +
            " vec2 n = (q.x > 0. && q.y > 0.) ? normalize(e2) : (q.x > q.y ? vec2(1., 0.) : vec2(0., 1.));" +
            " n *= vec2(p.x < 0. ? -1. : 1., p.y < 0. ? -1. : 1.);" +
            " float u = 1. - clamp(-d / o.y, 0., 1.);" +
            " vec2 r = at(v - n * (o.z * o.w * u * u));" +
            " vec3 x = mix(texture2D(b, r).rgb, texture2D(m, r).rgb, c.w * u * u);" +
            " float y = dot(x, vec3(.3, .59, .11));" +
            " x = (y + (x - y) * c.x) * c.y + c.z;" +
            " gl_FragColor = vec4(mix(texture2D(s, at(v)).rgb, x, clamp(.5 - d, 0., 1.) * o.w), 1.);" +
            "}"
    }
}
