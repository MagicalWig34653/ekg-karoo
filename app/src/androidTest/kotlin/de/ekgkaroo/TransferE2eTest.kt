package de.ekgkaroo

import android.app.Activity
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ekg.core.EcgSimulator
import ekg.core.EkgEngine
import ekg.core.Ride
import ekg.core.Settings
import ekg.core.SimulatedStrap
import ekg.transfer.QrCode
import ekg.transfer.Refused
import ekg.transfer.TestPhone
import ekg.transfer.readQrCode
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real app with its key in the Android Keystore and the real Wi-Fi address; the phone is [TestPhone]. */
@RunWith(AndroidJUnit4::class)
class TransferE2eTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val app = instr.targetContext.applicationContext as App
    private var page: Activity? = null

    @Before fun clean() {
        app.rideState(Ride.IDLE)
        app.recordings.listFiles()?.forEach { it.delete() }
        app.prefs.noticeAccepted = true
        app.prefs.strapAddress = null
        app.transfer.unpair()
        app.engine.applySettings()
    }

    @After fun leave() { close(); app.transfer.unpair(); app.rideState(Ride.IDLE) }

    private fun open() {
        page = instr.startActivitySync(Intent(app, MainActivity::class.java).putExtra("screen", "list")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    private fun close() { page?.let { p -> instr.runOnMainSync { p.finish() } }; page = null }

    private fun await(what: String, check: () -> Boolean) {
        repeat(100) { if (check()) return; Thread.sleep(200) }
        throw AssertionError("not reached: $what")
    }

    /** Leaves the page with the QR code and waits until the server has started again for the paired phone. */
    private fun hideCode() {
        app.transfer.hideCode()
        val done = CountDownLatch(1)
        app.ticks.post { done.countDown() } // the transfer works on this thread, one thing after the other
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    private fun record(startMs: Long, seconds: Int): String {
        var now = startMs
        val before = app.engine.store.list().map { it.id }
        val e = EkgEngine(app.recordings, { now }, { Settings() }, { SimulatedStrap(EcgSimulator(startMs), emptyList()) }, { 1L shl 34 }, { "Beispieldaten" })
        e.rideState(Ride.RECORDING)
        repeat(seconds * 2) { now += 500; e.tick() }
        e.rideState(Ride.IDLE)
        return app.engine.store.list().first { it.id !in before }.id
    }

    /** As the phone reads it from the screen. The Wi-Fi of the emulator may take a moment. */
    private fun code(show: ((QrCode?) -> Unit) -> Unit): QrCode {
        repeat(30) {
            var qr: QrCode? = null
            val latch = CountDownLatch(1)
            show { qr = it; latch.countDown() }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            qr?.let { return readQrCode(it.text()) }
            Thread.sleep(1000)
        }
        throw AssertionError("no Wi-Fi")
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun file(id: String) = File(app.recordings, "$id.journal")
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").run { load(null); aliases().toList() }
    private fun onPhone() = app.engine.store.list().filter { app.transfer.onPhone(it.phone) }.map { it.id }

    @Test fun oneRecordingByQrCode() {
        val now = System.currentTimeMillis()
        val id = record(now - 86_400_000, 60)
        val other = record(now - 43_200_000, 5)
        open()
        val qr = code { app.transfer.showOne(id, it) }
        TestPhone().open(qr).use { s ->
            assertEquals(listOf(id), s.list().map { it.getString("id") })
            assertEquals("gone", assertFailsWith<Refused> { s.get(other) }.reason)
            val bytes = s.get(id)
            assertContentEquals(file(id).readBytes(), bytes)
            assertEquals(emptyList(), onPhone())
            s.received(id, sha(bytes))
        }
        assertEquals(listOf(id), onPhone())
        assertTrue(file(id).exists(), "nothing is ever deleted by a transfer")
        await("nothing is open any more") { app.transfer.port == null }
        await("the key is gone") { keys().isEmpty() }
        assertFailsWith<IOException> { TestPhone().open(qr) }
    }

    @Test fun pairedOnceThenByItself() {
        val first = record(System.currentTimeMillis() - 86_400_000, 30)
        open()
        val phone = TestPhone()
        val qr = code(app.transfer::showPairing)
        phone.open(qr).use { s ->
            assertEquals(listOf(first), s.list().map { it.getString("id") })
            s.received(first, sha(s.get(first)))
        }
        assertEquals("iPhone", app.transfer.pairing?.name)
        hideCode()
        await("open for the paired phone") { app.transfer.port != null }
        assertTrue(found(), "announced in the Wi-Fi")

        fun connect() = phone.open(qr.address, app.transfer.port ?: throw IOException("closed"), qr.fingerprint)
        connect().close()
        close()
        await("closed with the app") { app.transfer.port == null }
        open()
        await("open again") { app.transfer.port != null }
        assertEquals(qr.port, app.transfer.port, "at the same port")
        assertEquals("denied", assertFailsWith<Refused> { TestPhone().open(qr.address, qr.port, qr.fingerprint) }.reason)

        // a recording: nobody gets in, afterwards the new one is there (sample data only begins by hand)
        val session = connect()
        app.act("start")
        await("closed during the recording") { app.transfer.port == null }
        assertTrue(session.hungUp())
        assertFailsWith<IOException> { phone.open(qr.address, qr.port, qr.fingerprint) }
        Thread.sleep(7000)
        app.rideState(Ride.RECORDING); app.rideState(Ride.IDLE)
        await("open after the recording") { app.transfer.port != null }
        connect().use { s ->
            val ids = s.list().map { it.getString("id") }
            assertEquals(2, ids.size)
            s.received(ids.first { it != first }, sha(s.get(ids.first { it != first })))
        }
        assertEquals(2, onPhone().size)

        // somebody else gets one of them by QR code: the paired phone still has it, and says so only once
        val given = app.transfer.pairing?.sinceMs
        TestPhone().open(code { app.transfer.showOne(first, it) }).use { it.received(first, sha(it.get(first))) }
        hideCode()
        assertEquals(2, onPhone().size)
        assertEquals(given, app.transfer.pairing?.sinceMs)

        // another phone takes its place
        val next = TestPhone(name = "Neues iPhone")
        val again = code(app.transfer::showPairing)
        next.open(again).close()
        hideCode()
        await("open for the new phone") { app.transfer.port != null && app.transfer.pairing?.name == "Neues iPhone" }
        assertEquals(emptyList(), onPhone(), "the new one has nothing yet")
        assertFailsWith<IOException> { phone.open(qr.address, app.transfer.port!!, qr.fingerprint) }
        assertEquals(1, keys().size)

        app.transfer.unpair()
        await("closed without a pairing") { app.transfer.pairing == null && app.transfer.port == null }
        assertNull(app.prefs.pairing)
        assertEquals(emptyList(), keys())
        assertNotNull(file(first).takeIf { it.exists() })
    }

    @Test fun unpairedWhileTheCodeIsStillOnTheScreen() {
        record(System.currentTimeMillis() - 86_400_000, 5)
        open()
        val session = TestPhone().open(code(app.transfer::showPairing))
        assertEquals(1, session.list().size)
        assertNotNull(app.transfer.pairing)
        app.transfer.unpair()
        await("closed") { app.transfer.port == null }
        assertTrue(session.hungUp())
        assertNull(app.prefs.pairing)
        await("the key is gone") { keys().isEmpty() }
    }

    @Test fun aPairingWithoutItsKeyIsForgotten() {
        open()
        TestPhone().open(code(app.transfer::showPairing)).close()
        hideCode()
        await("paired") { app.transfer.port != null }
        close()
        await("closed with the app") { app.transfer.port == null }
        KeyStore.getInstance("AndroidKeyStore").run { load(null); aliases().toList().forEach(::deleteEntry) }
        open()
        await("forgotten") { app.transfer.pairing == null && app.prefs.pairing == null }
        assertNull(app.transfer.port)
        assertNull(Pairing.of("""{"alias":"a","phoneKey":"%%%","name":"iPhone","since":0,"port":1}"""), "a note that cannot be read is none")
    }

    @Test fun nothingIsOpenWithoutAReason() {
        open()
        Thread.sleep(4000)
        assertNull(app.transfer.port)
    }

    private fun found(): Boolean {
        val names = CopyOnWriteArrayList<String>()
        val nsd = app.getSystemService(NsdManager::class.java)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { names += info.serviceName }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        nsd.discoverServices("_krsync._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        repeat(50) { if (names.isNotEmpty()) return@repeat; Thread.sleep(200) }
        nsd.stopServiceDiscovery(listener)
        return names.any { it.matches(Regex("[0-9a-f]{16}")) }
    }
}
