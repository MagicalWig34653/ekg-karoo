package ekg.core

import java.io.File
import kotlin.test.*

private class FakeRadio(var available: Boolean = true) : H10Radio {
    var opened = 0
    var closed = 0
    override fun open(): Boolean { opened++; return available }
    override fun close() { closed++ }
}

/** The H10 without Bluetooth, checked against the Polar PMD specification and SDK (2026-12-23). */
class H10StrapTest {
    private val now = 1_796_799_600_000L

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun packet(ns: Long = 0) = PolarPmd.frame(ShortArray(73) { 5 }, ns)

    @Test fun `ECG commands match the Polar specification`() {
        assertContentEquals(bytes(0x02, 0x00, 0x00, 0x01, 0x82, 0x00, 0x01, 0x01, 0x0E, 0x00), PolarPmd.START_ECG)
        assertContentEquals(bytes(0x03, 0x00), PolarPmd.STOP_ECG)
        assertEquals(PolarPmd.MTU, packet().size + 3)
    }

    @Test fun `packet with values and strap time round trip`() {
        val v = shortArrayOf(0, 1200, -567, 32767, -32767)
        val data = PolarPmd.frame(v, 0x0123_4567_89AB_CDEF)
        assertContentEquals(v, PolarPmd.parseEcg(data))
        assertEquals(0x0123_4567_89AB_CDEF, PolarPmd.timestampNs(data))
    }

