package ekg.core

import java.io.File
import kotlin.test.*

class StoreTest {
    private fun dir() = File.createTempFile("ekgstore", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    private fun make(d: File, name: String, startMs: Long, seconds: Int, markers: Int = 0, close: Boolean = true, gapSec: Int = 0): File {
        val f = File(d, "$name.journal")
        val rec = Recorder(JournalWriter.create(f, 130, startMs))
        val sim = EcgSimulator(seed = 1)
        rec.feed(0, sim.next(130 * seconds))
        repeat(markers) { rec.marker(MarkerSource.LAP_BUTTON) }
        if (gapSec > 0) { sim.skip(130 * gapSec); rec.feed(130L * (seconds + gapSec), sim.next(130 * 2)) }
        if (close) rec.stop(CloseReason.NORMAL) else rec.stop(CloseReason.NORMAL).also { /* unten abschneiden */ }
        return f
    }

    @Test fun `Liste zeigt neueste zuerst mit Dauer Luecken Marker Export`() {
        val d = dir()
        make(d, "a", 1_000_000_000_000L, 10, markers = 2)
        val b = make(d, "b", 2_000_000_000_000L, 20, gapSec = 3)
        Exporter.export(b, File(d, "usb"), "b")
        val l = RecordingStore(d).list()
        assertEquals(listOf("b", "a"), l.map { it.id })
        assertEquals(25.0, l[0].durationSec, 1e-9)   // 20 s + 3 s Lücke + 2 s
        assertEquals(3.0, l[0].gapSeconds, 1e-9)
        assertTrue(l[0].exported); assertFalse(l[1].exported)
        assertEquals(2, l[1].markerCount)
        assertEquals(RecordingState.COMPLETE, l[1].state)
        assertTrue(l[1].sizeBytes > 0)
    }

    @Test fun `a file that has not changed is read once`() {
        val d = dir()
        val f = make(d, "a", 5, 10, markers = 1)
        val store = RecordingStore(d)
        val before = store.list().single()
        val time = f.lastModified()
        f.writeBytes(ByteArray(f.length().toInt()))
        f.setLastModified(time)
        assertEquals(before, store.list().single(), "it was read again")
        // what stands next to it is looked at every time
        File(d, "a.journal.strap").writeText("Polar H10")
        File(d, "a.journal.exported").writeText("")
        assertEquals(before.copy(strap = "Polar H10", exported = true), store.list().single())
        f.setLastModified(time + 1000)
        assertEquals(RecordingState.UNREADABLE, store.list().single().state)
        // the same name again is another file
        store.delete("a", confirmed = true)
        make(d, "a", 5, 20).setLastModified(time + 1000)
        assertEquals(20.0, store.list().single().durationSec, 1e-9)
    }

    @Test fun `Detail liefert Luecken und Marker`() {
        val d = dir(); make(d, "a", 5, 10, markers = 1, gapSec = 4)
        val det = RecordingStore(d).detail("a")
        assertEquals(listOf(GapInfo(1300, 1820)), det.gaps)
        assertEquals(1, det.markers.size)
    }

    @Test fun `Rettung beim Start rettet offene Dateien ausser der laufenden`() {
        val d = dir()
        val open = File(d, "offen.journal"); JournalWriter.create(open, 130, 7).appendSamples(0, ShortArray(650))
        val running = File(d, "laeuft.journal"); JournalWriter.create(running, 130, 8).appendSamples(0, ShortArray(650))
        val store = RecordingStore(d)
        assertEquals(RecordingState.OPEN, store.list().first { it.id == "offen" }.state)
        val res = store.recoverAll(exclude = setOf("laeuft"))
        assertEquals(listOf("offen"), res)
        assertEquals(RecordingState.RECOVERED, store.list().first { it.id == "offen" }.state)
        assertEquals(RecordingState.OPEN, store.list().first { it.id == "laeuft" }.state)
    }

    @Test fun `unlesbare Datei bleibt in der Liste und wird nie geloescht`() {
        val d = dir(); File(d, "kaputt.journal").writeBytes(ByteArray(50) { 3 })
        val store = RecordingStore(d)
        assertEquals(RecordingState.UNREADABLE, store.list().single().state)
        store.recoverAll()
        assertTrue(File(d, "kaputt.journal").exists())
    }

    @Test fun `Loeschen nur mit Rueckfrage - Datum Dauer exportiert`() {
        val d = dir(); val f = make(d, "a", 1_700_000_000_000L, 30)
        val store = RecordingStore(d)
        val p = store.deletePrompt("a")
        assertEquals(1_700_000_000_000L, p.startEpochMs)
        assertEquals(30.0, p.durationSec, 1e-9)
        assertFalse(p.exported)
        assertFailsWith<IllegalStateException> { store.delete("a", confirmed = false) }
        assertTrue(f.exists())
        Exporter.export(f, File(d, "usb"), "a")
        assertTrue(store.deletePrompt("a").exported)
        store.delete("a", confirmed = true)
        assertFalse(f.exists()); assertFalse(File(f.path + ".exported").exists())
        assertTrue(store.list().isEmpty())
    }

    @Test fun `kein automatisches Aufraeumen`() {
        val d = dir()
        repeat(5) { make(d, "r$it", 1_000L + it, 5) }
        val store = RecordingStore(d)
        repeat(3) { store.list(); store.recoverAll() }
        assertEquals(5, store.list().size)
    }

    @Test fun `unbekannte Kennung ist ein Fehler`() {
        assertFailsWith<NoSuchElementException> { RecordingStore(dir()).deletePrompt("../x") }
    }

    @Test fun `the core says real, sample or unknown, and a missing strap note is unknown`() {
        val d = dir()
        fun recording(name: String, startMs: Long, note: String?) {
            make(d, name, startMs, 2)
            note?.let { File(d, "$name.journal.strap").writeText(it) }
        }
        recording("real", 6_000, "Polar H10")
        recording("sample", 5_000, "Beispieldaten")
        recording("research", 4_000, "Beispieldaten MIT-BIH")
        recording("missing", 3_000, null) // writing the note may fail
        recording("empty", 2_000, "")
        recording("cut", 1_000, "Beispiel")
        val expected = listOf(Origin.REAL, Origin.SAMPLE, Origin.SAMPLE, Origin.UNKNOWN, Origin.UNKNOWN, Origin.UNKNOWN)
        assertEquals(expected, RecordingStore(d).list().map { it.origin })
    }
}
