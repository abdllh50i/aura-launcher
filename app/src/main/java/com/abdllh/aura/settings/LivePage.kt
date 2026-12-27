package com.abdllh.aura.settings

import android.content.Context
import android.view.View
import com.abdllh.aura.R
import com.abdllh.aura.diag.LiveLink
import com.abdllh.aura.diag.OwnerPc
import com.abdllh.aura.ui.MATCH
import com.abdllh.aura.ui.Space
import com.abdllh.aura.ui.WRAP
import com.abdllh.aura.ui.lp
import com.abdllh.aura.util.Fmt
import com.abdllh.aura.util.Prefs
import java.util.Date

/** اتصال مباشر, a sub-page of Car and system: the switch that lets his own PC see this screen and try things on it ([LiveLink]), what that means, and his PC: whether it is there, and behind the row its address and key ([PcPage]). */
class LivePage(private val act: SettingsPanel) : Page(R.string.live_title) {
    override val keep: Boolean get() = false
    override val scrolls: Boolean get() = false
    private var dot: StateDot? = null
    private var built = LiveLink.State.OFF

    private val heard: () -> Unit = {
        // (it went off by itself, or its time began anew)
        if ((LiveLink.state == LiveLink.State.OFF) != (built == LiveLink.State.OFF)) act.rebuild() else sync()
    }

    override fun onShow() {
        LiveLink.addListener(heard)
        heard()
    }

    override fun onHide() = LiveLink.removeListener(heard)

    override fun build(ctx: Context): View {
        built = LiveLink.state
        val on = built != LiveLink.State.OFF
        val col = ctx.pageColumn()
        dot = if (on) ctx.stateDot("", false, opens = true) else null
        col.addView(ctx.rows(
            ctx.switchRow(null, ctx.getString(R.string.live_title), null, on) { if (it && !LiveLink.possible) act.open(PcPage()) else LiveLink.set(it) },
            ctx.settingRow(null, ctx.getString(R.string.live_pc), null, dot ?: ctx.valueChevron(ctx.getString(if (OwnerPc.configured) R.string.st_saved else R.string.st_not_set))) { act.open(PcPage()) }
        ))
        val said = ctx.getString(R.string.live_hint, LiveLink.HOURS.toString()) +
            (if (on) "\n" + ctx.getString(R.string.live_until, Fmt.clock(Date(LiveLink.until), Prefs.clock24)) else "")
        col.addView(ctx.hint(said), lp(MATCH, WRAP).apply { topMargin = Space.S })
        sync()
        return col
    }

    private fun sync() {
        val linked = LiveLink.state == LiveLink.State.LINKED
        dot?.set(act.getString(if (linked) R.string.live_linked else R.string.live_waiting), linked)
    }
}

/** The word at the end of its row. */
internal fun liveWord(c: Context): String = c.getString(if (LiveLink.state == LiveLink.State.OFF) R.string.live_off else R.string.live_on)
