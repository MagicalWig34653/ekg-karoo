package ekg.core

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Real crash: a child process writes, gets killed, then recovery. */
class CrashTest {
    @Test fun `a process killed in the middle of a recording leaves an intact file`() {
        val dir = File.createTempFile("ekgcrash", "").also { it.delete(); it.mkdirs() }
        val f = File(dir, "aufz.journal")
        val ready = File(dir, "bereit")
        val java = File(System.getProperty("java.home"), "bin/java").path
        val cp = System.getProperty("ekg.classpath")
        val p = ProcessBuilder(java, "-cp", cp, "ekg.core.CrashWriterKt", f.path, ready.path, "42")
            .redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            // wait until at least 6 blocks are on disk
            while (!ready.exists() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(ready.exists(), "child did not get going: " + File(dir, "log.txt").readText())
            Thread.sleep(37) // hit in the middle of a write
        } finally {
            p.destroyForcibly()
            p.waitFor(10, TimeUnit.SECONDS)
        }
        val before = JournalReader.read(f)
        assertEquals(JournalStatus.OPEN, before.status, "no clean end expected")
        val rec = Journal.recover(f)
        val c = JournalReader.read(f)
        assertEquals(JournalStatus.COMPLETE, c.status)
        assertEquals(CloseReason.RECOVERED, c.closeReason)
        assertTrue(rec.samplesKept >= 6 * 650, "kept: ${rec.samplesKept}")
        // content = exactly the start of the deterministic sequence, nothing made up, no gap
        val expect = EcgSimulator(seed = 42).next(rec.samplesKept)
        val got = c.samples.flatMap { it.values.toList() }.toShortArray()
        assertContentEquals(expect, got)
        assertTrue(c.gaps.isEmpty())
        // the recovered file can be appended to and recovered again without change
        assertFalse(Journal.recover(f).changed)
    }
}
