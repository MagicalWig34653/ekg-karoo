package ekg.transfer

import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val HOST = InetAddress.getByName("127.0.0.1") as Inet4Address
private const val RIDE = "20261220-083000"
private const val OTHER = "20261221-083000"

class TransferTest {
    @TempDir lateinit var dir: File
    private val received = CopyOnWriteArrayList<String>()
    private val events = CopyOnWriteArrayList<TransferEvent>()
    private val servers = ArrayList<TransferServer>()
    @Volatile private var from: String? = null
    @Volatile private var recording = false
    @Volatile private var time = 0L

    private val files by lazy {
        mapOf(RIDE to 30_000_000, OTHER to 5_000).mapValues { (id, size) ->
            File(dir, "$id.journal").apply { writeBytes(Random(size).nextBytes(size)) }
        }
    }
    private val recordings = object : Recordings {
        override fun finished() = files.map { (id, f) -> Recording(id, f, 1_797_000_000_000, "Beispieldaten") }
        override fun received(id: String, phoneKey: ByteArray) { this@TransferTest.received += id; from = phoneId(phoneKey) }
    }

    private companion object {
        val identity by lazy { testIdentity() }
        val stranger by lazy { testIdentity() }
    }

    @AfterEach fun closeAll() = servers.forEach { it.close() }

    private fun serve(access: Access, signInMs: Long = 10_000, port: Int = 0, net: LocalNet = LocalNet(HOST, 8)) =
        TransferServer(identity, net, port, access, recordings, { !recording }, signInMs) { events += it }.also { servers += it }

    private fun qr(server: TransferServer, access: Access) =
        readQrCode(QrCode(access.kind!!, HOST, server.port, 1_797_000_300, access.code!!, identity.fingerprint).text())

    private fun one(id: String = RIDE, validMs: Long = Access.VALID_MS): Pair<TransferServer, QrCode> {
        val access = Access.oneRecording(id, { time }, validMs)
        return serve(access).let { it to qr(it, access) }
    }

