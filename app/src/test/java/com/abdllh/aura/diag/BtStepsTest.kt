package com.abdllh.aura.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lines as the program's own words would make them (read out of it, not heard from a unit); every name and number is made up. */
class BtStepsTest {
    private val log = """
        --------- beginning of main
        12-25 19:31:22.100 D/nwdbt   ( 2009): pbap_start 1
        12-25 19:31:22.101 D/nwdbt   ( 2009): pbap_connect  device 1234:AB:0099CC.
        12-25 19:31:22.150 E/nwdbt   ( 2009): handlePacConnectCfm error: Connection failed: 0x4b
        12-25 19:31:22.151 D/nwdbt   ( 2009): pbap_SetDownplace g_EpbDownType(1)
        12-25 19:31:22.152 D/nwdbt   ( 2009): send_phone_book_done : count(0)
        12-25 19:31:22.160 D/nwdbt   ( 2009): handlePacAuthInd OBEX authentication failed with passkey: 0000
        12-25 19:31:22.161 D/nwdbt   ( 2009): send_phone_book Somebody Made Up 0550001234
        12-25 19:31:22.162 D/nwdbt   ( 2009): handle_hfpAT_Clip_Token +CLIP 3 0550001234, len : 10, pos : 4
        12-25 19:31:22.170  2009  2050 D nwdbt   : handlePacPullPbCfm Error occurred. OBEX response code: 0x00c3
        12-25 19:31:22.171  2009  2050 D nwdbt   : handlePullvCardListCfm Phonebook size: 214
        12-25 19:31:22.180 D/other   ( 2009): pbap_start 1
    """.trimIndent()

    @Test fun theWayOfADownload() = assertEquals(
        listOf(
            "19:31:22.100 pbap_start 1",
            "19:31:22.101 pbap_connect  device #.",
            "19:31:22.150 handlePacConnectCfm error: Connection failed: 0x4b",
            "19:31:22.151 pbap_SetDownplace g_EpbDownType(1)",
            "19:31:22.152 send_phone_book_done : count(0)",
            "19:31:22.170 handlePacPullPbCfm Error occurred. OBEX response code: 0x00c3",
            "19:31:22.171 handlePullvCardListCfm Phonebook size: 214"
        ), BtSteps.of(log)
    )

    @Test fun nobodyIsInIt() {
        // (as if one of the functions that are kept did write what it must not)
        val worst = listOf("Somebody", "+966550001234", "0550001234", "550001234", "12:34:AB:00:99:CC", "1234:AB:0099CC", "1234AB0099CC").joinToString(" ")
        val kept = BtSteps.of("12-25 19:31:22.100 D/nwdbt   ( 2009): pbap_downover $worst").single()
        assertTrue(kept, Regex("""\d{5,}""").find(kept.substring(12)) == null)
        assertTrue(kept, !kept.substring(12).contains(':'))
        assertEquals("the lines of the functions that do are not kept at all", 7, BtSteps.of(log).size)
    }

    @Test fun theLastOnesOnly() {
        val many = (0 until 500).joinToString("\n") { "12-25 19:31:22.100 D/nwdbt   ( 2009): pbap_start ${it % 7}" }
        assertEquals(100, BtSteps.of(many).size)
        assertTrue(BtSteps.of("").isEmpty())
    }
}
