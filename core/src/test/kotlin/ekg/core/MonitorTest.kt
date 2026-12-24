package ekg.core

import kotlin.test.*

class ContactMonitorTest {
    private var now = 0L
    private fun mon() = ContactMonitor(clock = { now })

    private fun run(m: ContactMonitor, seconds: Int, gen: (Int) -> ShortArray) {
        repeat(seconds) { s -> m.feed(gen(s)); now += 1000 }
    }

    @Test fun `contact is checked for the first ten seconds`() {
        val m = mon(); val sim = EcgSimulator(seed = 1)
        run(m, 9) { sim.next(130) }
        assertEquals(ContactState.CHECKING, m.state())
        run(m, 4) { sim.next(130) }
        assertEquals(ContactState.GOOD, m.state())
    }

    @Test fun `noise gives poor contact`() {
        val m = mon(); val sim = EcgSimulator(seed = 2, noiseUv = 500.0)
        run(m, 20) { sim.next(130) }
        assertEquals(ContactState.POOR, m.state())
    }

    @Test fun `a flat line gives poor contact`() {
        val m = mon()
        run(m, 20) { ShortArray(130) }
        assertEquals(ContactState.POOR, m.state())
    }

    @Test fun `a slow pulse is not poor contact`() {
        val m = mon(); val sim = EcgSimulator(seed = 3, bpm = 40)
        run(m, 40) { sim.next(130) }
        assertEquals(ContactState.GOOD, m.state())
    }

    @Test fun `contact becomes good again`() {
        val m = mon(); val good = EcgSimulator(seed = 4); val bad = EcgSimulator(seed = 5, noiseUv = 500.0)
        run(m, 15) { good.next(130) }
        run(m, 8) { bad.next(130) }
        assertEquals(ContactState.POOR, m.state())
        run(m, 8) { good.next(130) }
        assertEquals(ContactState.GOOD, m.state())
    }

    @Test fun `without data there is no signal`() {
        val m = mon(); val sim = EcgSimulator(seed = 6)
        now += 5000
        assertEquals(ContactState.CHECKING, m.state())   // still within the first 10 s
        now += 6000
        assertEquals(ContactState.NONE, m.state())
        run(m, 14) { sim.next(130) }
        assertEquals(ContactState.GOOD, m.state())
        now += 4000
        assertEquals(ContactState.NONE, m.state())
    }

    @Test fun `the notice appears once and stays 8 seconds`() {
        val m = mon(); val good = EcgSimulator(seed = 7); val bad = EcgSimulator(seed = 8, noiseUv = 500.0)
        run(m, 15) { good.next(130) }
        assertFalse(m.noticeVisible())
        var shownAt = -1L
        repeat(10) { if (shownAt < 0) { m.feed(bad.next(130)); if (m.noticeVisible()) shownAt = now; now += 1000 } }
        assertEquals(ContactState.POOR, m.state())
        assertTrue(shownAt >= 0)
        now = shownAt + 7_999; assertTrue(m.noticeVisible())
        now += 2; assertFalse(m.noticeVisible())
        // second drop: no second notice
        run(m, 8) { good.next(130) }
        run(m, 7) { bad.next(130) }
        assertEquals(ContactState.POOR, m.state())
        assertFalse(m.noticeVisible())
        assertEquals(1, m.noticeCount)
    }
}

class StorageMonitorTest {
    @Test fun `below 500 MB free there is a warning`() {
        var free = 2_000_000_000L
        val m = StorageMonitor({ free })
        assertFalse(m.status().low)
        free = 499_999_999L
        val s = m.status()
        assertTrue(s.low)
        assertEquals(499_999_999L, s.freeBytes)
        free = 500_000_000L
        assertFalse(m.status().low)
    }

    @Test fun `time left from space and data rate`() {
        val m = StorageMonitor({ 940_000_000L })
        // about 0.94 MB per hour at 130 Hz
        assertEquals(1000.0, m.status().hoursLeft, 80.0)
    }

    @Test fun `a storage read error reports unknown instead of crashing`() {
        val m = StorageMonitor({ throw java.io.IOException("gone") })
        assertNull(m.status().freeBytesOrNull)
        assertFalse(m.status().low)
    }
}

class RecorderResilienceTest {
    private class Flaky(val failFirst: Int) : JournalSink {
        var calls = 0
        val blocks = ArrayList<Pair<Long, Int>>()
        val markers = ArrayList<Long>()
        var closed = false
        override fun appendSamples(firstIndex: Long, values: ShortArray) {
            if (calls++ < failFirst) throw java.io.IOException("full")
            blocks += firstIndex to values.size
        }
        override fun appendMarker(sampleIndex: Long, source: MarkerSource, atMs: Long) {
            if (calls++ < failFirst) throw java.io.IOException("full")
            markers += sampleIndex
        }
        override fun close(reason: CloseReason) { closed = true }
    }

    @Test fun `unsaved values leave no clean end behind`() {
        val sink = Flaky(failFirst = 100)
        val rec = Recorder(sink)
        rec.feed(0, ShortArray(100))
        rec.stop(CloseReason.NORMAL)
        assertTrue(rec.writeError)
        assertFalse(sink.closed, "a closed file would claim to be complete")
    }

    @Test fun `a write error loses nothing and is made up later`() {
        val sink = Flaky(failFirst = 2)
        val rec = Recorder(sink)
        rec.feed(0, ShortArray(650))
        assertTrue(rec.writeError)
        rec.feed(650, ShortArray(650))
        assertTrue(rec.writeError)
        rec.feed(1300, ShortArray(10))
        assertFalse(rec.writeError)
        assertEquals(listOf(0L to 650, 650L to 650), sink.blocks)
        rec.stop(CloseReason.NORMAL)
        assertEquals(1300 + 10, sink.blocks.sumOf { it.second })
    }

    @Test fun `a marker during a write error returns false`() {
        val sink = Flaky(failFirst = 1)
        val rec = Recorder(sink)
        rec.feed(0, ShortArray(5))
        assertFalse(rec.marker(MarkerSource.LAP_BUTTON))
        assertTrue(rec.marker(MarkerSource.LAP_BUTTON))
    }

    @Test fun `counters for the field`() {
        val sink = Flaky(0)
        val rec = Recorder(sink)
        rec.feed(0, ShortArray(100)); rec.feed(150, ShortArray(50)); rec.marker(MarkerSource.FIELD_TAP)
        assertEquals(150, rec.recordedSamples)
        assertEquals(50L, rec.gapSamples)
        assertEquals(1, rec.gapCount)
        assertEquals(1, rec.markerCount)
        assertEquals(200 / 130.0, rec.seconds)
    }
}
