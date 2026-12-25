package ekg.core

import java.io.File
import kotlin.test.*

class PipelineTest {
    private var now = 1_796_799_600_000L
    private fun dir() = File.createTempFile("ekgpipe", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    private class CountingAdapter(val okFrom: Long, val clock: () -> Long) : StrapAdapter {
        val attempts = ArrayList<Long>()
        override fun connect(nowMs: Long): Boolean { attempts += nowMs; return nowMs >= okFrom }
        override fun read(nowMs: Long, originMs: Long): List<Packet> = emptyList()
    }

    @Test fun `Wiederverbinden mit wachsendem Abstand bis 15 s`() {
        val start = now
        val d = dir()
        val session = RecordingSession(d, { now }); session.onRideStart()
        val ad = CountingAdapter(okFrom = start + 100_000) { now }
        val p = StrapPipeline(ad, session) { now }
        repeat(100) { p.tick(); now += 1000 }
        val rel = ad.attempts.map { it - start }
        // erster Versuch sofort, dann 1, 2, 4, 8, 15, 15 … s Abstand (Tickraster 1 s)
        assertEquals(listOf(0L, 1000L, 3000L, 7000L, 15000L, 30000L, 45000L, 60000L, 75000L, 90000L), rel.take(10))
        assertEquals(LinkState.RECONNECTING, p.link)
    }

    @Test fun `Funkaussetzer ergibt eine ehrliche Luecke und nichts Erfundenes - E2E bis zum Export`() {
        val d = dir()
        val session = RecordingSession(d, { now }); session.onRideStart()
        val strap = SimulatedStrap(EcgSimulator(seed = 21), outagesMs = listOf(20_000L..50_000L))
        val p = StrapPipeline(strap, session) { now }
        repeat(120) { p.tick(); now += 1000 }
        assertEquals(LinkState.CONNECTED, p.link)
        val st = session.stats()
        assertEquals(1, st.gapCount)
        session.onRideEnd()
        val id = session.id!!
        val c = JournalReader.read(File(d, "$id.journal"))
        assertEquals(JournalStatus.COMPLETE, c.status)
        assertEquals(1, c.gaps.size)
        val g = c.gaps.single()
        assertTrue(g.afterIndex <= 20 * 130L && g.afterIndex >= 18 * 130L, "Lückenbeginn ${g.afterIndex}")
        assertTrue(g.nextIndex >= 50 * 130L && g.nextIndex <= 66 * 130L, "Lückenende ${g.nextIndex}")   // Aussetzer 30 s + Wartezeit bis 15 s
        assertEquals(g.nextIndex - g.afterIndex, c.gapSamples)
        assertEquals((g.nextIndex - g.afterIndex).toDouble() / 130, st.gapSeconds, 1e-9)
        // jeder gespeicherte Wert ist der echte Wert der Quelle an dieser Stelle
        val ref = EcgSimulator(seed = 21).next(130 * 125)
        c.samples.forEach { b -> b.values.forEachIndexed { i, v -> assertEquals(ref[(b.firstIndex + i).toInt()], v) } }
        // Export zeigt die Lücke
        val res = Exporter.export(File(d, "$id.journal"), File(d, "usb"), id)
        assertTrue(res.events.readLines().any { it.startsWith("luecke,${g.afterIndex},") })
    }

    @Test fun `Gurt war am Start noch nicht da - Luecke am Anfang`() {
        val d = dir()
        val session = RecordingSession(d, { now }); session.onRideStart()
        val strap = SimulatedStrap(EcgSimulator(seed = 22), outagesMs = listOf(0L..4_500L))
        val p = StrapPipeline(strap, session) { now }
        repeat(30) { p.tick(); now += 1000 }
        session.onRideEnd()
        val c = JournalReader.read(File(d, "${session.id}.journal"))
        assertTrue(c.samples.first().firstIndex > 0)
        assertEquals(listOf(GapInfo(0, c.samples.first().firstIndex)), c.gaps) // also in list and detail, not only in the export
        val res = Exporter.export(File(d, "${session.id}.journal"), File(d, "usb"), "x")
        assertEquals(1, res.events.readLines().count { it.startsWith("luecke,0,") })
    }

    @Test fun `waehrend STOPP wird nichts gespeichert und beim Weiter steht die Luecke`() {
        val d = dir()
        val session = RecordingSession(d, { now }); session.onRideStart()
        val strap = SimulatedStrap(EcgSimulator(seed = 23), outagesMs = emptyList())
        val p = StrapPipeline(strap, session) { now }
        repeat(10) { p.tick(); now += 1000 }
        session.stopTap(); session.stopTap()
        repeat(20) { p.tick(); now += 1000 }
        assertTrue(session.resume())
        repeat(10) { p.tick(); now += 1000 }
        session.onRideEnd()
        val c = JournalReader.read(File(d, "${session.id}.journal"))
        assertEquals(1, c.gaps.size)
        assertTrue(c.gapSamples in (19 * 130L)..(21 * 130L), "${c.gapSamples}")
    }

    @Test fun `Kontaktampel am Gurt-Strom`() {
        val d = dir()
        val session = RecordingSession(d, { now }); session.onRideStart()
        val strap = SimulatedStrap(EcgSimulator(seed = 24), emptyList())
        val p = StrapPipeline(strap, session) { now }
        repeat(8) { p.tick(); now += 1000 }
        assertEquals(ContactState.CHECKING, p.contact.state())
        repeat(8) { p.tick(); now += 1000 }
        assertEquals(ContactState.GOOD, p.contact.state())
    }

    @Test fun `Marker wird ueber die Session gesetzt waehrend die Pipeline laeuft`() {
        val d = dir()
        val session = RecordingSession(d, { now }); session.onRideStart()
        val p = StrapPipeline(SimulatedStrap(EcgSimulator(seed = 25), emptyList()), session) { now }
        repeat(5) { p.tick(); now += 1000 }
        assertTrue(session.marker(MarkerSource.LAP_BUTTON))
        assertEquals(1, session.stats().markerCount)
    }
}