    /** A phone that is already paired, and how it connects. */
    private fun paired(): Pair<TransferServer, () -> TestPhone.Session> {
        val phone = TestPhone()
        val server = serve(Access.paired(phone.keys.public.encoded))
        return server to { phone.open(HOST, server.port, identity.fingerprint) }
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun refused(block: () -> Unit) = assertFailsWith<Refused> { block() }.reason
    private fun await(what: String, check: () -> Boolean) {
        repeat(100) { if (check()) return; Thread.sleep(50) }
        throw AssertionError("not reached: $what")
    }
    private fun closed() = events.filterIsInstance<TransferEvent.Closed>().map { it.reason }

    // --- One recording by QR code ---

    @Test fun `one QR code hands out exactly the chosen recording and then ends`() {
        val (server, qr) = one()
        val phone = TestPhone()
        phone.open(qr).use { s ->
            val item = s.list().single()
            assertEquals(RIDE, item.getString("id"))
            assertEquals("Beispieldaten", item.getString("source"))
            val bytes = s.get(RIDE)
            assertContentEquals(files[RIDE]!!.readBytes(), bytes)
            assertEquals(item.getString("sha256"), sha(bytes))
            assertTrue(received.isEmpty(), "nothing counts as received before the phone has said so")
            s.received(RIDE, sha(bytes))
            assertEquals(listOf(RIDE), received)
            assertEquals(phoneId(phone.keys.public.encoded), from)
        }
        await("the server is closed") { closed() == listOf(TransferEvent.Reason.DONE) }
        assertFailsWith<ConnectException> { Socket(HOST, server.port).close() }
    }

    @Test fun `one QR code shows no other recording`() {
        val (_, qr) = one()
        TestPhone().open(qr).use { s ->
            assertEquals("gone", refused { s.get(OTHER) })
            assertEquals("gone", refused { s.received(OTHER, sha(files[OTHER]!!.readBytes())) })
        }
        assertTrue(received.isEmpty())
    }

    @Test fun `a code is over in time, also in the middle of a transfer`() {
        val (_, qr) = one(validMs = 1500)
        val s = TestPhone().open(qr)
        await("closed by itself") { closed() == listOf(TransferEvent.Reason.EXPIRED) }
        assertTrue(s.hungUp())
        assertFailsWith<ConnectException> { TestPhone().open(qr) }
    }

    @Test fun `the time limit is five minutes`() {
        val a = Access.oneRecording(RIDE, { time })
        time = 5 * 60_000 - 1
        assertEquals(1, a.remainingMs())
        time = 5 * 60_000
        assertEquals(Refusal.EXPIRED, a.admit(byteArrayOf(1), a.code))
        assertEquals(Refusal.DENIED, a.admit(byteArrayOf(1), ByteArray(16)), "a wrong code learns nothing about the time")
    }

    @Test fun `a code works for one phone only`() {
        val (_, qr) = one()
        val mine = TestPhone()
        mine.open(qr).close()
        assertEquals("used", refused { TestPhone().open(qr) })
        mine.open(qr).use { assertEquals(1, it.list().size, "the same phone may come back after a lost connection") }
    }

    @Test fun `a wrong code is turned away`() {
        val (server, _) = one()
        assertEquals("denied", refused { TestPhone().open(HOST, server.port, identity.fingerprint, ByteArray(16)) })
        assertEquals("denied", refused { TestPhone().open(HOST, server.port, identity.fingerprint, null) })
        assertTrue(events.none { it is TransferEvent.Connected })
    }

    // --- Who is who ---

    @Test fun `the phone leaves when the certificate is not the one from the QR code`() {
        val (server, qr) = one()
        assertFailsWith<IOException> { TestPhone().open(HOST, server.port, stranger.fingerprint, qr.code) }
        assertTrue(events.none { it is TransferEvent.Connected }, "the code was never sent")
    }

    @Test fun `nothing below TLS 1_3`() {
        val (server, _) = one()
        assertFailsWith<IOException> { TestPhone().greet(HOST, server.port, identity.fingerprint, protocol = "TLSv1.2") }
    }

    @Test fun `a signature counts only for this connection, this Karoo and this key`() {
        val (server, qr) = one()
        val phone = TestPhone()
        fun greet() = phone.greet(HOST, server.port, identity.fingerprint)
        val old = greet().use { it.signature(code = qr.code) }
        for ((what, forged) in listOf<Pair<String, (TestPhone.Session) -> ByteArray>>(
            "from an earlier connection" to { old },
            "for another Karoo" to { it.signature(fingerprint = stranger.fingerprint, code = qr.code) },
            "without the code" to { it.signature() },
            "garbage" to { ByteArray(70) },
        )) greet().use { s -> assertEquals("denied", refused { s.signIn(qr.code, forged(s)) }, what) }
        greet().use { s ->
            val other = TestPhone().greet(HOST, server.port, identity.fingerprint).use { it.signature(nonce = s.nonce, code = qr.code) }
            assertEquals("denied", refused { s.signIn(qr.code, other) }, "with another key")
        }
        assertTrue(events.none { it is TransferEvent.Connected })
        phone.open(qr).close()
    }

    @Test fun `a key on another curve is turned away`() {
        val (_, qr) = one()
        assertEquals("denied", refused { TestPhone(TestPhone.newKeys("secp384r1")).open(qr) })
    }

    // --- Pairing ---

    @Test fun `paired once, the phone comes back with its key alone and sees everything finished`() {
        val access = Access.pairing({ time })
        val server = serve(access)
        val phone = TestPhone(name = "iPhone\nvon \u202EX" + "x".repeat(200))
        phone.open(qr(server, access)).use { assertEquals(setOf(RIDE, OTHER), it.list().map { r -> r.getString("id") }.toSet()) }
        val c = events.filterIsInstance<TransferEvent.Connected>().single()
        assertTrue(c.pairedNow)
        assertContentEquals(phone.keys.public.encoded, c.phoneKey)
        assertEquals(40, c.name.length)
        assertTrue(c.name.startsWith("iPhonevon Xx"), "only what can be shown: ${c.name}")
        time = 24 * 3_600_000 // the time limit was for the code
        phone.open(HOST, server.port, identity.fingerprint).close()
        assertFalse(events.filterIsInstance<TransferEvent.Connected>().last().pairedNow)
        assertEquals("denied", refused { TestPhone().open(HOST, server.port, identity.fingerprint) })
        assertEquals("used", refused { TestPhone().open(HOST, server.port, identity.fingerprint, access.code) })
        server.close()

        val next = serve(Access.paired(phone.keys.public.encoded)) // the app was opened again
        phone.open(HOST, next.port, identity.fingerprint).close()
        assertEquals("denied", refused { TestPhone().open(HOST, next.port, identity.fingerprint) })
        assertEquals("denied", refused { TestPhone().open(HOST, next.port, identity.fingerprint, access.code) }, "the old code")
    }

    @Test fun `nobody has paired in time`() {
        serve(Access.pairing({ time }, validMs = 200))
        await("closed by itself") { closed() == listOf(TransferEvent.Reason.EXPIRED) }
    }

    @Test fun `a pairing survives the end of its code`() {
        val access = Access.pairing({ time }, validMs = 1500)
        val server = serve(access)
        val phone = TestPhone()
        phone.open(qr(server, access)).close()
        Thread.sleep(2000)
        assertTrue(closed().isEmpty())
        phone.open(HOST, server.port, identity.fingerprint).close()
    }

    @Test fun `the phone hears that the pairing has ended, also if that closes everything`() {
        val phone = TestPhone()
        lateinit var server: TransferServer
        server = TransferServer(identity, LocalNet(HOST, 8), 0, Access.paired(phone.keys.public.encoded), recordings, { true }) {
            if (it is TransferEvent.Unpaired) { server.close(); Thread.sleep(300) } // the app does that
        }
        servers += server
        phone.open(HOST, server.port, identity.fingerprint).use { it.unpair() }
    }

    @Test fun `the phone can end the pairing`() {
        val (_, open) = paired()
        open().use { it.unpair() }
        await("unpaired and closed") { closed().isNotEmpty() }
        assertTrue(events.any { it is TransferEvent.Unpaired })
        assertFailsWith<ConnectException> { open() }
    }

    @Test fun `the phone says when it ends the pairing because it cannot keep it`() {
        val (_, open) = paired()
        open().use { it.ask(JSONObject().put("op", "unpair").put("reason", "not_saved")) }
        await("unpaired") { events.any { it is TransferEvent.Unpaired } }
        assertTrue((events.first { it is TransferEvent.Unpaired } as TransferEvent.Unpaired).phoneCannotKeep)
    }

    @Test fun `a phone that does not get in is noticed, one that does is not`() {
        val access = Access.pairing({ time })
        val server = serve(access)
        TestPhone().greet(HOST, server.port, identity.fingerprint).close()
        await("noticed") { events.any { it is TransferEvent.NotIn } }
        events.clear()
        TestPhone().open(qr(server, access)).close()
        await("gone again") { events.any { it is TransferEvent.Left } }
        assertFalse(events.any { it is TransferEvent.NotIn })
    }

    @Test fun `one recording by QR code cannot end anything`() {
        val (_, qr) = one()
        TestPhone().open(qr).use { s -> assertEquals("unknown", refused { s.unpair() }) }
        assertFalse(events.any { it is TransferEvent.Unpaired })
    }

    // --- Broken off and resumed ---

    @Test fun `after a lost connection it goes on where it stopped`() {
        val (_, open) = paired()
        val first = open().let { s -> s.get(RIDE, most = 1_234_567).also { s.close() } }
        open().use { s ->
            val whole = first + s.get(RIDE, offset = first.size.toLong())
            assertContentEquals(files[RIDE]!!.readBytes(), whole)
            s.received(RIDE, sha(whole))
            assertEquals(0, s.get(RIDE, offset = whole.size.toLong()).size)
            assertEquals("range", refused { s.get(RIDE, offset = whole.size + 1L) })
            assertEquals("range", refused { s.get(RIDE, offset = -1) })
        }
        assertEquals(listOf(RIDE), received)
    }

    @Test fun `only the right file counts as received`() {
        val (_, qr) = one()
        TestPhone().open(qr).use { s ->
            assertEquals("changed", refused { s.received(RIDE, sha(ByteArray(3))) })
            assertTrue(received.isEmpty())
        }
    }

    @Test fun `a recording that begins ends the transfer, afterwards it goes on`() {
        val (_, open) = paired()
        val s = open()
        val part = s.get(RIDE, most = 100_000)
        recording = true
        // what is already on its way still arrives, then the line is dead
        var more = 0
        runCatching { val b = ByteArray(64 * 1024); while (true) { val n = s.socket.inputStream.read(b); if (n < 0) break; more += n } }
        assertTrue(part.size + more < files[RIDE]!!.length(), "stopped before the end")
        assertFailsWith<IOException> { open() }
        recording = false
        open().use { it.get(RIDE, offset = part.size.toLong()) }
    }

    @Test fun `a second connection of the same phone replaces the first`() {
        val (_, open) = paired()
        val first = open()
        open().use { assertEquals(2, it.list().size) }
        assertTrue(first.hungUp())
    }

    // --- Hostile input ---

    @Test fun `garbage never gets through and never stops the server`() {
        val (server, qr) = one()
        fun raw(send: (TestPhone.Session) -> Unit) =
            TestPhone().greet(HOST, server.port, identity.fingerprint).use { send(it); assertTrue(it.hungUp()) }
        raw { it.write("[".repeat(1000).toByteArray()) }
        raw { it.write("{}".toByteArray()); assertEquals("denied", refused { it.read() }) }
        raw { it.write("""{"key":"%%%","signature":"","code":7}""".toByteArray()); assertEquals("denied", refused { it.read() }) }
        raw { it.socket.outputStream.write(byteArrayOf(0x7F, -1, -1, -1)) } // a message of 2 GB
        raw { it.socket.outputStream.write(byteArrayOf(-1, -1, -1, -1)) }
        Socket(HOST, server.port).use { it.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray()) }
        TestPhone().open(qr).use { s ->
            for (id in listOf("../$RIDE", "/etc/passwd", "", "$RIDE.journal")) assertEquals("gone", refused { s.get(id) }, id)
            assertEquals("unknown", refused { s.ask(JSONObject().put("op", "delete").put("id", RIDE)) })
            assertEquals(1, s.list().size)
        }
    }

