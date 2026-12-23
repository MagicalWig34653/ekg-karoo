package ekg.core

import java.io.File
import java.time.ZoneOffset
import kotlin.test.*

/** Ablauf, wie ihn die Karoo-Erweiterung fährt: Fahrtzustände rein, Feldinhalt raus (Simulator als Gurt). */
class EngineTest {
    private var now = 1_796_799_600_000L
    private var free = 8_000_000_000L
    private var settings = Settings()
    private var outages: List<LongRange> = emptyList()
    private var noise = 15.0
    private val dir = File.createTempFile("ekgengine", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    private fun engine() = EkgEngine(dir, { now }, { settings }, { SimulatedStrap(EcgSimulator(7, noiseUv = noise), outages) },
        { free }, { "Beispielgurt" })

    private fun EkgEngine.run(seconds: Int) = repeat(seconds * 2) { now += 500; tick() }

    @Test fun `ohne Fahrt ist das Feld aus und bietet START, nichts wird gespeichert`() {
        val e = engine(); e.run(20)
        val f = e.field()
        assertEquals(FieldKind.OFF, f.kind)
        assertEquals("EKG · aus", f.title)
        assertEquals(listOf(FieldAction.START), f.actions)
        assertEquals(emptyList(), e.store.list())
    }

    @Test fun `Start mit der Fahrt, erst 10 s Kontaktpruefung, dann gut`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(3)
        assertEquals(FieldKind.CHECKING, e.field().kind)
        assertEquals("REC 0:00:03", e.field().title)
        assertEquals("Kontakt wird geprüft … noch 7 s", e.field().headline)
        e.run(12)
        val f = e.field()
        assertEquals(FieldKind.RUNNING, f.kind)
        assertEquals(ContactState.GOOD, f.contact)
        assertEquals("Kontakt gut", f.headline)
        assertTrue(f.savedText!!.startsWith("gesichert vor "), f.savedText)
        assertEquals("keine", f.gapText)
        assertEquals(listOf(FieldAction.STOP, FieldAction.MARKER), f.actions)
    }

