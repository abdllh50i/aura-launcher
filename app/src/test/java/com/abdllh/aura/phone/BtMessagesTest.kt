package com.abdllh.aura.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure JVM tests for [BtMessageParser] — verifies K2501 `com.bt.bc03` / `gocsdk_8800` Bluetooth MAP
 * payload parsing (both standard 3-extra `ACTION_BT_SHORT_LETTER` broadcasts and packed `0xFF` `YL` strings).
 */
class BtMessagesTest {

    @Test fun standardThreeExtraArabicAndEnglishMessages() {
        val ar = BtMessageParser.parse("أبو محمد", "+966501234567", "وينك يا غالي؟")
        assertNotNull(ar)
        assertEquals("أبو محمد", ar!!.sender)
        assertEquals("وينك يا غالي؟", ar.text)

        val en = BtMessageParser.parse("Mom", "+966550000000", "Dinner is ready")
        assertNotNull(en)
        assertEquals("Mom", en!!.sender)
        assertEquals("Dinner is ready", en.text)
    }

    @Test fun fallsBackToPhoneNumberWhenNameBlankOrNullLiteral() {
        val blank = BtMessageParser.parse("   ", "+966501234567", "كود التحقق 4921")
        assertNotNull(blank)
        assertEquals("+966501234567", blank!!.sender)
        assertEquals("كود التحقق 4921", blank.text)

        val nullLiteral = BtMessageParser.parse("null", "STC", "تم تجديد الباقة")
        assertNotNull(nullLiteral)
        assertEquals("STC", nullLiteral!!.sender)
        assertEquals("تم تجديد الباقة", nullLiteral.text)
    }

    @Test fun parsesPackedGocsdk0xFFDelimitedPayload() {
        val sep = '\u00FF'
        val packed = "0001${sep}1${sep}20261204T010000${sep}خالد${sep}+966551112222${sep}وصلت البيت"
        val parsed = BtMessageParser.parse(null, null, packed)
        assertNotNull(parsed)
        assertEquals("خالد", parsed!!.sender)
        assertEquals("وصلت البيت", parsed.text)
    }

    @Test fun stripsControlCharsAndRejectsEmptyPayloads() {
        val dirty = BtMessageParser.parse("\u0000سعد\u0007 ", "", "هلا\u000B   والله\u007F")
        assertNotNull(dirty)
        assertEquals("سعد", dirty!!.sender)
        assertEquals("هلا والله", dirty.text)

        assertNull(BtMessageParser.parse(null, null, null))
        assertNull(BtMessageParser.parse("  ", "\u0000", "\n\t"))
    }
}
