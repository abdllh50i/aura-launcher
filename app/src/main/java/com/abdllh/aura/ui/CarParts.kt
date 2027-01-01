package com.abdllh.aura.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES20
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The camera the car's 180 frames were drawn by (debug CarBaker): 24 degrees, 14 up, the whole car in at every angle. What is drawn live over a frame goes through the same one, or it would not sit on it.
 * The model: x forward, y up, z to the car's right, 95 either way along it (1 is about 25 mm of the car).
 */
internal object CarCamera {
    const val WIDTH = 2560f
    const val HEIGHT = 1440f
    private val lo = floatArrayOf(-95.0432f, 0f, -40.6863f)
    private val hi = floatArrayOf(95.0432f, 58.651f, 40.6863f)
    private const val LOOK_AT = 58.651f * .42f
    private val se = sin(Math.toRadians(14.0)).toFloat()
    private val ce = cos(Math.toRadians(14.0)).toFloat()
    private val focus = (1.0 / tan(Math.toRadians(12.0))).toFloat()

    /** How far it stands: eight rounds of trying, as the baker did. */
    val distance: Float = run {
        var d = .5f * sqrt((0..2).sumOf { val s = (hi[it] - lo[it]).toDouble(); s * s }).toFloat() * 1.02f * 3f
        val q = FloatArray(2)
        repeat(8) {
            var w = 0f
            for (a in 0 until 360 step 5) for (c in 0..7) {
                ndc(q, if (c and 1 != 0) hi[0] else lo[0], if (c and 2 != 0) hi[1] else lo[1], if (c and 4 != 0) hi[2] else lo[2], a.toFloat(), d)
                w = max(w, max(abs(q[0]), abs(q[1])))
            }
            d *= w / .86f
        }
        d
    }

    /** Where it stands, in the room (the car turns in it). */
    val eye = floatArrayOf(0f, LOOK_AT + distance * se, distance * ce)

