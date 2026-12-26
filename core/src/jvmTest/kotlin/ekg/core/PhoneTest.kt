package ekg.core

import java.io.File
import kotlin.test.*

private class FakeRadio(var available: Boolean = true, override var connecting: Boolean = false) : H10Radio {
    var opened = 0
    var closed = 0
    override fun open(): Boolean { opened++; return available }
    override fun close() { closed++ }
}

/** H10-Anbindung (ohne Bluetooth), Nachspielen als PMD-Pakete und was die iPhone-App vom Kern braucht. */
class PhoneTest {
    private var now = 1_796_799_600_000L
    private fun dir() = File.createTempFile("ekgphone", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    @Test fun `PMD Paket bauen und lesen passt zusammen`() {
        val v = shortArrayOf(0, 1200, -567, 32767, -32767)
        assertContentEquals(v, PolarPmd.parseEcg(PolarPmd.frame(v)))
    }

    @Test fun `H10 verbindet erst wenn der Gurt liefert und reicht Werte mit Zeitlage weiter`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        assertFalse(strap.connect(now))
        assertEquals(1, radio.opened)
        strap.onStreaming()
        assertTrue(strap.connect(now + 100))
        strap.onData(PolarPmd.frame(ShortArray(73) { 5 }), now + 560)
        val got = strap.read(now + 600, now)
        assertEquals(1, got.size)
        assertEquals(0, got[0].firstIndex)
        assertEquals(73, got[0].values.size)
        strap.onData(ByteArray(3), now + 700) // fremdes Paket: nichts
        assertTrue(strap.read(now + 800, now).isEmpty())
        strap.onBattery(62)
        assertEquals(62, strap.batteryPercent)
    }