    @Test fun `connected only when the strap delivers, values keep their place in time`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        assertFalse(strap.connect(now))
        assertEquals(1, radio.opened)
        strap.onStreaming()
        assertTrue(strap.connect(now + 100))
        strap.onData(packet(), now + 560)
        val got = strap.read(now + 600, now)
        assertEquals(1, got.size)
        assertEquals(0, got[0].firstIndex)
        assertEquals(73, got[0].values.size)
        strap.onData(ByteArray(3), now + 700) // foreign packet: nothing
        assertTrue(strap.read(now + 800, now).isEmpty())
        strap.onBattery(62)
        assertEquals(62, strap.batteryPercent)
    }

    @Test fun `streaming starts with the answer of the strap, not before`() {
        for (status in listOf(0, 6)) { // success, already in state
            val strap = H10Strap(FakeRadio())
            strap.connect(now)
            assertFalse(strap.streaming)
            strap.onControl(bytes(0xF0, 0x02, 0x00, status, 0x00))
            assertTrue(strap.streaming)
            assertTrue(strap.connect(now + 100))
        }
    }

    @Test fun `a refused start is retried instead of waiting forever`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now)
        strap.onControl(bytes(0xF0, 0x02, 0x00, 0x0A, 0x00)) // invalid MTU
        assertFalse(strap.connect(now + 1000))
        assertEquals(2, radio.opened)
    }

    @Test fun `answers about something else change nothing`() {
        val strap = H10Strap(FakeRadio())
        strap.connect(now)
        strap.onControl(bytes(0xF0, 0x03, 0x00, 0x00, 0x00)) // stop
        strap.onControl(bytes(0xF0, 0x02, 0x02, 0x00, 0x00)) // acceleration
        strap.onControl(bytes(0x0F, 0x05, 0x00))             // feature list
        strap.onControl(bytes(0xF0, 0x02))                   // broken
        assertFalse(strap.streaming)
        strap.onControl(bytes(0xF0, 0x02, 0x00, 0x00))
        strap.onControl(bytes(0x01, 0x02))                   // strap stopped the acceleration stream
        assertTrue(strap.streaming)
    }

    @Test fun `the strap ending the stream is a loss`() {
        val strap = H10Strap(FakeRadio())
        strap.connect(now); strap.onStreaming()
        strap.onControl(bytes(0x01, 0x00))
        assertFailsWith<StrapDisconnected> { strap.read(now + 100, now) }
    }

    @Test fun `a loss is reported and then connected again`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now); strap.onStreaming()
        strap.onLost()
        assertFailsWith<StrapDisconnected> { strap.read(now + 100, now) }
        assertFalse(strap.connect(now + 1100))
        assertEquals(2, radio.opened)
        assertEquals(1, radio.closed)
    }

    @Test fun `without an answer it starts over after ten seconds, without Bluetooth it asks every time`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now)
        strap.connect(now + 5_000)
        assertEquals(1, radio.opened)
        strap.connect(now + 11_000)
        assertEquals(2, radio.opened)
        val off = FakeRadio(available = false)
        val s2 = H10Strap(off)
        assertFalse(s2.connect(now)); assertFalse(s2.connect(now + 1000))
        assertEquals(2, off.opened)
    }

    @Test fun `a link in setup has time for the pairing dialog, but not forever`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now)
        strap.onLinked(now + 2_000)
        strap.connect(now + 40_000)
        assertEquals(0, radio.closed)
        strap.connect(now + 48_000)
        assertEquals(1, radio.closed)
        assertEquals(2, radio.opened)
    }

    @Test fun `a silent stream counts as lost after ten seconds`() {
        val strap = H10Strap(FakeRadio())
        strap.connect(now); strap.onStreaming(); strap.connect(now + 100)
        strap.onData(packet(), now + 600)
        assertEquals(1, strap.read(now + 700, now).size)
        assertTrue(strap.read(now + 10_000, now).isEmpty())
        assertFailsWith<StrapDisconnected> { strap.read(now + 10_700, now) }
    }

    /** From radio packets to the exported file: a slow strap (127.4 Hz), one loss of 20 s, a stall that delivers late. */
    @Test fun `packets of a slow strap end up in the export with exactly the one real gap`() {
        var clock = now
        val dir = File.createTempFile("ekgh10", "").also { it.delete(); it.mkdirs() }
        val strap = H10Strap(FakeRadio())
        val e = EkgEngine(dir, { clock }, { Settings() }, { strap }, { 1L shl 40 }, { "Polar H10" })
        val source = EcgSimulator(seed = 5, bpm = 72)
        var sent = 0
        fun drive(seconds: Int, linked: Boolean = true, stall: Boolean = false) {
            val held = ArrayList<ByteArray>()
            repeat(seconds * 10) {
                clock += 100
                while ((sent + 1) * 73 / 127.4 * 1000 <= clock - now) {
                    sent++
                    val data = PolarPmd.frame(source.next(73), 1_000_000_000_000 + (sent * 73 / 127.4 * 1e9).toLong())
                    if (linked && stall) held += data else if (linked) strap.onData(data, clock)
                }
                if (it % 5 == 0) e.tick()
            }
            held.forEach { strap.onData(it, clock) }
        }
        e.rideState(Ride.RECORDING); strap.onControl(bytes(0xF0, 0x02, 0x00, 0x00, 0x00))
        drive(300)
        drive(3, stall = true)
        drive(60)
        assertEquals("keine", e.field().gapText, "no gap from drift or late packets")
        strap.onLost()
        drive(20, linked = false)
        strap.connect(clock); strap.onStreaming()
        drive(120)
        e.rideState(Ride.IDLE)

        val s = e.store.list().single()
        assertEquals(RecordingState.COMPLETE, s.state)
        val c = JournalReader.read(File(dir, "${s.id}.journal"))
        assertEquals(1, c.gaps.size)
        assertEquals(20.0, s.gapSeconds, 3.0)
        val res = Exporter.export(File(dir, "${s.id}.journal"), File(dir, "usb"), "x")
        assertEquals(c.samples.sumOf { it.values.size } + 1, res.csv.readLines().size)
    }

    @Test fun `setting the clock forward is not silence`() {
        val strap = H10Strap(FakeRadio())
        strap.connect(now); strap.onStreaming(); strap.connect(now + 100)
        strap.onData(packet(), now + 600)
        strap.read(now + 700, now)
        strap.clockMoved(3_600_000)
        assertTrue(strap.read(now + 3_600_000 + 1_000, now + 3_600_000).isEmpty()) // would throw as ten seconds of silence
    }
}
