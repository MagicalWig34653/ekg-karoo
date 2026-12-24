package ekg.core

import java.io.File
import kotlin.test.*

/** Files of the Karoo (version 2) with the clock of the recording; the sample is the one ekg-karoo checks its writer with. */
class KarooFileTest {
    private val sample = File("../transfer/src/testFixtures/resources/ekg/transfer/sample.journal")
    private fun dir() = File.createTempFile("karoofile", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    @Test fun `a file of the Karoo is read with its own clock`() {
        val c = JournalReader.read(sample)
        assertEquals(JournalStatus.COMPLETE, c.status)
        assertEquals(3900, c.sampleCount)
        assertEquals(listOf(GapInfo(1560, 1950)), c.gaps)
        assertEquals(30.3, c.seconds(3900), 1e-9)          // not 30.0: the strap was 1 % slow
        assertEquals(10_000L, c.micros(0))                 // the first clock point is one second in
        assertEquals(12_120_000 + 1_515_000, c.micros(1755)) // half way through the gap
        assertEquals(listOf(5_550_000L, 20_700_000L), c.markers.map { c.micros(it) })
    }

    @Test fun `list and export show the same times as the Karoo`() {
        val dir = dir()
        sample.copyTo(File(dir, "20261211-144000.journal"))
        val s = RecordingStore(dir).list().single()
        assertEquals(listOf(30.3, 3.0, 2, RecordingState.COMPLETE), listOf(s.durationSec, s.gapSeconds, s.markerCount, s.state))
        val out = Exporter.export(File(dir, "20261211-144000.journal"), File(dir, "out"), "sample")
        val events = out.events.readLines()
        assertEquals("marker,715,5.550000,,Feldtaste", events[1])
        assertEquals("luecke,1560,12.120000,3.030000,fehlende Werte", events[2])
        assertEquals("3899,30.292231", out.csv.readLines().last().substringBeforeLast(','))
    }

    @Test fun `a clock that stands still is damage, not a crash`() {
        val f = File(dir(), "x.journal")
        fun clock(index: Long, at: Long) = ByteWriter(16).run { putLong(index); putLong(at); JournalFormat.block(JournalFormat.T_CLOCK, bytes) }
        val head = JournalFormat.header(130, 0).also { it[4] = 2 }
        val crc = ByteWriter(4).apply { putInt(JournalFormat.crc(head, 0, 15)) }.bytes
        f.writeBytes(head.copyOf(15) + crc + clock(130, 1000) + clock(130, 2000))
        val c = JournalReader.read(f)
        assertEquals(JournalStatus.DAMAGED, c.status)
        assertEquals(listOf(ClockPoint(130, 1000)), c.clock)
    }

    @Test fun `a newer format is refused, not guessed`() {
        val f = File(dir(), "x.journal").apply { writeBytes(sample.readBytes().also { it[4] = 3 }) }
        assertFailsWith<JournalException> { JournalReader.read(f) }
    }
}
