package ekg.transfer

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * A Karoo without Android, only on 127.0.0.1 and only with sample data: the real server, told by a test of the iPhone app
 * what to do. Commands are lines on the control port, every one is answered with one line:
 *
 *   add [parts]        a new finished recording of 30 s per part, answers its id
 *   pair [ms]          a QR code that pairs, valid for ms; answers its text
 *   one <id> [ms]      a QR code for this one recording
 *   leave              the page with the QR code is left; a paired phone can still connect
 *   ride on|off        a recording is running / is over; its end adds a finished recording
 *   drop <n>           the connection is lost at the n-th next moment the Karoo asks itself whether it may go on (every request, every 32 KB)
 *   spoil <id>         the file arrives with a wrong byte
 *   impostor           another device answers at the same address with its own key
 *   unpair             the pairing is ended on the Karoo
 *   move               the Karoo gets another port
 *   state              JSON: port, paired, connections, onPhone, pieces (steps of a percent sent), service (Bonjour name)
 *   quit
 */
class DemoKaroo(private val dir: File) : AutoCloseable {
    private val net = LocalNet(InetAddress.getByName("127.0.0.1") as Inet4Address, 8)
    private val list = Collections.synchronizedList(ArrayList<Recording>())
    private val onPhone = Collections.synchronizedSet(LinkedHashSet<String>())
    private val connected = AtomicInteger()
    @Volatile private var riding = false
    @Volatile private var dropAfter = Int.MAX_VALUE
    @Volatile private var pieces = 0L
    @Volatile private var phone: ByteArray? = null
    private var server: TransferServer? = null
    private var shown: Pair<ServerIdentity, Access>? = null
    private var paired: ServerIdentity? = null
    private var port = 0
    private var clockMs = System.currentTimeMillis() - 86_400_000

    private val recordings = object : Recordings {
        override fun finished() = synchronized(list) { list.toList() }
        override fun received(id: String) { onPhone += id }
    }

    @Synchronized private fun serve(identity: ServerIdentity, access: Access, port: Int) {
        server?.close()
        server = TransferServer(identity, net, port, access, recordings, ::allowed) { e ->
            when (e) {
                is TransferEvent.Connected -> { connected.incrementAndGet(); if (e.pairedNow) { phone = e.phoneKey; paired = identity } }
                is TransferEvent.Progress -> pieces += 1
                is TransferEvent.Unpaired -> { phone = null; paired = null }
                else -> Unit
            }
        }.also { this.port = it.port }
    }

    /** Asked before every piece of a file and after every request. */
    private fun allowed(): Boolean {
        if (riding) return false
        if (dropAfter == Int.MAX_VALUE) return true
        dropAfter -= 1
        if (dropAfter > 0) return true
        dropAfter = Int.MAX_VALUE
        return false
    }

    /** Back to what applies without a QR code. */
    @Synchronized private fun backToPaired() {
        shown = null
        server?.close(); server = null
        val key = phone ?: return
        serve(paired ?: return, Access.paired(key), port)
    }

    private fun show(access: Access): String {
        val identity = testIdentity()
        shown = identity to access
        serve(identity, access, 0)
        val until = (System.currentTimeMillis() + (access.remainingMs() ?: 0)) / 1000
        return QrCode(access.kind!!, net.address, port, until, access.code!!, identity.fingerprint).text()
    }

    private fun now() = System.nanoTime() / 1_000_000

    fun command(line: String): String {
        val w = line.trim().split(" ")
        fun ms(i: Int) = w.getOrNull(i)?.toLong() ?: Access.VALID_MS
        return when (w[0]) {
            "add" -> add(w.getOrNull(1)?.toInt() ?: 1)
            "pair" -> show(Access.pairing(::now, ms(1)))
            "one" -> show(Access.oneRecording(w[1], ::now, ms(2)))
            "leave" -> { backToPaired(); "ok" }
            "ride" -> if (w[1] == "on") { riding = true; synchronized(this) { server?.close(); server = null }; "ok" } else { riding = false; add(1).also { backToPaired() } }
            "drop" -> { dropAfter = w[1].toInt(); "ok" }
            "spoil" -> { spoil(list.first { it.id == w[1] }.file); "ok" }
            "impostor" -> { serve(testIdentity(), shown?.second ?: Access.paired(phone!!), port); "ok" }
            "unpair" -> { phone = null; paired = null; backToPaired(); "ok" }
            "move" -> { synchronized(this) { server?.close(); server = null; port = 0 }; backToPaired(); port.toString() }
            "state" -> JSONObject().put("port", port).put("paired", phone != null).put("connections", connected.get())
                .put("onPhone", JSONArray(onPhone)).put("pieces", pieces).put("service", paired?.serviceName ?: "").toString()
            else -> "?"
        }
    }

    private fun add(parts: Int): String {
        clockMs += 3_600_000
        val id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(clockMs))
        val file = File(dir, "$id.journal").apply { writeBytes(sampleJournal(clockMs, parts)) }
        list += Recording(id, file, clockMs, "Beispieldaten")
        return id
    }

    /** The checksum is already known when a wrong byte gets into the file. */
    private fun spoil(f: File) {
        // so the real server reads the file once
        val identity = testIdentity()
        val access = Access.oneRecording(f.nameWithoutExtension, ::now)
        TransferServer(identity, net, 0, access, recordings, { true }) {}.use { s ->
            TestPhone().open(net.address, s.port, identity.fingerprint, access.code).use { it.list() }
        }
        val time = f.lastModified()
        f.writeBytes(f.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        f.setLastModified(time)
    }

    override fun close() { server?.close() }
}

/** The shared sample with another start, [parts] times in a row. */
fun sampleJournal(startMs: Long, parts: Int = 1): ByteArray {
    val sample = DemoKaroo::class.java.getResourceAsStream("sample.journal")!!.use { it.readBytes() }
    val out = ByteArrayOutputStream()
    fun crc(b: ByteArray) = ByteBuffer.allocate(4).putInt(CRC32().apply { update(b) }.value.toInt()).array()
    fun put(b: ByteArray) { out.write(b); out.write(crc(b)) }
    put(ByteBuffer.wrap(sample.copyOf(15)).putLong(7, startMs).array())
    repeat(parts) { n ->
        var at = 19
        while (true) {
            val type = sample[at].toInt() and 0xFF
            val length = ByteBuffer.wrap(sample).getInt(at + 1)
            if (type == 255) break
            val block = ByteBuffer.wrap(sample.copyOfRange(at, at + 5 + length))
            block.putLong(5, block.getLong(5) + n * 3900L)
            val time = when (type) { 2 -> 14; 3 -> 13; else -> 0 }
            if (time > 0) block.putLong(time, block.getLong(time) + n * 30_300L)
            put(block.array())
            at += 5 + length + 4
        }
    }
    put(byteArrayOf(-1, 0, 0, 0, 1, 0))
    return out.toByteArray()
}

/** `DemoKaroo <folder>`: prints `control <port>` and then waits for commands. */
fun main(args: Array<String>) {
    val karoo = DemoKaroo(File(args[0]).apply { mkdirs() })
    val control = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    println("control ${control.localPort}")
    System.out.flush()
    while (true) {
        val s = control.accept()
        thread(isDaemon = true) {
            s.use {
                val out = s.getOutputStream()
                for (line in s.getInputStream().bufferedReader().lineSequence()) {
                    if (line == "quit") exitProcess(0)
                    val answer = try { karoo.command(line) } catch (e: Exception) { "failed: $e" }
                    out.write((answer + "\n").toByteArray())
                    out.flush()
                }
            }
        }
    }
}
