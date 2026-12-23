package ekg.core

import java.io.File
import kotlin.test.*

class SessionTest {
    private var now = 1_796_799_600_000L // 2026-12-09 07:00:00 UTC
    private fun dir() = File.createTempFile("ekgsess", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }
    private fun session(d: File = dir(), mode: StartMode = StartMode.WITH_RIDE, manualStop: Boolean = false) =
        RecordingSession(d, { now }, startMode = mode, stopOnManualPause = manualStop)
    private fun read(d: File, id: String) = JournalReader.read(File(d, "$id.journal"))

    @Test fun `starting with the ride creates a file and records`() {
        val d = dir(); val s = session(d)
        assertEquals(SessionState.IDLE, s.state)
        s.onRideStart()
        assertEquals(SessionState.RECORDING, s.state)
        assertEquals("20261209-070000", s.id)
        s.feed(0, ShortArray(1300))
        assertEquals(2, read(d, s.id!!).samples.size)
        assertEquals(now, read(d, s.id!!).startEpochMs)
    }

    @Test fun `manual mode does not start with the ride`() {
        val s = session(mode = StartMode.MANUAL)
        s.onRideStart()
        assertEquals(SessionState.IDLE, s.state)
        s.startManual()
        assertEquals(SessionState.RECORDING, s.state)
    }

    @Test fun `STOP needs a second tap`() {
        val d = dir(); val s = session(d)
        s.onRideStart(); s.feed(0, ShortArray(100))
        assertEquals(StopResult.ARMED, s.stopTap())
        assertEquals(SessionState.STOP_ARMED, s.state)
        s.feed(100, ShortArray(100))                  // keeps recording
        assertEquals(StopResult.STOPPED, s.stopTap())
        assertEquals(SessionState.STOPPED_RESUMABLE, s.state)
    }

    @Test fun `the first tap expires after the waiting time`() {
        val s = session(); s.onRideStart()
        s.stopTap()
        now += RecordingSession.ARM_WINDOW_MS + 1; s.tick()
        assertEquals(SessionState.RECORDING, s.state)
        assertEquals(StopResult.ARMED, s.stopTap())   // from the beginning again, not stopped at once
    }

    @Test fun `resuming within 5 minutes goes into the same file with a visible gap`() {
        val d = dir(); val s = session(d); s.onRideStart()
        s.feed(0, ShortArray(650)); s.stopTap(); s.stopTap()
        val id = s.id!!
        // the file stays open (crash safe), no end written
        assertEquals(JournalStatus.OPEN, read(d, id).status)
        s.feed(650, ShortArray(130))                  // discarded while stopped
        now += 4 * 60_000
        assertTrue(s.resume())
        assertEquals(SessionState.RECORDING, s.state)
        s.feed(650 + 130 * 240, ShortArray(130))
        s.onRideEnd()
        val c = read(d, id)
        assertEquals(JournalStatus.COMPLETE, c.status)
        assertEquals(id, s.id)
        assertEquals(listOf(GapInfo(650, 650 + 130L * 240)), c.gaps)
        assertEquals(650 + 130, c.samples.sumOf { it.values.size })
    }

    @Test fun `after 5 minutes the recording is closed and cannot be resumed`() {
        val d = dir(); val s = session(d); s.onRideStart()
        s.feed(0, ShortArray(300)); s.stopTap(); s.stopTap()
        now += RecordingSession.RESUME_WINDOW_MS - 1; s.tick()
        assertEquals(SessionState.STOPPED_RESUMABLE, s.state)
        now += 2; s.tick()
        assertEquals(SessionState.CLOSED, s.state)
        assertFalse(s.resume())
        val c = read(d, s.id!!)
        assertEquals(JournalStatus.COMPLETE, c.status); assertEquals(CloseReason.NORMAL, c.closeReason)
    }

    @Test fun `resuming after expiry without a tick does not work either`() {
        val s = session(); s.onRideStart(); s.stopTap(); s.stopTap()
        now += RecordingSession.RESUME_WINDOW_MS + 1
        assertFalse(s.resume())
        assertEquals(SessionState.CLOSED, s.state)
    }

    @Test fun `the end of the ride closes at once`() {
        val d = dir(); val s = session(d); s.onRideStart(); s.feed(0, ShortArray(10))
        s.onRideEnd()
        assertEquals(SessionState.CLOSED, s.state)
        assertEquals(JournalStatus.COMPLETE, read(d, s.id!!).status)
    }

    @Test fun `auto-pause keeps the recording running, a manual pause stops only if wanted`() {
        val d = dir(); val s = session(d); s.onRideStart()
        s.onRidePause(manual = false); s.feed(0, ShortArray(100))
        s.onRidePause(manual = true); s.feed(100, ShortArray(100))
        s.onRideEnd()
        assertEquals(200, read(d, s.id!!).samples.sumOf { it.values.size })

        val d2 = dir(); val s2 = session(d2, manualStop = true); s2.onRideStart()
        s2.feed(0, ShortArray(100)); s2.onRidePause(manual = true)
        s2.feed(100, ShortArray(100)); s2.onRideResume(); s2.feed(200, ShortArray(100))
        s2.onRideEnd()
        val c = read(d2, s2.id!!)
        assertEquals(200, c.samples.sumOf { it.values.size })
        assertEquals(listOf(GapInfo(100, 200)), c.gaps)
    }

    @Test fun `markers only while recording`() {
        val d = dir(); val s = session(d)
        assertFalse(s.marker(MarkerSource.LAP_BUTTON))      // nothing open yet
        s.onRideStart(); s.feed(0, ShortArray(50))
        assertTrue(s.marker(MarkerSource.LAP_BUTTON))
        s.stopTap(); s.stopTap()
        assertFalse(s.marker(MarkerSource.LAP_BUTTON))
        s.onRideEnd()
        assertEquals(1, read(d, s.id!!).markers.size)
    }

    @Test fun `a new ride after closing creates a new file`() {
        val d = dir(); val s = session(d); s.onRideStart(); s.onRideEnd()
        val first = s.id
        now += 1000
        s.onRideStart()
        assertEquals(SessionState.RECORDING, s.state)
        assertNotEquals(first, s.id)
        assertEquals(2, d.listFiles()!!.count { it.name.endsWith(".journal") })
    }

    @Test fun `a crash while stopped leaves a recoverable file`() {
        val d = dir(); val s = session(d); s.onRideStart()
        s.feed(0, ShortArray(650)); s.stopTap(); s.stopTap()
        // process gone: no tick, no close
        val r = RecordingStore(d).recoverAll()
        assertEquals(listOf(s.id), r)
        assertEquals(RecordingState.RECOVERED, RecordingStore(d).list().single().state)
    }
}
