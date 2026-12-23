package de.ekgkaroo

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ekg.core.EcgSimulator
import ekg.core.EkgEngine
import ekg.core.FieldKind
import ekg.core.MarkerSource
import ekg.core.RecordingState
import ekg.core.Ride
import ekg.core.Settings
import ekg.core.SimulatedStrap
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Die echte App im Emulator mit nachgespielten Daten: bedient sie über das, was man sieht, prüft Dateien und legt
 * von jedem Zustand ein Bild ab (`files/shots` der App). `-e theme dunkel` benennt die Bilder des dunklen Laufs.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class E2eTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val app = instr.targetContext.applicationContext as App
    private val theme = InstrumentationRegistry.getArguments().getString("theme") ?: "hell"
    private val shots = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }
    private val exportDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "EKG")

    private fun shell(cmd: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instr.uiAutomation.executeShellCommand(cmd)).use { it.readBytes() }
    }

    @Before fun clean() {
        app.engine.rideState(Ride.IDLE)
        app.recordings.listFiles()?.forEach { it.delete() }
        exportDir.listFiles()?.forEach { it.deleteRecursively() }
        app.prefs.noticeAccepted = true
        app.prefs.strapAddress = null
        app.prefs.startMode = ekg.core.StartMode.WITH_RIDE
        app.demoNoiseUv = 15.0
        app.exportDelayMs = 0
        app.testStraps = emptyMap()
        app.testBluetoothOff = false
        app.prefs.manifestUrl = ""
        app.updates.check()
        app.engine.applySettings()
    }

    private fun shot(name: String) {
        instr.waitForIdleSync()
        Thread.sleep(700)
        val bmp = instr.uiAutomation.takeScreenshot()
        File(shots, "$name-$theme.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun await(what: String, ms: Long = 20_000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (check()) return
            Thread.sleep(200)
        }
        shot("fehler-${what.filter { it.isLetterOrDigit() }.take(30)}")
        throw AssertionError("nicht erreicht: $what")
    }

    private fun nodes(text: String): List<AccessibilityNodeInfo> =
        instr.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text).orEmpty()
            .filter { it.text?.contains(text) == true } // die Suche selbst ignoriert Groß/klein

    private fun see(text: String) = await("„$text“ sichtbar") { nodes(text).isNotEmpty() }

    private fun tap(text: String) {
        see(text)
        var n: AccessibilityNodeInfo? = nodes(text).last()
        while (n != null && !n.isClickable) n = n.parent
        assertTrue(n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK), "„$text“ nicht antippbar")
        instr.waitForIdleSync()
    }

    private fun start(screen: String): Activity = instr.startActivitySync(
        Intent(app, MainActivity::class.java).putExtra("screen", screen)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
    )

    private fun finish(a: Activity) = instr.runOnMainSync { a.finish() }

    /** Aufzeichnung in der Vergangenheit, mit gestellter Uhr durch dieselbe Engine. */
    private fun record(startMs: Long, seconds: Int, outages: List<LongRange> = emptyList(), markers: Int = 0,
                       end: Boolean = true) {
        var now = startMs
        val e = EkgEngine(app.recordings, { now }, { Settings() }, { SimulatedStrap(EcgSimulator(startMs, bpm = 72), outages) },
            { 1L shl 34 }, { "Beispieldaten" })
        e.rideState(Ride.RECORDING)
        for (s in 1..seconds * 2) {
            now += 500
            e.tick()
            if (markers > 0 && s % (seconds * 2 / (markers + 1)) == 0 && s < seconds * 2 - 2) e.marker(MarkerSource.FIELD_TAP)
        }
        if (end) e.rideState(Ride.IDLE)
    }

    private val day = 86_400_000L

    @Test fun a_ersterStartUndSensor() {
        app.prefs.noticeAccepted = false
        val a = start("list")
        see("Kein Medizinprodukt"); shot("B01-hinweis")
        tap("Verstanden"); see("EKG-Gurt wählen")
        shell("pm grant ${app.packageName} android.permission.BLUETOOTH_SCAN")
        shell("pm grant ${app.packageName} android.permission.BLUETOOTH_CONNECT")
        app.testBluetoothOff = true
        tap("Gurt"); see("Bluetooth ist aus"); shot("B03-bluetooth-aus")
        app.testBluetoothOff = false
        tap("Aufzeichnungen"); tap("Gurt")
        await("kein Gurt", 30_000) { nodes("Kein Gurt gefunden").any { it.isVisibleToUser } }
        shot("B04-kein-gurt")
        app.testStraps = mapOf("00:11:22:33:44:55" to "Polar H10 7A3F2B21")
        tap("Aufzeichnungen"); tap("Gurt"); see("Polar H10 7A3F2B21"); shot("B02-gurt-waehlen")
        app.testStraps = emptyMap()
        tap("Aufzeichnungen"); tap("Gurt"); tap("Mit Beispieldaten prüfen")
        see("Herzschläge erkannt"); shot("B05-kontakt-gut")
        app.demoNoiseUv = 600.0
        tap("Noch einmal prüfen"); see("Schlecht"); shot("B06-kontakt-schlecht")
        app.demoNoiseUv = 15.0
        tap("Gurt"); tap("Mit Forschungs-EKG prüfen")
        see("Beispieldaten MIT-BIH"); see("Herzschläge erkannt"); shot("B31-kontakt-mitbih")
        assertEquals(MITBIH, app.prefs.strapAddress)
        tap("Gurt"); see("ODC-By"); scrollDown(); shot("B32-gurt-beispielquellen")
        assertEquals(emptyList(), app.engine.store.list(), "beim Prüfen wird nichts aufgezeichnet")
        finish(a)
    }

    @Test fun b_einstellungen() {
        val a = start("settings")
        see("Start der Aufzeichnung"); shot("B07-start")
        tap("Von Hand")
        await("Von Hand gewählt") { app.prefs.startMode == ekg.core.StartMode.MANUAL }
        see("◉ Von Hand")
        finish(a)
    }

    /** Das Datenfeld in allen Zuständen: echte Engine (gestellte Uhr), echte RemoteViews. */
    @Test fun c_feldZustaende() {
        val host = instr.startActivitySync(
            Intent(app, FieldHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as FieldHostActivity
        var now = 1_797_429_600_000L
        var free = 24_600_000_000L
        var noise = 15.0
        var outages: List<LongRange> = emptyList()
        fun engine(): EkgEngine {
            app.recordings.listFiles()?.forEach { it.delete() }
            return EkgEngine(app.recordings, { now }, { Settings() },
                { SimulatedStrap(EcgSimulator(3, bpm = 72, noiseUv = noise), outages) }, { free }, { "Beispieldaten" })
        }
        fun EkgEngine.run(s: Int) = repeat(s * 2) { now += 500; tick() }
        fun show(e: EkgEngine, name: String, kind: FieldKind, big: Boolean) {
            val f = e.field()
            assertEquals(kind, f.kind, name)
            instr.runOnMainSync { host.showField(FieldView.render(host, f, big, demo = true), big) }
            shot(name)
            assertNothingClipped(host, name)
        }

        engine().let { it.run(3); show(it, "B08-feld-aus", FieldKind.OFF, false) }
        engine().let { it.rideState(Ride.RECORDING); it.run(3); show(it, "B09-feld-pruefen", FieldKind.CHECKING, false) }
        engine().let {
            it.rideState(Ride.RECORDING); it.run(2530); show(it, "B10-feld-klein-laeuft", FieldKind.RUNNING, false)
            it.stopTap(); show(it, "B12-feld-stopp-einmal", FieldKind.STOP_ARMED, false)
            it.stopTap(); show(it, "B13-feld-gestoppt", FieldKind.STOPPED, false)
        }
        engine().let {
            it.rideState(Ride.RECORDING); it.run(3941); it.marker(MarkerSource.FIELD_TAP); it.run(382)
            show(it, "B14-feld-gross-laeuft", FieldKind.RUNNING, true)
            it.rideState(Ride.PAUSED_AUTO); it.run(20); show(it, "B15-feld-auto-pause", FieldKind.AUTO_PAUSE, true)
        }
        outages = listOf(60_000L..600_000L)
        engine().let {
            it.rideState(Ride.RECORDING); it.run(72)
            show(it, "B11-feld-gurt-weg", FieldKind.STRAP_LOST, true)
            show(it, "B11-feld-gurt-weg-klein", FieldKind.STRAP_LOST, false)
        }
        outages = emptyList()
        noise = 600.0
        engine().let { it.rideState(Ride.RECORDING); it.run(20); show(it, "B16-feld-kontakt-schlecht", FieldKind.POOR, false) }
        noise = 15.0
        free = 480_000_000L
        engine().let {
            it.rideState(Ride.RECORDING); it.run(30)
            show(it, "B17-feld-speicher-knapp", FieldKind.RUNNING, false)
            show(it, "B17-feld-speicher-knapp-gross", FieldKind.RUNNING, true)
        }
        finish(host)
    }

    /** Keine Taste und keine Zeile darf unten aus dem Feld ragen oder gestaucht sein. */
    private fun assertNothingClipped(host: Activity, name: String) = instr.runOnMainSync {
        val root = host.findViewById<ViewGroup>(R.id.field_root)
        val full = (34 * host.resources.displayMetrics.density).toInt()
        for (id in listOf(R.id.start, R.id.stop, R.id.stop_confirm, R.id.marker, R.id.resume)) {
            val b = root.findViewById<View>(id)
            if (b.visibility != View.VISIBLE) continue
            val r = Rect(0, 0, b.width, b.height)
            root.offsetDescendantRectToMyCoords(b, r)
            assertTrue(r.bottom <= root.height - root.paddingBottom && b.height >= full, "$name: Taste abgeschnitten ($r in ${root.height})")
        }
    }

    /** Tasten im Feld: echtes Antippen der RemoteViews, über den Empfänger bis in die Datei. */
    @Test fun d_feldTastenBisZurDatei() {
        val host = instr.startActivitySync(
            Intent(app, FieldHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as FieldHostActivity
        fun press(id: Int) {
            instr.runOnMainSync {
                host.showField(FieldView.render(host, app.engine.field(), big = false, demo = true), false)
                assertTrue(host.findViewById<View>(id).performClick())
            }
            Thread.sleep(800)
        }
        press(R.id.start)
        await("Aufzeichnung läuft") { app.engine.activeId != null }
        Thread.sleep(7000)
        press(R.id.marker)
        press(R.id.stop)
        assertEquals(FieldKind.STOP_ARMED, app.engine.field().kind)
        press(R.id.stop)
        assertEquals(FieldKind.STOPPED, app.engine.field().kind)
        press(R.id.resume)
        await("läuft weiter") { app.engine.field().kind != FieldKind.STOPPED }
        app.engine.rideState(Ride.RECORDING); app.engine.rideState(Ride.IDLE) // Ende der Fahrt
        val s = app.engine.store.list().single()
        assertEquals(RecordingState.COMPLETE, s.state)
        assertEquals(1, s.markerCount)
        assertEquals("Beispieldaten", s.strap)
        assertTrue(s.durationSec > 5, "${s.durationSec}")
        finish(host)
    }

    @Test fun e_vorschau() {
        app.act("start")
        Thread.sleep(12_000)
        val a = start("preview")
        see("EKG-Vorschau"); shot("B18-vorschau")
        await("schaltet sich selbst aus", 15_000) { a.isFinishing || a.isDestroyed }
        app.engine.rideState(Ride.RECORDING); app.engine.rideState(Ride.IDLE)
    }

    @Test fun f_listeDetailExportLoeschen() {
        var a = start("list")
        see("Noch keine Aufzeichnung"); see("Gurt wählen"); shot("B20-liste-leer")
        tap("Gurt wählen"); see("EKG-Gurt wählen")
        finish(a)

        val now = System.currentTimeMillis()
        record(now - 9 * day, 2902, end = false) // Absturz: beim Start gerettet
        app.engine.store.recoverAll()
        record(now - 3 * day, 1810, outages = listOf(100_000L..108_000L, 600_000L..641_000L), markers = 5)
        record(now - day, 4325, markers = 3)
        a = start("list")
        see("3 Stück"); shot("B19-liste")
        val newest = app.engine.store.list().first()
        tap("✓ komplett"); see("Per USB exportieren"); shot("B21-detail")

        tap("Aufzeichnung löschen …"); see("unwiederbringlich"); shot("B22-loeschen-rueckfrage")
        tap("Abbrechen")
        assertEquals(3, app.engine.store.list().size)

        app.exportDelayMs = 4000
        tap("Per USB exportieren"); see("Export läuft"); shot("B23-export-laeuft")
        see("Exportiert"); shot("B24-export-fertig")
        val files = exportDir.listFiles()!!.sortedBy { it.name }
        assertEquals(4, files.size, files.joinToString { it.name })
        val sums = files.single { it.name.endsWith(".sha256") }.readLines().filter { it.isNotBlank() }
        assertEquals(3, sums.size)
        for (line in sums) {
            val (hex, name) = line.split(Regex("\\s+"), limit = 2)
            val real = MessageDigest.getInstance("SHA-256").digest(File(exportDir, name.removePrefix("*")).readBytes())
            assertEquals(hex, real.joinToString("") { "%02x".format(it) }, name)
        }

        // Fehlerfall: am Ziel liegt ein Ordner mit dem Namen der Datei
        val edf = files.single { it.name.endsWith(".edf") }
        files.forEach { it.delete() }
        assertTrue(File(edf, "x").mkdirs())
        app.exportDelayMs = 0
        tap("Fertig")
        await("als exportiert markiert") { nodes("✓ komplett · exportiert").isNotEmpty() }
        shot("B26-liste-exportiert")
        tap("✓ komplett"); tap("Per USB exportieren")
        see("Export gescheitert"); shot("B25-export-fehler")
        edf.deleteRecursively()

        tap("Zurück")
        tap("Aufzeichnung löschen …"); see("Schon exportiert"); shot("B27-loeschen-exportiert")
        tap("Aufzeichnung löschen")
        see("2 Stück")
        assertTrue(app.engine.store.list().none { it.id == newest.id })
        finish(a)
    }

    /**
     * A whole ride with an H10: choose it, check the contact, record while the Karoo shows the field, lose the strap, switch
     * the screen off, set a marker, end the ride, export, compare. Only the radio is replayed, everything behind it is real.
     */
    @Test fun h_fahrtMitH10() {
        val strap = ReplayedH10(app)
        val real = app.h10At
        app.h10At = { strap.strap }
        try { rideWithH10(strap) } finally { app.h10At = real; app.prefs.strapAddress = null; app.rideState(Ride.IDLE) }
    }

    private fun rideWithH10(strap: ReplayedH10) {
        for (p in listOf("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT")) shell("pm grant ${app.packageName} android.permission.$p")
        app.testStraps = mapOf("00:11:22:33:44:55" to "Polar H10 7A3F2B21")
        var a = start("sensor")
        see("Polar H10 7A3F2B21"); tap("Verbinden")
        see("Herzschläge erkannt"); shot("B40-h10-kontakt")
        finish(a)

        val host = instr.startActivitySync(
            Intent(app, FieldHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as FieldHostActivity
        val karoo = KarooHost(app) { views -> instr.runOnMainSync { host.showField(views, true) } }
        karoo.show(big = true)
        await("Feld kommt an") { karoo.updates > 0 }
        see("Polar H10 bereit")
        app.rideState(Ride.RECORDING)
        await("Kontakt gut im Feld", 30_000) { nodes("Kontakt gut").isNotEmpty() }
        Thread.sleep(8000)
        shot("B41-h10-fahrt")
        karoo.press("marker")
        await("Marker gesetzt") { app.engine.field().markerText.startsWith("1 Marker") }

        strap.loseLink(8000)
        await("Gurt weg im Feld") { nodes("Kein Signal vom Gurt").isNotEmpty() }
        shot("B42-h10-gurt-weg")
        await("wieder da", 40_000) { app.engine.field().kind == FieldKind.RUNNING }

        // screen off: goes on recording, draws nothing
        shell("input keyevent KEYCODE_SLEEP")
        await("Bildschirm aus") { !app.screenOn }
        Thread.sleep(1500)
        val before = karoo.updates
        val sent = strap.sent
        Thread.sleep(15_000)
        assertEquals(before, karoo.updates, "bei dunklem Bildschirm wird nichts gezeichnet")
        assertTrue(strap.sent > sent + 1500, "der Gurt sendet weiter")
        shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard")
        await("Feld wieder frisch") { karoo.updates > before }
        assertEquals(1, app.engine.field().gapText.substringBefore(' ').toInt(), "nur die eine echte Lücke")

        app.rideState(Ride.IDLE)
        karoo.close()
        finish(host)
        val s = app.engine.store.list().single()
        assertEquals("Polar H10", s.strap)
        assertEquals(RecordingState.COMPLETE, s.state)
        assertEquals(1, s.markerCount)
        assertTrue(s.gapSeconds in 6.0..14.0, "Lücke ${s.gapSeconds} s")

        a = start("list")
        tap("Polar H10"); see("Per USB exportieren"); shot("B43-h10-detail")
        tap("Per USB exportieren"); see("Exportiert")
        val csv = exportDir.listFiles()!!.single { it.name.endsWith("_H10.csv") }
        val values = csv.readLines().dropWhile { !it.first().isDigit() }.map { it.split(',', ';').last() }.filter { it.isNotEmpty() && it != "0" }
        assertTrue(values.size > strap.received * 0.95, "${values.size} von ${strap.received} Werten im Export")
        finish(a)
        await("Gurt darf schlafen", 90_000) { strap.closed && !app.ticking }
    }

    private fun scrollDown() {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? = when {
            n == null -> null
            n.isScrollable -> n
            else -> (0 until n.childCount).firstNotNullOfOrNull { find(n.getChild(it)) }
        }
        find(instr.uiAutomation.rootInActiveWindow)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        instr.waitForIdleSync()
    }

    /** Echter HTTP-Abruf gegen einen Server im Testprozess: ohne Adresse, neue Version, aktuell, nicht erreichbar. */
    @Test fun g_updates() {
        val next = BuildConfig.VERSION_CODE + 1
        var code = next
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { c ->
                    val input = c.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) Unit
                    val body = """{"label":"EKG","packageName":"de.ekgkaroo","latestApkUrl":"http://127.0.0.1/ekg.apk",
                        "latestVersion":"0.$code","latestVersionCode":$code,"releaseNotes":"Beispiel-Hinweis aus dem Test."}"""
                        .toByteArray()
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                }
            }
        }
        val url = "http://127.0.0.1:${server.localPort}/manifest.json"

        var a = start("settings")
        see("Keine Adresse eingetragen"); scrollDown(); shot("B28-version-ohne-adresse")
        finish(a)

        app.prefs.manifestUrl = url
        a = start("list") // die App sucht selbst, ohne Tippen
        see("Neue Version 0.$next verfügbar"); shot("B30-liste-update")
        tap("Neue Version 0.$next verfügbar"); see("Installiert: ${BuildConfig.VERSION_NAME}"); shot("B29-update-verfuegbar")
        code = BuildConfig.VERSION_CODE
        scrollDown(); tap("Nach neuer Version suchen")
        see("neueste Version"); scrollDown(); shot("B33-version-aktuell")
        server.close()
        tap("Nach neuer Version suchen")
        see("nicht erreichbar"); scrollDown(); shot("B34-version-nicht-erreichbar")
        finish(a)
    }
}
