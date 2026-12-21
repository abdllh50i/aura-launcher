package com.abdllh.aura.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.abdllh.aura.music.PhoneLink
import org.json.JSONObject
import java.io.File

/**
 * Debug builds: a phone's song on the music screen with no phone and no server, for looking at it (AuraMusicProbe in the log). First the module's side of it:
 *   am broadcast -a com.bt.ACTION_AVRCP_MUSIC_ID3 --ez sim true --es extra_avrcp_id3_title "..." --es extra_avrcp_id3_artist "..."
 * then what Naghm would say, from a file of the app's own folder on the card (tools of the look write it: {"state": {...}, "lyrics": {...}}, as Naghm sends them):
 *   am broadcast -n com.abdllh.aura/.debug.MusicProbe --es file song0.json --es cover sunset.png --ef pos 12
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
        val dir = File(c.getExternalFilesDir(null), "probe")
        try {
            val o = JSONObject(File(dir, i.getStringExtra("file") ?: return).readText())
            val handle = PhoneLink::class.java.getDeclaredMethod("handle", JSONObject::class.java, String::class.java).apply { isAccessible = true }
            val state = o.getJSONObject("state")
            if (i.hasExtra("pos")) state.put("position", i.getFloatExtra("pos", 0f).toDouble())
            if (i.hasExtra("playing")) state.put("playing", i.getBooleanExtra("playing", true))
            val cover: Bitmap? = i.getStringExtra("cover")?.let { BitmapFactory.decodeFile(File(dir, it).path) }
            handle.invoke(PhoneLink, state, "probe")
            PhoneLink::class.java.getDeclaredField("art").apply { isAccessible = true }.set(PhoneLink, cover)
            handle.invoke(PhoneLink, o.getJSONObject("lyrics"), "probe")
            Log.i("AuraMusicProbe", "${state.optString("title")} at ${state.optDouble("position")}")
        } catch (t: Throwable) {
            Log.w("AuraMusicProbe", "no: $t")
        }
    }
}
