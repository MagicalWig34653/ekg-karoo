package ekg.core

import java.io.File
import kotlin.test.*

/** A marker that could not be written is reported as such and is not counted anywhere. */
class MarkerWriteTest {
    private var now = 1_796_799_600_000L
    private var full = false
    private val dir = File.createTempFile("ekgmarker", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    private inner class Disk : JournalSink {
        private fun write() { if (full) throw java.io.IOException("disk full") }
        override fun appendSamples(firstIndex: Long, values: ShortArray) = write()
        override fun appendMarker(sampleIndex: Long, source: MarkerSource) = write()
        override fun close(reason: CloseReason) = write()
    }

    @Test fun `session reports a marker that was not written`() {
        val s = RecordingSession(dir, { now }, startMode = StartMode.MANUAL)
        s.openJournal = { _, _, _ -> Disk() }
        s.startManual()
        full = true
        assertFalse(s.marker(MarkerSource.FIELD_TAP))
        assertEquals(0, s.stats().markerCount)
        full = false
        assertTrue(s.marker(MarkerSource.FIELD_TAP))
        assertEquals(1, s.stats().markerCount)
    }

    @Test fun `engine neither counts nor times a marker that was not written`() {
        val e = EkgEngine(dir, { now }, { Settings(startMode = StartMode.MANUAL) },
            { SimulatedStrap(EcgSimulator(7), emptyList()) }, { 8_000_000_000L }, { "Example strap" })
        e.openJournal = { _, _, _ -> Disk() }
        e.startManual()
        now += 65_000
        full = true
        assertFalse(e.marker(MarkerSource.FIELD_TAP))
        assertEquals("0 Marker", e.field().markerText)
        assertEquals(0, e.field().markerCount)
        full = false
        assertTrue(e.marker(MarkerSource.FIELD_TAP))
        assertEquals("1 Marker · letzter bei 1:05", e.field().markerText)
        assertEquals(1, e.field().markerCount)
    }
}
