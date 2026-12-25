package com.abdllh.aura.system

import android.os.Process
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs a shell command through the unit's own adbd (TCP 5555, root, no authorisation on this firmware: see the ROM
 * notes). Used for the few things a privileged app cannot do through APIs after an in-app update, e.g. disabling the
 * stock music app (privileged permissions added by an update are not granted until the ROM copy requests them).
 * Minimal ADB protocol: CNXN, OPEN "shell:cmd", WRTE/OKAY, CLSE. Blocking: call it off the main thread.
 */
object LocalAdb {
    private const val TAG = "AuraAdb"
    private const val A_CNXN = 0x4E584E43
    private const val A_AUTH = 0x48545541
    private const val A_OPEN = 0x4E45504F
    private const val A_OKAY = 0x59414B4F
    private const val A_CLSE = 0x45534C43
    private const val A_WRTE = 0x45545257
    private const val VERSION = 0x01000000
    private const val MAXDATA = 256 * 1024

    /** Why nothing ran: adbd is there and will not have us (asking again changes nothing). */
    const val WANTS_KEY = "adbd asks for authorisation"
    const val REFUSED = "adbd refused the shell"

    /** Debug builds may point at a test double (fake_adbd.py through the emulator's 10.0.2.2 host alias). */
    @Volatile var host = "127.0.0.1"
    @Volatile var port = 5555

    class Result(val ok: Boolean, val output: String)

    fun run(cmd: String, timeoutMs: Int = 15000): Result {
        val r = service("shell:$cmd", timeoutMs)
        return if (r.ok) Result(true, r.data.toString(Charsets.UTF_8).replace("\r\n", "\n").trim()) else Result(false, r.why)
    }

    /** What a command put out, byte for byte; not [ok]: [why], and what had come until then. */
    class Bytes(val ok: Boolean, val data: ByteArray, val why: String = "")

    /** As [run], with no terminal between the command and here: for a picture or a file. */
    fun bytes(cmd: String, timeoutMs: Int = 15000): Bytes {
        val r = service("exec:$cmd", timeoutMs)
        if (r.ok || r.why != REFUSED) return r
        // (an adbd without that service: through its terminal, which bytes as they are would not live through)
        val t = service("shell:( $cmd\n) | base64", timeoutMs)
        return if (t.ok) Bytes(true, android.util.Base64.decode(t.data, android.util.Base64.DEFAULT)) else t
    }

