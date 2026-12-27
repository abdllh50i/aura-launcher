package com.abdllh.aura.settings

import android.content.Context
import android.view.View
import com.abdllh.aura.R
import com.abdllh.aura.diag.OwnerPc
import com.abdllh.aura.ui.MATCH
import com.abdllh.aura.ui.Space
import com.abdllh.aura.ui.WRAP
import com.abdllh.aura.ui.lp

/**
 * كمبيوترك: his own PC ([OwnerPc]), which takes the Screen check's report and is the other end of the live link: its address, its key and, under
 * them, whether it answers with that key, asked by itself at each visit and after each change.
 */
class PcPage : Page(R.string.live_pc) {
    private lateinit var ctx: Context
    private lateinit var address: ValueChevron
    private lateinit var key: ValueChevron
    private lateinit var answer: com.abdllh.aura.ui.AText
    /** A newer question makes the answer to an older one old. */
    private var asked = 0

    override fun onShow() = ask()

    override fun build(ctx: Context): View {
        this.ctx = ctx
        address = ctx.valueChevron("")
        key = ctx.valueChevron("")
        answer = ctx.hint("")
        val col = ctx.pageColumn()
        col.addView(ctx.rows(
            ctx.settingRow(null, ctx.getString(R.string.pc_address), null, address) {
                InputDialog.show(ctx, ctx.getString(R.string.pc_address), ctx.getString(R.string.pc_address_hint), OwnerPc.address, uri = true) {
                    OwnerPc.address = it
                    ask()
                }
            },
            ctx.settingRow(null, ctx.getString(R.string.pc_key), null, key) {
                InputDialog.show(ctx, ctx.getString(R.string.pc_key), ctx.getString(R.string.pc_key_hint), OwnerPc.key, uri = false) {
                    OwnerPc.key = it
                    ask()
                }
            }
        ))
        col.addView(answer, lp(MATCH, WRAP).apply { topMargin = Space.S })
        return col
    }

    private fun ask() {
        address.value = OwnerPc.address.ifBlank { ctx.getString(R.string.st_not_set) }
        // (that a key is set, not any of it)
        key.value = ctx.getString(if (OwnerPc.key.isBlank()) R.string.st_not_set else R.string.st_saved)
        val mine = ++asked
        answer.setText(R.string.pc_testing)
        OwnerPc.check { res, info ->
            if (mine != asked) return@check
            answer.text = when (res) {
                OwnerPc.Check.OK -> ctx.getString(R.string.pc_ok, info)
                OwnerPc.Check.WRONG_KEY -> ctx.getString(R.string.pc_wrong_key)
                OwnerPc.Check.NOT_IT -> ctx.getString(R.string.pc_not_it, info)
                OwnerPc.Check.UNREACHABLE -> ctx.getString(R.string.pc_unreachable)
                OwnerPc.Check.CLEARTEXT -> ctx.getString(R.string.pc_cleartext)
                OwnerPc.Check.NO_ADDRESS -> ctx.getString(R.string.pc_no_address)
            }
        }
    }
}
