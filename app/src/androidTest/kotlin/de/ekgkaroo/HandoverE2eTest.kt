package de.ekgkaroo

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import ekg.core.Format
import ekg.core.RecordingSummary
import ekg.core.Ride
import ekg.transfer.Access
import ekg.transfer.LocalNet
import ekg.transfer.QrCode
import ekg.transfer.Refused
import ekg.transfer.TestPhone
import ekg.transfer.readQrCode
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import android.view.View
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.MessageDigest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pages for the iPhone, from the key to the last word. The QR code is read from the picture like a camera does it. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class HandoverE2eTest : ScreenTest() {
    private val day = 86_400_000L

    @Before fun clean() {
        app.rideState(Ride.IDLE)
        app.recordings.listFiles()?.forEach { it.delete() }
        app.prefs.noticeAccepted = true
        app.prefs.strapAddress = null
        app.delayMs = 0
        app.transfer.unpair()
        app.engine.applySettings()
    }

    @After fun leave() {
        app.transfer.validMs = Access.VALID_MS
        app.transfer.testNet = null
        app.transfer.unpair()
        shell("svc wifi enable")
        endRide()
    }

    private fun all() = app.engine.store.list()
    private fun title(r: RecordingSummary) = Format.day(r.startEpochMs, System.currentTimeMillis())
    private fun bytes(r: RecordingSummary) = File(app.recordings, "${r.id}.journal").readBytes()
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /**
     * The picture is clean, so the reader is told so (PURE_BARCODE): searching the whole screen, ZXing misses about one code in 200
     * that a camera reads well. It then wants nothing black around the code, so the round corners stay out.
     */
    private fun onScreen(): QrCode? {
        val sheet = instr.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("QR-Code für das iPhone")?.firstOrNull() ?: return null
        val at = Rect().also(sheet::getBoundsInScreen).apply { inset(20, 20) }
        val b = instr.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        if (at.isEmpty || !Rect(0, 0, b.width, b.height).contains(at)) return null // the page is still being laid out
        val pixels = IntArray(at.width() * at.height()).also { b.getPixels(it, 0, at.width(), at.left, at.top, at.width(), at.height()) }
        return try {
            val bits = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(at.width(), at.height(), pixels)))
            readQrCode(QRCodeReader().decode(bits, mapOf(DecodeHintType.PURE_BARCODE to true)).text)
        } catch (e: ReaderException) { null }
    }

    /** The code on the screen, a newer one than [before]. */
    private fun code(before: QrCode? = null, ms: Long = 30_000): QrCode {
        var qr: QrCode? = null
        await("a new QR code on the screen", ms) { qr = onScreen(); qr != null && !(before != null && qr!!.code.contentEquals(before.code)) }
        return qr!!
    }

    /** The number before the percent sign, once it is no longer 0. */
    private fun percent(): Int {
        fun now() = nodes(" %").firstNotNullOfOrNull { Regex("(\\d+) %").find(it.text)?.groupValues?.get(1)?.toInt() } ?: 0
        await("the percentage moves") { now() > 0 }
        Thread.sleep(500)
        return now()
    }

    @Test fun a_oneRecording() {
        val now = System.currentTimeMillis()
        record(now - 3 * day, 60)
        record(now - day, 4325, markers = 2)
        val ride = all().first()
        val file = bytes(ride)
        val a = start("list")
        see("noch nicht ans iPhone übertragen"); shot("T01-list")
        tap(title(ride)); see("noch nicht übertragen"); tap("Ans iPhone übertragen")
        val qr = code(); see("gilt noch"); see("nur diese: ${title(ride)} · 1:12:05"); shot("T02-code-one")
        assertEquals(QrCode.Kind.ONE_RECORDING, qr.kind)

        val phone = TestPhone()
        val some = file.size * 45 / 100
        val begun = phone.open(qr).use { s ->
            see("Übertragung läuft")
            assertEquals(listOf(ride.id), s.list().map { it.getString("id") })
            val part = s.get(ride.id, most = some)
            val said = percent()
            assertTrue(said * file.size / 100 <= some + 2 * TestPhone.BUFFER && said > 25, "$said % of ${file.size}, the phone has $some")
            shot("T03-sending")
            part
        }
        see("Unterbrochen"); see("% sind schon auf dem iPhone. Der Rest fehlt noch"); shot("T04-lost")
        tap("Neuen Code zeigen")
        phone.open(code(qr)).use { s ->
            val rest = s.get(ride.id, offset = some.toLong())
            assertContentEquals(file, begun + rest)
            s.received(ride.id, sha(file))
        }
        see("vollständig angekommen und geprüft"); see("Auf dem Karoo bleibt sie, bis du sie löschst"); shot("T05-done")
        tap("Fertig")
        see("✓ ans iPhone übertragen"); see("noch nicht ans iPhone übertragen"); shot("T06-list-one-there")
        assertNull(app.transfer.port, "nothing is open any more")

        tap(title(ride)); see("✓ übertragen"); scrollDown(); shot("T07-detail-there")
        tap("Aufzeichnung löschen …"); see("Sie ist auf dem iPhone angekommen. Hast du sie dort schon gelöscht"); shot("T08-delete-there")
        tap("Abbrechen")
        tap("Aufzeichnungen"); tap(title(all().last()))
        tap("Aufzeichnung löschen …"); see("Noch nicht exportiert und nicht ans iPhone übertragen"); shot("T09-delete-nowhere")
        tap("Abbrechen")
        assertEquals(2, all().size)
        finish(a)
    }

    @Test fun b_pairOnceThenByItself() {
        val now = System.currentTimeMillis()
        record(now - 3 * day, 60)
        record(now - day, 600)
        val a = start("settings")
        see("Noch kein iPhone gekoppelt"); shot("T10-settings-unpaired")
        tap("iPhone koppeln")
        val qr = code(); see("nur einmal nötig"); shot("T11-code-pair")
        assertEquals(QrCode.Kind.PAIRING, qr.kind)
        val phone = TestPhone()
        phone.open(qr).use { s ->
            see("Gekoppelt. Jetzt kommen die Aufzeichnungen."); shot("T12-paired-sending")
            assertEquals(2, s.list().size)
            for (r in all()) s.received(r.id, sha(s.get(r.id)))
        }
        see("2 Aufzeichnungen übertragen"); see("Neue kommen ab jetzt von selbst"); shot("T13-paired")
        tap("Fertig")
        see("✓ iPhone gekoppelt"); see("nichts"); see("heute "); shot("T14-settings-paired")

        record(now - day / 24, 4325)
        val ride = all().first()
        val file = bytes(ride)
        tap("Aufzeichnungen"); see("noch nicht ans iPhone übertragen")
        tap("Einstellungen"); see("Kommt, sobald EKG am iPhone offen ist"); see("1 Aufzeichnung"); shot("T15-settings-one-waits")
        assertTrue(nodes("nicht noch einmal").isEmpty(), "as drawn, the hint is one sentence")
        tap("Aufzeichnungen")
        await("open for the paired phone") { app.transfer.port != null }
        fun connect() = phone.open(qr.address, app.transfer.port!!, qr.fingerprint)
        connect().use { s ->
            s.get(ride.id, most = file.size / 2)
            see("↑ wird gerade übertragen ·"); shot("T16-list-sending")
        }
        await("not on its way any more") { nodes("wird gerade übertragen").isEmpty() }
        tap(title(ride)); see("noch nicht übertragen")
        connect().use { s -> s.received(ride.id, sha(s.get(ride.id))) }
        see("✓ übertragen")
        tap("Aufzeichnungen")
        await("everything is there") { nodes("✓ ans iPhone übertragen").size == 3 }

        tap("Einstellungen"); tap("Kopplung aufheben …"); see("Was schon dort ist, bleibt."); shot("T17-unpair")
        tap("Abbrechen"); see("✓ iPhone gekoppelt")
        tap("Kopplung aufheben …"); see("Was schon dort ist, bleibt."); tap("Kopplung aufheben")
        see("Noch kein iPhone gekoppelt")
        assertNull(app.transfer.pairing)
        finish(a)
    }

    /**
     * What the iPhone does after pairing: it hangs up and is back at once. The same server has to answer on the same port,
     * without a gap, also with nothing to fetch. Later the port may be taken by somebody else: then the new one is kept.
     */
    @Test fun b2_pairedPhoneComesBackAtOnce() {
        val a = start("settings")
        tap("iPhone koppeln")
        val qr = code()
        val phone = TestPhone()
        phone.open(qr).use { s -> assertEquals(0, s.list().size) }
        fun visit(port: Int) = phone.open(qr.address, port, qr.fingerprint).use { it.list() }
        val until = SystemClock.elapsedRealtime() + 3_000 // the page changes within this time
        while (SystemClock.elapsedRealtime() < until) { visit(qr.port); Thread.sleep(10) }
        see("Gekoppelt"); see("Neue kommen ab jetzt von selbst")
        visit(qr.port)
        assertEquals(qr.port, app.transfer.port)
        assertTrue(nodes("Unterbrochen").isEmpty())
        tap("Fertig"); see("✓ iPhone gekoppelt")
        visit(qr.port)
        // the QR code is worth nothing any more, although it is still the same server
        assertEquals("denied", assertFailsWith<Refused> { TestPhone().open(qr) }.reason)

        shell("input keyevent KEYCODE_HOME") // the same as a screen that goes off
        await("closed with the app") { app.transfer.port == null }
        ServerSocket(qr.port).use {
            shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${app.packageName}/.MainActivity")
            await("open on another port") { app.transfer.port.let { it != null && it != qr.port } }
            visit(app.transfer.port!!)
            assertEquals(app.transfer.port, app.transfer.pairing?.port, "the phone finds it there the next time")
        }
        finish(a)
    }

    /** The phone ends the pairing while the page is open, and breaks off in the middle of the first fetching. */
    @Test fun c_pairedButNotEverythingCame() {
        record(System.currentTimeMillis() - day, 4325)
        val ride = all().single()
        val a = start("settings")
        tap("iPhone koppeln")
        val qr = code()
        val phone = TestPhone()
        phone.open(qr).use { s -> s.get(ride.id, most = 300_000); percent() }
        see("Gekoppelt"); see("steht noch aus"); shot("T18-paired-one-missing")
        // back by itself while the page is still there
        await("open for the paired phone") { app.transfer.port != null }
        phone.open(qr.address, app.transfer.port!!, qr.fingerprint).use { s ->
            s.received(ride.id, sha(s.get(ride.id)))
            see("1 Aufzeichnung übertragen")
            await("nothing is missing") { nodes("steht noch aus").isEmpty() }
            s.unpair()
        }
        see("Kein iPhone gekoppelt")
        finish(a)
    }

    /** A pairing that goes without the person doing it on the Karoo leaves a word about why, not only "not paired". */
    @Test fun c2_whyThePairingIsGone() {
        val a = start("settings")
        fun pair() { tap("iPhone koppeln"); TestPhone().also { p -> p.open(code()).close(); see("Gekoppelt"); tap("Fertig"); see("✓ iPhone gekoppelt") } }

        // the iPhone cannot keep what it needs to come back
        tap("iPhone koppeln")
        TestPhone().open(code()).use { it.ask(JSONObject().put("op", "unpair").put("reason", "not_saved")) }
        see("Kein iPhone gekoppelt"); see("Das iPhone konnte die Kopplung nicht speichern"); shot("T28-phone-could-not-save")
        pair()
        assertTrue(nodes("nicht speichern").isEmpty())

        // the Karoo has lost its own key for this phone
        val alias = app.transfer.pairing!!.alias
        shell("input keyevent KEYCODE_HOME")
        await("closed with the app") { app.transfer.port == null }
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${app.packageName}/.MainActivity")
        see("Der Karoo hat seinen Schlüssel für das iPhone verloren"); shot("T29-key-lost")
        assertNull(app.transfer.pairing)

        // ended on the iPhone
        tap("iPhone koppeln")
        TestPhone().open(code()).use { it.unpair() }
        see("Am iPhone wurde die Kopplung aufgehoben"); shot("T30-ended-on-the-phone")
        finish(a)
    }

    /** A key store that fails is not the same as a lost key: the pairing stays, and the page says what is wrong. */
    @Test fun c3_theKeyCannotBeRead() {
        val a = start("settings")
        tap("iPhone koppeln"); TestPhone().open(code()).close(); see("Gekoppelt"); tap("Fertig")
        see("✓ iPhone gekoppelt")
        fun reopen() {
            shell("input keyevent KEYCODE_HOME")
            // the port is closed already while the key cannot be read, so the page itself says when it has been left
            await("the page is left") { a.window.decorView.windowVisibility != View.VISIBLE }
            instr.waitForIdleSync()
            shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${app.packageName}/.MainActivity")
        }
        app.transfer.testKeyError = KeyStoreException("test")
        reopen()
        see("iPhone nicht erreichbar"); see("Der Karoo kann seinen Schlüssel gerade nicht lesen"); shot("T32-key-unreadable")
        assertTrue(nodes("✓ iPhone gekoppelt").isEmpty())
        assertTrue(app.transfer.pairing != null)
        app.transfer.testKeyError = null
        reopen()
        see("✓ iPhone gekoppelt")
        await("reachable again") { app.transfer.port != null }
        finish(a)
    }

    /** A phone that reaches the Karoo and does not get in is not "no phone". */
    @Test fun d0_aPhoneThatDidNotGetIn() {
        app.transfer.validMs = 8_000
        val a = start("settings")
        tap("iPhone koppeln")
        val qr = code()
        TestPhone().greet(qr.address, qr.port, qr.fingerprint).close()
        see("Ein iPhone hat sich gemeldet, kam aber nicht durch", 30_000); shot("T31-did-not-get-in")
        assertTrue(nodes("kein iPhone gemeldet").isEmpty())
        finish(a)
    }

    @Test fun d_timeIsOver() {
        record(System.currentTimeMillis() - day, 4325)
        val ride = all().single()
        app.transfer.validMs = 3_000
        val a = start("list")
        tap(title(ride)); tap("Ans iPhone übertragen")
        see("In 5 Minuten hat sich kein iPhone gemeldet"); shot("T19-expired")
        app.transfer.validMs = 13_000
        tap("Neuen Code zeigen")
        TestPhone().open(code()).use { s ->
            s.get(ride.id, most = 500_000)
            see("Zeit abgelaufen"); see("% sind schon auf dem iPhone"); shot("T20-time-up")
            assertTrue(s.hungUp())
        }
        tap("Zurück"); see("noch nicht übertragen")
        finish(a)
    }

    /** The code is over, and the paired phone comes for something else: the page does not take that for its own. */
    @Test fun d_timeIsOverAndThePairedPhoneComes() {
        val now = System.currentTimeMillis()
        record(now - 3 * day, 60)
        record(now - day, 600)
        val (ride, other) = all()
        val a = start("settings")
        tap("iPhone koppeln")
        val qr = code()
        val phone = TestPhone()
        phone.open(qr).close()
        see("steht noch aus"); tap("Fertig")
        app.transfer.validMs = 2_000
        tap("Aufzeichnungen"); tap(title(ride)); tap("Ans iPhone übertragen")
        see("In 5 Minuten hat sich kein iPhone gemeldet")
        await("open for the paired phone") { app.transfer.port == qr.port }
        phone.open(qr.address, app.transfer.port!!, qr.fingerprint).use { s ->
            s.received(other.id, sha(s.get(other.id)))
            Thread.sleep(1500)
            assertTrue(nodes("angekommen und geprüft").isEmpty(), "the other one has arrived, not this one")
            see("Code abgelaufen")
            // a question that is open stays, whatever arrives meanwhile
            tap("Zurück"); tap("Aufzeichnung löschen …"); see("nicht ans iPhone übertragen")
            s.received(ride.id, sha(s.get(ride.id)))
            Thread.sleep(1500)
            tap("Abbrechen")
            see("✓ übertragen")
        }
        finish(a)
    }

    /** Paired, and still fetched by QR code: that phone has another key, the paired one has not said yet that it is there. */
    @Test fun d_byCodeAlthoughPaired() {
        record(System.currentTimeMillis() - day, 600)
        val ride = all().single()
        val a = start("settings")
        tap("iPhone koppeln")
        TestPhone().open(code()).close()
        see("steht noch aus"); tap("Fertig")
        tap("Aufzeichnungen"); tap(title(ride)); tap("Ans iPhone übertragen")
        TestPhone().open(code()).use { s -> s.received(ride.id, sha(s.get(ride.id))) }
        see("vollständig angekommen und geprüft")

        // Android may end the app and bring it back: no new code for what is done
        val back = instr.addMonitor(MainActivity::class.java.name, null, false)
        instr.runOnMainSync { a.recreate() }
        see("✓ schon einmal übertragen"); scrollDown(); shot("T25-detail-by-code")
        tap("Aufzeichnung löschen …"); see("schon einmal auf einem iPhone angekommen"); shot("T26-delete-by-code")
        assertTrue(nodes("unwiederbringlich").isEmpty())
        tap("Abbrechen"); tap("Aufzeichnungen"); see("✓ schon einmal ans iPhone übertragen")
        finish(back.lastActivity)
        instr.removeMonitor(back)
    }

    @Test fun e_anotherWifiOrNone() {
        val a = start("settings")
        tap("iPhone koppeln")
        val first = code(); see("nur einmal nötig")
        app.transfer.testNet = LocalNet(InetAddress.getByName("127.0.0.1") as Inet4Address, 8)
        app.ticks.post { app.transfer.update() }
        see("neuer Code für das neue WLAN")
        val second = code(first); shot("T21-code-new-wifi")
        assertEquals("127.0.0.1", second.address.hostAddress)
        app.transfer.testNet = null
        app.ticks.post { app.transfer.update() }
        val third = code(second)

        // the app is left, for example for the Wi-Fi settings: the code is worth nothing, afterwards there is a new one
        shell("input keyevent KEYCODE_HOME")
        await("closed with the app") { app.transfer.port == null }
        shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${app.packageName}/.MainActivity")
        code(third)

        shell("svc wifi disable")
        see("Der Karoo ist mit keinem WLAN verbunden", 40_000); shot("T22-no-wifi")
        tap("Noch einmal versuchen"); see("Kein WLAN")
        shell("svc wifi enable")
        see("gilt noch", 60_000) // by itself
        tap("Abbrechen"); see("Noch kein iPhone gekoppelt")
        assertNull(app.transfer.port)
        finish(a)
    }

    /** When the Wi-Fi goes, its address is gone before Android says so: no code can be made, and then there is no Wi-Fi. */
    @Test fun e2_wifiGoneWhileNoCode() {
        app.transfer.testNet = LocalNet(InetAddress.getByName("192.0.2.1") as Inet4Address, 24) // not an address of this device
        val a = start("settings")
        tap("iPhone koppeln")
        see("Kein Code möglich")
        app.transfer.testNet = null
        shell("svc wifi disable")
        see("Der Karoo ist mit keinem WLAN verbunden", 40_000)
        shell("svc wifi enable")
        see("nur einmal nötig", 60_000) // by itself
        finish(a)
    }

    @Test fun f_notWhileRecording() {
        record(System.currentTimeMillis() - day, 60)
        val ride = all().single()
        var a = start("list")
        tap(title(ride)); tap("Ans iPhone übertragen"); code()
        app.act("start") // begins while the code is on the screen
        see("Übertragen geht erst danach"); see("tippe dann noch einmal auf „Ans iPhone übertragen“"); shot("T23-recording")
        assertNull(app.transfer.port)
        tap("Zurück"); see("noch nicht übertragen")
        // stopped, but it can still be continued
        app.act("stop"); app.act("stop")
        tap("Ans iPhone übertragen"); see("Aufzeichnung gestoppt"); shot("T27-stopped")
        endRide()
        see("gilt noch") // by itself
        tap("Abbrechen")
        app.act("start")
        finish(a)
        a = start("settings")
        see("Übertragen wird erst danach"); shot("T24-settings-recording")
        tap("iPhone koppeln"); see("Koppeln geht erst danach")
        tap("Zurück"); see("Noch kein iPhone gekoppelt")
        endRide()
        finish(a)
    }
}
