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
        assertTrue("its log is behind the same switch: not asked for, which would leave the service waiting for the end of it", asks().isEmpty())
        assertTrue(k.callsKnown)
        assertTrue("and nobody says that there are no calls", k.callsLost)
        assertFalse(k.busy)
        k.callEnded(); pass(10_000)
        assertTrue("nor after a call", asks().isEmpty())

        k.look(); linked()
        assertEquals("he has only just read it", listOf(Ask.LINK), asks())
        pass(61_000)
        k.look(); linked()
        assertEquals("a minute later it is worth another try, from the phone itself", listOf(Ask.LINK, Ask.FRESH), asks())
        assertEquals(State.LOADING, k.state)
        k.contact(two); k.finished(1)
        assertEquals(State.READY, k.state)
        assertEquals("now the log may be there as well", listOf(Ask.CALLS), asks())
        assertFalse("and is waited for again", k.callsKnown)
    }

    @Test fun tryingAgainAsksForTheNamesFirst() {
        k.look(); linked(); k.store(emptyList()); k.finished(1); k.store(emptyList())
        asks()
        k.callsAgain()
        assertEquals(listOf(Ask.FRESH), asks())
        assertEquals(State.LOADING, k.state)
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
        asks()
        pass(26_000)
        assertTrue("it is not waited for any longer", k.callsKnown)
        assertTrue("and that is not the same as no calls", k.callsLost)
        assertTrue(k.calls.isEmpty())
        assertFalse(k.busy)
        assertTrue("the service waits for the end of it, and would refuse another", asks().isEmpty())

        assertTrue(k.stuck)
        assertFalse("a refresh would bring nothing and cost the names it has put by", k.refresh())
        assertTrue(asks().isEmpty())
        assertEquals(two, k.names)

        k.callsAgain()
        assertEquals("asked for by hand it goes all the same", listOf(Ask.CALLS), asks())
        k.callsRefused()
        assertTrue("one refusal is enough now", k.callsLost)
        assertFalse(k.busy)
        k.callEnded(); pass(4_000); k.callsRefused()
        assertTrue("and what never came is not \"no calls\" after the second time either", k.callsLost)

        k.gone(); k.look(); linked(); k.store(two)
        assertFalse("linked anew it is another service", k.stuck)
        assertEquals(Ask.CALLS, asks().last())
    }

    @Test fun theEndOfTheLogComesLate() {
        k.look(); linked(); k.store(two)
        pass(26_000)
        assertTrue(k.stuck)
        asks()
        k.finished(3)
        assertFalse(k.stuck)
        assertEquals("the service has it all now", listOf(Ask.CALLS), asks())
        k.call(log(3)); k.finished(3)
        assertEquals(3, k.calls.size)
        assertFalse(k.callsLost)
    }

    @Test fun oneOfTheListsComesAndNotTheOthers() {
        k.look(); linked(); k.store(two)
        k.call(listOf(LogCall(LogCall.RECEIVED, "", "0550000001"), LogCall(LogCall.RECEIVED, "", "0550000002")))
        pass(9_000)
        assertEquals("what came is worth having", 2, k.calls.size)
        assertTrue(k.callsKnown)
        assertTrue("the lists that did not come are not empty ones", k.callsLost)
    }

    @Test fun aLogThatIsRefusedAfterACall() {
        ready()
        k.callEnded()
        for (i in 1..PhoneKeeper.CALL_TRIES) { pass(7_000); k.callsRefused() }
        pass(60_000)
        assertFalse("the ones there are stay when the log does not come after a call", k.callsLost)
        assertEquals(3, k.calls.size)
        assertEquals(PhoneKeeper.CALL_TRIES, asks().count { it == Ask.CALLS })
    }

    @Test fun aCallHadHere() {
        k.happened(LogCall(LogCall.DIALLED, "", "0550000009"))
        assertTrue("with no phone there is no call", k.calls.isEmpty())
        // (a phone that tells nothing)
        k.look(); linked(); k.store(emptyList()); k.finished(1); k.store(emptyList())
        k.happened(LogCall(LogCall.DIALLED, "", "0550000001"))
        k.happened(LogCall(LogCall.MISSED, "", "0550000002"))
        assertEquals("the last one first", listOf("0550000002", "0550000001"), k.calls.map { it.number })
        k.gone()
        assertTrue("and it is nobody's business when the phone has gone", k.calls.isEmpty())
    }

    @Test fun aCallHadHereIsTheLogsOnceItIsInIt() {
        ready()
        k.happened(LogCall(LogCall.DIALLED, "", "+966550000007"))
        assertEquals("at once, ahead of the log", 4, k.calls.size)
        assertEquals("+966550000007", k.calls[0].number)
        k.callEnded(); pass(4_000)
        k.call(listOf(LogCall(LogCall.DIALLED, "", "0550000007"))); k.call(log(3)); k.finished(3)
        assertEquals("not twice, however it is written", 4, k.calls.size)
        assertEquals("0550000007", k.calls[0].number)

        k.happened(LogCall(LogCall.RECEIVED, "", "0550000008"))
        k.callEnded(); pass(4_000); k.call(log(3)); k.finished(3)
        assertEquals("a log that has not heard of it yet does not take it away", listOf("0550000008"), k.calls.map { it.number }.minus(log(3).map { it.number }.toSet()))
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

    @Test fun aRefreshThatWaitedForALogWithNoEnd() {
        k.look(); linked(); k.store(two)
        asks()
        k.refresh()
        pass(26_000)
        assertTrue(k.stuck)
        assertTrue(asks().isEmpty())
        assertFalse(k.refreshing)
        assertFalse(k.busy)
        assertEquals(two, k.names)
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
