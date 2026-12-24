package ekg.core

import java.io.File
import kotlin.test.*

/** The iPhone app has its own reader and checks it with this file, so a new format must not go unnoticed there. */
class SampleFileTest {
    private val shared = File("../transfer/src/testFixtures/resources/ekg/transfer/sample.journal")

    @Test fun `the sample for the iPhone app is what this app writes`() {
        val made = File.createTempFile("sample", ".journal").apply { deleteOnExit() }
        val heart = EcgSimulator(7, bpm = 72)
        JournalWriter.create(made, 130, 1_797_000_000_000).run {
            // a strap 1 % too slow, three seconds without values, two markers
            for (s in 0L until 30L) {
                if (s in 12L..14L) { heart.skip(130); continue }
                appendSamples(s * 130, heart.next(130))
                appendClock(s * 130 + 130, s * 1010 + 1010)
                if (s == 5L || s == 20L) appendMarker(s * 130 + 65, MarkerSource.FIELD_TAP, s * 1010 + 500)
            }
            close(CloseReason.NORMAL)
        }
        if (System.getenv("EKG_WRITE_SAMPLE") != null) made.copyTo(shared, overwrite = true)
        assertContentEquals(made.readBytes(), shared.readBytes())
        val c = JournalReader.read(shared)
        assertEquals(listOf(JournalStatus.COMPLETE, 3900, listOf(GapInfo(1560, 1950)), 30_300_000L),
            listOf(c.status, c.sampleCount, c.gaps, c.micros(3900)))
    }
}