    @Test fun `H10 Abbruch wird gemeldet und danach neu verbunden`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now); strap.onStreaming()
        strap.onLost()
        assertFailsWith<StrapDisconnected> { strap.read(now + 100, now) }
        assertFalse(strap.connect(now + 1100))
        assertEquals(2, radio.opened)
        assertEquals(1, radio.closed)
    }

    @Test fun `H10 ohne Antwort wird nach zehn Sekunden neu aufgebaut, ohne Bluetooth gar nicht`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now)
        strap.connect(now + 5_000)
        assertEquals(1, radio.opened)
        strap.connect(now + 11_000)
        assertEquals(2, radio.opened)
        val off = FakeRadio(available = false)
        val s2 = H10Strap(off)
        assertFalse(s2.connect(now)); assertFalse(s2.connect(now + 1000))
        assertEquals(2, off.opened) // jeder Versuch fragt neu, ob Bluetooth wieder da ist
    }

    // iPhone radio, checked against the Polar PMD specification and SDK (23.12.2026)

    private fun control(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test fun `ECG commands match the Polar specification`() {
        assertContentEquals(control(0x02, 0x00, 0x00, 0x01, 0x82, 0x00, 0x01, 0x01, 0x0E, 0x00), PolarPmd.START_ECG)
        assertContentEquals(control(0x03, 0x00), PolarPmd.STOP_ECG)
    }

    @Test fun `streaming starts with the strap's answer, not before`() {
        for (status in listOf(0, 6)) { // success, already in state
            val strap = H10Strap(FakeRadio())
            strap.connect(now)
            assertFalse(strap.streaming)
            strap.onControl(control(0xF0, 0x02, 0x00, status, 0x00))
            assertTrue(strap.streaming)
            assertTrue(strap.connect(now + 100))
        }
    }

    @Test fun `a refused start is retried instead of waiting forever`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now)
        strap.onControl(control(0xF0, 0x02, 0x00, 0x0C, 0x00)) // invalid state
        assertFalse(strap.connect(now + 1000))
        assertEquals(2, radio.opened)
    }

    @Test fun `answers about something else change nothing`() {
        val strap = H10Strap(FakeRadio())
        strap.connect(now)
        strap.onControl(control(0xF0, 0x03, 0x00, 0x00, 0x00)) // stop
        strap.onControl(control(0xF0, 0x02, 0x02, 0x00, 0x00)) // acceleration
        strap.onControl(control(0x0F, 0x05, 0x00))             // feature list
        strap.onControl(control(0xF0, 0x02))                   // broken
        assertFalse(strap.streaming)
        strap.onControl(control(0xF0, 0x02, 0x00, 0x00))
        strap.onControl(control(0x01, 0x02))                   // strap stopped the acceleration stream
        assertTrue(strap.streaming)
    }

    @Test fun `the strap ending the stream is a loss`() {
        val strap = H10Strap(FakeRadio())
        strap.connect(now); strap.onStreaming()
        strap.onControl(control(0x01, 0x00))
        assertFailsWith<StrapDisconnected> { strap.read(now + 100, now) }
    }

    @Test fun `a connection attempt the system keeps open is never restarted`() {
        val radio = FakeRadio(connecting = true)
        val strap = H10Strap(radio)
        strap.connect(now)
        for (s in 1..3600) assertFalse(strap.connect(now + s * 1000L))
        assertEquals(0, radio.closed)
        // the link is up: subscribing may take long, iOS asks for pairing the first time
        radio.connecting = false
        strap.onLinked(now + 3_600_000)
        assertFalse(strap.connect(now + 3_620_000))
        assertEquals(0, radio.closed)
        strap.onStreaming()
        assertTrue(strap.connect(now + 3_621_000))
    }

    @Test fun `a link that never starts to stream is rebuilt`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now)
        strap.onLinked(now + 2_000)
        strap.connect(now + 26_000)
        assertEquals(0, radio.closed)
        strap.connect(now + 27_000)
        assertEquals(1, radio.closed)
        assertEquals(2, radio.opened)
    }

    @Test fun `a radio that reconnects by itself after a loss is left alone`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now); strap.onStreaming()
        strap.onLost()
        radio.connecting = true
        assertFailsWith<StrapDisconnected> { strap.read(now + 100, now) }
        assertFalse(strap.connect(now + 1100))
        assertEquals(1, radio.opened)
        assertEquals(0, radio.closed)
        radio.connecting = false
        strap.onStreaming()
        strap.onData(PolarPmd.frame(ShortArray(73) { 5 }), now + 5_000)
        assertTrue(strap.connect(now + 5_100))
        assertEquals(1, strap.read(now + 5_100, now).size)
    }

    @Test fun `a silent stream counts as lost after ten seconds`() {
        val strap = H10Strap(FakeRadio())
        strap.connect(now); strap.onStreaming(); strap.connect(now + 100)
        strap.onData(PolarPmd.frame(ShortArray(73) { 5 }), now + 600)
        assertEquals(1, strap.read(now + 700, now).size)
        assertTrue(strap.read(now + 10_000, now).isEmpty())
        assertFailsWith<StrapDisconnected> { strap.read(now + 10_700, now) }
    }

    /** Spielt das Nachspielen wie die App: alle 100 ms Funk bedienen, dann die Aufzeichnung ticken. */
    private fun run(replay: ReplayH10, engine: EkgEngine, seconds: Int) = repeat(seconds * 10) {
        now += 100
        replay.pump(now)
        engine.tick()
    }

    private fun replayEngine(dir: File, replay: ReplayH10) =
        EkgEngine(dir, { now }, { Settings(StartMode.MANUAL) }, { replay.strap }, { 1L shl 40 }, { "Beispieldaten" })

    @Test fun `nachgespielte H10 Pakete werden aufgezeichnet, gelistet und exportiert`() {
        val dir = dir()
        val replay = ReplayH10(EcgSimulator(seed = 5, bpm = 72))
        val engine = replayEngine(dir, replay)
        engine.startManual()
        run(replay, engine, 30)
        engine.marker(MarkerSource.FIELD_TAP)
        engine.stopTap(); engine.stopTap(); engine.finish()
        assertNull(engine.activeId)

        val item = engine.store.list().single()
        assertEquals(RecordingState.COMPLETE, item.state)
        assertEquals("Beispieldaten", item.strap)
        assertEquals(30.0, item.durationSec, 1.0)
        assertEquals(0.0, item.gapSeconds)
        assertEquals(1, item.markerCount)

        // aufgezeichnet ist genau das, was nachgespielt wurde
        val values = JournalReader.read(File(dir, "${item.id}.journal")).samples.flatMap { it.values.toList() }.toShortArray()
        assertContentEquals(EcgSimulator(seed = 5, bpm = 72).next(values.size), values)

        val res = Exporter.export(File(dir, "${item.id}.journal"), dir(), "x")
        assertEquals(values.size + 1, res.csv.readLines().size)
    }

    @Test fun `Funkaussetzer beim Nachspielen wird zur Luecke, ohne erfundene Werte`() {
        val dir = dir()
        val replay = ReplayH10(EcgSimulator(seed = 6), outagesMs = listOf(10_000L..18_000L))
        val engine = replayEngine(dir, replay)
        engine.startManual()
        run(replay, engine, 14)
        assertEquals(FieldKind.STRAP_LOST, engine.field().kind)
        run(replay, engine, 46)
        engine.stopTap(); engine.stopTap(); engine.finish()
        val item = engine.store.list().single()
        assertEquals(8.0, item.gapSeconds, 3.0)
        assertEquals(60.0, item.durationSec, 2.0)
    }

    @Test fun `lange nicht bedient (App angehalten) heisst Luecke statt Nachliefern`() {
        val replay = ReplayH10(EcgSimulator(seed = 7))
        val engine = replayEngine(dir(), replay)
        engine.startManual()
        run(replay, engine, 10)
        now += 60_000
        run(replay, engine, 20)
        engine.stopTap(); engine.stopTap(); engine.finish()
        assertEquals(60.0, engine.store.list().single().gapSeconds, 3.0)
    }

    @Test fun `Fertig nach STOPP schliesst sofort, ohne STOPP passiert nichts`() {
        val replay = ReplayH10(EcgSimulator(seed = 8))
        val engine = replayEngine(dir(), replay)
        engine.startManual()
        run(replay, engine, 5)
        engine.finish()
        assertNotNull(engine.activeId) // laufende Aufzeichnung wird nie nebenbei beendet
        engine.stopTap(); engine.stopTap(); engine.finish()
        assertNull(engine.activeId)
        assertEquals(RecordingState.COMPLETE, engine.store.list().single().state)
    }

    @Test fun `Ausschnitt fuer die Anzeige mit Luecken als fehlenden Werten`() {
        val f = File(dir(), "a.journal")
        val w = JournalWriter.create(f, 130, 0)
        w.appendSamples(0, shortArrayOf(1, 2, 3))
        w.appendSamples(6, shortArrayOf(7, 8))
        w.close(CloseReason.NORMAL)
        val c = JournalReader.read(f)
        assertEquals(8, c.sampleCount)
        val gap = JournalContents.MISSING
        assertContentEquals(shortArrayOf(2, 3, gap, gap, gap, 7, 8, gap), c.window(1, 8))
    }

    @Test fun `export name says sample, H10 or unknown`() {
        assertEquals("2026-12-18_1402_H10", Exporter.baseName("2026-12-18_1402", "Polar H10"))
        assertEquals("2026-12-18_1402_Beispiel", Exporter.baseName("2026-12-18_1402", "Beispieldaten MIT-BIH"))
        assertEquals("2026-12-18_1402_Unbekannt", Exporter.baseName("2026-12-18_1402", null))
        assertEquals("2026-12-18_1402_Unbekannt", Exporter.baseName("2026-12-18_1402", "Beispiel")) // half-written note
    }
}
