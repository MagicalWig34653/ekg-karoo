package ekg.core

import java.io.File
import kotlin.test.*

class RecorderTest {
    private fun tmp(): File = File.createTempFile("ekg", ".journal").also { it.delete(); it.deleteOnExit() }

    @Test fun `schreibt Blocks zu je fuenf Sekunden`() {
        val f = tmp()
        val rec = Recorder(JournalWriter.create(f, 130, 0))
        val sim = EcgSimulator(seed = 1)
        rec.feed(0, sim.next(130 * 12))   // 12 s
        // vor dem Stopp: zwei volle Blocks auf der Platte, Rest (2 s) noch im Speicher
        val mid = JournalReader.read(f)
        assertEquals(listOf(650, 650), mid.samples.map { it.values.size })
        rec.stop(CloseReason.NORMAL)
        val c = JournalReader.read(f)
        assertEquals(listOf(650, 650, 260), c.samples.map { it.values.size })
        assertEquals(JournalStatus.COMPLETE, c.status)
    }

    @Test fun `Luecke wird nicht aufgefuellt`() {
        val f = tmp()
        val rec = Recorder(JournalWriter.create(f, 130, 0))
        val sim = EcgSimulator(seed = 2)
        rec.feed(0, sim.next(300))
        sim.skip(1000)
        rec.feed(1300, sim.next(300))
        rec.stop(CloseReason.NORMAL)
        val c = JournalReader.read(f)
        assertEquals(600, c.samples.sumOf { it.values.size })
        assertEquals(listOf(GapInfo(300, 1300)), c.gaps)
        assertEquals(1000L, c.gapSamples)
    }

    @Test fun `Marker steht an der Position`() {
        val f = tmp()
        val rec = Recorder(JournalWriter.create(f, 130, 0))
        rec.feed(0, ShortArray(100))
        rec.marker(MarkerSource.LAP_BUTTON)
        rec.stop(CloseReason.NORMAL)
        assertEquals(listOf(Marker(100, MarkerSource.LAP_BUTTON)), JournalReader.read(f).markers)
    }

    @Test fun `Marker liegt nach Stopp trotzdem auf der Platte`() {
        val f = tmp()
        val rec = Recorder(JournalWriter.create(f, 130, 0))
        rec.feed(0, ShortArray(10))
        rec.marker(MarkerSource.FIELD_TAP)
        // Marker wird sofort geschrieben (nicht erst mit dem Block)
        assertEquals(1, JournalReader.read(f).markers.size)
    }

    @Test fun `Auto-Pause haelt nichts an - Pause von Hand nur auf Wunsch`() {
        val f = tmp()
        val rec = Recorder(JournalWriter.create(f, 130, 0))
        rec.feed(0, ShortArray(10))
        rec.onRidePause(manual = false)
        assertFalse(rec.paused)
        rec.feed(10, ShortArray(10))
        rec.onRidePause(manual = true)
        assertFalse(rec.paused, "Standard: Schalter aus")
        val rec2 = Recorder(JournalWriter.create(tmp(), 130, 0), stopOnManualPause = true)
        rec2.onRidePause(manual = false); assertFalse(rec2.paused)
        rec2.onRidePause(manual = true); assertTrue(rec2.paused)
        rec2.feed(0, ShortArray(10))   // wird in Pause verworfen
        rec2.onRideResume()
        assertFalse(rec2.paused)
    }
}
