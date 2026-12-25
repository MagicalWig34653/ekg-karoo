package ekg.core

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class StoreCacheTest {
    private fun dir() = Files.createTempDirectory("ekgcache").toFile().apply { deleteOnExit() }

    private fun open(d: File, name: String, seconds: Int): File {
        val f = File(d, "$name.journal")
        JournalWriter.create(f, 130, 7).appendSamples(0, ShortArray(130 * seconds))
        return f
    }

    @Test fun `a file that grew is read again`() {
        val d = dir(); val f = open(d, "a", 5)
        val store = RecordingStore(d)
        assertEquals(5.0, store.list().single().durationSec, 1e-9)
        JournalWriter.create(f, 130, 7).appendSamples(0, ShortArray(130 * 9))
        assertEquals(9.0, store.list().single().durationSec, 1e-9)
    }

    @Test fun `a file with a new modification time is read again, an untouched one is not`() {
        val d = dir(); val f = open(d, "a", 5)
        val store = RecordingStore(d)
        store.list()
        val time = f.lastModified()
        f.writeBytes(ByteArray(f.length().toInt()) { 3 }) // same size, unreadable now
        f.setLastModified(time)
        assertEquals(RecordingState.OPEN, store.list().single().state, "same size and time: taken from memory")
        f.setLastModified(time + 2000)
        assertEquals(RecordingState.UNREADABLE, store.list().single().state)
    }

    @Test fun `export mark and strap name are never taken from memory`() {
        val d = dir(); val f = open(d, "a", 5)
        val store = RecordingStore(d)
        assertFalse(store.list().single().exported)
        File(f.path + ".exported").writeText("x")
        File(f.path + ".strap").writeText("Polar H10")
        val s = store.list().single()
        assertTrue(s.exported)
        assertEquals("Polar H10", s.strap)
    }

    @Test fun `recovery touches only the files it is given`() {
        val d = dir(); open(d, "left", 5); open(d, "new", 5)
        val store = RecordingStore(d)
        assertEquals(setOf("left", "new"), store.ids())
        assertEquals(listOf("left"), store.recover(setOf("left", "gone")))
        assertEquals(mapOf("left" to RecordingState.RECOVERED, "new" to RecordingState.OPEN), store.list().associate { it.id to it.state })
    }
}
