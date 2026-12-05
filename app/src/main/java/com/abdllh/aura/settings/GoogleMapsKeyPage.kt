package com.abdllh.aura.settings

import android.content.Context
import android.view.View
import com.abdllh.aura.R
import com.abdllh.aura.nav.GoogleMapsApi
import com.abdllh.aura.ui.ABtn
import com.abdllh.aura.ui.MATCH
import com.abdllh.aura.ui.Space
import com.abdllh.aura.ui.WRAP
import com.abdllh.aura.ui.lp

/**
 * Configures the owner's optional Google Maps Platform API key for live Google Routes v2 (with traffic),
 * Google Places (New), and Google Map Tiles API inside AMRI OS.
 */
class GoogleMapsKeyPage : Page(R.string.st_gmaps_title) {
    private lateinit var ctx: Context
    private lateinit var keyRow: ValueChevron
    private lateinit var statusHint: com.abdllh.aura.ui.AText

    override fun onShow() = refresh()

    override fun build(ctx: Context): View {
        this.ctx = ctx
        keyRow = ctx.valueChevron("")
        statusHint = ctx.hint("")
        val col = ctx.pageColumn()
        col.addView(ctx.rows(
            ctx.settingRow(null, ctx.getString(R.string.st_gmaps_key_label), null, keyRow) {
                InputDialog.show(
                    ctx,
                    ctx.getString(R.string.st_gmaps_key_label),
                    ctx.getString(R.string.st_gmaps_key_hint),
                    GoogleMapsApi.apiKey,
                    uri = false
                ) {
                    GoogleMapsApi.apiKey = it
                    refresh()
                }
            },
            if (!GoogleMapsApi.hasKey) null else ctx.settingRow(null, ctx.getString(R.string.st_gmaps_clear), null, ABtn(ctx).apply {
                kind = ABtn.Kind.TONAL
                setText(R.string.music_timing_reset_btn)
                setOnClickListener {
                    GoogleMapsApi.apiKey = ""
                    refresh()
                }
            })
        ))
        col.addView(statusHint, lp(MATCH, WRAP).apply { topMargin = Space.S })
        refresh()
        return col
    }

    private fun refresh() {
        keyRow.value = if (GoogleMapsApi.hasKey) GoogleMapsApi.maskedKey else ctx.getString(R.string.st_not_set)
        statusHint.text = ctx.getString(if (GoogleMapsApi.hasKey) R.string.st_gmaps_active_hint else R.string.st_gmaps_empty_hint)
    }
}