    /** One service of adbd's from its beginning to its end. [timeoutMs]: how long it may stay silent. */
    private fun service(name: String, timeoutMs: Int): Bytes {
        var s: Socket? = null
        val data = ByteArrayOutputStream()
        return try {
            s = Socket()
            s.connect(InetSocketAddress(host, port), 2000)
            s.soTimeout = timeoutMs
            val out = s.getOutputStream()
            val inp = DataInputStream(s.getInputStream())
            if (!greet(out, inp)) return Bytes(false, ByteArray(0), WANTS_KEY)
            val local = 1
            out.write(packet(A_OPEN, local, 0, "$name\u0000".toByteArray()))
            out.flush()
            var remote = 0
            while (true) {
                val m = read(inp)
                when (m.cmd) {
                    A_OKAY -> remote = m.arg0
                    A_WRTE -> {
                        data.write(m.data)
                        out.write(packet(A_OKAY, local, m.arg0, ByteArray(0)))
                        out.flush()
                    }
                    A_CLSE -> {
                        // closed before it was ever accepted (OKAY): adbd refused to open the shell
                        if (remote == 0) return Bytes(false, ByteArray(0), REFUSED)
                        out.write(packet(A_CLSE, local, remote, ByteArray(0)))
                        out.flush()
                        return Bytes(true, data.toByteArray())
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE") Bytes(false, ByteArray(0))
        } catch (t: Throwable) {
            Log.w(TAG, "adb '$name': $t")
            Bytes(false, data.toByteArray(), t.toString())
        } finally {
            try { s?.close() } catch (_: Throwable) { }
        }
    }

    /**
     * Runs a command that goes on for hours and hands its output out line by line as it comes: [onLine], on the stream's own
     * thread (a daemon at background priority). It ends with [Closeable.close], or by itself: then, and only then, [onEnd]
     * gets the reason. Once the command runs nothing times out (a quiet one is not a broken one, and an adbd that goes away
     * closes the socket). Nothing of it goes to the log.
     */
    fun stream(cmd: String, onLine: (String) -> Unit, onEnd: (String) -> Unit = {}): Closeable = Stream(cmd, onLine, onEnd).apply { start() }

    private class Stream(private val cmd: String, onLine: (String) -> Unit, private val onEnd: (String) -> Unit) : Thread("aura-adb-stream"), Closeable {
        private val socket = Socket()
        private val lines = Lines(onLine)
        @Volatile private var closed = false

        init { isDaemon = true }

        override fun run() {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) { }
            val why = try { talk() } catch (t: Throwable) { t.toString() }
            shut()
            if (!closed) onEnd(why)
        }

        private fun talk(): String {
            socket.connect(InetSocketAddress(host, port), 2000)
            socket.soTimeout = 15_000
            val out = socket.getOutputStream()
            val inp = DataInputStream(socket.getInputStream())
            if (!greet(out, inp)) return WANTS_KEY
            val local = 1
            out.write(packet(A_OPEN, local, 0, "shell:$cmd\u0000".toByteArray()))
            out.flush()
            var remote = 0
            while (true) {
                val m = read(inp)
                when (m.cmd) {
                    A_OKAY -> { remote = m.arg0; socket.soTimeout = 0 }
                    A_WRTE -> {
                        lines.add(m.data)
                        out.write(packet(A_OKAY, local, m.arg0, ByteArray(0))) // (only now: adbd sends no more than is read)
                        out.flush()
                    }
                    A_CLSE -> return if (remote == 0) REFUSED else "the command ended"
                }
            }
        }

        /** The command ends with it, also one that is silent: adbd runs even a plain shell on a terminal of its own, which hangs up when the socket goes. */
        override fun close() { closed = true; shut() }

        private fun shut() { try { socket.close() } catch (_: Throwable) { } }
    }

    /** Cuts what comes in pieces into lines (ended by LF, or by CR LF where a terminal made that of it). Of an endless line only the first [MAX_LINE] bytes are kept. */
    internal class Lines(private val onLine: (String) -> Unit) {
        private val line = ByteArrayOutputStream(256)

        fun add(piece: ByteArray) {
            var from = 0
            for (i in piece.indices) if (piece[i] == LF) { keep(piece, from, i); from = i + 1; end() }
            keep(piece, from, piece.size)
        }

        private fun keep(b: ByteArray, from: Int, to: Int) {
            val n = minOf(to - from, MAX_LINE - line.size())
            if (n > 0) line.write(b, from, n)
        }

        private fun end() {
            val s = line.toString("UTF-8")
            line.reset()
            onLine(s.trimEnd('\r'))
        }

        companion object {
            const val MAX_LINE = 4096
            private const val LF = '\n'.code.toByte()
        }
    }

    private class Msg(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    /** The greeting; false: this adbd wants a key first. */
    private fun greet(out: OutputStream, inp: DataInputStream): Boolean {
        out.write(packet(A_CNXN, VERSION, MAXDATA, "host::\u0000".toByteArray()))
        out.flush()
        while (true) when (read(inp).cmd) {
            A_CNXN -> return true
            A_AUTH -> return false
        }
    }

    private fun read(inp: DataInputStream): Msg {
        val h = ByteArray(24)
        inp.readFully(h)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int
        val a0 = b.int
        val a1 = b.int
        val len = b.int
        if (len < 0 || len > MAXDATA * 4) throw IllegalStateException("bad length $len")
        val data = ByteArray(len)
        inp.readFully(data)
        return Msg(cmd, a0, a1, data)
    }

    private fun packet(cmd: Int, a0: Int, a1: Int, data: ByteArray): ByteArray {
        var sum = 0
        for (x in data) sum += (x.toInt() and 0xFF)
        val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(sum).putInt(cmd.inv())
        b.put(data)
        return b.array()
    }
}