    @Test fun `who does not sign in is hung up on and cannot block the others`() {
        val access = Access.oneRecording(RIDE, { time })
        val server = serve(access, signInMs = 700)
        val silent = List(20) { runCatching { Socket(HOST, server.port) }.getOrNull() }
        Thread.sleep(1500)
        TestPhone().open(qr(server, access)).use { assertEquals(1, it.list().size) }
        for (s in silent.filterNotNull()) {
            s.soTimeout = 5000
            assertTrue(try { while (s.getInputStream().read() >= 0) Unit; true } catch (e: java.net.SocketTimeoutException) { false } catch (e: IOException) { true })
            s.close()
        }
    }

    @Test fun `one address cannot take all the places`() {
        val (server, qr) = one()
        val silent = List(6) { Socket(HOST, server.port).apply { soTimeout = 300 } }
        Thread.sleep(500)
        assertEquals(2, silent.count { try { it.getInputStream().read() >= 0 } catch (e: java.net.SocketTimeoutException) { true } catch (e: IOException) { false } })
        silent.forEach { it.close() }
        await("room again") { runCatching { TestPhone().open(qr).close() }.isSuccess }
    }

    @Test fun `a pairing that cannot be kept is none for the phone either`() {
        val access = Access.pairing({ time })
        val server = TransferServer(identity, LocalNet(HOST, 8), 0, access, recordings, { true }) {
            if (it is TransferEvent.Connected) throw IOException("the page is gone")
        }.also { servers += it }
        assertFailsWith<IOException> { TestPhone().open(qr(server, access)) }
    }

