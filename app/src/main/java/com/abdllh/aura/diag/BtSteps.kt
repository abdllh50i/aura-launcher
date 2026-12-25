package com.abdllh.aura.diag

/**
 * What the unit's Bluetooth program (gocsdk_8800, tag "nwdbt") writes about getting names and calls from the phone: why nothing came is only said there. Its lines carry names, numbers and addresses
 * as well, so nothing is kept but the lines of the functions named here, and of those nothing that could be a number or an address (BtStepsTest). No Android in it.
 */
internal object BtSteps {
    /** The whole way of a download, without the ones that write what is in it (handlePacAuthInd: the pass key; send_phone_book and the vCard readers: names and numbers). */
    private val ABOUT = setOf(
        "pbap_start", "pbap_connect", "pbap_query_connect_handle", "pbap_connectfail", "pbap_disconnect", "pbap_SetDownplace", "pbap_UpdatePhoneContacts", "pbap_UpdateCallog", "pbap_download_start",
        "pbap_download_stop", "pbap_down_timeout", "pbap_downover", "pbap_vCardUninit", "handlePacConnectCfm", "handlePacDisconnect", "handlePacAbort", "handlePacPullPbCfm", "handlePullvCardListCfm",
        "handleSetFolderCfm", "send_phone_book_done", "send_calllog_done", "send_hfp_connected"
    )
    private val LINE = Regex("""^\d\d-\d\d (\d\d:\d\d:\d\d\.\d{3}).*?\bnwdbt\s*(?:\(\s*\d+\))?:\s*([A-Za-z_]+)\b(.*)$""")
    private val ADDRESS = Regex("""[0-9A-Fa-f]{2,4}(?::[0-9A-Fa-f]{2,6}){1,5}""")
    private val LONG = Regex("""\+?[0-9A-Fa-f]*\d[0-9A-Fa-f]{4,}""")

    /** Of a log as `logcat -v time` or `-v threadtime` has it: the last [most] lines that may be kept, each with its time. */
    fun of(log: String, most: Int = 100): List<String> = log.lineSequence().mapNotNull { l ->
        val m = LINE.find(l.trimEnd()) ?: return@mapNotNull null
        val (at, name, rest) = m.destructured
        if (name in ABOUT) "$at $name${rest.replace(ADDRESS, "#").replace(LONG, "#")}".trimEnd() else null
    }.toList().takeLast(most)
}
