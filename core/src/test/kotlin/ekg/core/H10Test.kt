package ekg.core

import java.io.File
import kotlin.test.*

class H10Test {
    private fun frame(vararg uv: Int, type: Int = 0, frameType: Int = 0): ByteArray {
        val out = ByteArray(10 + uv.size * 3)
        out[0] = type.toByte(); out[9] = frameType.toByte()
        uv.forEachIndexed { i, v -> repeat(3) { b -> out[10 + i * 3 + b] = (v shr (8 * b)).toByte() } }
        return out
    }

    @Test fun `EKG-Paket nach Polar-PMD - 3 Byte je Wert, vorzeichenrichtig`() {
        assertContentEquals(shortArrayOf(0, 1234, -567), PolarPmd.parseEcg(frame(0, 1234, -567)))
        assertContentEquals(shortArrayOf(32767, -32767), PolarPmd.parseEcg(frame(100_000, -100_000)))
    }

    @Test fun `fremde oder kaputte Pakete ergeben nichts statt Werten`() {
        assertNull(PolarPmd.parseEcg(frame(1, type = 2)))
        assertNull(PolarPmd.parseEcg(frame(1, frameType = 0x80)))
        assertNull(PolarPmd.parseEcg(ByteArray(5)))
        assertNull(PolarPmd.parseEcg(frame(1).copyOf(12)))
    }

    @Test fun `Ankunftsschwankung ist keine Luecke, ein Aussetzer schon`() {
        val ix = PacketIndexer(130)
        assertEquals(0L, ix.place(560, 73))      // erstes Paket nach ~0,56 s
        assertEquals(73L, ix.place(1400, 73))    // 0,3 s später als erwartet: weiter ohne Lücke
        assertEquals(146L, ix.place(1500, 73))   // zwei auf einmal: nie überlappen
        assertEquals(219L + 8_500 * 130 / 1000 - 73, ix.place(10_000, 73)) // 8.5 s after the last packet: gap
    }

    /** Packets as a strap sends them whose clock runs at [rate] instead of 130 Hz; [arrive] maps the send time to the arrival. */
    private fun PacketIndexer.packets(n: Int, rate: Double, arrive: (Double) -> Double = { it }): List<Long> = (1..n).map { k ->
        val sec = k * 73 / rate
        place((arrive(sec) * 1000).toLong(), 73, 1_000_000_000_000 + (sec * 1e9).toLong())
    }

    @Test fun `a strap that runs two or five percent off has no gaps`() {
        for (rate in listOf(130 * 0.95, 130 * 0.98, 130.0, 130 * 1.02, 130 * 1.05)) {
            val placed = PacketIndexer(130).packets(6000, rate) // almost an hour
            assertEquals(placed.first() + 5999 * 73L, placed.last(), "strap at $rate Hz")
        }
    }

    @Test fun `without strap times a slow strap has no gaps either`() {
        val ix = PacketIndexer(130)
        val placed = (1..6000).map { ix.place((it * 73 / 127.4 * 1000).toLong(), 73) }
        assertEquals(placed.first() + 5999 * 73L, placed.last())
    }

    @Test fun `a radio stall that delivers everything late is no gap`() {
        // nothing for 4 s, then all packets at once
        val placed = PacketIndexer(130).packets(100, 130.0) { if (it in 20.0..24.0) 24.0 else it }
        assertEquals(placed.first() + 99 * 73L, placed.last())
    }

    @Test fun `a single lost packet is a gap of its size`() {
        val ix = PacketIndexer(130)
        val step = 73 * 1_000_000_000L / 130
        assertEquals(0L, ix.place(560, 73, step))
        assertEquals(146L, ix.place(1690, 73, 3 * step), "one packet of 73 values is missing")
    }

    @Test fun `a gap late in a recording is not mixed up with the drift since the start`() {
        val ix = PacketIndexer(130)
        val before = ix.packets(6000, 127.4).last() + 73
        val sec = 6000 * 73 / 127.4 + 30 + 73 / 127.4 // 30 s without a link
        val after = ix.place((sec * 1000).toLong(), 73, 1_000_000_000_000 + (sec * 1e9).toLong())
        assertEquals(30.0 * 130, (after - before).toDouble(), 10.0)
    }

    @Test fun `a strap that was off in between counts by arrival`() {
        val ix = PacketIndexer(130)
        ix.place(10_000, 73, 900_000_000_000)
        val first = ix.place(40_000, 73, 1_000_000_000) // its clock starts again
        assertEquals(10_000L * 130 / 1000 + 30_000L * 130 / 1000 - 73, first)
    }

    @Test fun `neuer Beginn zaehlt neu`() {
        val ix = PacketIndexer(130)
        ix.place(60_000, 73)
        ix.reset()
        assertEquals(0L, ix.place(560, 73))
    }

    @Test fun `Gurtname bleibt bei der Aufzeichnung und geht mit ihr weg`() {
        var now = 1_796_799_600_000L
        val dir = File.createTempFile("ekgstrap", "").also { it.delete(); it.mkdirs() }
        var name = "Beispieldaten"
        val e = EkgEngine(dir, { now }, { Settings() }, { SimulatedStrap(EcgSimulator(1), emptyList()) }, { 1L shl 40 }, { name })
        e.rideState(Ride.RECORDING); repeat(12) { now += 500; e.tick() }; e.rideState(Ride.IDLE)
        name = "Polar H10"
        val s = e.store.list().single()
        assertEquals("Beispieldaten", s.strap)
        e.store.delete(s.id, confirmed = true)
        assertEquals(emptyList(), dir.list()!!.toList())
    }
}