    @Test fun `only the own Wi-Fi`() {
        fun net(a: String, prefix: Int) = LocalNet(InetAddress.getByName(a) as Inet4Address, prefix)
        val home = net("192.168.178.20", 24)
        assertTrue(InetAddress.getByName("192.168.178.99") in home)
        assertFalse(InetAddress.getByName("192.168.179.99") in home)
        assertFalse(InetAddress.getByName("8.8.8.8") in home)
        assertFalse(InetAddress.getByName("::1") in home)
        val hotspot = net("172.20.10.3", 28)
        assertTrue(InetAddress.getByName("172.20.10.1") in hotspot, "the iPhone itself")
        assertFalse(InetAddress.getByName("172.20.10.17") in hotspot)

        val access = Access.oneRecording(RIDE, { time })
        val server = serve(access, net = object : LocalNet(HOST, 32) { override fun contains(other: InetAddress) = false })
        assertFailsWith<IOException> { TestPhone().open(HOST, server.port, identity.fingerprint, access.code) }
    }

    // --- Around it ---

    @Test fun `closing is immediate and happens once`() {
        val (server, open) = paired()
        val s = open()
        server.close(); server.close()
        assertTrue(s.hungUp())
        assertEquals(listOf(TransferEvent.Reason.CLOSED), closed())
        assertFailsWith<ConnectException> { Socket(HOST, server.port).close() }
    }

