package ekg.core

import java.io.File
import kotlin.test.*

class SessionTest {
    private var now = 1_796_799_600_000L // 2026-12-09 07:00:00 UTC
    private fun dir() = File.createTempFile("ekgsess", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }
    private fun session(d: File = dir(), mode: StartMode = StartMode.WITH_RIDE, manualStop: Boolean = false) =
        RecordingSession(d, { now }, startMode = mode, stopOnManualPause = manualStop)
    private fun read(d: File, id: String) = JournalReader.read(File(d, "$id.journal"))

    @Test fun `Start mit der Fahrt legt Datei an und zeichnet auf`() {
        val d = dir(); val s = session(d)
        assertEquals(SessionState.IDLE, s.state)
        s.onRideStart()
        assertEquals(SessionState.RECORDING, s.state)
        assertEquals("20261209-070000", s.id)
        s.feed(0, ShortArray(1300))
        assertEquals(2, read(d, s.id!!).samples.size)
        assertEquals(now, read(d, s.id!!).startEpochMs)
    }

    @Test fun `Von Hand startet nicht mit der Fahrt`() {
        val s = session(mode = StartMode.MANUAL)
        s.onRideStart()
        assertEquals(SessionState.IDLE, s.state)
        s.startManual()
        assertEquals(SessionState.RECORDING, s.state)
    }

    @Test fun `STOPP braucht ein zweites Tippen`() {
        val d = dir(); val s = session(d)
        s.onRideStart(); s.feed(0, ShortArray(100))
        assertEquals(StopResult.ARMED, s.stopTap())
        assertEquals(SessionState.STOP_ARMED, s.state)
        s.feed(100, ShortArray(100))                  // zeichnet weiter
        assertEquals(StopResult.STOPPED, s.stopTap())
        assertEquals(SessionState.STOPPED_RESUMABLE, s.state)
    }

    @Test fun `erstes Tippen verfaellt nach der Wartezeit`() {
        val s = session(); s.onRideStart()
        s.stopTap()
        now += RecordingSession.ARM_WINDOW_MS + 1; s.tick()
        assertEquals(SessionState.RECORDING, s.state)
        assertEquals(StopResult.ARMED, s.stopTap())   // wieder von vorn, nicht sofort gestoppt
    }

    @Test fun `taking the stop question back makes the next STOPP ask for the full time again`() {
        val s = session(); s.onRideStart()
        s.stopTap()
        now += RecordingSession.ARM_WINDOW_MS - 1_000
        s.disarmStop()
        assertEquals(SessionState.RECORDING, s.state)
        assertEquals(StopResult.ARMED, s.stopTap())   // asks again instead of stopping
        assertEquals(RecordingSession.ARM_WINDOW_MS, s.armedRemainingMs())
        now += 2_000                                  // the first question would have expired by now
        assertEquals(StopResult.STOPPED, s.stopTap())
    }

    @Test fun `Weiter aufzeichnen innerhalb 5 Minuten in derselben Datei mit sichtbarer Luecke`() {
        val d = dir(); val s = session(d); s.onRideStart()
        s.feed(0, ShortArray(650)); s.stopTap(); s.stopTap()
        val id = s.id!!
        // Datei bleibt offen (absturzsicher), kein Ende geschrieben
        assertEquals(JournalStatus.OPEN, read(d, id).status)
        s.feed(650, ShortArray(130))                  // in der Stopp-Zeit verworfen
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

    @Test fun `nach 5 Minuten wird die Aufzeichnung abgeschlossen und Weiter geht nicht mehr`() {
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

    @Test fun `Weiter nach Ablauf ohne tick geht ebenfalls nicht`() {
        val s = session(); s.onRideStart(); s.stopTap(); s.stopTap()
        now += RecordingSession.RESUME_WINDOW_MS + 1
        assertFalse(s.resume())
        assertEquals(SessionState.CLOSED, s.state)
    }

    @Test fun `Ende der Fahrt schliesst sofort`() {
        val d = dir(); val s = session(d); s.onRideStart(); s.feed(0, ShortArray(10))
        s.onRideEnd()
        assertEquals(SessionState.CLOSED, s.state)
        assertEquals(JournalStatus.COMPLETE, read(d, s.id!!).status)
    }

    @Test fun `Auto-Pause laesst die Aufzeichnung laufen, Pause von Hand nur auf Wunsch`() {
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

    @Test fun `Marker nur waehrend der Aufzeichnung`() {
        val d = dir(); val s = session(d)
        assertFalse(s.marker(MarkerSource.LAP_BUTTON))      // noch nichts offen
        s.onRideStart(); s.feed(0, ShortArray(50))
        assertTrue(s.marker(MarkerSource.LAP_BUTTON))
        s.stopTap(); s.stopTap()
        assertFalse(s.marker(MarkerSource.LAP_BUTTON))
        s.onRideEnd()
        assertEquals(1, read(d, s.id!!).markers.size)
    }

    @Test fun `neue Fahrt nach Abschluss legt neue Datei an`() {
        val d = dir(); val s = session(d); s.onRideStart(); s.onRideEnd()
        val first = s.id
        now += 1000
        s.onRideStart()
        assertEquals(SessionState.RECORDING, s.state)
        assertNotEquals(first, s.id)
        assertEquals(2, d.listFiles()!!.count { it.name.endsWith(".journal") })
    }

    @Test fun `Absturz waehrend Stopp-Zeit ergibt rettbare Datei`() {
        val d = dir(); val s = session(d); s.onRideStart()
        s.feed(0, ShortArray(650)); s.stopTap(); s.stopTap()
        // Prozess weg: kein tick, kein close
        val r = RecordingStore(d).recoverAll()
        assertEquals(listOf(s.id), r)
        assertEquals(RecordingState.RECOVERED, RecordingStore(d).list().single().state)
    }
}
