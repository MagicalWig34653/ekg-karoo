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
        assertEquals(10L * 130 - 73, ix.place(10_000, 73)) // 8 s Funkstille: Lücke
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