    @Test fun `the same port again if it is free`() {
        val phone = TestPhone().keys.public.encoded
        val first = serve(Access.paired(phone))
        val second = serve(Access.paired(phone), port = first.port)
        assertTrue(second.port != first.port)
        // over and over: the thread that accepts may hold the old one for a moment
        var last = first
        repeat(200) {
            last.close()
            last = serve(Access.paired(phone), port = first.port)
            assertEquals(first.port, last.port, "round $it")
        }
    }

    @Test fun `the text fits a QR code of 37 by 37`() {
        val (_, qr) = one()
        val text = QrCode(QrCode.Kind.PAIRING, HOST, 65535, 4_000_000_000, qr.code, qr.fingerprint).text()
        assertEquals(84, text.length)
        val back = readQrCode(text)
        assertEquals(65535, back.port)
        assertEquals(4_000_000_000, back.validUntilEpochSec)
        assertContentEquals(identity.fingerprint, back.fingerprint)
    }

    @Test fun `progress for the page`() {
        val (_, qr) = one()
        TestPhone().open(qr).use { it.get(RIDE); it.list() }
        val p = events.filterIsInstance<TransferEvent.Progress>()
        assertEquals(files[RIDE]!!.length(), p.last().size)
        assertTrue(p.last().sent < p.last().size, "what may still be on its way does not count")
        assertTrue(p.zipWithNext().all { (a, b) -> a.sent < b.sent })
        assertTrue(p.size in 2..101, "not for every packet: ${p.size}")
    }

    @Test fun `progress never says more than the phone has`() {
        val (_, qr) = one()
        TestPhone().open(qr).use { s ->
            s.get(RIDE, most = 1_000_000)
            Thread.sleep(1000) // the Karoo writes on until every buffer is full
            val sent = events.filterIsInstance<TransferEvent.Progress>().last().sent
            // what waits in the phone's buffers has arrived there too; Linux lets them hold more than the socket says
            assertTrue(sent in 800_000L..1_000_000L + 512 * 1024, "$sent")
        }
    }

    @Test fun `the page hears when the phone is gone, but not when it is already back`() {
        val (_, open) = paired()
        fun gone() = events.count { it is TransferEvent.Left }
        val first = open()
        open().use { again ->
            assertTrue(first.hungUp(), "one phone, one connection")
            again.list()
            assertEquals(0, gone())
        }
        await("gone") { gone() == 1 }
        runCatching { TestPhone().open(HOST, servers.last().port, identity.fingerprint) } // a stranger was never there
        Thread.sleep(300)
        assertEquals(1, gone())
    }
}
