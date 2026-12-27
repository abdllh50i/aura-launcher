package com.abdllh.aura.phone

import com.abdllh.aura.phone.PhoneKeeper.Ask
import com.abdllh.aura.phone.PhoneKeeper.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The way to the phone's names, with the car's service played by the test: every answer it can give, late ones and none. */
class PhoneKeeperTest {
    private var t = 1_000L
    private val asked = ArrayList<Ask>()
    private val k = PhoneKeeper({ t }, { asked.add(it) }, { })

    private val two = listOf("أ" to "0550000001", "ب" to "0550000002")
    private val one = listOf("ج" to "0550000003")

    private fun linked(mac: String? = "AA") = k.link(known = true, on = true, mac = mac)

    /** Time goes by a second at a time, as the clock of [PhoneBook] has it. */
    private fun pass(ms: Long) {
        val end = t + ms
        while (t < end) { t += 1000; k.tick() }
    }

    /** What was asked since the last time. */
    private fun asks(): List<Ask> = asked.toList().also { asked.clear() }

    private fun ready() {
        k.look(); linked(); k.store(two)
        asks()
    }

    @Test fun theNamesTheServiceKeeps() {
        k.look()
        assertEquals(listOf(Ask.LINK), asks())
        linked()
        assertEquals(listOf(Ask.STORE), asks())
        assertEquals(State.LOADING, k.state)
        k.store(two)
        assertEquals(State.READY, k.state)
        assertEquals(two, k.names)
        assertTrue("and that is all: no call log", asks().isEmpty())
        assertFalse("nothing is awaited any more", k.busy)
    }

    @Test fun noPhone() {
        k.look()
        k.link(known = true, on = false, mac = null)
        assertEquals(State.NO_PHONE, k.state)
        assertFalse(k.busy)
    }

    @Test fun namesFromThePhoneWhenNoneAreKept() {
        k.look(); linked(); k.store(emptyList())
        assertEquals(listOf(Ask.LINK, Ask.STORE, Ask.NAMES), asks())
        k.contact(two)
        assertEquals(2, k.came)
        assertEquals(State.LOADING, k.state)
        pass(5_000); k.contact(one); pass(5_000)
        assertEquals("they still come", State.LOADING, k.state)
        k.finished(1)
        assertEquals(State.READY, k.state)
        assertEquals(two + one, k.names)
        assertEquals("phone", k.source)
        assertTrue(asks().isEmpty())
    }

    @Test fun theStoreMayNotBeRead() {
        k.look(); linked(); k.store(null)
        assertEquals(Ask.NAMES, asks().last())
    }

    @Test fun noAddressNoStore() {
        k.look(); linked(null)
        assertEquals(listOf(Ask.LINK, Ask.NAMES), asks())
        k.finished(1)
        assertEquals(State.NOTHING, k.state)
    }

    @Test fun thePhoneDoesNotAllowIt() {
        k.look(); linked(); k.store(emptyList()); k.finished(1)
        assertEquals("the store once more: they are put by as they come", Ask.STORE, asks().last())
        k.store(emptyList())
        assertEquals(State.NOTHING, k.state)
        assertFalse(k.busy)
        pass(10_000)
        assertTrue(asks().isEmpty())

        k.look(); linked()
        assertEquals("he has only just read it", listOf(Ask.LINK), asks())
        pass(61_000)
        k.look(); linked()
        assertEquals("a minute later it is worth another try, from the phone itself", listOf(Ask.LINK, Ask.FRESH), asks())
        assertEquals(State.LOADING, k.state)
        k.contact(two); k.finished(1)
        assertEquals(State.READY, k.state)
    }

    @Test fun theyWentPastUsButWereKept() {
        k.look(); linked(); k.store(emptyList()); k.finished(1); k.store(two)
        assertEquals(State.READY, k.state)
        assertEquals("store", k.source)
    }

    @Test fun silence() {
        k.look(); linked(); k.store(emptyList())
        pass(26_000)
        assertEquals(Ask.STORE, asks().last())
        pass(11_000)
        assertEquals(State.NOTHING, k.state)
        assertEquals(2, k.silent)
    }

    @Test fun whatCameBeforeItWentQuietIsKept() {
        k.look(); linked(); k.store(emptyList()); k.contact(two)
        pass(9_000)
        assertEquals(State.READY, k.state)
        assertEquals(two, k.names)
    }

    @Test fun aRefresh() {
        ready()
        k.refresh()
        assertEquals(listOf(Ask.FRESH), asks())
        assertTrue(k.refreshing)
        assertEquals("the names stay", State.READY, k.state)
        k.contact(one)
        assertEquals(two, k.names)
        k.finished(1)
        assertEquals(one, k.names)
        assertFalse(k.refreshing)
    }

    @Test fun aRefreshThatBringsNothing() {
        ready()
        k.refresh()
        k.finished(1); k.store(emptyList())
        assertEquals(State.READY, k.state)
        assertEquals(two, k.names)
        assertFalse(k.refreshing)
    }

    @Test fun anotherPhone() {
        ready()
        k.look(); linked("BB")
        assertTrue("the first one's names are nobody's business now", k.names.isEmpty())
        assertEquals(State.LOADING, k.state)
        assertEquals(listOf(Ask.LINK, Ask.STORE), asks())
    }

    @Test fun thePhoneGoes() {
        ready()
        k.gone()
        assertEquals(State.NO_PHONE, k.state)
        assertTrue(k.names.isEmpty())
        k.contact(two); k.finished(1); k.finished(3)
        assertTrue("what comes late is not taken", k.names.isEmpty())
        assertTrue(asks().isEmpty())
        k.look(); linked()
        assertEquals(listOf(Ask.LINK, Ask.STORE), asks())
    }

    @Test fun theSamePhoneAgainAsksNothing() {
        ready()
        k.look(); linked()
        assertEquals(listOf(Ask.LINK), asks())
        assertFalse(k.busy)
    }

    @Test fun somebodyElseLoadedThem() {
        ready()
        k.contact(one)
        assertEquals("not asked for by us", two, k.names)
        k.finished(1)
        assertEquals(listOf(Ask.STORE), asks())
        k.store(two + one)
        assertEquals(3, k.names.size)
    }

    @Test fun somebodyElseAskedForTheCallLog() {
        ready()
        k.finished(3)
        assertTrue("it is not ours, and nothing comes of it", asks().isEmpty())
        k.refresh()
        assertEquals(listOf(Ask.FRESH), asks())
        k.finished(3)
        assertTrue("nor is its end the names'", k.refreshing)
        // (a service that waits for the end of a log says nothing more: the names there are stay)
        pass(56_000); k.store(emptyList())
        assertEquals(State.READY, k.state)
        assertEquals(two, k.names)
        assertFalse(k.refreshing)
        assertFalse(k.busy)
    }

    @Test fun theServiceIsNotThereYet() {
        k.look()
        k.link(known = false, on = false, mac = null)
        assertEquals(State.LOADING, k.state)
        pass(3_000)
        assertEquals(listOf(Ask.LINK, Ask.LINK), asks())
        linked()
        assertEquals(listOf(Ask.STORE), asks())
    }

    @Test fun theServiceNeverComes() {
        k.look()
        for (i in 1..PhoneKeeper.LINK_TRIES) { k.link(known = false, on = false, mac = null); pass(3_000) }
        assertEquals(State.NO_PHONE, k.state)
        assertFalse(k.busy)
    }
}
