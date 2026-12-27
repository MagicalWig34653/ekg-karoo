package de.ekgkaroo

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.Rect
import android.os.Environment
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import ekg.core.EcgSimulator
import ekg.core.EkgEngine
import ekg.core.FieldKind
import ekg.core.Format
import ekg.core.MarkerSource
import ekg.core.RecordingState
import ekg.core.Ride
import ekg.core.Settings
import ekg.core.SimulatedStrap
import ekg.core.StartMode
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
 * The real app in the emulator with replayed data: works it through what is on the screen, checks the files and takes a
 * picture of every state (`files/shots` of the app). `-e theme dark` names the pictures of the dark run.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class E2eTest : ScreenTest() {
    private val exportDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "EKG")
    private val day = 86_400_000L

    /** What Android itself says: does the app keep the processor awake? */
    private fun awake() = shell("dumpsys power").lines().any { "PARTIAL_WAKE_LOCK" in it && "ekg:recording" in it }

    @Before fun clean() {
        app.rideState(Ride.IDLE)
        app.recordings.listFiles()?.forEach { it.delete() }
        exportDir.listFiles()?.forEach { it.deleteRecursively() }
        app.prefs.noticeAccepted = true
        app.prefs.strapAddress = null
        app.prefs.startMode = StartMode.WITH_RIDE
        app.prefs.curveInField = false
        app.prefs.searchUpdates = true
        app.demoNoiseUv = 15.0
        app.delayMs = 0
        app.testStraps = emptyMap()
        app.testBluetoothOff = false
        app.testDenied = false
        app.testTimePassedMs = 0
        app.updates.source = ""
        app.engine.applySettings()
    }

    /** Strips on the page that hang below each other, blank ones too. */
    private fun strips(a: Activity): List<TornStrip> {
        fun find(v: View): List<TornStrip> = when (v) {
            is TornStrip -> listOf(v)
            is ViewGroup -> (0 until v.childCount).flatMap { find(v.getChildAt(it)) }
            else -> emptyList()
        }
        return find(a.window.decorView)
    }

    private fun stripHeight(a: Activity) = strips(a).first().height

    private fun field(): FieldHostActivity = instr.startActivitySync(
        Intent(app, FieldHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as FieldHostActivity

    @Test fun a_firstStartAndStrap() {
        app.prefs.noticeAccepted = false
        val a = start("list")
        see("Kein Medizinprodukt"); shot("B01-notice")
        tap("Verstanden"); see("Gurt wählen")
        for (p in listOf("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT")) shell("pm grant ${app.packageName} android.permission.$p")
        app.testDenied = true
        tap("Gurt"); see("Recht geben"); shot("B35-permission")
        app.testDenied = false
        app.testBluetoothOff = true
        tap("Gurt"); see("Bluetooth ist aus"); shot("B03-bluetooth-off")
        app.testBluetoothOff = false
        tap("Aufzeichnungen"); tap("Gurt"); see("Suche läuft"); shot("B36-searching")
        see("Kein Gurt gefunden", 30_000); shot("B04-no-strap")
        app.testStraps = mapOf("00:11:22:33:44:55" to "Polar H10 7A3F2B21")
        tap("Aufzeichnungen"); tap("Gurt"); see("Polar H10 7A3F2B21"); shot("B02-choose-strap")
        app.testStraps = emptyMap()
        tap("Aufzeichnungen"); tap("Gurt"); tap("Mit Beispieldaten prüfen")
        see("Wird geprüft"); shot("B37-contact-checking")
        see("Herzschläge erkannt"); shot("B05-contact-good")
        app.demoNoiseUv = 600.0
        tap("Noch einmal prüfen"); see("Kontakt schlecht"); shot("B06-contact-poor")
        app.demoNoiseUv = 15.0
        tap("Gurt"); tap("Mit Forschungs-EKG prüfen")
        see("Beispieldaten MIT-BIH"); see("Herzschläge erkannt"); shot("B31-contact-mitbih")
        assertEquals(MITBIH, app.prefs.strapAddress)
        tap("Gurt"); see("ODC-By"); scrollDown(); shot("B32-sample-sources")
        assertEquals(emptyList(), app.engine.store.list(), "checking the contact records nothing")
        finish(a)
    }

    /** The Karoo has Bluetooth off until the app asks for it, and only then. */
    @Test fun a2_bluetoothIsAskedFor() {
        for (p in listOf("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT")) shell("pm grant ${app.packageName} android.permission.$p")
        val karoo = ReplayedKarooSystem(app)
        val before = app.bluetooth
        app.bluetooth = BluetoothClaim(karoo, SystemClock::elapsedRealtime)
        try {
            app.testBluetoothOff = true
            app.testDenied = true
            val a = start("list")
            tap("Gurt"); see("Recht geben"); shot("B43-permission-before-bluetooth")
            assertTrue(nodes("Bluetooth ist aus").isEmpty() && nodes("wird eingeschaltet").isEmpty(), "the permission comes first")
            assertEquals(emptyList(), karoo.sent, "nothing is asked for without the permission")
            tap("Aufzeichnungen")
            app.testDenied = false
            assertEquals(emptyList(), karoo.sent, "the list does not need Bluetooth")
            tap("Gurt"); see("Bluetooth wird eingeschaltet"); shot("B40-bluetooth-coming")
            assertEquals(listOf("request"), karoo.sent)
            karoo.switchOn()
            see("Suche läuft"); shot("B41-bluetooth-on-searching")
            tap("Aufzeichnungen")
            await("handed back") { karoo.sent == listOf("request", "release") }
            app.testBluetoothOff = true
            tap("Gurt"); see("Bluetooth ist aus", 30_000); shot("B42-bluetooth-stays-off")
            karoo.sent.clear()
            tap("Erneut prüfen"); see("Bluetooth wird eingeschaltet")
            assertEquals(listOf("release", "request"), karoo.sent)
            karoo.switchOn()
            see("Suche läuft")
            finish(a)
            await("handed back when the app is left") { karoo.sent.last() == "release" }
        } finally {
            app.testBluetoothOff = false
            app.bluetooth = before
        }
    }

    /** The contact page says the same about Bluetooth as the strap page, and waiting for the radio is not an alarm. */
    @Test fun a3_contactPageNamesBluetooth() = withH10 { strap ->
        val karoo = ReplayedKarooSystem(app)
        val before = app.bluetooth
        app.bluetooth = BluetoothClaim(karoo, SystemClock::elapsedRealtime)
        try {
            val a = start("contact")
            see("Kontakt gut", 40_000)
            strap.loseLink(120_000)
            see("Kein Signal", 30_000)
            assertEquals(app.getColor(R.color.rec), textColor(a, "Kein Signal"), "a lost signal is red")

            app.testBluetoothOff = true
            app.bluetooth.lost()
            see("Bluetooth wird eingeschaltet"); shot("B50-contact-bluetooth-coming")
            assertEquals(app.getColor(R.color.ink), textColor(a, "Bluetooth wird eingeschaltet"), "waiting is not an error")

            see("Bluetooth ist aus", 30_000); shot("B51-contact-bluetooth-off")
            assertEquals(app.getColor(R.color.warn), textColor(a, "Bluetooth ist aus"))
            see("starte den Karoo neu")

            app.testDenied = true
            see("Bluetooth-Recht fehlt"); shot("B52-contact-permission")
            assertEquals(app.getColor(R.color.warn), textColor(a, "Bluetooth-Recht fehlt"))
            see("Recht geben")

            app.testDenied = false
            karoo.switchOn()
            see("Kein Signal") // the page goes on by itself
            finish(a)
        } finally {
            app.testBluetoothOff = false
            app.testDenied = false
            app.bluetooth = before
        }
    }

    /** The colour of the line that shows [text]; a screen reader does not tell it. */
    private fun textColor(a: Activity, text: String): Int {
        fun find(v: View): TextView? = when {
            v is TextView && text in v.text -> v
            v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        var color = 0
        instr.runOnMainSync { color = find(a.window.decorView)!!.currentTextColor }
        return color
    }

    @Test fun b_settings() {
        val a = start("settings")
        see("Start der Aufzeichnung"); shot("B07-settings")
        tap("Von Hand")
        await("started by hand") { app.prefs.startMode == StartMode.MANUAL }
        see("◉ Von Hand")
        assertTrue(!app.prefs.curveInField, "the curve in the field is off until switched on")
        tap("Kurve im großen Feld")
        await("curve switched on") { app.prefs.curveInField }
        scrollDown(); shot("B38-settings-below")
        tap("Lizenzen und Quellen"); see("GNU Affero"); shot("B39-licenses")
        see("SIL OPEN FONT LICENSE")
        finish(a)
    }

    /** The data field in every state: real engine (clock set by hand), real RemoteViews. */
    @Test fun c_fieldStates() {
        val host = field()
        var now = 1_797_429_600_000L
        var free = 24_600_000_000L
        var noise = 15.0
        var outages: List<LongRange> = emptyList()
        var settings = Settings()
        fun engine(): EkgEngine {
            app.recordings.listFiles()?.forEach { it.delete() }
            return EkgEngine(app.recordings, { now }, { settings },
                { SimulatedStrap(EcgSimulator(3, bpm = 72, noiseUv = noise), outages) }, { free }, { "Beispieldaten" })
        }
        fun EkgEngine.run(s: Int) = repeat(s * 2) { now += 500; tick() }
        fun show(e: EkgEngine, name: String, kind: FieldKind, big: Boolean, curve: Boolean = false) {
            val f = e.field()
            assertEquals(kind, f.kind, name)
            val density = host.resources.displayMetrics.density
            val strip = if (curve) FieldStrip(e.recentStrip(3 * RATE), 480, 400 - (94 * density).toInt(), density) else null
            instr.runOnMainSync { host.showField(FieldView.render(host, f, big, demo = true, strip = strip), big) }
            shot(name)
            assertNothingClipped(host, name)
        }

        engine().let {
            it.run(3)
            show(it, "B08-field-off", FieldKind.OFF, false)
            show(it, "B08-field-off-big", FieldKind.OFF, true)
        }
        engine().let { it.rideState(Ride.RECORDING); it.run(3); show(it, "B09-field-checking", FieldKind.CHECKING, false) }
        engine().let {
            it.rideState(Ride.RECORDING); it.run(2530); show(it, "B10-field-running", FieldKind.RUNNING, false)
            it.stopTap(); show(it, "B12-field-stop-once", FieldKind.STOP_ARMED, false)
            it.stopTap(); show(it, "B13-field-stopped", FieldKind.STOPPED, false)
            show(it, "B13-field-stopped-big", FieldKind.STOPPED, true)
        }
        engine().let {
            it.rideState(Ride.RECORDING); it.run(3941); it.marker(MarkerSource.FIELD_TAP); it.run(1)
            show(it, "B14-field-curve", FieldKind.RUNNING, true, curve = true)
            it.run(381)
            show(it, "B14-field-values", FieldKind.RUNNING, true)
            it.stopTap(); show(it, "B12-field-stop-once-big", FieldKind.STOP_ARMED, true, curve = true)
            it.run(6)
            it.rideState(Ride.PAUSED_AUTO); it.run(20)
            show(it, "B15-field-auto-pause", FieldKind.AUTO_PAUSE, false)
            show(it, "B15-field-auto-pause-big", FieldKind.AUTO_PAUSE, true)
        }
        settings = Settings(stopOnManualPause = true)
        engine().let {
            it.rideState(Ride.RECORDING); it.run(60); it.rideState(Ride.PAUSED_MANUAL); it.run(5)
            show(it, "B19-field-manual-pause", FieldKind.MANUAL_PAUSE, false)
        }
        settings = Settings()
        outages = listOf(60_000L..600_000L)
        engine().let {
            it.rideState(Ride.RECORDING); it.run(72)
            show(it, "B11-field-strap-lost", FieldKind.STRAP_LOST, false)
            show(it, "B11-field-strap-lost-big", FieldKind.STRAP_LOST, true)
        }
        outages = listOf(60_000L..61_000L)
        engine().let {
            it.rideState(Ride.RECORDING); it.run(63)
            show(it, "B14-field-curve-gap", FieldKind.RUNNING, true, curve = true)
        }
        outages = emptyList()
        noise = 600.0
        engine().let {
            it.rideState(Ride.RECORDING); it.run(20)
            show(it, "B16-field-poor", FieldKind.POOR, false)
            show(it, "B16-field-poor-big", FieldKind.POOR, true, curve = true)
        }
        noise = 15.0
        free = 480_000_000L
        engine().let {
            it.rideState(Ride.RECORDING); it.run(30)
            show(it, "B17-field-storage", FieldKind.RUNNING, false)
            show(it, "B17-field-storage-big", FieldKind.RUNNING, true)
        }
        free = 24_600_000_000L
        outages = listOf(20_000L..7_200_000L)
        engine().let {
            it.rideState(Ride.RECORDING); it.run(40); it.rideState(Ride.PAUSED_MANUAL); it.run(31 * 60)
            show(it, "B48-field-resting", FieldKind.RESTING, false)
            show(it, "B48-field-resting-big", FieldKind.RESTING, true)
        }
        app.recordings.listFiles()?.forEach { it.delete() }
        EkgEngine(app.recordings, { now }, { settings }, { SimulatedStrap(EcgSimulator(3), emptyList()) }, { free },
            { "Beispieldaten" }, strapChosen = { false }).let {
            show(it, "B50-field-no-strap-both", FieldKind.OFF, false)
            show(it, "B50-field-no-strap-big", FieldKind.OFF, true)
        }
        finish(host)
    }

    /** No key and no line may leave the field, be squeezed or cut off with an ellipsis. */
    private fun assertNothingClipped(host: Activity, name: String) = instr.runOnMainSync {
        val root = host.findViewById<ViewGroup>(R.id.field_root)
        val density = host.resources.displayMetrics.density
        fun check(v: View) {
            if (v.visibility != View.VISIBLE) return
            val r = Rect(0, 0, v.width, v.height)
            root.offsetDescendantRectToMyCoords(v, r)
            if (v is TextView) {
                assertTrue(r.right <= root.width && r.bottom <= root.height && v.height >= v.layout.height, "$name: “${v.text}” is cut off ($r)")
                assertTrue((0 until v.layout.lineCount).all { v.layout.getEllipsisCount(it) == 0 }, "$name: “${v.text}” is shortened")
            }
            if (v.id in KEYS) assertTrue(r.bottom <= root.height && v.height >= (38 * density).toInt(), "$name: key is cut off ($r in ${root.height})")
            if (v is ViewGroup) for (i in 0 until v.childCount) check(v.getChildAt(i))
        }
        check(root)
    }

    /** Keys in the field: real taps on the RemoteViews, through the receiver into the file. */
    @Test fun d_fieldKeysIntoTheFile() {
        val host = field()
        fun press(id: Int) {
            instr.runOnMainSync {
                host.showField(FieldView.render(host, app.engine.field(), big = false, demo = true), false)
                assertTrue(host.findViewById<View>(id).performClick())
            }
            Thread.sleep(800)
        }
        press(R.id.start)
        await("recording runs") { app.engine.activeId != null }
        Thread.sleep(7000)
        press(R.id.marker)
        press(R.id.stop)
        assertEquals(FieldKind.STOP_ARMED, app.engine.field().kind)
        press(R.id.stop_confirm)
        assertEquals(FieldKind.STOPPED, app.engine.field().kind)
        press(R.id.resume)
        await("goes on") { app.engine.field().kind != FieldKind.STOPPED }
        app.rideState(Ride.RECORDING); app.rideState(Ride.IDLE) // end of the ride
        val s = app.engine.store.list().single()
        assertEquals(RecordingState.COMPLETE, s.state)
        assertEquals(1, s.markerCount)
        assertEquals("Beispieldaten", s.strap)
        assertTrue(s.durationSec > 5, "${s.durationSec}")
        finish(host)
    }

    @Test fun e_curvePage() {
        app.act("start")
        Thread.sleep(12_000)
        val a = start("curve")
        see("schließt in"); see("Kontakt gut")
        tap("Marker"); see("1 Marker"); shot("B18-curve")
        tap("STOPP"); see("Ja, stoppen"); shot("B18-curve-stop-once")
        see("■ STOPP") // without a second tap it goes on
        assertTrue(app.engine.activeId != null)
        await("closes by itself", 15_000) { a.isFinishing || a.isDestroyed }
        app.rideState(Ride.RECORDING); app.rideState(Ride.IDLE)
    }

    @Test fun f_listDetailExportDelete() {
        var a = start("list")
        see("Noch keine Aufzeichnung"); shot("B20-list-empty")
        tap("Gurt wählen"); see("Ohne Gurt ausprobieren")
        finish(a)

        val now = System.currentTimeMillis()
        record(now - 9 * day, 2902, end = false) // crash: rescued at the start
        app.engine.store.recoverAll()
        record(now - 3 * day, 1810, outages = listOf(100_000L..102_000L, 600_000L..641_000L), markers = 6)
        record(now - day, 4325, markers = 3)
        app.delayMs = 3000
        a = start("list")
        see("werden gelesen"); shot("B21-list-loading")
        assertEquals(3, strips(a).size, "one blank strip for each recording")
        app.delayMs = 0
        val blank = stripHeight(a)
        see("3 Aufzeichnungen"); shot("B19-list")
        assertEquals(blank, stripHeight(a), "nothing jumps when the recordings are there")
        val newest = app.engine.store.list().first()

        // the strip: starts at the first marker, turns with the keys and the finger
        tap("▲ Lücken"); see("ungefiltert"); see("Marker 4"); shot("B22-detail")
        assertTrue(nodes("Marker 5").isEmpty())
        see("4:15 – 4:21")
        tap("Weiter ›"); see("4:21 – 4:27")
        swipe(100, 200, 340, 200) // three seconds back
        see("4:18 – 4:24")
        tap("Marker 2"); see("8:34 – 8:40")
        tap("Aufzeichnungen")

        tap("✓ komplett"); see("Exportieren"); scrollDown(); see("Größe"); shot("B22-detail-below")
        tap("Aufzeichnung löschen …"); see("unwiederbringlich"); shot("B23-delete-question")
        tap("Abbrechen")
        assertEquals(3, app.engine.store.list().size)

        app.delayMs = 4000
        tap("Exportieren"); see("Export läuft"); shot("B24-export-running")
        val percent = nodes("% fertig").single().text.toString().substringBefore(' ').toInt()
        await("the export moves on") { (nodes("% fertig").firstOrNull()?.text?.toString()?.substringBefore(' ')?.toInt() ?: 100) > percent }
        see("Exportiert"); shot("B25-export-done")
        app.delayMs = 0
        val files = exportDir.listFiles()!!.sortedBy { it.name }
        assertEquals(4, files.size, files.joinToString { it.name })
        val sums = files.single { it.name.endsWith(".sha256") }.readLines().filter { it.isNotBlank() }
        assertEquals(3, sums.size)
        for (line in sums) {
            val (hex, name) = line.split(Regex("\\s+"), limit = 2)
            val real = MessageDigest.getInstance("SHA-256").digest(File(exportDir, name.removePrefix("*")).readBytes())
            assertEquals(hex, real.joinToString("") { "%02x".format(it) }, name)
        }

        // failure: in the place of the file there is a directory
        val edf = files.single { it.name.endsWith(".edf") }
        files.forEach { it.delete() }
        assertTrue(File(edf, "x").mkdirs())
        tap("Fertig")
        see("✓ komplett · exportiert"); shot("B26-list-exported")
        tap("✓ komplett"); tap("Exportieren")
        see("Export gescheitert"); shot("B27-export-failed")
        edf.deleteRecursively()

        tap("Zurück")
        tap("Aufzeichnung löschen …"); see("Schon exportiert"); shot("B23-delete-exported")
        tap("Aufzeichnung löschen")
        see("2 Aufzeichnungen")
        assertTrue(app.engine.store.list().none { it.id == newest.id })
        finish(a)
    }

    /** Real HTTP against a server in the test process: newer version, up to date, not reachable (like a private repository), off. */
    @Test fun g_updates() {
        val next = BuildConfig.VERSION_CODE + 1
        var code = next
        var status = "200 OK"
        var asked = 0
        var head = ""
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { c ->
                    val input = c.getInputStream().bufferedReader()
                    head = generateSequence { input.readLine().takeIf { !it.isNullOrEmpty() } }.joinToString("\n")
                    asked++
                    val body = """{"label":"EKG","packageName":"de.ekgkaroo","latestApkUrl":"http://127.0.0.1/ekg.apk",
                        "latestVersion":"0.$code","latestVersionCode":$code,"releaseNotes":"Beispiel-Hinweis aus dem Test."}"""
                        .toByteArray()
                    c.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                }
            }
        }
        app.updates.source = "http://127.0.0.1:${server.localPort}/manifest.json"
        app.prefs.manifestAt = 0
        var a = start("list") // the app looks by itself
        see("Neue Version 0.$next verfügbar"); shot("B30-list-update")
        assertTrue(head.startsWith("GET /manifest.json ") && "User-Agent: EKG\n" in head + "\n", head)
        tap("Neue Version 0.$next verfügbar"); see("Installiert: ${BuildConfig.VERSION_NAME}"); shot("B29-update-available")
        code = BuildConfig.VERSION_CODE
        tap("Jetzt suchen"); see("neueste Version"); scrollDown(); shot("B33-up-to-date")
        status = "404 Not Found"
        tap("Jetzt suchen"); see("nicht erreichbar"); scrollDown(); shot("B34-not-reachable")
        finish(a)

        // not reachable is nothing to worry about on the list, and nothing is asked again and again
        val before = asked
        a = start("list"); see("Noch keine Aufzeichnung")
        assertTrue(nodes("erreichbar").isEmpty())
        finish(a)
        a = start("settings")
        tap("Nach neuen Versionen suchen")
        await("switched off") { !app.prefs.searchUpdates }
        app.updates.check(force = true)
        Thread.sleep(1000)
        assertEquals(before, asked)
        server.close()
        finish(a)
    }

    /** The launcher icon as the system loads it: the dot strip with one orange dot, in the colours of the theme. */
    @Test fun i_appIcon() {
        val icon = app.packageManager.getApplicationIcon(app.packageName) as AdaptiveIconDrawable
        val bmp = Bitmap.createBitmap(1080, 1080, Bitmap.Config.ARGB_8888) // ten pixels per unit of the drawing
        val canvas = Canvas(bmp)
        for (layer in listOf(icon.background, icon.foreground)) { layer.setBounds(0, 0, 1080, 1080); layer.draw(canvas) }
        File(shots, "icon-$theme.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shell("input keyevent KEYCODE_HOME"); Thread.sleep(2000)
        swipe(240, 700, 240, 100); see("EKG"); shot("icon-launcher") // the app list of the emulator's launcher
        val (ground, off, on) = if (theme == "dark") Triple("#111214", "#2C2E32", "#F3F3F1") else Triple("#E3E5E9", "#C6C9CF", "#17181A")
        fun colorAt(x: Int, y: Int) = String.format("#%06X", bmp.getPixel(x, y) and 0xFFFFFF)
        assertEquals(ground, colorAt(100, 100), "ground")
        assertEquals(off, colorAt(307, 307), "unlit dot")
        assertEquals(on, colorAt(307, 618), "lit dot")
        assertEquals("#FF6A1A", colorAt(514, 359), "tip of the peak")
        assertEquals(255, Color.alpha(bmp.getPixel(0, 0)), "the ground fills the layer")
    }

    /**
     * A whole ride with an H10: choose it, check the contact, record while the Karoo shows the field, lose the strap, switch
     * the screen off, set a marker, end the ride, look at it, export, compare. Only the radio is replayed, everything behind it is real.
     */
    @Test fun h_rideWithH10() {
        val strap = ReplayedH10(app)
        val real = app.h10At
        app.h10At = { strap.strap }
        try { rideWith(strap) } finally { app.h10At = real; app.prefs.strapAddress = null; app.rideState(Ride.IDLE) }
    }

    private fun rideWith(strap: ReplayedH10) {
        for (p in listOf("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT")) shell("pm grant ${app.packageName} android.permission.$p")
        app.testStraps = mapOf("00:11:22:33:44:55" to "Polar H10 7A3F2B21")
        var a = start("strap")
        see("Polar H10 7A3F2B21"); tap("Verbinden")
        see("Herzschläge erkannt"); shot("B40-h10-contact")
        strap.loseLink(8000)
        see("Kein Signal"); shot("B47-h10-contact-lost")
        see("Herzschläge erkannt", 60_000)
        finish(a)

        app.prefs.curveInField = true
        val host = field()
        val karoo = KarooHost(app) { views -> instr.runOnMainSync { host.showField(views, true) } }
        karoo.show(big = true)
        see("Polar H10 bereit"); shot("B41-h10-ready")
        app.rideState(Ride.RECORDING)
        see("Kontakt gut", 30_000)
        Thread.sleep(8000)
        karoo.press("marker")
        await("marker set") { app.engine.field().markerText.startsWith("1 Marker") }
        val tapped = app.engine.field().markerText.substringAfter("letzter bei ")
        // the Karoo takes about one drawing per second, so the marker may only be on the next one
        val drawn = karoo.updates
        await("curve with the marker") { karoo.updates > drawn }
        shot("B42-h10-ride-curve")

        // without the curve nothing is drawn as long as nothing changes; the clock runs by itself
        app.prefs.curveInField = false
        await("values instead of the curve") { nodes("Gurt-Akku").isNotEmpty() }
        shot("B42-h10-ride-values")
        Thread.sleep(1500)
        val still = karoo.updates
        val clock = nodes("0:00:").firstOrNull()?.text ?: nodes("0:0").first().text
        Thread.sleep(20_000)
        assertTrue(karoo.updates - still <= 1, "${karoo.updates - still} drawings in 20 s without a change")
        assertTrue(nodes("0:0").first().text != clock, "the clock stands still")

        strap.loseLink(8000)
        see("Kein Signal vom Gurt"); shot("B43-h10-strap-lost")
        await("strap is back", 40_000) { app.engine.field().kind == FieldKind.RUNNING }

        // screen off: goes on recording, draws nothing
        app.prefs.curveInField = true
        shell("input keyevent KEYCODE_SLEEP")
        await("screen off") { !app.screenOn }
        Thread.sleep(1500)
        val before = karoo.updates
        val sent = strap.sent
        Thread.sleep(15_000)
        assertEquals(before, karoo.updates, "nothing is drawn while the screen is dark")
        assertTrue(strap.sent > sent + 1500, "the strap keeps sending")
        shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard")
        await("field is fresh again") { karoo.updates > before }
        assertEquals(1, app.engine.field().gapText.substringBefore(' ').toInt(), "only the one real gap")

        val rideClock = app.engine.field().elapsedMs!! / 1000.0
        app.rideState(Ride.IDLE)
        karoo.close()
        finish(host)
        val s = app.engine.store.list().single()
        assertEquals("Polar H10", s.strap)
        assertEquals(RecordingState.COMPLETE, s.state)
        assertEquals(1, s.markerCount)
        assertTrue(s.gapSeconds in 8.0..25.0, "gap ${s.gapSeconds} s") // out of range for 8 s, then up to 8 s until the next attempt

        a = start("list")
        see("Polar H10"); shot("B44-h10-list")
        assertEquals(rideClock, s.durationSec, 1.5, "as long as the clock in the field said")
        tap("Polar H10"); see("ungefiltert"); see("Marker 1"); see("$tapped ›"); shot("B45-h10-detail")
        val c = app.engine.store.detail(s.id).contents!!
        assertEquals(c.seconds(c.markers.single()), c.seconds(c.markers.single().sampleIndex), 0.7, "the strip around the marker has its time")
        tap("Exportieren"); see("Exportiert"); shot("B46-h10-exported")
        val csv = exportDir.listFiles()!!.single { it.name.endsWith("_H10.csv") }
        val rows = csv.readLines().drop(1)
        assertTrue(rows.size > strap.received * 0.95, "${rows.size} of ${strap.received} values in the export")
        val marker = exportDir.listFiles()!!.single { it.name.endsWith(".ereignisse.csv") }.readLines().single { it.startsWith("marker,") }
        assertEquals(tapped, Format.short(marker.split(',')[2].toDouble()), "the same time in field, recording and export")
        finish(a)
        await("the strap may sleep", 90_000) { strap.closed && !app.ticking }
    }

    /** Strap taken off during a pause: after half an hour search and processor rest, riding on brings both back. */
    @Test fun j_pauseWithoutStrap() = withH10 { strap ->
        val host = field()
        val karoo = KarooHost(app) { views -> instr.runOnMainSync { host.showField(views, true) } }
        karoo.show(big = true)
        app.rideState(Ride.RECORDING)
        see("Kontakt gut", 30_000)
        val id = app.engine.activeId
        app.rideState(Ride.PAUSED_MANUAL)
        val linkedBy = strap.opens.size
        strap.loseLink(3_600_000)
        see("Kein Signal vom Gurt", 30_000)
        // the two minutes start with the first search, not before
        await("searching") { strap.opens.size > linkedBy }
        assertTrue(awake(), "still searching, so awake")
        app.testTimePassedMs = 3 * 60_000L
        await("low power search") { strap.opens.lastOrNull() == true }
        assertTrue(!app.engine.resting)
        app.testTimePassedMs = 34 * 60_000L
        see("Gurt fehlt, Suche ruht", 30_000); shot("B48-h10-resting")
        await("the processor may sleep") { !awake() }
        val asked = strap.opens.size
        Thread.sleep(20_000)
        assertEquals(asked, strap.opens.size, "nothing searches")
        assertEquals(id, app.engine.activeId)

        strap.back()
        app.rideState(Ride.RECORDING)
        see("Kontakt gut", 40_000); shot("B49-h10-goes-on")
        assertTrue(awake())
        assertEquals(false, strap.opens[asked], "searched directly")
        app.rideState(Ride.IDLE)
        karoo.close(); finish(host)
        val s = app.engine.store.list().single()
        assertEquals(RecordingState.COMPLETE, s.state)
        assertEquals(id, s.id)
        val c = app.engine.store.detail(s.id).contents!!
        assertEquals(1, c.gaps.size, "one honest gap")
        assertTrue(c.samples.first().firstIndex < c.gaps.single().afterIndex, "values before the rest")
        assertTrue(c.samples.last().firstIndex >= c.gaps.single().nextIndex, "values after it")
    }

    /** A ride without a chosen strap records nothing and says so. */
    @Test fun k_rideWithoutStrap() {
        await("processor free after the last recording", 70_000) { !awake() }
        val host = field()
        val karoo = KarooHost(app) { views -> instr.runOnMainSync { host.showField(views, false) } }
        karoo.show(big = false)
        app.rideState(Ride.RECORDING)
        see("Kein Gurt gewählt"); shot("B50-field-no-strap")
        assertNothingClipped(host, "B50-field-no-strap")
        assertTrue(app.engine.activeId == null)
        assertTrue(!awake())
        val list = start("list"); see("erst, wenn ein Gurt gewählt ist"); shot("B51-list-no-strap")
        finish(list)
        app.rideState(Ride.IDLE)
        karoo.close(); finish(host)
        assertEquals(emptyList(), app.engine.store.list())
    }

    /** After the end the strap stays linked for a minute; the processor stays awake until it has been told to stop. */
    @Test fun l_awakeUntilTheStrapIsLetGo() = withH10 { strap ->
        app.rideState(Ride.RECORDING)
        await("recording with the strap", 30_000) { app.engine.linked() && app.engine.activeId != null }
        app.rideState(Ride.IDLE)
        Thread.sleep(5_000)
        assertTrue(!strap.closed && awake(), "linked and awake")
        await("strap released", 90_000) { strap.closed && !app.ticking }
        await("processor free again", 10_000) { !awake() }
    }

    private fun withH10(test: (ReplayedH10) -> Unit) {
        for (p in listOf("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT")) shell("pm grant ${app.packageName} android.permission.$p")
        val strap = ReplayedH10(app)
        val real = app.h10At
        app.h10At = { strap.strap }
        app.prefs.strapAddress = "00:11:22:33:44:5${serial++ % 10}" // a fresh address, so the app builds a fresh adapter
        app.engine.applySettings()
        try { test(strap) } finally {
            app.rideState(Ride.IDLE)
            app.removeViewers() // a failed test leaves its field behind
            app.h10At = real; app.prefs.strapAddress = null; app.testTimePassedMs = 0
        }
    }

    private companion object {
        var serial = 0
        val KEYS = setOf(R.id.start, R.id.stop, R.id.stop_confirm, R.id.marker, R.id.resume)
    }
}