    private fun ndc(out: FloatArray, x: Float, y: Float, z: Float, degrees: Float, d: Float) {
        val a = Math.toRadians(degrees.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        val qy = y - LOOK_AT - d * se
        val qz = c * z - s * x - d * ce
        val w = -(se * qy + ce * qz)
        out[0] = focus / (WIDTH / HEIGHT) * (c * x + s * z) / w
        out[1] = focus * (ce * qy - se * qz) / w
    }

    /** A point of the car turned by [degrees], in the frame's own px (2560 x 1440). */
    fun inFrame(x: Float, y: Float, z: Float, degrees: Float): FloatArray {
        val q = FloatArray(2)
        ndc(q, x, y, z, degrees, distance)
        return floatArrayOf((q[0] * .5f + .5f) * WIDTH, (.5f - q[1] * .5f) * HEIGHT)
    }

    /**
     * Room to clip, column by column, for a target that is the rect ([rx], [ry], [rw], [rh]) of the screen while the frame stands at ([x], [y]) on it at [scale]. Near and far lie close round the car:
     * a door's inner side is 6 cm behind its outer one.
     */
    fun clip(out: FloatArray, scale: Float, x: Float, y: Float, rx: Float, ry: Float, rw: Float, rh: Float) {
        val sx = scale * WIDTH / 2f
        val sy = scale * HEIGHT / 2f
        val ax = 2f * sx / rw
        val bx = 2f * (x + sx - rx) / rw - 1f
        val ay = 2f * sy / rh
        val by = 1f - 2f * (y + sy - ry) / rh
        val d = distance
        val near = d - 125f
        val far = d + 125f
        val a = -(far + near) / (far - near)
        val b = -2f * far * near / (far - near)
        val ty = -(ce * eye[1] - se * eye[2])
        val tz = -(se * eye[1] + ce * eye[2])
        // the eye's rows: right (1, 0, 0, 0), up (0, ce, -se, ty), back (0, se, ce, tz); clip w is minus the last
        val f = focus / (WIDTH / HEIGHT) * ax
        out[0] = f; out[4] = -bx * se; out[8] = -bx * ce; out[12] = -bx * tz
        out[1] = 0f; out[5] = focus * ce * ay - by * se; out[9] = -focus * se * ay - by * ce; out[13] = focus * ty * ay - by * tz
        out[2] = 0f; out[6] = a * se; out[10] = a * ce; out[14] = a * tz + b
        out[3] = 0f; out[7] = -se; out[11] = -ce; out[15] = -tz
    }

    /** A turn by [degrees] about the axis ([ax], [ay], [az]) through ([px], [py], [pz]), column by column. */
    fun hinge(out: FloatArray, px: Float, py: Float, pz: Float, ax: Float, ay: Float, az: Float, degrees: Float) {
        val r = Math.toRadians(degrees.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        val t = 1f - c
        out[0] = c + ax * ax * t; out[1] = ax * ay * t + az * s; out[2] = ax * az * t - ay * s; out[3] = 0f
        out[4] = ax * ay * t - az * s; out[5] = c + ay * ay * t; out[6] = ay * az * t + ax * s; out[7] = 0f
        out[8] = ax * az * t + ay * s; out[9] = ay * az * t - ax * s; out[10] = c + az * az * t; out[11] = 0f
        out[12] = px - (out[0] * px + out[4] * py + out[8] * pz)
        out[13] = py - (out[1] * px + out[5] * py + out[9] * pz)
        out[14] = pz - (out[2] * px + out[6] * py + out[10] * pz)
        out[15] = 1f
    }
}

/**
 * What opens on the car: the four doors, the boot's lid and the bonnet, cut out of its model along its own seams, with what is behind them (tools/car3d/parts.py; `assets/car/car-parts.*`). The frames are
 * pictures of a shut car, 2 degrees apart: an open door in them would be a set of frames for every door and every width. So the frames stay, and what is open is drawn live over them, by the same camera
 * and in the same room's light, at twice the stage's size, into a target of its own: where a part was is a hole now (its place, from this side of the body only, in the stencil), in there the frame of the
 * hole and the inside of the car, then the part turned on its hinge, and its shade on the floor. Only while something is not shut: a car that is shut costs nothing.
 *
 * On the stage's GL thread, all but [read]. ES 2, like the stage.
 */
internal class CarParts private constructor(private var file: File?) {
    /** The files, read beside the GL thread. */
    class File(val vertices: ByteBuffer, val indices: ByteBuffer, val meshes: Map<String, Mesh>, val picture: ByteBuffer, val size: Int)

    /** [v] and [i]: where its vertices and indices begin; [n] indices, of a part first the [skin] (its outer side) and the [horn] (what stands out of it: a mirror). [hinge]: point, axis, degrees when open. */
    class Mesh(val v: Int, val i: Int, val n: Int, val skin: Int, val horn: Int, val hinge: FloatArray)

    private class Prog(vs: String, fs: String, vararg attributes: String) {
        val id: Int = GLES20.glCreateProgram()
        private val at = HashMap<String, Int>()

        init {
            for ((type, src) in listOf(GLES20.GL_VERTEX_SHADER to vs, GLES20.GL_FRAGMENT_SHADER to fs)) {
                val s = GLES20.glCreateShader(type)
                GLES20.glShaderSource(s, src)
                GLES20.glCompileShader(s)
                val ok = IntArray(1)
                GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) throw IllegalStateException("shader: " + GLES20.glGetShaderInfoLog(s))
                GLES20.glAttachShader(id, s)
            }
            attributes.forEachIndexed { i, a -> GLES20.glBindAttribLocation(id, i, a) }
            GLES20.glLinkProgram(id)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("link: " + GLES20.glGetProgramInfoLog(id))
        }

        operator fun get(name: String): Int = at.getOrPut(name) { GLES20.glGetUniformLocation(id, name) }
    }

    /** What a theme says of the light: the room is the one the frames were drawn in (tools/car3d/light). */
    private class Room(val env: String, val sh: FloatArray, val exposure: Float, val lamps: Float, val dome: FloatArray, val shade: FloatArray, val shadeA: Float, val pool: FloatArray?)

    private val meshes = file!!.meshes
    private val parts = NAMES.map { meshes.getValue(it) }
    private val holes = NAMES.map { meshes.getValue("hole-$it") }
    private var vbo = 0
    private var ibo = 0
    private var floorVbo = 0
    private var atlas = 0
    private var target = 0
    private var targetTex = 0
    private var targetDepth = 0
    private var tw = 0
    private var th = 0
    private var flat: Prog? = null
    private var floor: Prog? = null
    private var lay: Prog? = null
    private val lit = arrayOfNulls<Prog>(2)
    private val m = FloatArray(16)
    private val turn = FloatArray(16)
    private val still = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }

