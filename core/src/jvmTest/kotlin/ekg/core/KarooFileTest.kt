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

    /** A file with the right checksums, whatever is in it. */
    private fun made(vararg blocks: ByteArray, rate: Int = 130, start: Long = 1_700_000_000_000) = File(dir(), "x.journal").apply {
        val head = JournalFormat.header(rate, start).also { it[4] = 2 }
        val crc = ByteWriter(4).apply { putInt(JournalFormat.crc(head, 0, 15)) }.bytes
        writeBytes(blocks.fold(head.copyOf(15) + crc) { all, b -> all + b })
    }
    private fun values(first: Long, count: Int = 130) =
        ByteWriter(8 + 2 * count).run { putLong(first); repeat(count) { putShort(it) }; JournalFormat.block(JournalFormat.T_SAMPLES, bytes) }
    private fun marker(index: Long, at: Long = 0) =
        ByteWriter(17).run { putLong(index); put(MarkerSource.FIELD_TAP.code); putLong(at); JournalFormat.block(JournalFormat.T_MARKER, bytes) }
    private fun clock(index: Long, at: Long) = ByteWriter(16).run { putLong(index); putLong(at); JournalFormat.block(JournalFormat.T_CLOCK, bytes) }
    private val end = JournalFormat.block(JournalFormat.T_END, byteArrayOf(0))

    @Test fun `only what a Karoo writes gets in from outside`() {
        JournalReader.checkImport(sample)
        JournalReader.checkImport(made(values(0), marker(70, 500), clock(130, 1000), values(390), end))
        val impossible = mapOf(
            "no rate" to made(values(0), end, rate = 0),
            "another rate" to made(values(0), end, rate = 65535),
            "before 1970" to made(values(0), end, start = Long.MIN_VALUE),
            "far future" to made(values(0), end, start = Long.MAX_VALUE),
            "nothing in it" to made(end),
            "only an empty block" to made(values(0, 0), end),
            "unfinished" to made(values(0)),
            "values before the start" to made(values(-10), end),
            "values at the end of time" to made(values(Long.MAX_VALUE - 5), end),
            "values after a year" to made(values(0), values(130L * 86_400 * 365), end),
            "ten days" to made(values(0), values(130L * 86_400 * 10), end),
            "marker before the start" to made(values(0), marker(Long.MIN_VALUE), end),
            "marker at the end of time" to made(values(0), marker(Long.MAX_VALUE), end),
            "marker with an endless time" to made(values(0), marker(5, Long.MAX_VALUE), end),
            "clock before the start" to made(clock(Long.MIN_VALUE, 0), values(0), end),
            "clock with an endless time" to made(values(0), clock(1, Long.MAX_VALUE), clock(130, Long.MIN_VALUE), end),
            "more markers than anybody taps" to made(values(0), *Array(10_001) { marker(5) }, end),
        )
        for ((what, f) in impossible) assertFailsWith<JournalException>(what) { JournalReader.checkImport(f) }
        // and should such a file be there after all: no page and no start of the app may fail because of it
        for ((what, f) in impossible) try {
            val store = RecordingStore(f.parentFile)
            store.recoverAll()
            store.list().single()
            store.detail("x")
            store.deletePrompt("x")
            try { JournalReader.read(f).run { window(0, 780); markers.forEach { micros(it) } } } catch (e: JournalException) { continue }
            try { Exporter.export(f, File(f.parentFile, "out"), "x") } catch (e: ExportException) { continue }
        } catch (e: Throwable) { throw AssertionError("$what: $e", e) }
    }

    @Test fun `a clock that stands still is damage, not a crash`() {
        val c = JournalReader.read(made(clock(130, 1000), clock(130, 2000)))
        assertEquals(JournalStatus.DAMAGED, c.status)
        assertEquals(listOf(ClockPoint(130, 1000)), c.clock)
    }

    @Test fun `a newer format is refused, not guessed`() {
        val f = File(dir(), "x.journal").apply { writeBytes(sample.readBytes().also { it[4] = 3 }) }
        assertFailsWith<JournalException> { JournalReader.read(f) }
    }
}
