package com.abdllh.aura.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import com.abdllh.aura.music.PhoneLink
import org.json.JSONObject
import java.io.File

/**
 * Debug builds: a phone's song on the music screen with no phone and no server, for looking at it (AuraMusicProbe in the log). First the module's side of it:
 *   am broadcast -a com.bt.ACTION_AVRCP_MUSIC_ID3 --ez sim true --es extra_avrcp_id3_title "..." --es extra_avrcp_id3_artist "..."
 * then what Naghm would say, from a file of the app's own folder on the card (tools of the look write it: {"state": {...}, "lyrics": {...}}, as Naghm sends them):
 *   am broadcast -n com.abdllh.aura/.debug.MusicProbe --es file song0.json --es cover sunset.png --ef pos 12
 * [--ei waver 150]: from then on the phone says every half second where the song is, up to so many ms wrong (0: it is quiet again), as a real one does over a slow link.
 * [--ez made true]: how many objects drawing the line being sung makes, over the next four seconds (none is what it should be).
 * And [--ez drift false]: the backdrop stands still from now on (true: moves again), to measure what its moving costs. [--es say "..."]: a message, over whatever shows ([--es act "..."]: with a word to tap).
 */
class MusicProbe : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.hasExtra("drift")) {
            val top = com.abdllh.aura.home.HomeActivity.current?.panels?.top ?: return
            val f = top.javaClass.declaredFields.firstOrNull { it.name == "field" }?.apply { isAccessible = true }?.get(top) as? com.abdllh.aura.music.SongField
            f?.awake = i.getBooleanExtra("drift", true)
            Log.i("AuraMusicProbe", "drift ${f?.awake}")
            return
        }
        i.getStringExtra("say")?.let { say ->
            val act = i.getStringExtra("act")
            com.abdllh.aura.ui.Snack.show(com.abdllh.aura.home.HomeActivity.current ?: return, say, action = act, onAction = if (act != null) ({ }) else null)
            return
        }
        if (i.hasExtra("made")) { made(); return }
        if (i.hasExtra("waver")) { waver(i.getIntExtra("waver", 0)); return }
        // (the app's own folder first: newer Androids do not let it read what adb put on the card)
        val dir = File(c.filesDir, "probe").takeIf { it.isDirectory } ?: File(c.getExternalFilesDir(null), "probe")
        try {
            val o = JSONObject(File(dir, i.getStringExtra("file") ?: return).readText())
            val handle = PhoneLink::class.java.getDeclaredMethod("handle", JSONObject::class.java, String::class.java).apply { isAccessible = true }
            val state = o.getJSONObject("state")
            if (i.hasExtra("pos")) state.put("position", i.getFloatExtra("pos", 0f).toDouble())
            if (i.hasExtra("playing")) state.put("playing", i.getBooleanExtra("playing", true))
            val cover: Bitmap? = i.getStringExtra("cover")?.let { BitmapFactory.decodeFile(File(dir, it).path) }
            handle.invoke(PhoneLink, state, "probe")
            told = state
            toldAt = SystemClock.elapsedRealtime()
            PhoneLink::class.java.getDeclaredField("art").apply { isAccessible = true }.set(PhoneLink, cover)
            handle.invoke(PhoneLink, o.getJSONObject("lyrics"), "probe")
            Log.i("AuraMusicProbe", "${state.optString("title")} at ${state.optDouble("position")}")
        } catch (t: Throwable) {
            Log.w("AuraMusicProbe", "no: $t")
        }
    }

    @Suppress("DEPRECATION")
    private fun made() {
        val lines = ArrayList<View>()
        fun walk(v: View) { if (v.javaClass.name.endsWith("LyricsView\$Line")) lines.add(v) else if (v is ViewGroup) for (k in 0 until v.childCount) walk(v.getChildAt(k)) }
        walk(com.abdllh.aura.home.HomeActivity.current?.window?.decorView ?: return)
        val sung = lines.firstOrNull()?.javaClass?.getDeclaredField("activeLine")?.apply { isAccessible = true } ?: return
        val node = android.graphics.RenderNode("probe").apply { setPosition(0, 0, 640, 300) }
        var frames = 0
        var objects = 0
        var worst = 0
        var bytes = 0
        val until = SystemClock.uptimeMillis() + 4000L
        android.os.Debug.startAllocCounting()
        val tick = object : Runnable {
            override fun run() {
                if (SystemClock.uptimeMillis() > until) {
                    android.os.Debug.stopAllocCounting()
                    Log.i("AuraMusicProbe", "drawing: $objects objects in $frames drawings, $worst at most in one, $bytes bytes")
                    return
                }
                for (v in lines) if (v.isShown && sung.getBoolean(v)) {
                    val c = node.beginRecording()
                    val empty = android.os.Debug.getThreadAllocCount().let { android.os.Debug.getThreadAllocCount() - it }
                    val size = android.os.Debug.getThreadAllocSize()
                    val before = android.os.Debug.getThreadAllocCount()
                    v.draw(c)
                    val n = android.os.Debug.getThreadAllocCount() - before - empty
                    bytes += android.os.Debug.getThreadAllocSize() - size
                    node.endRecording()
                    frames++; objects += n; worst = maxOf(worst, n)
                }
                main.postDelayed(this, 16L)
            }
        }
        main.post(tick)
    }

    private fun waver(ms: Int) {
        main.removeCallbacksAndMessages(null)
        if (ms <= 0) return
        val handle = PhoneLink::class.java.getDeclaredMethod("handle", JSONObject::class.java, String::class.java).apply { isAccessible = true }
        val r = java.util.Random(7)
        val say = object : Runnable {
            override fun run() {
                val s = told ?: return
                val right = s.optDouble("position") + (SystemClock.elapsedRealtime() - toldAt) / 1000.0
                val off = r.nextInt(2 * ms + 1) - ms
                handle.invoke(PhoneLink, JSONObject(s.toString()).put("position", right + off / 1000.0), "probe")
                Log.d("AuraMusicProbe", "said $off ms off")
                main.postDelayed(this, 500L)
            }
        }
        say.run()
    }

    private companion object {
        val main = Handler(Looper.getMainLooper())
        var told: JSONObject? = null
        var toldAt = 0L
    }
}