    /** The target's px to one of the screen: 2 where the GPU keeps up, less where it does not ([slower]). */
    var fine = 2f
        private set

    /** Everything is in the GPU. */
    var ready = false
        private set

    private var step = 0

    /** Takes in the next piece, a short one: the stage must go on turning beside it. True while there is more. */
    fun loadNext(dark: Boolean): Boolean {
        val f = file ?: return false
        when (step++) {
            0 -> {
                val b = IntArray(3)
                GLES20.glGenBuffers(3, b, 0)
                vbo = b[0]; ibo = b[1]; floorVbo = b[2]
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, f.vertices.remaining(), f.vertices, GLES20.GL_STATIC_DRAW)
                GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
                GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, f.indices.remaining(), f.indices, GLES20.GL_STATIC_DRAW)
                GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, floorVbo)
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, 32, floats(-160f, -120f, 160f, -120f, -160f, 120f, 160f, 120f), GLES20.GL_STATIC_DRAW)
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            }
            1 -> {
                val t = IntArray(1)
                GLES20.glGenTextures(1, t, 0)
                atlas = t[0]
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, atlas)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, f.size, f.size, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, f.picture)
                GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
                filter(GLES20.GL_LINEAR_MIPMAP_LINEAR)
            }
            2 -> { flat = Prog(VERTEX_FLAT, FRAGMENT_FLAT, "a_p", "a_l", "a_n"); floor = Prog(VERTEX_FLOOR, FRAGMENT_FLOOR, "a_p"); lay = Prog(VERTEX_LAY, FRAGMENT_LAY, "a_p") }
            3 -> light(dark)
            else -> {
                makeTarget()
                val e = GLES20.glGetError()
                if (e != GLES20.GL_NO_ERROR) throw IllegalStateException("parts: 0x" + Integer.toHexString(e))
                file = null // (it is in the GPU)
                ready = true
                return false
            }
        }
        return true
    }

    private fun light(dark: Boolean): Prog {
        val k = if (dark) 0 else 1
        lit[k]?.let { return it }
        val r = ROOMS[k]
        val p = Prog(VERTEX, FRAGMENT.replace("//ENV//", r.env), "a_p", "a_l", "a_n", "a_t")
        GLES20.glUseProgram(p.id)
        GLES20.glUniform1i(p["u_tex"], 0)
        GLES20.glUniform3f(p["u_cam"], CarCamera.eye[0], CarCamera.eye[1], CarCamera.eye[2])
        GLES20.glUniform3fv(p["u_sh"], 9, r.sh, 0)
        GLES20.glUniform1f(p["u_exp"], r.exposure)
        lit[k] = p
        return p
    }

    private fun filter(min: Int) {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, min)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun makeTarget() {
        val one = IntArray(1)
        if (target == 0) {
            GLES20.glGenFramebuffers(1, one, 0); target = one[0]
            GLES20.glGenTextures(1, one, 0); targetTex = one[0]
            GLES20.glGenRenderbuffers(1, one, 0); targetDepth = one[0]
        }
        tw = (CarGlView.RECT_W * fine).toInt()
        th = (CarGlView.RECT_H * fine).toInt()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, targetTex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tw, th, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        filter(GLES20.GL_LINEAR)
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, targetDepth)
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, DEPTH24_STENCIL8, tw, th)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, targetTex, 0)
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_RENDERBUFFER, targetDepth)
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_STENCIL_ATTACHMENT, GLES20.GL_RENDERBUFFER, targetDepth)
        val s = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (s != GLES20.GL_FRAMEBUFFER_COMPLETE) throw IllegalStateException("parts' target: 0x" + Integer.toHexString(s))
    }

    /** The frames take too long: fewer px. False: there is nothing left to take off. */
    fun slower(): Boolean {
        if (!ready || fine <= 1f) return false
        fine = if (fine > 1.5f) 1.5f else 1f
        makeTarget()
        return true
    }

    private fun geometry(mesh: Mesh) {
        val b = mesh.v * STRIDE
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_SHORT, false, STRIDE, b)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_UNSIGNED_BYTE, true, STRIDE, b + 6)
        GLES20.glVertexAttribPointer(2, 3, GLES20.GL_BYTE, true, STRIDE, b + 8)
        GLES20.glVertexAttribPointer(3, 2, GLES20.GL_UNSIGNED_SHORT, true, STRIDE, b + 12)
    }

    private fun draw(mesh: Mesh, from: Int = 0, n: Int = mesh.n) = GLES20.glDrawElements(GLES20.GL_TRIANGLES, n, GLES20.GL_UNSIGNED_SHORT, (mesh.i + from) * 2)

    private fun put(mesh: Mesh) { geometry(mesh); draw(mesh) }

    private fun meshBuffers() {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        for (i in 0..3) GLES20.glEnableVertexAttribArray(i)
    }

    /**
     * The open parts of a car turned by [degrees], its frame at ([x], [y]) on the screen at [scale], into the target. Before the window's own drawing: a GPU that works in tiles would have to take the window
     * in again after it. [open]: how far each of [NAMES] stands open, 0 to 1; [dome]: the lamps inside; [lamps]: those outside. Leaves the GL as the stage expects it, but for its own vertex array ([CarGlView] sets it again).
     */
    fun paint(degrees: Float, scale: Float, x: Float, y: Float, open: FloatArray, dome: Float, lamps: Float, dark: Boolean, wall: Int, cast: FloatArray) {
        val room = ROOMS[if (dark) 0 else 1]
        val flat = flat!!
        val floor = floor!!
        val lit = light(dark)
        CarCamera.clip(m, scale, x, y, CarGlView.RECT_X, CarGlView.RECT_Y, CarGlView.RECT_W, CarGlView.RECT_H)
        val a = Math.toRadians(degrees.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        fun use(p: Prog) {
            GLES20.glUseProgram(p.id)
            GLES20.glUniformMatrix4fv(p["u_m"], 1, false, m, 0)
            GLES20.glUniform2f(p["u_rot"], c, s)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target)
        GLES20.glViewport(0, 0, tw, th)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClearStencil(0)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT or GLES20.GL_STENCIL_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        meshBuffers()

        // what is shut, as depth alone
        use(flat)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wall)
        GLES20.glUniform1i(flat["u_wall"], 0)
        GLES20.glUniform2f(flat["u_px"], 1f / tw, 1f / th)
        GLES20.glUniformMatrix4fv(flat["u_part"], 1, false, still, 0)
        GLES20.glUniform1f(flat["u_grow"], 0f)
        GLES20.glColorMask(false, false, false, false)
        put(meshes.getValue("body"))
        for (i in parts.indices) {
            put(holes[i])
            if (open[i] <= 0f) { geometry(parts[i]); draw(parts[i], 0, parts[i].skin + parts[i].horn) }
        }
        GLES20.glColorMask(true, true, true, true)

        // where a part was, as this side of the car shows it: the wall, until something stands there. A little wider than it was: the frames' edges are soft
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_STENCIL_TEST)
        GLES20.glStencilFunc(GLES20.GL_ALWAYS, 1, 255)
        GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_REPLACE)
        GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glPolygonOffset(-1f, -4f)
        GLES20.glUniform1f(flat["u_grow"], .45f)
        GLES20.glCullFace(GLES20.GL_BACK)
        for (i in parts.indices) if (open[i] > 0f) {
            val p = parts[i]
            geometry(p)
            if (p.horn > 0) draw(p, p.skin, p.horn)
            GLES20.glEnable(GLES20.GL_CULL_FACE)
            draw(p, 0, p.skin)
            GLES20.glDisable(GLES20.GL_CULL_FACE)
        }
        GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glDepthMask(true)
        GLES20.glStencilFunc(GLES20.GL_EQUAL, 1, 255)
        GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_KEEP)

        // in there: the body's own edge, the frame of the hole, the inside, and the inner sides of what is shut
        use(lit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, atlas)
        GLES20.glUniform3f(lit["u_dome"], room.dome[0] * dome, room.dome[1] * dome, room.dome[2] * dome)
        GLES20.glUniform1f(lit["u_tail"], room.lamps * lamps)
        GLES20.glUniform3f(lit["u_cast"], cast[0], cast[1], cast[2])
        GLES20.glUniformMatrix4fv(lit["u_part"], 1, false, still, 0)
        GLES20.glUniform1f(lit["u_back"], 1f)
        put(meshes.getValue("body"))
        GLES20.glUniform1f(lit["u_back"], 0f)
        for (i in parts.indices) if (open[i] > 0f) put(holes[i])
        val left = open[FRONT_LEFT] > 0f || open[BACK_LEFT] > 0f
        val right = open[FRONT_RIGHT] > 0f || open[BACK_RIGHT] > 0f
        if (left) put(meshes.getValue("post-left"))
        if (right) put(meshes.getValue("post-right"))
        if (left || right) put(meshes.getValue("cabin"))
        if (open[LID] > 0f) put(meshes.getValue("boot"))
        if (open[BONNET] > 0f) put(meshes.getValue("bay"))
        for (i in parts.indices) if (open[i] <= 0f) put(parts[i])
        GLES20.glDisable(GLES20.GL_STENCIL_TEST)

        // on the floor: a door's soft shade, and by night the light that falls out beside the sill
        use(floor)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, floorVbo)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, 0)
        for (i in 1..3) GLES20.glDisableVertexAttribArray(i)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        for (i in FRONT_LEFT..BACK_RIGHT) if (open[i] > 0f) {
            val h = parts[i].hinge
            val r = Math.toRadians((h[6] * open[i]).toDouble())
            val long = if (i == FRONT_LEFT || i == FRONT_RIGHT) 44f else 40f
            val side = if (h[2] < 0f) -46f else 46f
            room.pool?.let {
                val g = open[i] * dome
                GLES20.glUniform4f(floor["u_seg"], h[0] - 8f, side, h[0] - long + 8f, side)
                GLES20.glUniform4f(floor["u_col"], it[0] * g, it[1] * g, it[2] * g, 0f)
                GLES20.glUniform2f(floor["u_soft"], 200f, .001f)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }
            val k = room.shadeA * open[i]
            GLES20.glUniform4f(floor["u_seg"], h[0], h[2], h[0] - long * cos(r).toFloat(), h[2] + long * sin(r).toFloat())
            GLES20.glUniform4f(floor["u_col"], room.shade[0] * k, room.shade[1] * k, room.shade[2] * k, k)
            GLES20.glUniform2f(floor["u_soft"], 110f, .5f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)

        // and the parts, on their hinges
        use(lit)
        meshBuffers()
        for (i in parts.indices) if (open[i] > 0f) {
            val h = parts[i].hinge
            CarCamera.hinge(turn, h[0], h[1], h[2], h[3], h[4], h[5], h[6] * open[i])
            GLES20.glUniformMatrix4fv(lit["u_part"], 1, false, turn, 0)
            put(parts[i])
        }

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        for (i in 1..3) GLES20.glDisableVertexAttribArray(i)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /** The target over what the stage has just drawn, as much of it as [alpha]; the car is seen [shown] of the way, and through it the [wall]. [quad]: the stage's rect, corner by corner. */
    fun lay(alpha: Float, shown: Float, wall: Int, quad: FloatBuffer) {
        val p = lay!!
        GLES20.glUseProgram(p.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, targetTex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wall)
        GLES20.glUniform1i(p["u_live"], 0)
        GLES20.glUniform1i(p["u_wall"], 1)
        GLES20.glUniform4f(p["u_rect"], CarGlView.RECT_X, CarGlView.RECT_Y, CarGlView.RECT_W, CarGlView.RECT_H)
        GLES20.glUniform2f(p["u_how"], alpha, shown)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    companion object {
        /** The parts, in the order of [CarGlView.State.open]. */
        val NAMES = arrayOf("fl", "fr", "bl", "br", "lid", "bonnet")
        const val FRONT_LEFT = 0
        const val FRONT_RIGHT = 1
        const val BACK_LEFT = 2
        const val BACK_RIGHT = 3
        const val LID = 4
        const val BONNET = 5
        private const val STRIDE = 16
        private const val DEPTH24_STENCIL8 = 0x88F0 // (GL_OES_packed_depth_stencil)

        fun of(f: File) = CarParts(f)

        private fun floats(vararg f: Float): FloatBuffer = ByteBuffer.allocateDirect(f.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(f).also { it.flip() }

        /** The files (any thread but the main one's: 1.5 MB and a picture of 1024 x 1024). */
        fun read(ctx: Context): File {
            val all = ctx.assets.open("car/car-parts.bin").use { it.readBytes() }
            val head = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN).getInt(0)
            val j = JSONObject(String(all, 4, head, Charsets.UTF_8))
            fun direct(from: Int, n: Int): ByteBuffer = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder()).put(all, from, n).also { it.flip() }
            val v = j.getInt("vertices") * STRIDE
            val i = j.getInt("indices") * 2
            val list = j.getJSONArray("meshes")
            val meshes = HashMap<String, Mesh>()
            for (k in 0 until list.length()) {
                val o = list.getJSONObject(k)
                val h = o.optJSONArray("hinge")
                meshes[o.getString("name")] = Mesh(o.getInt("v"), o.getInt("i"), o.getInt("n"), o.optInt("skin"), o.optInt("horn"), FloatArray(7) { h?.getDouble(it)?.toFloat() ?: 0f })
            }
            // (its alpha is the gloss, not how much is seen: the colours must not be multiplied by it)
            val bmp = ctx.assets.open("car/car-parts.webp").use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false; inPremultiplied = false }) }!!
            val px = ByteBuffer.allocateDirect(bmp.byteCount).order(ByteOrder.nativeOrder())
            bmp.copyPixelsToBuffer(px)
            px.flip()
            val size = bmp.width
            bmp.recycle()
            return File(direct(4 + head, v), direct(4 + head + v, i), meshes, px, size)
        }

        // ---- the shaders, as proven in a browser over the real frames (WebGL 1 is ES 2)
        private const val VERTEX = """
attribute vec3 a_p; attribute vec2 a_l; attribute vec3 a_n; attribute vec2 a_t;
uniform mat4 u_m; uniform mat4 u_part; uniform vec2 u_rot;
varying vec3 v_n; varying vec3 v_w; varying vec2 v_t; varying vec2 v_l;
void main() {
  vec4 q = u_part * vec4(a_p / 256.0, 1.0);
  vec3 n = mat3(u_part[0].xyz, u_part[1].xyz, u_part[2].xyz) * a_n;
  v_w = vec3(u_rot.x * q.x + u_rot.y * q.z, q.y, u_rot.x * q.z - u_rot.y * q.x);
  v_n = vec3(u_rot.x * n.x + u_rot.y * n.z, n.y, u_rot.x * n.z - u_rot.y * n.x);
  v_t = a_t; v_l = a_l;
  gl_Position = u_m * vec4(v_w, 1.0);
}"""

        // the room's own light on it: its even part as nine numbers a colour, its lights in what shines; v_l is how much of the room it sees and what the lamps inside give it
        private const val FRAGMENT = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec3 v_n; varying vec3 v_w; varying vec2 v_t; varying vec2 v_l;