    @Test fun `Auto-Pause laeuft weiter, Ende der Fahrt schliesst`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(12)
        e.rideState(Ride.PAUSED_AUTO); e.run(30)
        assertEquals(FieldKind.AUTO_PAUSE, e.field().kind)
        e.rideState(Ride.IDLE)
        assertEquals(FieldKind.OFF, e.field().kind)
        val s = e.store.list().single()
        assertEquals(RecordingState.COMPLETE, s.state)
        assertEquals(42.0, s.durationSec, 1.0)
        assertEquals(0.0, s.gapSeconds)
    }

    @Test fun `STOPP zweimal, Weiter aufzeichnen in derselben Datei`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        e.stopTap()
        assertEquals(FieldKind.STOP_ARMED, e.field().kind)
        assertEquals("Wirklich stoppen? Noch 5 s.", e.field().headline)
        e.stopTap()
        assertEquals(FieldKind.STOPPED, e.field().kind)
        assertEquals("0:00:20 gespeichert", e.field().headline)
        assertEquals(listOf(FieldAction.RESUME), e.field().actions)
        e.run(30); e.resumeRecording(); e.run(10)
        assertEquals(FieldKind.RUNNING, e.field().kind)
        assertEquals("1 (0:30)", e.field().gapText)
        e.rideState(Ride.IDLE)
        assertEquals(1, e.store.list().size)
    }

    @Test fun `Gurt weg zeigt Versuch und Luecke, nichts wird erfunden`() {
        outages = listOf(20_000L..60_000L)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(32)
        val f = e.field()
        assertEquals(FieldKind.STRAP_LOST, f.kind)
        assertEquals("REC läuft weiter", f.title)
        assertEquals("Kein Signal vom Gurt, schon 12 s.", f.headline)
        assertNull(f.contact)
        assertTrue(f.detail!!.contains("Versuch "), f.detail)
        assertEquals("1 (läuft, 12 s)", f.gapText)
    }

    @Test fun `schlechter Kontakt nach dem Pruefen`() {
        noise = 600.0
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        assertEquals(FieldKind.POOR, e.field().kind)
        assertEquals("Gurt anfeuchten, Sitz prüfen", e.field().detail)
    }

    @Test fun `Speicher knapp einmal melden, OK nimmt die Meldung weg, Aufzeichnung laeuft`() {
        free = 480_000_000L
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        assertEquals("Nur noch 480 MB frei.", e.field().storageWarning)
        e.dismissStorage(); e.run(10)
        assertNull(e.field().storageWarning)
        assertEquals(FieldKind.RUNNING, e.field().kind)
    }

    @Test fun `Marker zaehlen mit Zeit des letzten`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(65)
        assertTrue(e.marker(MarkerSource.FIELD_TAP))
        assertEquals("1 Marker · letzter bei 1:05", e.field().markerText)
    }

    @Test fun `Von Hand - Fahrtstart zeichnet nicht auf, START schon`() {
        settings = Settings(startMode = StartMode.MANUAL)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(5)
        assertEquals(FieldKind.OFF, e.field().kind)
        e.startManual(); e.run(5)
        assertEquals("REC 0:00:05", e.field().title)
    }

    @Test fun `Pause von Hand haelt nur mit Schalter an`() {
        settings = Settings(stopOnManualPause = true)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(12)
        e.rideState(Ride.PAUSED_MANUAL); e.run(10)
        assertEquals(FieldKind.MANUAL_PAUSE, e.field().kind)
        e.rideState(Ride.RECORDING); e.run(5)
        assertEquals(FieldKind.RUNNING, e.field().kind)
        assertEquals("1 (0:10)", e.field().gapText)
    }

    @Test fun `beim Start werden offene Dateien gerettet`() {
        val a = engine(); a.rideState(Ride.RECORDING); a.run(20) // Prozess stirbt hier
        val b = engine()
        assertEquals(RecordingState.RECOVERED, b.store.list().single().state)
    }

    @Test fun `Kontakt pruefen ohne Aufzeichnung liefert Werte und Herzschlaege`() {
        val e = engine(); e.run(15)
        assertEquals(ContactState.GOOD, e.contactState())
        assertEquals(10, countBeats(e.recentSamples(10), 130), "60 Schläge je Minute in 10 s")
        assertEquals(emptyList(), e.store.list())
    }

    @Test fun `Zahlen und Zeiten wie in den Mockups`() {
        assertEquals("1:12:05", Format.duration(4325.0))
        assertEquals("1:05", Format.short(65.0))
        assertEquals("1,1 MB", Format.bytes(1_100_000))
        assertEquals("24,6 GB", Format.bytes(24_600_000_000))
        assertEquals("1 kB", Format.bytes(312))
        assertEquals("6.12.2026 · 14:02", Format.dateTime(1_796_565_720_000, ZoneOffset.UTC))
    }

    @Test fun `Rundentaste markiert, automatische Runden nicht`() {
        for (t in listOf("manual", "MANUAL", "button", "unbekannt")) assertTrue(isManualLap(t), t)
        for (t in listOf("distance", "time", "position_lap", "session_end", "auto")) assertFalse(isManualLap(t), t)
    }

    @Test fun `gestoppt sagt, wie lange Weiter aufzeichnen noch geht`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20); e.stopTap(); e.stopTap()
        assertEquals("Noch 5:00 min: gleiche Aufzeichnung.", e.field().detail)
        e.run(30)
        assertEquals("Noch 4:30 min: gleiche Aufzeichnung.", e.field().detail)
        e.run(271)
        assertEquals(FieldKind.OFF, e.field().kind)
    }

    @Test fun `Gurt-Akku steht im Feld, bei Funkverlust nur der letzte Stand`() {
        outages = listOf(20_000L..200_000L)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(15)
        assertEquals("87 %", e.field().batteryText)
        e.run(20)
        assertEquals(FieldKind.STRAP_LOST, e.field().kind)
        assertEquals("unbekannt (zuletzt 87 %)", e.field().batteryText)
    }

    @Test fun `ein Gurt ohne Akkuwert zeigt unbekannt`() {
        val silent = object : StrapAdapter {
            override fun connect(nowMs: Long) = true
            override fun read(nowMs: Long, originMs: Long) = emptyList<Packet>()
        }
        val e = EkgEngine(dir, { now }, { settings }, { silent }, { free }, { "Beispielgurt" })
        e.rideState(Ride.RECORDING); e.run(15)
        assertEquals("unbekannt", e.field().batteryText)
    }

    /** What the field shows apart from the running clock. */
    private fun EkgEngine.shown() = field().copy(title = "", savedText = null, elapsedMs = null)

    @Test fun `a running recording changes nothing in the field but the clock`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        val first = e.shown()
        assertEquals("alle 5 s gesichert", first.savedSteady)
        repeat(600) { e.run(1); assertEquals(first, e.shown()) }
        assertEquals(620_000L, e.field().elapsedMs)
    }

    @Test fun `a long outage changes the field once a minute`() {
        outages = listOf(20_000L..4_000_000L)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(200)
        val texts = HashSet<Pair<String, String>>()
        repeat(300) { e.run(1); texts += e.field().let { it.headline to it.gapText } }
        assertTrue(texts.size <= 6, "$texts")
        assertEquals("Kein Signal vom Gurt, schon 8 min.", e.field().headline)
    }

    @Test fun `without a signal the field does not claim to save`() {
        outages = listOf(20_000L..60_000L)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(3)
        assertEquals("gesichert wird schon", e.field().savedSteady)
        e.run(30)
        assertNull(e.field().savedSteady)
    }

    @Test fun `the live strip leaves a gap empty instead of joining both ends`() {
        outages = listOf(20_000L..22_000L)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(26)
        val live = e.recentSamples(10)
        assertEquals(1300, live.size)
        val missing = live.count { it == JournalContents.MISSING }
        assertTrue(missing in 200..600, "$missing missing values")
        val ref = EcgSimulator(7, noiseUv = noise).next(26 * 130)
        live.forEachIndexed { i, v -> if (v != JournalContents.MISSING) assertEquals(ref[26 * 130 - 1300 + i], v) }
        assertEquals(0, countBeats(live, 130), "no beat count across a gap")
    }

    @Test fun `markers of the last seconds are on the live strip`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        e.marker(MarkerSource.FIELD_TAP); e.run(4); e.marker(MarkerSource.FIELD_TAP); e.run(1)
        val live = e.recentStrip(6)
        assertEquals(6 * 130, live.samples.size)
        assertEquals(listOf(130 to 1, 5 * 130 to 2), live.markers)
        e.run(3)
        assertEquals(listOf(2 * 130 to 2), e.recentStrip(6).markers)
    }

    @Test fun `without room the ride goes on, the recording follows as soon as there is room`() {
        val e = engine()
        dir.deleteRecursively(); dir.writeText("a file where the folder should be")
        e.rideState(Ride.RECORDING); e.run(3)
        assertNull(e.activeId)
        assertTrue(e.waiting)
        assertEquals("Speichern geht gerade nicht.", e.field().headline)
        dir.delete(); e.run(6)
        assertNotNull(e.activeId)
        assertFalse(e.waiting)
        e.run(20)
        e.rideState(Ride.IDLE)
        assertEquals(RecordingState.COMPLETE, e.store.list().single().state)
    }

    @Test fun `a ride that ends without room leaves nothing waiting`() {
        val e = engine()
        dir.deleteRecursively(); dir.writeText("a file where the folder should be")
        e.rideState(Ride.RECORDING); e.run(3)
        e.rideState(Ride.IDLE)
        dir.delete(); e.run(20)
        assertNull(e.activeId)
        assertFalse(e.waiting)
    }
}
