package ekg.core

import java.io.File
import kotlin.test.*

private class FakeRadio(var available: Boolean = true) : H10Radio {
    var opened = 0
    var closed = 0
    val lowPower = ArrayList<Boolean>()
    override fun open(lowPower: Boolean): Boolean { opened++; this.lowPower += lowPower; return available }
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

    /** Asks every second like the pipeline does (at most every 15 s there), from [from] to [to] seconds. */
    private fun H10Strap.search(from: Int, to: Int) { for (s in from..to) connect(now + s * 1000L) }

    @Test fun `after two minutes without the strap it waits in low power and leaves the request open`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.search(0, 119)
        assertEquals(List(12) { false }, radio.lowPower, "as before: a new direct try every ten seconds")
        strap.search(120, 3600)
        assertEquals(List(12) { false } + true, radio.lowPower, "one low power request, never restarted")
        strap.onLost() // the link attempt failed
        strap.search(3601, 3700)
        assertEquals(List(12) { false } + true + true, radio.lowPower)
    }

    @Test fun `short dropouts are searched directly, each one for two minutes of its own`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.connect(now); strap.onStreaming(); strap.connect(now + 1_000)
        for (s in listOf(100, 500, 900)) {
            strap.onLost(); strap.search(s, s + 60)
            strap.onStreaming(); strap.connect(now + (s + 61) * 1000L)
        }
        assertFalse(true in radio.lowPower)
    }

    @Test fun `searching again is direct for half a minute, then low power`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.search(0, 600)
        radio.lowPower.clear()
        strap.searchAgain(now + 601_000)
        strap.search(601, 629)
        assertEquals(listOf(false, false, false), radio.lowPower)
        strap.search(630, 900)
        assertEquals(listOf(false, false, false, true), radio.lowPower)
    }

    @Test fun `searching again early does not shorten the first two minutes`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.search(0, 10)
        strap.searchAgain(now + 10_000)
        strap.search(11, 119)
        assertFalse(true in radio.lowPower)
    }

    @Test fun `after release the search starts over, directly`() {
        val radio = FakeRadio()
        val strap = H10Strap(radio)
        strap.search(0, 300)
        strap.release()
        strap.connect(now + 301_000)
        assertEquals(false, radio.lowPower.last())
        assertEquals(radio.opened - 1, radio.closed, "the request before was given up")
    }

    /** A ride with a slow strap (127.4 Hz instead of 130), from the radio packets to the file. */
    private inner class SlowRide {
        var clock = now
        val dir = File.createTempFile("ekgh10", "").also { it.delete(); it.mkdirs() }
        val strap = H10Strap(FakeRadio())
        val engine = EkgEngine(dir, { clock }, { Settings() }, { strap }, { 1L shl 40 }, { "Polar H10" })
        private val source = EcgSimulator(seed = 5, bpm = 72)
        private var sent = 0
        val elapsed get() = (clock - now) / 1000.0

        init { engine.rideState(Ride.RECORDING); strap.onControl(bytes(0xF0, 0x02, 0x00, 0x00, 0x00)) }

        fun drive(seconds: Int, linked: Boolean = true, stall: Boolean = false) {
            val held = ArrayList<ByteArray>()
            repeat(seconds * 10) {
                clock += 100
                while ((sent + 1) * 73 / 127.4 * 1000 <= clock - now) {
                    sent++
                    val data = PolarPmd.frame(source.next(73), 1_000_000_000_000 + (sent * 73 / 127.4 * 1e9).toLong())
                    if (linked && stall) held += data else if (linked) strap.onData(data, clock)
                }
                if (it % 5 == 0) engine.tick()
            }
            held.forEach { strap.onData(it, clock) }
        }

        fun loseLink(seconds: Int) {
            strap.onLost()
            drive(seconds, linked = false)
            strap.connect(clock); strap.onStreaming()
        }

        fun end(): RecordingSummary { engine.rideState(Ride.IDLE); return engine.store.list().single() }
        fun journal(s: RecordingSummary) = File(dir, "${s.id}.journal")
    }

    @Test fun `packets of a slow strap end up in the export with exactly the one real gap`() {
        val r = SlowRide()
        r.drive(300)
        r.drive(3, stall = true)
        r.drive(60)
        assertEquals("keine", r.engine.field().gapText, "no gap from drift or late packets")
        r.loseLink(20)
        r.drive(120)

        val s = r.end()
        assertEquals(RecordingState.COMPLETE, s.state)
        val c = JournalReader.read(r.journal(s))
        assertEquals(1, c.gaps.size)
        assertEquals(20.0, s.gapSeconds, 3.0)
        val res = Exporter.export(r.journal(s), File(r.dir, "usb"), "x")
        assertEquals(c.samples.sumOf { it.values.size } + 1, res.csv.readLines().size)
    }

    @Test fun `a marker has one time, the moment of the tap, in the field, the recording and the export`() {
        val r = SlowRide()
        val taps = ArrayList<Double>()
        val shown = ArrayList<String>()
        fun tap() {
            assertTrue(r.engine.marker(MarkerSource.FIELD_TAP))
            taps += r.elapsed
            shown += r.engine.field().markerText.substringAfter("letzter bei ")
        }
        r.drive(17); r.clock += 400; tap()    // between two packets
        r.drive(1200); tap()                  // the strap is 24 s behind the clock by now
        r.strap.onLost(); r.drive(300, linked = false); tap(); r.strap.connect(r.clock); r.strap.onStreaming()
        r.drive(900); tap()
        r.drive(5)
        val whole = r.elapsed

        val s = r.end()
        val c = JournalReader.read(r.journal(s))
        assertEquals(listOf("0:17", "20:17", "25:17", "40:17"), shown)
        assertEquals(shown, c.markers.map { Format.short(c.seconds(it)) }, "the same time in the recording")
        assertEquals((taps[0] * 127.4), c.markers[0].sampleIndex.toDouble(), 70.0, "on the beat of the tap")
        assertEquals((taps[1] * 127.4), c.markers[1].sampleIndex.toDouble(), 70.0, "on the beat of the tap")
        taps.forEachIndexed { i, t -> assertEquals(t, c.seconds(c.markers[i].sampleIndex), 1.0, "place of marker ${i + 1} on the strip") }
        assertEquals(whole, s.durationSec, 1.0, "as long as the clock in the field said")

        val res = Exporter.export(r.journal(s), File(r.dir, "usb"), "x")
        val events = res.events.readLines().filter { it.startsWith("marker,") }.map { it.split(',')[2].toDouble() }
        taps.zip(events).forEach { (t, e) -> assertEquals(t, e, 0.01) }
        assertEquals(whole, res.csv.readLines().last().split(',')[1].toDouble(), 1.0)
        val times = res.csv.readLines().drop(1).map { it.split(',')[1].toDouble() }
        assertTrue(times.zipWithNext().all { (a, b) -> b > a }, "time only goes forward")
    }

    @Test fun `a marker after the last value stays on the strip`() {
        val r = SlowRide()
        r.drive(60)
        r.strap.onLost(); r.drive(30, linked = false)
        r.engine.marker(MarkerSource.FIELD_TAP)
        val s = r.end()
        val c = JournalReader.read(r.journal(s))
        assertEquals("1:30", Format.short(c.seconds(c.markers.single())))
        assertEquals(listOf(780 to 1), c.strip(c.sampleCount - 780, 780).markers)
        Exporter.export(r.journal(s), File(r.dir, "usb"), "x")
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
