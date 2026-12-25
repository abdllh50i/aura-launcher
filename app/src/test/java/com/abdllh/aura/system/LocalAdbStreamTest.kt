package com.abdllh.aura.system

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** [LocalAdb.stream] against a small adbd of its own on a free port (never the unit's 5555), and how it cuts lines. */
class LocalAdbStreamTest {
    private val host = LocalAdb.host
    private val port = LocalAdb.port
    private val doubles = ArrayList<FakeAdbd>()

    @After fun away() {
        LocalAdb.host = host
        LocalAdb.port = port
        for (d in doubles) d.server.close()
    }

    /** One connection of an adbd: strict about the order, the check sum and an answer to every piece, as the real one is. */
    private class Conn(s: Socket) {
        private val inp = DataInputStream(s.getInputStream())
        private val out = s.getOutputStream()
        fun send(cmd: String, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) {
            val c = ByteBuffer.wrap(cmd.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int
            val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(c).putInt(a0).putInt(a1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xFF }).putInt(c.inv()).put(data)
            out.write(b.array())
            out.flush()
        }
        fun expect(cmd: String): ByteArray {
            val h = ByteArray(24)
            inp.readFully(h)
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val c = b.int
            val got = String(h, 0, 4)
            b.int
            val a1 = b.int
            val data = ByteArray(b.int)
            val sum = b.int
            check(b.int == c.inv()) { "bad magic" }
            inp.readFully(data)
            check(got == cmd) { "$got instead of $cmd" }
            check(sum == data.sumOf { it.toInt() and 0xFF }) { "bad sum" }
            if (cmd == "OKAY") check(a1 == REMOTE) { "an answer to somebody else" }
            return data
        }
        /** Up to the running command: its text. */
        fun shell(): String {
            check(String(expect("CNXN")).startsWith("host::"))
            send("CNXN", 0x01000000, 4096, "device::".toByteArray())
            val cmd = String(expect("OPEN"))
            send("OKAY", REMOTE, 1)
            return cmd
        }
        fun say(piece: ByteArray) { send("WRTE", REMOTE, 1, piece); expect("OKAY") }
        fun say(piece: String) = say(piece.toByteArray())
        /** The other side is gone. */
        fun hungUp() = try { inp.read() < 0 } catch (_: java.io.IOException) { true }
    }

    private class FakeAdbd(private val script: Conn.() -> Unit) {
        val server = ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        val wrong = Collections.synchronizedList(ArrayList<Throwable>())
        val done = LinkedBlockingQueue<String>()
        init {
            thread(isDaemon = true) {
                try {
                    server.accept().use { s -> s.soTimeout = 5000; Conn(s).script() }
                } catch (t: Throwable) {
                    wrong.add(t)
                }
                done.add("done")
            }
        }
    }

    private fun adbd(script: Conn.() -> Unit) = FakeAdbd(script).also { doubles.add(it); LocalAdb.host = "127.0.0.1"; LocalAdb.port = it.server.localPort }

    private val lines = LinkedBlockingQueue<String>()
    private val ends = LinkedBlockingQueue<String>()
    private fun next(q: LinkedBlockingQueue<String>) = q.poll(5, TimeUnit.SECONDS)
    private fun stream(cmd: String = "logcat") = LocalAdb.stream(cmd, { lines.add(it) }, { ends.add(it) })

    // --- the lines ---

    private fun cut(vararg pieces: String): List<String> {
        val got = ArrayList<String>()
        val l = LocalAdb.Lines { got.add(it) }
        for (p in pieces) l.add(p.toByteArray())
        return got
    }

    @Test fun linesOfAShell() {
        assertEquals(listOf("one", "two"), cut("one\r\ntwo\r\n"))
        assertEquals(listOf("one", "two"), cut("one\ntwo\n"))
        assertEquals(listOf("", "a", ""), cut("\r\na\r\n\n"))
        assertEquals(emptyList<String>(), cut("no end yet"))
        assertEquals(emptyList<String>(), cut(""))
    }

    @Test fun aLineInPieces() {
        assertEquals(listOf("DataHandler.java--distribution--1------2E3A03200000A2"), cut("DataHand", "ler.java--distribution--1----", "--2E3A03", "", "200000A2\r", "\n"))
        assertEquals(listOf("one", "two", "three"), cut("on", "e\r\ntwo\r\nth", "ree\r\nfo"))
        // whatever the pieces are
        val text = "a\r\nbc\r\n\r\ndef--distribution--1------2E\r\n"
        for (i in 0..text.length) for (j in i..text.length)
            assertEquals(cut(text), cut(text.substring(0, i), text.substring(i, j), text.substring(j)))
    }

    @Test fun aLetterTornInTwo() {
        val got = ArrayList<String>()
        val l = LocalAdb.Lines { got.add(it) }
        val b = "\u0633\u0644\u0627\u0645\n".toByteArray()
        l.add(b.copyOfRange(0, 3))
        l.add(b.copyOfRange(3, b.size))
        assertEquals(listOf("\u0633\u0644\u0627\u0645"), got)
    }

    @Test fun aLineWithoutAnEndDoesNotFillTheMemory() {
        val got = ArrayList<String>()
        val l = LocalAdb.Lines { got.add(it) }
        repeat(100) { l.add(ByteArray(1000) { 'x'.code.toByte() }) }
        l.add("\nnext\n".toByteArray())
        assertEquals(listOf(LocalAdb.Lines.MAX_LINE, 4), got.map { it.length })
        assertEquals("next", got[1])
    }

    // --- the stream ---

    @Test fun linesComeAsTheyAreSaid() {
        var asked = ""
        val go = LinkedBlockingQueue<String>()
        val d = adbd {
            asked = shell()
            say("pid 1234\r\nData")
            go.poll(5, TimeUnit.SECONDS) // (the first line is there although the command goes on)
            say("Handler.java--distribution--1------2E3A03")
            say("200000A2\r\n--------- beginning of main\r\n")
            send("CLSE", 77, 1)
        }
        stream("exec logcat --pid=1")
        assertEquals("pid 1234", next(lines))
        assertTrue(lines.isEmpty())
        go.add("go")
        assertEquals("DataHandler.java--distribution--1------2E3A03200000A2", next(lines))
        assertEquals("--------- beginning of main", next(lines))
        assertEquals("the command ended", next(ends))
        next(d.done)
        assertEquals("shell:exec logcat --pid=1\u0000", asked)
        assertEquals(emptyList<Throwable>(), d.wrong)
    }

    @Test fun manyPiecesAreAllAnswered() {
        val d = adbd {
            shell()
            for (i in 0 until 2000) say("line $i\r\n")
            send("CLSE", REMOTE, 1)
        }
        stream()
        for (i in 0 until 2000) assertEquals("line $i", next(lines))
        assertEquals("the command ended", next(ends))
        next(d.done)
        assertEquals(emptyList<Throwable>(), d.wrong)
    }

    @Test fun closingIsTheEndAndTellsNothing() {
        var hungUp = false
        val answered = LinkedBlockingQueue<String>()
        val d = adbd { shell(); say("one\r\n"); answered.add("yes"); hungUp = hungUp() }
        val s = stream()
        assertEquals("one", next(lines))
        next(answered) // (a stream closed before it could answer is an end in the middle of a word for this adbd)
        s.close()
        assertEquals("done", next(d.done))
        assertTrue(hungUp) // (adbd ends the command with it)
        (s as Thread).join(5000)
        assertFalse(s.isAlive)
        assertNull(ends.poll(200, TimeUnit.MILLISECONDS))
        s.close() // (twice is nothing)
    }

    @Test fun anAdbdThatGoesAwayIsAnEnd() {
        adbd { shell(); say("one\r\ntw") }
        stream()
        assertEquals("one", next(lines))
        assertTrue(next(ends)!!.contains("Exception")) // (the end of the stream, or a reset)
        assertTrue(lines.isEmpty()) // (half a line is none)
    }

    @Test fun refusedInWords() {
        adbd { expect("CNXN"); send("CNXN", 0x01000000, 4096, "device::".toByteArray()); expect("OPEN"); send("CLSE", 0, 1); hungUp() }
        stream()
        assertEquals(LocalAdb.REFUSED, next(ends))
        adbd { expect("CNXN"); send("AUTH", 1, 0, ByteArray(20)); hungUp() }
        stream()
        assertEquals(LocalAdb.WANTS_KEY, next(ends))
        assertTrue(lines.isEmpty())
    }

    @Test fun nobodyThere() {
        val free = ServerSocket(0).use { it.localPort }
        LocalAdb.host = "127.0.0.1"
        LocalAdb.port = free
        stream()
        assertTrue(next(ends)!!.contains("Connect"))
    }

    /** The one-shot shell shares the greeting with the stream. */
    @Test fun oneCommandStillWorks() {
        val d = adbd { shell(); say("hel"); say("lo\r\nyou\r\n"); send("CLSE", REMOTE, 1); expect("CLSE") }
        val r = LocalAdb.run("echo hello")
        assertTrue(r.ok)
        assertEquals("hello\nyou", r.output)
        next(d.done)
        assertEquals(emptyList<Throwable>(), d.wrong)
    }

    private companion object { const val REMOTE = 77 }
}
