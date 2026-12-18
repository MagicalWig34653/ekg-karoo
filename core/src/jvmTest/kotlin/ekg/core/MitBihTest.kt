package ekg.core

import kotlin.test.*

/** Zweite Signalquelle: Ausschnitt aus der MIT-BIH Arrhythmia Database (Quelle: core/src/main/resources/ekg/QUELLE.md). */
class MitBihTest {
    @Test fun `60 s in 130 Hz mit plausiblem Puls und gutem Kontakt`() {
        val source = MitBihSource()
        val v = source.next(60 * 130)
        assertEquals(130, source.sampleRateHz)
        assertTrue(countBeats(v, 130) in 65..85, "${countBeats(v, 130)} Schläge")
        var now = 0L
        val contact = ContactMonitor(130) { now }
        v.toList().chunked(65).forEach { now += 500; contact.feed(it.toShortArray()) }
        assertEquals(ContactState.GOOD, contact.state())
    }

    @Test fun `laeuft in der Schleife weiter und ueberspringt Funkaussetzer`() {
        val all = MitBihSource().next(60 * 130)
        val looped = MitBihSource()
        looped.skip(60 * 130)
        assertContentEquals(all.copyOfRange(0, 130), looped.next(130))
    }

    @Test fun `als Gurt wie der Generator, die Quelle steht dabei`() {
        val strap = SimulatedStrap(MitBihSource(), emptyList())
        assertTrue(strap.connect(0))
        assertEquals(130, strap.read(1000, 0).sumOf { it.values.size })
        assertTrue("MIT-BIH" in MitBihSource.ATTRIBUTION && "ODC-By" in MitBihSource.ATTRIBUTION)
    }
}
