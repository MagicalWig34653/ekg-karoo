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
        if (close) rec.stop(CloseReason.NORMAL) else rec.stop(CloseReason.NORMAL).also { /* truncate below */ }
        return f
    }

    @Test fun `the list shows newest first with duration, gaps, markers and export`() {
        val d = dir()
        make(d, "a", 1_000_000_000_000L, 10, markers = 2)
        val b = make(d, "b", 2_000_000_000_000L, 20, gapSec = 3)
        Exporter.export(b, File(d, "usb"), "b")
        val l = RecordingStore(d).list()
        assertEquals(listOf("b", "a"), l.map { it.id })
        assertEquals(25.0, l[0].durationSec, 1e-9)   // 20 s + 3 s gap + 2 s
        assertEquals(3.0, l[0].gapSeconds, 1e-9)
        assertTrue(l[0].exported); assertFalse(l[1].exported)
        assertEquals(2, l[1].markerCount)
        assertEquals(RecordingState.COMPLETE, l[1].state)
        assertTrue(l[1].sizeBytes > 0)
    }

    @Test fun `detail delivers gaps and markers`() {
        val d = dir(); make(d, "a", 5, 10, markers = 1, gapSec = 4)
        val det = RecordingStore(d).detail("a")
        assertEquals(listOf(GapInfo(1300, 1820)), det.gaps)
        assertEquals(1, det.markers.size)
    }

    @Test fun `recovery at startup recovers open files except the running one`() {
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

    @Test fun `an unreadable file stays in the list and is never deleted`() {
        val d = dir(); File(d, "kaputt.journal").writeBytes(ByteArray(50) { 3 })
        val store = RecordingStore(d)
        assertEquals(RecordingState.UNREADABLE, store.list().single().state)
        store.recoverAll()
        assertTrue(File(d, "kaputt.journal").exists())
    }

    @Test fun `delete only after confirmation - date, duration, exported`() {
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

    @Test fun `no automatic cleanup`() {
        val d = dir()
        repeat(5) { make(d, "r$it", 1_000L + it, 5) }
        val store = RecordingStore(d)
        repeat(3) { store.list(); store.recoverAll() }
        assertEquals(5, store.list().size)
    }

    @Test fun `only closed recordings leave the Karoo, and it remembers what the phone has`() {
        val d = dir()
        make(d, "a", 1_000, 5); make(d, "b", 2_000, 5); make(d, "running", 3_000, 5)
        JournalWriter.create(File(d, "open.journal"), 130, 4_000).appendSamples(0, ShortArray(650))
        JournalWriter.create(File(d, "empty.journal"), 130, 5_000).close(CloseReason.NORMAL) // the strap was never there
        File(d, "broken.journal").writeBytes(ByteArray(50) { 3 })
        val store = RecordingStore(d)
        assertEquals(6, store.list().size)
        assertEquals(listOf("b", "a"), store.finished(exclude = "running").map { it.id })
        assertTrue(store.list().all { it.phone == null })
        store.markOnPhone("a", "0a1b")
        assertEquals(mapOf("a" to "0a1b"), store.list().filter { it.phone != null }.associate { it.id to it.phone })
        assertEquals("0a1b", RecordingStore(d).list().first { it.id == "a" }.phone, "also after a restart")
        store.markOnPhone("a", "2c3d")
        assertEquals("2c3d", store.list().first { it.id == "a" }.phone, "another phone")
        assertEquals("2c3d", store.phone("a"))
        assertNull(store.phone("b"))
        assertEquals("2c3d", store.deletePrompt("a").phone, "the question before deleting knows it")
        store.delete("a", confirmed = true)
        make(d, "a", 1_000, 5)
        assertNull(store.list().first { it.id == "a" }.phone, "the note goes with the recording")
        assertFailsWith<NoSuchElementException> { store.markOnPhone("../x", "0a1b") }
    }

    @Test fun `an unknown id is an error`() {
        assertFailsWith<NoSuchElementException> { RecordingStore(dir()).deletePrompt("../x") }
    }

    @Test fun `the list shows six seconds around the first marker`() {
        val d = dir()
        val values = ShortArray(130 * 60) { (it / 130).toShort() } // the value is the second
        JournalWriter.create(File(d, "marked.journal"), 130, 1).apply {
            appendSamples(0, values); appendMarker(130L * 40, MarkerSource.FIELD_TAP); close(CloseReason.NORMAL)
        }
        JournalWriter.create(File(d, "plain.journal"), 130, 2).apply { appendSamples(0, values); close(CloseReason.NORMAL) }
        JournalWriter.create(File(d, "short.journal"), 130, 3).apply { appendSamples(0, ShortArray(130)); close(CloseReason.NORMAL) }
        val by = RecordingStore(d).list().associate { it.id to it.preview!! }
        assertEquals(780, by.getValue("marked").samples.size)
        assertEquals(38, by.getValue("marked").samples[0])
        assertEquals(listOf(260 to 1), by.getValue("marked").markers)
        assertEquals(27, by.getValue("plain").samples[0])
        assertEquals(650, by.getValue("short").samples.count { it == JournalContents.MISSING })
    }

    @Test fun `an unchanged file is read once, a changed one again`() {
        val d = dir(); val f = make(d, "a", 1_700_000_000_000L, 30)
        val store = RecordingStore(d)
        val first = store.list().single()
        assertSame(first.preview, store.list().single().preview)
        File(f.path + ".exported").writeText("x")
        assertTrue(store.list().single().exported)
        f.delete()
        make(d, "a", 1_700_000_000_000L, 40)
        assertEquals(40.0, store.list().single().durationSec, 1e-9)
    }
}
