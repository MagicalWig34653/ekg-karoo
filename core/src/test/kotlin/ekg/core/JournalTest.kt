package ekg.core

import java.io.File
import kotlin.test.*

class JournalTest {
    private fun tmp(): File = File.createTempFile("ekg", ".journal").also { it.delete(); it.deleteOnExit() }

    @Test fun `round trip of header, blocks, marker and end`() {
        val f = tmp()
        val w = JournalWriter.create(f, sampleRateHz = 130, startEpochMs = 1_700_000_000_000L)
        w.appendSamples(0, shortArrayOf(1, -2, 3))
        w.appendMarker(2, MarkerSource.LAP_BUTTON)
        w.close(CloseReason.NORMAL)
        val c = JournalReader.read(f)
        assertEquals(130, c.sampleRateHz)
        assertEquals(1_700_000_000_000L, c.startEpochMs)
        assertEquals(JournalStatus.COMPLETE, c.status)
        assertContentEquals(shortArrayOf(1, -2, 3), c.samples.single().values)
        assertEquals(0L, c.samples.single().firstIndex)
        assertEquals(listOf(Marker(2, MarkerSource.LAP_BUTTON)), c.markers)
        assertEquals(CloseReason.NORMAL, c.closeReason)
    }

    @Test fun `a gap stays visible as a jump in the index`() {
        val f = tmp()
        val w = JournalWriter.create(f, 130, 0)
        w.appendSamples(0, ShortArray(10))
        w.appendSamples(200, ShortArray(10))
        w.close(CloseReason.NORMAL)
        val c = JournalReader.read(f)
        assertEquals(listOf(GapInfo(10, 200)), c.gaps)
        assertEquals(20, c.samples.sumOf { it.values.size })
    }

    @Test fun `a file without an end is open`() {
        val f = tmp()
        val w = JournalWriter.create(f, 130, 0)
        w.appendSamples(0, ShortArray(5))
        // no close: crash
        assertEquals(JournalStatus.OPEN, JournalReader.read(f).status)
    }

    @Test fun `a broken checksum is detected`() {
        val f = tmp()
        val w = JournalWriter.create(f, 130, 0)
        w.appendSamples(0, ShortArray(50) { it.toShort() })
        w.appendSamples(50, ShortArray(50) { it.toShort() })
        w.close(CloseReason.NORMAL)
        val bytes = f.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x55).toByte()
        f.writeBytes(bytes)
        assertEquals(JournalStatus.DAMAGED, JournalReader.read(f).status)
    }

    @Test fun `recovery after truncation at any spot gives an intact file with a growing prefix`() {
        val ref = tmp()
        val w = JournalWriter.create(ref, 130, 5)
        repeat(4) { w.appendSamples(it * 100L, ShortArray(100) { i -> (it * 100 + i).toShort() }) }
        w.appendMarker(150, MarkerSource.LAP_BUTTON)
        val full = ref.readBytes()
        val headerLen = JournalFormat.HEADER_SIZE
        var lastCount = -1
        for (cut in headerLen..full.size) {
            val f = tmp(); f.writeBytes(full.copyOf(cut))
            val r = Journal.recover(f)
            val c = JournalReader.read(f)
            assertEquals(JournalStatus.COMPLETE, c.status, "cut=$cut")
            assertEquals(CloseReason.RECOVERED, c.closeReason, "cut=$cut")
            val n = c.samples.sumOf { it.values.size }
            assertTrue(n >= lastCount, "monotonic at cut=$cut")
            lastCount = n
            // all values read match the original
            c.samples.forEach { b -> b.values.forEachIndexed { i, v -> assertEquals((b.firstIndex + i).toShort(), v) } }
            assertTrue(r.discardedBytes >= 0)
        }
        assertEquals(400, lastCount)
    }

    @Test fun `recovering a clean file changes nothing`() {
        val f = tmp()
        val w = JournalWriter.create(f, 130, 0)
        w.appendSamples(0, ShortArray(10)); w.close(CloseReason.NORMAL)
        val before = f.readBytes()
        val r = Journal.recover(f)
        assertFalse(r.changed)
        assertContentEquals(before, f.readBytes())
    }

    @Test fun `a broken header is not recovered`() {
        val f = tmp(); f.writeBytes(ByteArray(40) { 1 })
        assertFailsWith<JournalException> { Journal.recover(f) }
    }

    @Test fun `excerpt and overview show gaps as missing values`() {
        val f = File.createTempFile("ekgwin", ".journal")
        val w = JournalWriter.create(f, 130, 0)
        w.appendSamples(0, shortArrayOf(1, 2, 3))
        w.appendSamples(6, shortArrayOf(7, 8))
        w.close(CloseReason.NORMAL)
        val c = JournalReader.read(f)
        val gap = JournalContents.MISSING
        assertEquals(8, c.sampleCount)
        assertContentEquals(shortArrayOf(2, 3, gap, gap, gap, 7, 8, gap), c.window(1, 8))
        assertContentEquals(shortArrayOf(1, 2, 3, 3, gap, gap, 7, 8), c.envelope(4))
        assertContentEquals(shortArrayOf(gap, 1), c.window(-1, 2))
    }

    /** Storage that fills up in the middle of a block. */
    private class FullStorage(file: File) : java.io.RandomAccessFile(file, "rw") {
        var full = false
        override fun write(b: ByteArray) {
            if (!full) return super.write(b)
            super.write(b, 0, b.size / 2)
            throw java.io.IOException("full")
        }
    }

    @Test fun `half a block on full storage does not cost what is written later`() {
        val f = tmp()
        JournalWriter.create(f, 130, 0).close(CloseReason.NORMAL)
        val raf = FullStorage(f)
        raf.setLength(JournalFormat.header(130, 0).size.toLong()); raf.seek(raf.length())
        val w = JournalWriter(raf)
        w.appendSamples(0, ShortArray(10) { 1 })
        raf.full = true
        assertFailsWith<java.io.IOException> { w.appendSamples(10, ShortArray(10) { 2 }) }
        raf.full = false
        w.appendSamples(10, ShortArray(10) { 2 })
        w.close(CloseReason.NORMAL)
        val c = JournalReader.read(f)
        assertEquals(JournalStatus.COMPLETE, c.status)
        assertEquals(20, c.samples.sumOf { it.values.size })
    }

    @Test fun `files of version 1 without clock and marker time stay readable`() {
        val f = File.createTempFile("ekgj", ".journal").also { it.deleteOnExit() }
        val old = JournalFormat.header(130, 1_000L).also { it[4] = 1 }
        java.nio.ByteBuffer.wrap(old).putInt(JournalFormat.HEADER_SIZE - 4, JournalFormat.crc(old, 0, JournalFormat.HEADER_SIZE - 4))
        val values = java.nio.ByteBuffer.allocate(8 + 2 * 1300).putLong(0)
        val marker = java.nio.ByteBuffer.allocate(9).putLong(650).put(MarkerSource.FIELD_TAP.code.toByte())
        f.writeBytes(old + JournalFormat.block(JournalFormat.T_SAMPLES, values.array()) +
            JournalFormat.block(JournalFormat.T_MARKER, marker.array()) + JournalFormat.block(JournalFormat.T_END, byteArrayOf(0)))
        val c = JournalReader.read(f)
        assertEquals(JournalStatus.COMPLETE, c.status)
        assertEquals(5.0, c.seconds(c.markers.single()))
        assertEquals(10.0, c.seconds(c.sampleCount.toLong()))
    }
}
