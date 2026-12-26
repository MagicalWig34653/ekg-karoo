package ekg.core

import java.io.File
import kotlin.test.*

/** Recording through a night: every stretch without signal stays visible in the file, also at its start and end. */
class NightTest {
    private val start = 1_796_799_600_000L
    private var now = start
    private fun dir() = File.createTempFile("ekgnight", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    /** Engine with a replayed H10 on a virtual clock; [outagesSec] are seconds after the start of the recording. */
    private inner class Night(outagesSec: List<LongRange> = emptyList()) {
        val d = dir()
        val replay = ReplayH10(EcgSimulator(1, 130), outagesSec.map { it.first * 1000..it.last * 1000 })
        val engine = EkgEngine(d, { now }, { Settings(StartMode.MANUAL) }, { replay.strap }, { Long.MAX_VALUE }, { "Beispieldaten" })

        fun start() { replay.mark(now); engine.startManual() }
        fun run(seconds: Long) {
            val end = now + seconds * 1000
            while (now < end) { now += 200; replay.pump(now); engine.tick() }
        }
        fun stop() { engine.stopTap(); engine.stopTap() }
        fun journal(id: String = engine.activeId!!) = File(d, "$id.journal")
    }

    private fun seconds(g: GapInfo) = (g.nextIndex - g.afterIndex) / 130.0

    @Test fun `silence until stop stays in the recording as a gap`() {
        val n = Night(listOf(60L..100_000L))
        n.start(); n.run(600); n.stop()
        assertEquals("1 (9:00)", n.engine.field().gapText.replace("8:59", "9:00"))
        val id = n.engine.activeId!!
        n.engine.finish()
        val c = JournalReader.read(n.journal(id))
        assertEquals(600.0, c.sampleCount / 130.0, 1.0)
        assertEquals(1, c.gaps.size)
        assertEquals(540.0, seconds(c.gaps[0]), 2.0)
        val s = n.engine.store.list().single()
        assertEquals(600.0, s.durationSec, 1.0)
        assertEquals(540.0, s.gapSeconds, 2.0)
    }

    @Test fun `continuing after a silent stop keeps one gap`() {
        val n = Night(listOf(30L..90L))
        n.start(); n.run(60); n.stop(); n.run(60)
        assertEquals(1, n.engine.field().gapText.substringBefore(' ').toInt())
        n.engine.resumeRecording(); n.run(30); n.stop()
        val id = n.engine.activeId!!
        assertTrue(n.engine.field().gapText.startsWith("1 ("), n.engine.field().gapText)
        n.engine.finish()
        val c = JournalReader.read(n.journal(id))
        assertEquals(1, c.gaps.size, c.gaps.toString())
        assertEquals(90.0, seconds(c.gaps[0]), 3.0)
    }

    @Test fun `a strap that comes late leaves a gap at the start`() {
        val n = Night(listOf(0L..120L))
        n.start(); n.run(300); n.stop()
        val id = n.engine.activeId!!
        assertTrue(n.engine.field().gapText.startsWith("1 ("), n.engine.field().gapText)
        n.engine.finish()
        val c = JournalReader.read(n.journal(id))
        assertEquals(listOf(0L), c.gaps.map { it.afterIndex })
        assertEquals(120.0, seconds(c.gaps[0]), 3.0)
        val out = dir()
        val result = Exporter.export(n.journal(id), out, "x")
        assertEquals(1, result.events.readLines().count { it.startsWith("luecke,0,") }, result.events.readText())
    }

    @Test fun `a night without any signal is one long gap and can be exported`() {
        val n = Night(listOf(0L..100_000L))
        n.start(); n.run(600); n.stop()
        val id = n.engine.activeId!!
        n.engine.finish()
        val c = JournalReader.read(n.journal(id))
        assertEquals(600.0, c.sampleCount / 130.0, 1.0)
        assertEquals(1, c.gaps.size)
        val result = Exporter.export(n.journal(id), dir(), "x")
        assertEquals(1, result.csv.readLines().size) // header only: nothing invented
    }

    @Test fun `a short start delay or a normal stop is no gap`() {
        val n = Night()
        n.start(); n.run(20); n.stop()
        val id = n.engine.activeId!!
        n.engine.finish()
        assertEquals(emptyList(), JournalReader.read(n.journal(id)).gaps)
    }

    /** Ten hours in virtual time: strap away several times, marker, and gone for good in the morning. */
    @Test fun `ten hours through the replayed strap keep every gap`() {
        val outages = listOf(4_320L..4_360L, 11_100L..11_460L, 20_400L..21_900L, 27_000L..27_008L, 33_600L..100_000L)
        val n = Night(outages)
        n.start()
        n.run(2 * 3600); n.engine.marker(MarkerSource.FIELD_TAP); n.run(8 * 3600); n.stop()
        val id = n.engine.activeId!!
        n.engine.finish()
        val c = JournalReader.read(n.journal(id))
        assertEquals(36_000.0, c.sampleCount / 130.0, 2.0)
        assertEquals(outages.size, c.gaps.size, c.gaps.map(::seconds).toString())
        // each gap starts where the strap went away and is at most one reconnect pause longer than the outage
        outages.zip(c.gaps).forEach { (o, g) ->
            assertEquals(o.first.toDouble(), g.afterIndex / 130.0, 3.0)
            val lost = minOf(o.last, 36_000) - o.first
            assertTrue(seconds(g) >= lost - 2 && seconds(g) <= lost + 18, "outage $o: ${seconds(g)} s")
        }
        assertEquals(1, c.markers.size)
        assertEquals(JournalStatus.COMPLETE, c.status)
    }
}
