package ekg.transfer

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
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
 *   slow <ms>          so long before each of these moments, so that a test can see something on its way; 0: at once
 *   spoil <id>         the file arrives with a wrong byte
 *   impostor           another device answers at the same address with its own key
 *   babble <what>      a QR code to something that has the right key but does not keep to the protocol
 *   unpair             the pairing is ended on the Karoo
 *   move               the Karoo gets another port
 *   state              JSON: port, paired, connections, onPhone, pieces (steps of a percent sent), service (Bonjour name)
 *   reset              like new: no recordings, not paired
 *   quit
 */
class DemoKaroo(private val dir: File) : AutoCloseable {
    private val net = LocalNet(InetAddress.getByName("127.0.0.1") as Inet4Address, 8)
    private val list = Collections.synchronizedList(ArrayList<Recording>())
    private val onPhone = Collections.synchronizedMap(LinkedHashMap<String, String>())
    private val connected = AtomicInteger()
    @Volatile private var riding = false
    @Volatile private var dropAfter = Int.MAX_VALUE
    @Volatile private var slowMs = 0L
    @Volatile private var pieces = 0L
    @Volatile private var phone: ByteArray? = null
    private var server: TransferServer? = null
    private var shown: Pair<ServerIdentity, Access>? = null
    private var paired: ServerIdentity? = null
    private var port = 0
    /** Where the paired phone looks for it, also after a QR code for one recording. */
    private var pairedPort = 0
    private var clockMs = System.currentTimeMillis() - 86_400_000

    private val recordings = object : Recordings {
        override fun finished() = synchronized(list) { list.toList() }
        override fun received(id: String, phoneKey: ByteArray) { onPhone[id] = phoneId(phoneKey) }
    }

    @Synchronized private fun serve(identity: ServerIdentity, access: Access, port: Int) {
        server?.close()
        server = TransferServer(identity, net, port, access, recordings, ::allowed) { e ->
            when (e) {
                is TransferEvent.Connected -> { connected.incrementAndGet(); if (e.pairedNow) { phone = e.phoneKey; paired = identity; pairedPort = this.port } }
                is TransferEvent.Progress -> pieces += 1
                is TransferEvent.Unpaired -> { phone = null; paired = null }
                else -> Unit
            }
        }.also { this.port = it.port }
    }

    /** Asked before every piece of a file and after every request. */
    private fun allowed(): Boolean {
        if (slowMs > 0) Thread.sleep(slowMs)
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
        serve(paired ?: return, Access.paired(key), pairedPort)
        pairedPort = port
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
            "slow" -> { slowMs = w[1].toLong(); "ok" }
            "reset" -> { slowMs = 0; dropAfter = Int.MAX_VALUE; riding = false; phone = null; paired = null; backToPaired(); list.clear(); onPhone.clear(); "ok" }
            "drop" -> { dropAfter = w[1].toInt(); "ok" }
            "spoil" -> { spoil(list.first { it.id == w[1] }.file); "ok" }
            "impostor" -> { serve(testIdentity(), shown?.second ?: Access.paired(phone!!), port); "ok" }
            "babble" -> babble(w[1])
            "unpair" -> { phone = null; paired = null; backToPaired(); "ok" }
            "move" -> { synchronized(this) { server?.close(); server = null; pairedPort = 0 }; backToPaired(); port.toString() }
            "state" -> JSONObject().put("port", port).put("paired", phone != null).put("connections", connected.get())
                .put("onPhone", JSONArray(onPhone.filterValues { p -> phone.let { it == null || phoneId(it) == p } }.keys)).put("pieces", pieces).put("service", paired?.serviceName ?: "").toString()
            else -> "?"
        }
    }

    /** Says one thing at once and one after every message, then hangs up. */
    private fun babble(what: String): String {
        val store = testKey()
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, PASSWORD) }
        val sockets = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }.serverSocketFactory
        val listener = sockets.createServerSocket(0, 8, net.address) as SSLServerSocket
        listener.enabledProtocols = arrayOf(if (what == "old") "TLSv1.2" else "TLSv1.3")
        fun say(b: ByteArray) = ByteBuffer.allocate(4 + b.size).putInt(b.size).put(b).array()
        fun say(s: String) = say(s.toByteArray())
        val nonce = say("""{"nonce":"${"A".repeat(43)}="}""")
        val ok = say("""{"ok":true}""")
        fun list(id: String, size: Long) = say("""{"recordings":[{"id":"$id","size":$size,"sha256":"${"a".repeat(64)}"}]}""")
        val words = when (what) {
            "huge" -> listOf(byteArrayOf(127, -1, -1, -1))
            "negative" -> listOf(byteArrayOf(-1, -1, -1, -1))
            "noise" -> listOf(say(ByteArray(100) { 7 }))
            "deep" -> listOf(say("[".repeat(100_000)))
            "array" -> listOf(say("[]"))
            "short" -> listOf(say("""{"nonce":"AAAA"}"""))
            "number" -> listOf(nonce, ok, say("""{"recordings":5}"""))
            "path" -> listOf(nonce, ok, list("../../x", 100))
            "endless" -> listOf(nonce, ok, list("20261224-101112", Long.MAX_VALUE))
            "other" -> listOf(nonce, ok, list("20261224-101112", 100), say("""{"size":99,"sha256":"${"b".repeat(64)}"}"""))
            else -> listOf(nonce, ok)
        }
        thread(isDaemon = true) {
            while (true) listener.accept().use { s ->
                runCatching {
                    val input = DataInputStream(s.getInputStream())
                    words.forEachIndexed { i, w ->
                        if (i > 0) { input.readNBytes(input.readInt()); if (i == 1) connected.incrementAndGet() }
                        s.getOutputStream().run { write(w); flush() }
                    }
                    s.soTimeout = 2000
                    input.read()
                }
            }
        }
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(store.getCertificate("k").encoded)
        return QrCode(QrCode.Kind.ONE_RECORDING, net.address, listener.localPort, System.currentTimeMillis() / 1000 + 300, ByteArray(QrCode.CODE_SIZE), fingerprint).text()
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
