package com.abdllh.aura.phone

import com.abdllh.aura.phone.PhoneKeeper.Ask
import com.abdllh.aura.phone.PhoneKeeper.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The way to the phone's names and calls, with the car's service played by the test: every answer it can give, late ones and none. */
class PhoneKeeperTest {
    private var t = 1_000L
    private val asked = ArrayList<Ask>()
    private val k = PhoneKeeper({ t }, { asked.add(it) }, { })

    private val two = listOf("أ" to "0550000001", "ب" to "0550000002")
    private val one = listOf("ج" to "0550000003")
    private fun log(n: Int) = (0 until n).map { LogCall(it % 3, "", "055000000$it") }

    private fun linked(mac: String? = "AA") = k.link(known = true, on = true, mac = mac)

    /** Time goes by a second at a time, as the clock of [PhoneBook] has it. */
    private fun pass(ms: Long) {
        val end = t + ms
        while (t < end) { t += 1000; k.tick() }
    }

    /** What was asked since the last time. */
    private fun asks(): List<Ask> = asked.toList().also { asked.clear() }

    private fun ready() {
        k.look(); linked(); k.store(two); k.call(log(3)); k.finished(3)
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
        assertEquals("then the calls", listOf(Ask.CALLS), asks())
        assertFalse(k.callsKnown)
        k.call(log(2)); k.call(log(1)); k.finished(3)
        assertEquals(3, k.calls.size)
        assertTrue(k.callsKnown)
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
        assertEquals(listOf(Ask.CALLS), asks())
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
        // (the log is asked for all the same)
        assertEquals(listOf(Ask.CALLS), asks())
        k.finished(0)
        assertTrue(k.callsKnown)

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

    @Test fun theLogIsRefusedWhileSomethingLoads() {
        k.look(); linked(); k.store(two)
        asks()
        k.callsRefused()
        assertFalse(k.callsKnown)
        pass(7_000)
        assertEquals(listOf(Ask.CALLS), asks())
        k.call(log(1)); k.finished(3)
        assertEquals(1, k.calls.size)
        assertEquals(1, k.refused)
    }

    @Test fun theLogNeverComes() {
        k.look(); linked(); k.store(two)
        pass(150_000)
        assertTrue("it is not waited for any longer", k.callsKnown)
        assertTrue("and that is not the same as no calls", k.callsLost)
        assertTrue(k.calls.isEmpty())
        assertFalse(k.busy)
        asks()
        k.callsAgain()
        assertFalse(k.callsLost)
        assertEquals("asked for by hand it goes at once", listOf(Ask.CALLS), asks())
        k.call(log(1)); k.finished(3)
        assertEquals(1, k.calls.size)
        k.callEnded()
        pass(150_000)
        assertFalse("the ones there are stay when the log does not come after a call", k.callsLost)
        assertEquals(1, k.calls.size)
        assertEquals(PhoneKeeper.CALL_TRIES, asks().count { it == Ask.CALLS })
    }

    @Test fun aCallEnds() {
        ready()
        k.callEnded()
        assertTrue(k.busy)
        pass(2_000)
        assertTrue(asks().isEmpty())
        pass(2_000)
        assertEquals(listOf(Ask.CALLS), asks())
        assertEquals("the old ones stay until the new ones are here", 3, k.calls.size)
        k.call(log(4)); k.finished(3)
        assertEquals(4, k.calls.size)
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

    @Test fun aRefreshWaitsForTheLog() {
        k.look(); linked(); k.store(two)
        asks()
        k.refresh()
        assertTrue(k.refreshing)
        assertTrue("one at a time", asks().isEmpty())
        k.finished(3)
        assertEquals(listOf(Ask.FRESH), asks())
    }

    @Test fun anotherPhone() {
        ready()
        k.look(); linked("BB")
        assertTrue("the first one's names are nobody's business now", k.names.isEmpty())
        assertTrue(k.calls.isEmpty())
        assertEquals(State.LOADING, k.state)
        assertEquals(listOf(Ask.LINK, Ask.STORE), asks())
    }

    @Test fun thePhoneGoes() {
        ready()
        k.gone()
        assertEquals(State.NO_PHONE, k.state)
        assertTrue(k.names.isEmpty())
        assertFalse(k.callsKnown)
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
