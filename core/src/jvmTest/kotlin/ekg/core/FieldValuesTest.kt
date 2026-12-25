package ekg.core

import java.io.File
import kotlin.test.*

/** The values behind the texts of [Field], so that an app never has to read a number out of a sentence. */
class FieldValuesTest {
    private var now = 1_796_799_600_000L
    private var free = 8_000_000_000L
    private var outages: List<LongRange> = emptyList()
    private val dir = File.createTempFile("ekgfield", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    private fun engine() = EkgEngine(dir, { now }, { Settings(startMode = StartMode.MANUAL) },
        { SimulatedStrap(EcgSimulator(7), outages) }, { free }, { "Example strap" })

    private fun EkgEngine.run(seconds: Int) = repeat(seconds * 2) { now += 500; tick() }

    private fun recording(seconds: Int = 20) = engine().also { it.startManual(); it.run(seconds) }

    @Test fun `saved duration only once stopped`() {
        val e = recording()
        assertNull(e.field().savedDurationSec)
        e.stopTap(); e.stopTap()
        assertEquals(20.0, e.field().savedDurationSec!!, 1.0)
        assertTrue(e.field().headline.startsWith(Format.duration(e.field().savedDurationSec!!)))
    }

    @Test fun `seconds left to confirm the stop only while armed`() {
        val e = recording()
        assertNull(e.field().stopConfirmRemainingSec)
        e.stopTap()
        assertEquals(5, e.field().stopConfirmRemainingSec)
        e.run(2)
        assertEquals(3, e.field().stopConfirmRemainingSec)
        e.run(4)
        assertNull(e.field().stopConfirmRemainingSec)
    }

    @Test fun `seconds left to continue only once stopped`() {
        val e = recording()
        assertNull(e.field().resumeRemainingSec)
        e.stopTap(); e.stopTap()
        assertEquals(300, e.field().resumeRemainingSec)
        e.run(30)
        assertEquals(270, e.field().resumeRemainingSec)
    }

    @Test fun `seconds since the last save, unknown before the first one`() {
        val e = engine()
        e.startManual()
        assertNull(e.field().secondsSinceSave)
        e.run(20)
        val saved = e.field().secondsSinceSave!!
        assertTrue(saved in 0..5, "$saved")
        now += 3_000
        assertEquals(saved + 3, e.field().secondsSinceSave)
    }

    @Test fun `gap count includes the outage that is still running`() {
        outages = listOf(20_000L..40_000L)
        val e = recording(15)
        assertEquals(0, e.field().gapCount)
        e.run(17)
        assertEquals(1, e.field().gapCount)
        e.run(20)
        assertEquals(1, e.field().gapCount)
    }

    @Test fun `low space is a kind of storage warning until dismissed`() {
        free = 480_000_000L
        val e = recording()
        assertEquals(StorageWarning.LOW_SPACE, e.field().storageWarningKind)
        e.dismissStorage()
        assertNull(e.field().storageWarningKind)
    }

    @Test fun `a failed write is its own kind of storage warning`() {
        val e = engine()
        e.openJournal = { _, _, _ ->
            object : JournalSink {
                private fun fail(): Unit = throw java.io.IOException("disk full")
                override fun appendSamples(firstIndex: Long, values: ShortArray) = fail()
                override fun appendMarker(sampleIndex: Long, source: MarkerSource) = fail()
                override fun close(reason: CloseReason) = fail()
            }
        }
        e.startManual(); e.run(20)
        assertEquals(StorageWarning.WRITE_FAILED, e.field().storageWarningKind)
        assertNotNull(e.field().storageWarning)
    }
}
