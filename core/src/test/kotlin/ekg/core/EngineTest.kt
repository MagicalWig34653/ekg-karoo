package ekg.core

import java.io.File
import java.time.ZoneOffset
import kotlin.test.*

/** The flow as the Karoo extension runs it: ride states in, field content out (simulator as the strap). */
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

    @Test fun `without a ride the field is off and offers START, nothing is saved`() {
        val e = engine(); e.run(20)
        val f = e.field()
        assertEquals(FieldKind.OFF, f.kind)
        assertEquals("EKG · aus", f.title)
        assertEquals(listOf(FieldAction.START), f.actions)
        assertEquals(emptyList(), e.store.list())
    }

    @Test fun `start with the ride, first 10 s of contact check, then good`() {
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

    @Test fun `auto-pause keeps recording, the end of the ride closes`() {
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

    @Test fun `STOP twice, resume recording into the same file`() {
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

    @Test fun `a lost strap shows attempt and gap, nothing is made up`() {
        outages = listOf(20_000L..60_000L)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(32)
        val f = e.field()
        assertEquals(FieldKind.STRAP_LOST, f.kind)
        assertEquals("REC läuft weiter", f.title)
        assertEquals("Kein Signal vom Gurt, schon 12 s.", f.headline)
        assertNull(f.contact)
        assertTrue(f.detail!!.contains("Neu verbinden"), f.detail)
        assertEquals("1 (läuft, 12 s)", f.gapText)
    }

    @Test fun `poor contact after the check`() {
        noise = 600.0
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        assertEquals(FieldKind.POOR, e.field().kind)
        assertEquals("Gurt anfeuchten, Sitz prüfen", e.field().detail)
    }

    @Test fun `low storage is reported once, OK removes the notice, recording goes on`() {
        free = 480_000_000L
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        assertEquals("Nur noch 480 MB frei.", e.field().storageWarning)
        e.dismissStorage(); e.run(10)
        assertNull(e.field().storageWarning)
        assertEquals(FieldKind.RUNNING, e.field().kind)
    }

    @Test fun `markers are counted with the time of the last one`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(65)
        assertTrue(e.marker(MarkerSource.FIELD_TAP))
        assertEquals("1 Marker · letzter bei 1:05", e.field().markerText)
    }

    @Test fun `gaps, markers and the saving interval are values, not only sentences`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(3)
        assertNull(e.field().savedIntervalSec) // nothing on the disk yet
        e.run(62)
        e.field().let {
            assertEquals(5, it.savedIntervalSec)
            assertEquals(0, it.gapCount)
            assertEquals(0, it.markerCount)
            assertNull(it.lastMarkerSec)
        }
        assertTrue(e.marker(MarkerSource.FIELD_TAP))
        assertEquals(1, e.field().markerCount)
        assertEquals(65.0, e.field().lastMarkerSec!!, 1.0)
    }

    @Test fun `a running outage counts as a gap and saves nothing`() {
        outages = listOf(20_000L..60_000L)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(32)
        assertEquals(1, e.field().gapCount)
        assertNull(e.field().savedIntervalSec)
    }

    @Test fun `manual mode - the ride start does not record, START does`() {
        settings = Settings(startMode = StartMode.MANUAL)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(5)
        assertEquals(FieldKind.OFF, e.field().kind)
        e.startManual(); e.run(5)
        assertEquals("REC 0:00:05", e.field().title)
    }

    @Test fun `a manual pause only stops with the switch on`() {
        settings = Settings(stopOnManualPause = true)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(12)
        e.rideState(Ride.PAUSED_MANUAL); e.run(10)
        assertEquals(FieldKind.MANUAL_PAUSE, e.field().kind)
        e.rideState(Ride.RECORDING); e.run(5)
        assertEquals(FieldKind.RUNNING, e.field().kind)
        assertEquals("1 (0:10)", e.field().gapText)
    }

    @Test fun `open files are recovered at startup`() {
        val a = engine(); a.rideState(Ride.RECORDING); a.run(20) // the process dies here
        val b = engine()
        assertEquals(RecordingState.RECOVERED, b.store.list().single().state)
    }

    @Test fun `checking contact without recording delivers values and heartbeats`() {
        val e = engine(); e.run(15)
        assertEquals(ContactState.GOOD, e.contactState())
        assertEquals(10, countBeats(e.recentSamples(10), 130), "60 beats per minute in 10 s")
        assertEquals(emptyList(), e.store.list())
    }

    @Test fun `numbers and times as in the mockups`() {
        assertEquals("1:12:05", Format.duration(4325.0))
        assertEquals("1:05", Format.short(65.0))
        assertEquals("1,1 MB", Format.bytes(1_100_000))
        assertEquals("24,6 GB", Format.bytes(24_600_000_000))
        assertEquals("1 kB", Format.bytes(312))
        val now = 1_798_100_000_000L // 24.12.2026 08:13 UTC
        assertEquals("Heute · 07:52", Format.day(1_798_098_720_000L, now, ZoneOffset.UTC))
        assertEquals("Gestern · 07:52", Format.day(1_798_098_720_000L - 86_400_000, now, ZoneOffset.UTC))
        assertEquals("20.12. · 07:52", Format.day(1_798_098_720_000L - 4 * 86_400_000L, now, ZoneOffset.UTC))
        assertEquals("24.12.2025 · 07:52", Format.day(1_798_098_720_000L - 365 * 86_400_000L, now, ZoneOffset.UTC))
        assertEquals("0,6 von 1,3 MB", Format.part(573_440, 1_331_200))
        assertEquals("0 von 97 kB", Format.part(0, 97_400))
        assertEquals("24.12.2026", Format.date(1_798_098_720_000L, ZoneOffset.UTC))
        assertEquals("gestern 07:52", Format.moment(1_798_098_720_000L - 86_400_000, now, ZoneOffset.UTC))
        assertEquals("20.12. 07:52", Format.moment(1_798_098_720_000L - 4 * 86_400_000L, now, ZoneOffset.UTC))
        assertEquals("6.12.2026 · 14:02", Format.dateTime(1_796_565_720_000, ZoneOffset.UTC))
    }

    @Test fun `the lap button marks, automatic laps do not`() {
        for (t in listOf("manual", "MANUAL", "button", "unbekannt")) assertTrue(isManualLap(t), t)
        for (t in listOf("distance", "time", "position_lap", "session_end", "auto")) assertFalse(isManualLap(t), t)
    }

    @Test fun `when stopped it says how long resuming is still possible`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20); e.stopTap(); e.stopTap()
        assertEquals("Noch 5:00 min: gleiche Aufzeichnung.", e.field().detail)
        e.run(30)
        assertEquals("Noch 4:30 min: gleiche Aufzeichnung.", e.field().detail)
        e.run(271)
        assertEquals(FieldKind.OFF, e.field().kind)
    }

    @Test fun `the strap battery is in the field, after radio loss only the last reading`() {
        outages = listOf(20_000L..200_000L)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(15)
        assertEquals("87 %", e.field().batteryText)
        e.run(20)
        assertEquals(FieldKind.STRAP_LOST, e.field().kind)
        assertEquals("unbekannt (zuletzt 87 %)", e.field().batteryText)
    }

    @Test fun `a strap without a battery value shows unknown`() {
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
        val live = e.recentStrip(6 * 130)
        assertEquals(6 * 130, live.samples.size)
        assertEquals(listOf(130 to 1, 5 * 130 to 2), live.markers)
        e.run(3)
        assertEquals(listOf(2 * 130 to 2), e.recentStrip(6 * 130).markers)
    }

    @Test fun `a marker between two packets is on the live strip at once`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        now += 300; e.marker(MarkerSource.FIELD_TAP)
        assertEquals(listOf(6 * 130 to 1), e.recentStrip(6 * 130).markers)
        now += 200; e.tick()
        assertEquals(listOf(6 * 130 - 26 to 1), e.recentStrip(6 * 130).markers)
    }

    @Test fun `a steady ride needs no new drawing`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        val first = e.field()
        e.run(600)
        val later = e.field()
        assertNotEquals(first, later)
        assertEquals(first.withoutClocks(), later.withoutClocks())
        e.marker(MarkerSource.FIELD_TAP)
        assertNotEquals(first.withoutClocks(), e.field().withoutClocks())
    }

    @Test fun `after STOP only the clock counts down`() {
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(20)
        e.stopTap(); e.stopTap()
        val first = e.field()
        assertEquals(300_000L, first.resumeMs)
        e.run(30)
        assertEquals(270_000L, e.field().resumeMs)
        assertEquals(first.withoutClocks(), e.field().withoutClocks())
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

    private var chosen = true
    private fun engineWithChoice() = EkgEngine(dir, { now }, { settings }, { SimulatedStrap(EcgSimulator(7), outages) },
        { free }, { if (chosen) "Polar H10" else "Beispieldaten" }, strapChosen = { chosen })

    @Test fun `without a chosen strap the ride records nothing and the field says why`() {
        chosen = false
        val e = engineWithChoice()
        e.rideState(Ride.RECORDING); e.run(20)
        assertNull(e.activeId)
        assertFalse(e.waiting)
        assertEquals(emptyList(), e.store.list())
        val f = e.field()
        assertEquals(FieldKind.OFF, f.kind)
        assertEquals("Kein Gurt gewählt", f.headline)
        assertEquals("Gurt in der App wählen, sonst Beispieldaten.", f.detail)
    }

    @Test fun `sample data is recorded only when started by hand`() {
        chosen = false
        val e = engineWithChoice()
        e.startManual(); e.run(12)
        assertNotNull(e.activeId)
    }

    @Test fun `a strap chosen during the ride starts the recording with it`() {
        chosen = false
        val e = engineWithChoice()
        e.rideState(Ride.RECORDING); e.run(5)
        chosen = true
        e.applySettings(); e.run(12)
        assertNotNull(e.activeId)
        e.rideState(Ride.IDLE)
        assertEquals("Polar H10", e.store.list().single().strap)
    }

    @Test fun `further attempts to reconnect do not draw the field again`() {
        outages = listOf(20_000L..400_000L)
        val e = engine()
        e.rideState(Ride.RECORDING); e.run(205) // missing for a good three minutes
        val first = e.field().withoutClocks()
        e.run(45) // three more attempts, still the same minute
        assertEquals(first, e.field().withoutClocks())
    }

    @Test fun `a strip without width is empty`() {
        val e = engine(); e.run(5)
        assertEquals(0, e.recentStrip(-20).samples.size)
        assertEquals(0, e.recentStrip(0).samples.size)
    }
}