uniform sampler2D u_tex; uniform vec3 u_cam; uniform vec3 u_sh[9]; uniform vec3 u_dome; uniform float u_exp; uniform float u_tail; uniform float u_back; uniform vec3 u_cast;
//ENV//
vec3 sh(vec3 n) { return max(vec3(0.), u_sh[0] + u_sh[1] * n.y + u_sh[2] * n.z + u_sh[3] * n.x + u_sh[4] * (n.x * n.y) + u_sh[5] * (n.y * n.z) + u_sh[6] * (3. * n.z * n.z - 1.) + u_sh[7] * (n.x * n.z) + u_sh[8] * (n.x * n.x - n.y * n.y)); }
vec3 aces(vec3 x) { return clamp((x * (2.51 * x + .03)) / (x * (2.43 * x + .59) + .14), 0., 1.); }
void main() {
  vec4 t = texture2D(u_tex, v_t);
  vec3 b = pow(t.rgb, vec3(2.2)), N = normalize(v_n), V = normalize(u_cam - v_w);
  float g = t.a, ao = v_l.x;
  if (u_back > .5 && !gl_FrontFacing) { b = vec3(.012); g = 0.; N = -N; ao = .4; }
  float nv = max(dot(N, V), .02), f = pow(1. - nv, 5.);
  vec3 R = reflect(-V, N), c = b * sh(N) * ao, room = sh(R);
  if (g > .35) room = mix(room, env(R), smoothstep(.35, .95, g));
  c += room * (.04 + .96 * f * g) * (1. + clamp(dot(b, vec3(.3333)) * 1.6, 0., 1.) * .8) * ao;
  c += b * u_dome * v_l.y;
  if (v_l.y > .97) c += b * 1.4;
  c += vec3(1., .035, .025) * smoothstep(.03, .16, b.r - 1.8 * max(b.g, b.b)) * .75 * u_tail;
  gl_FragColor = vec4(pow(aces(c * u_exp), vec3(1. / 2.2)) * u_cast, 1.);
}"""

        private const val VERTEX_FLAT = """
