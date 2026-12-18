package ekg.core

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Echter Absturz: Kind-Prozess schreibt, wird hart beendet, danach Rettung. */
class CrashTest {
    @Test fun `Prozess hart beendet mitten in der Aufzeichnung ergibt heile Datei`() {
        val dir = File.createTempFile("ekgcrash", "").also { it.delete(); it.mkdirs() }
        val f = File(dir, "aufz.journal")
        val ready = File(dir, "bereit")
        val java = File(System.getProperty("java.home"), "bin/java").path
        val cp = System.getProperty("ekg.classpath")
        val p = ProcessBuilder(java, "-cp", cp, "ekg.core.CrashWriterKt", f.path, ready.path, "42")
            .redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            // warten bis mindestens 6 Blocks auf der Platte sind
            while (!ready.exists() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(ready.exists(), "Kind kam nicht in Gang: " + File(dir, "log.txt").readText())
            Thread.sleep(37) // mitten in einen Schreibvorgang treffen
        } finally {
            p.destroyForcibly()
            p.waitFor(10, TimeUnit.SECONDS)
        }
        val before = JournalReader.read(f)
        assertEquals(JournalStatus.OPEN, before.status, "kein sauberes Ende erwartet")
        val rec = Journal.recover(f)
        val c = JournalReader.read(f)
        assertEquals(JournalStatus.COMPLETE, c.status)
        assertEquals(CloseReason.RECOVERED, c.closeReason)
        assertTrue(rec.samplesKept >= 6 * 650, "behalten: ${rec.samplesKept}")
        // Inhalt = exakt der Anfang der deterministischen Folge, nichts erfunden, keine Luecke
        val expect = EcgSimulator(seed = 42).next(rec.samplesKept)
        val got = c.samples.flatMap { it.values.toList() }.toShortArray()
        assertContentEquals(expect, got)
        assertTrue(c.gaps.isEmpty())
        // gerettete Datei laesst sich weiter anhaengen / erneut retten ohne Aenderung
        assertFalse(Journal.recover(f).changed)
    }
}
