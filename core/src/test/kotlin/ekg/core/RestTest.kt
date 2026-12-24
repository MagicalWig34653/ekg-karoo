package ekg.core

import java.io.File
import kotlin.test.*

/** Ride paused and strap gone for half an hour: search and processor rest, the recording stays open and goes on by itself. */
class RestTest {
    private var now = 1_796_799_600_000L
    private val start = now
    private val dir = File.createTempFile("ekgrest", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    /** A strap that can be taken off, and writes down what is asked of it. */
    private inner class Strap : StrapAdapter {
        private val source = EcgSimulator(seed = 7)
        var worn = true
        var connects = 0
        var released = 0
        var searched = 0
        override fun connect(nowMs: Long): Boolean { connects++; return worn }
        override fun searchAgain(nowMs: Long) { searched++ }
        override fun release() { released++ }
        override fun read(nowMs: Long, originMs: Long): List<Packet> {
            if (!worn) throw StrapDisconnected()
            val target = (nowMs - originMs) * 130 / 1000
            val from = maxOf(source.position, target - 130)
            if (from > source.position) source.skip((from - source.position).toInt())
            if (target <= from) return emptyList()
            return listOf(Packet(from, source.next((target - from).toInt()), nowMs - originMs))
        }
    }

    private val strap = Strap()
    private fun engine() = EkgEngine(dir, { now }, { Settings() }, { strap }, { 1L shl 40 }, { "Polar H10" })
    private val e = engine()

    private fun run(seconds: Int) = repeat(seconds) { now += 1000; e.tick() }
    private fun minutes(n: Int) = run(n * 60)

    @Test fun `paused with the strap on never rests`() {
        e.rideState(Ride.RECORDING); run(20)
        e.rideState(Ride.PAUSED_MANUAL); minutes(90)
        assertFalse(e.resting)
        assertEquals(0, strap.released)
    }

    @Test fun `strap missing while riding never rests`() {
        e.rideState(Ride.RECORDING); run(20)
        strap.worn = false; minutes(90)
        assertFalse(e.resting)
        assertEquals(FieldKind.STRAP_LOST, e.field().kind)
        assertEquals(0, strap.released)
    }

    @Test fun `paused and strap missing rests after thirty minutes, not before`() {
        for (pause in listOf(Ride.PAUSED_AUTO, Ride.PAUSED_MANUAL)) {
            strap.worn = true
            e.rideState(Ride.RECORDING); run(20)
            strap.worn = false; e.rideState(pause); minutes(29)
            assertFalse(e.resting, "$pause")
            run(61)
            assertTrue(e.resting, "$pause")
            assertNotNull(e.activeId, "the recording stays open")
            val asked = strap.connects
            minutes(60)
            e.searchAgain(); run(5) // the screen comes on while still paused
            assertEquals(asked, strap.connects, "no search while resting")
            val f = e.field()
            assertEquals(FieldKind.RESTING, f.kind)
            assertEquals("Gurt fehlt, Suche ruht", f.headline)
            assertEquals("Aufnahme offen. Weiterfahren sucht wieder.", f.detail)
            assertEquals(listOf(FieldAction.STOP, FieldAction.MARKER), f.actions)
            e.rideState(Ride.IDLE)
            assertFalse(e.resting)
        }
        assertEquals(2, strap.released)
    }

    @Test fun `the half hour counts from the moment both are true`() {
        e.rideState(Ride.RECORDING); run(20)
        strap.worn = false; minutes(45)
        e.rideState(Ride.PAUSED_AUTO); minutes(29)
        assertFalse(e.resting)
        strap.worn = true; minutes(1) // the strap comes back for a moment
        strap.worn = false; minutes(29)
        assertFalse(e.resting)
        minutes(2)
        assertTrue(e.resting)
    }

    @Test fun `a strap put back just before the half hour is not rested past`() {
        e.rideState(Ride.RECORDING); run(20)
        strap.worn = false; run(3); e.rideState(Ride.PAUSED_AUTO)
        run(30 * 60 - 1)
        strap.worn = true // between two tries of the pipeline, which are 15 s apart by now
        run(30)
        assertFalse(e.resting)
        assertEquals(0, strap.released)
    }

    @Test fun `riding on after a long rest searches again and records into the same file`() {
        e.rideState(Ride.RECORDING); run(20)
        val id = e.activeId
        strap.worn = false; e.rideState(Ride.PAUSED_MANUAL); minutes(240)
        strap.worn = true
        val asked = strap.connects
        e.rideState(Ride.RECORDING)
        assertFalse(e.resting)
        run(1)
        assertEquals(asked + 1, strap.connects, "at once, no waiting for the next turn")
        run(20)
        assertEquals(id, e.activeId)
        assertEquals(FieldKind.RUNNING, e.field().kind)
        e.rideState(Ride.IDLE)
        val s = e.store.list().single()
        assertEquals(RecordingState.COMPLETE, s.state)
        val c = JournalReader.read(File(dir, "${s.id}.journal"))
        assertEquals(1, c.gaps.size, "the pause without the strap is one honest gap")
        assertEquals(240 * 60.0, s.gapSeconds, 60.0)
        val reference = EcgSimulator(seed = 7).next(((now - start) / 1000 * 130).toInt())
        c.samples.forEach { b -> b.values.forEachIndexed { i, v -> assertEquals(reference[(b.firstIndex + i).toInt()], v) } }
    }

    @Test fun `everything measured is on storage before it rests`() {
        e.rideState(Ride.RECORDING); run(23) // a block of five seconds is not full
        strap.worn = false; e.rideState(Ride.PAUSED_AUTO); minutes(31)
        assertTrue(e.resting)
        val recovered = engine().store.list().single() // the process dies while resting
        assertEquals(RecordingState.RECOVERED, recovered.state)
        val saved = JournalReader.read(File(dir, "${recovered.id}.journal")).samples.sumOf { it.values.size }
        assertEquals(23 * 130, saved)
    }

    @Test fun `riding on searches a missing strap directly again`() {
        e.rideState(Ride.RECORDING); run(20)
        strap.worn = false; e.rideState(Ride.PAUSED_AUTO); minutes(5)
        val before = strap.searched
        e.rideState(Ride.RECORDING)
        assertEquals(before + 1, strap.searched)
        e.rideState(Ride.RECORDING) // the same state again is no news
        assertEquals(before + 1, strap.searched)
    }
}