attribute vec3 a_p; attribute vec3 a_n; uniform mat4 u_m; uniform mat4 u_part; uniform vec2 u_rot; uniform float u_grow;
void main() { vec4 q = u_part * vec4(a_p / 256.0 + a_n * u_grow, 1.0); gl_Position = u_m * vec4(u_rot.x * q.x + u_rot.y * q.z, q.y, u_rot.x * q.z - u_rot.y * q.x, 1.0); }"""

        // (the stage's wall has its first row at the top)
        private const val FRAGMENT_FLAT = """
precision mediump float; uniform sampler2D u_wall; uniform vec2 u_px;
void main() { vec2 p = gl_FragCoord.xy * u_px; gl_FragColor = vec4(texture2D(u_wall, vec2(p.x, 1. - p.y)).rgb, 1.); }"""

        private const val VERTEX_FLOOR = """
attribute vec2 a_p; uniform mat4 u_m; uniform vec2 u_rot; varying vec2 v_p;
void main() { v_p = a_p; gl_Position = u_m * vec4(u_rot.x * a_p.x + u_rot.y * a_p.y, 0.05, u_rot.x * a_p.y - u_rot.y * a_p.x, 1.0); }"""

        // how far from the line under the door
        private const val FRAGMENT_FLOOR = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 v_p; uniform vec4 u_seg; uniform vec4 u_col; uniform vec2 u_soft;
void main() {
  vec2 a = u_seg.xy, b = u_seg.zw - a;
  float t = clamp(dot(v_p - a, b) / max(dot(b, b), .01), 0., 1.), d = length(v_p - a - b * t);
  gl_FragColor = u_col * (exp(-d * d / u_soft.x) * smoothstep(0., u_soft.y, t + .001));
}"""

        private const val VERTEX_LAY = """
attribute vec2 a_p; uniform vec4 u_rect; varying vec2 v_u;
void main() { v_u = (a_p - u_rect.xy) / u_rect.zw; gl_Position = vec4(v_u.x * 2.0 - 1.0, 1.0 - v_u.y * 2.0, 0.0, 1.0); }"""

        private const val FRAGMENT_LAY = """
precision mediump float; varying vec2 v_u; uniform sampler2D u_live; uniform sampler2D u_wall; uniform vec2 u_how;
void main() { vec4 l = texture2D(u_live, vec2(v_u.x, 1. - v_u.y)) * u_how.x; gl_FragColor = vec4(l.rgb * u_how.y + texture2D(u_wall, v_u).rgb * l.a * (1. - u_how.y), l.a); }"""

        // tools/car3d/light/night.glsl and day.glsl: the rooms the frames were drawn in
        private const val SOFT_RECT = """
float softRect(vec2 p, vec2 lo, vec2 hi, float s) { vec2 a = smoothstep(lo - s, lo + s, p) * (1.0 - smoothstep(hi - s, hi + s, p)); return a.x * a.y; }"""

        private const val NIGHT = SOFT_RECT + """
vec3 env(vec3 d) {
  float y = d.y;
  vec3 c = mix(vec3(0.012, 0.016, 0.026), vec3(0.036, 0.050, 0.082), smoothstep(-0.05, 0.9, y));
  c += vec3(0.024, 0.034, 0.058) * exp(-abs(y) * 5.0);
  c += vec3(0.016, 0.024, 0.042) * (1.0 - smoothstep(-0.4, 0.0, y));
  if (y > 0.05) { vec2 p = d.xz / y; c += vec3(1.55, 1.78, 2.25) * softRect(p, vec2(-1.8, -1.35), vec2(1.8, -0.35), 0.62); }
  if (d.z < -0.05) { vec2 p = d.xy / -d.z; c += vec3(2.5, 2.9, 3.8) * softRect(p, vec2(-2.6, 0.12), vec2(2.6, 0.34), 0.16); }
  if (d.z > 0.05) { vec2 p = d.xy / d.z; float q = (p.y - 0.10) / 0.11; c += vec3(0.95, 1.04, 1.22) * softRect(p, vec2(-2.2, 0.42), vec2(-0.5, 1.15), 0.55) + vec3(0.42, 0.48, 0.60) * exp(-q * q) * (1.0 - smoothstep(1.6, 3.4, abs(p.x))); }
  return c;
}"""

        private const val DAY = SOFT_RECT + """
vec3 env(vec3 d) {
  float y = d.y;
  vec3 c = mix(vec3(0.20, 0.225, 0.265), vec3(0.80, 0.85, 0.93), smoothstep(-0.05, 0.85, y));
  c = mix(c, vec3(0.40, 0.42, 0.455), 1.0 - smoothstep(-0.60, -0.12, y));
  if (y > 0.05) { vec2 p = d.xz / y; c += vec3(1.75, 1.76, 1.76) * softRect(p, vec2(-1.8, -1.2), vec2(1.8, 0.15), 0.60); }
  if (d.z > 0.05) { vec2 p = d.xy / d.z; float q = (p.y - 0.10) / 0.09; c += vec3(1.35, 1.33, 1.28) * softRect(p, vec2(-2.2, 0.45), vec2(-0.4, 1.20), 0.50) + vec3(0.34) * exp(-q * q); }
  if (d.z < -0.05) { vec2 p = d.xy / -d.z; c += vec3(1.0, 1.04, 1.10) * softRect(p, vec2(-2.6, 0.12), vec2(2.6, 0.38), 0.16); }
  return c;
}"""

        private val ROOMS = arrayOf(
            Room(NIGHT, floatArrayOf(0.257f, 0.3026f, 0.4018f, 0.2174f, 0.249f, 0.3142f, -0.1918f, -0.223f, -0.291f, -0.0208f, -0.0228f, -0.0267f, -0.0153f, -0.0167f, -0.0196f, -0.1638f, -0.1896f, -0.2437f, 0.0204f, 0.0235f, 0.0308f, -0.0233f, -0.0255f, -0.03f, -0.0109f, -0.0126f, -0.0157f), .86f, 1f, floatArrayOf(1.25f, 1.14f, 1f), floatArrayOf(.008f, .012f, .024f), .42f, floatArrayOf(.115f, .12f, .125f)),
            Room(DAY, floatArrayOf(0.7499f, 0.7832f, 0.8347f, 0.5539f, 0.5682f, 0.5863f, -0.1313f, -0.1348f, -0.1396f, -0.0313f, -0.0308f, -0.0297f, -0.0245f, -0.0242f, -0.0233f, -0.1533f, -0.1555f, -0.1579f, -0.0425f, -0.0427f, -0.0429f, -0.0352f, -0.0347f, -0.0334f, -0.1234f, -0.1249f, -0.1269f), .66f, .25f, floatArrayOf(.35f, .32f, .28f), floatArrayOf(.22f, .26f, .33f), .26f, null),
        )
    }
}
