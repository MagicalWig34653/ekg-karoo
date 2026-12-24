package ekg.core

import kotlin.test.*

/** Second signal source: excerpt from the MIT-BIH Arrhythmia Database (see core/src/main/resources/ekg/SOURCE.md). */
class MitBihTest {
    @Test fun `60 s at 130 Hz with a plausible pulse and good contact`() {
        val source = MitBihSource()
        val v = source.next(60 * 130)
        assertEquals(130, source.sampleRateHz)
        assertTrue(countBeats(v, 130) in 65..85, "${countBeats(v, 130)} beats")
        var now = 0L
        val contact = ContactMonitor(130) { now }
        v.toList().chunked(65).forEach { now += 500; contact.feed(it.toShortArray()) }
        assertEquals(ContactState.GOOD, contact.state())
    }

    @Test fun `keeps looping and skips radio dropouts`() {
        val all = MitBihSource().next(60 * 130)
        val looped = MitBihSource()
        looped.skip(60 * 130)
        assertContentEquals(all.copyOfRange(0, 130), looped.next(130))
    }

    @Test fun `works as a strap like the generator, with the source named`() {
        val strap = SimulatedStrap(MitBihSource(), emptyList())
        assertTrue(strap.connect(0))
        assertEquals(130, strap.read(1000, 0).sumOf { it.values.size })
        assertTrue("MIT-BIH" in MitBihSource.ATTRIBUTION && "ODC-By" in MitBihSource.ATTRIBUTION)
    }
}
