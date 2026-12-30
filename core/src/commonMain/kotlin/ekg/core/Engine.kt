package ekg.core

/** Fahrtzustand der Karoo-Fahrt (entspricht karoo-ext `RideState`). */
enum class Ride { IDLE, RECORDING, PAUSED_AUTO, PAUSED_MANUAL }

data class Settings(val startMode: StartMode = StartMode.WITH_RIDE, val stopOnManualPause: Boolean = false)

enum class FieldKind { OFF, CHECKING, RUNNING, AUTO_PAUSE, MANUAL_PAUSE, POOR, STRAP_LOST, STOP_ARMED, STOPPED }
enum class FieldAction { START, STOP, MARKER, RESUME }
enum class StorageWarning { WRITE_FAILED, LOW_SPACE }

/** Alles, was das Datenfeld zeigt; `contact == null` heißt unbekannt (nie raten). */
data class Field(
    val kind: FieldKind,
    val title: String,
    val headline: String,
    val detail: String? = null,
    val contact: ContactState? = null,
    val savedText: String? = null,
    val gapText: String = "keine",
    val markerText: String = "0 Marker",
    /** Markers written to the journal; the number behind [markerText]. */
    val markerCount: Int = 0,
    val batteryText: String = "unbekannt",
    val storageWarning: String? = null,
    val actions: List<FieldAction> = emptyList(),
    // The values behind the texts above: an app builds on these and never reads a number out of a sentence.
    /** Gaps so far, the running one included. */
    val gapCount: Int = 0,
    val storageWarningKind: StorageWarning? = null,
    /** Null before the first save and without a recording. */
    val secondsSinceSave: Long? = null,
    /** Only while the stop waits for the second tap. */
    val stopConfirmRemainingSec: Int? = null,
    /** Only once stopped: time left to continue the same recording. */
    val resumeRemainingSec: Int? = null,
    /** Only once stopped. */
    val savedDurationSec: Double? = null,
)

/** Automatische Runden (Strecke, Zeit, Ort …) sind kein Marker; alles andere (Rundentaste) schon. */
fun isManualLap(trigger: String): Boolean =
    listOf("distance", "time", "position", "session", "auto", "climb", "workout").none { trigger.lowercase().startsWith(it) }

/** Schläge im Ausschnitt: Spitzen über 60 % des Ausschlags, mindestens 0,3 s auseinander. Nur Kontaktprüfung, keine Auswertung. */
fun countBeats(samples: ShortArray, sampleRateHz: Int): Int {
    if (samples.isEmpty()) return 0
    val base = samples.sorted()[samples.size / 2]
    val peak = samples.max() - base
    if (peak < ContactMonitor.FLAT_RANGE_UV) return 0
    var n = 0
    var last = -sampleRateHz
    for (i in samples.indices) if (samples[i] - base > peak * 0.6 && i - last > sampleRateHz * 0.3) { n++; last = i }
    return n
}

/**
 * Die Erweiterung ohne Android: Fahrtzustände, Tasten und Zeit rein, Aufzeichnung und [Field] raus.
 * Die Karoo-Erweiterung ruft [tick] regelmäßig auf. Ein Objekt je Prozess.
 */
class EkgEngine(
    private val dir: PlatformFile,
    private val clock: () -> Long,
    private val settings: () -> Settings,
    private val adapter: () -> StrapAdapter,
    private val freeBytes: () -> Long,
    private val strapName: () -> String,
    private val sampleRateHz: Int = 130,
) {
    val store = RecordingStore(dir)
    private lateinit var session: RecordingSession
    private lateinit var strapAdapter: StrapAdapter
    private var lastBattery: Int? = null
    private lateinit var pipeline: StrapPipeline
    private val storage = StorageMonitor(freeBytes, sampleRateHz = sampleRateHz)
    private var ride = Ride.IDLE
    private val recent = ShortArray(sampleRateHz * 10)
    private var recentCount = 0
    private var savedSeen = 0L
    private var savedAt = 0L
    private var lastMarkerAt = -1.0
    /** See [RecordingSession.openJournal]. */
    internal var openJournal: ((PlatformFile, Int, Long) -> JournalSink)? = null
    private var storageDismissed = false

    val activeId: String? @JvmSync get() = if (active()) session.id else null
    /** Höchstens einmal je Aufzeichnung > 0: Die Erweiterung zeigt dann die Karoo-Meldung. */
    val contactNoticeCount: Int @JvmSync get() = if (active()) pipeline.contact.noticeCount else 0

    init {
        dir.makeDirs()
        store.recoverAll()
        reset()
    }

    private fun active() = session.state != SessionState.IDLE && session.state != SessionState.CLOSED

    /** Neue Sitzung und Verbindung; im Leerlauf liefert sie Werte für „Kontakt prüfen“. */
    private fun reset() {
        val s = settings()
        session = RecordingSession(dir, clock, sampleRateHz, s.startMode, s.stopOnManualPause)
        newPipeline()
        savedSeen = 0; lastMarkerAt = -1.0; storageDismissed = false
    }

    private fun newPipeline() {
        recentCount = 0
        val next = adapter()
        if (!::strapAdapter.isInitialized || next !== strapAdapter) lastBattery = null
        strapAdapter = next
        pipeline = StrapPipeline(next, session, sampleRateHz, onSamples = ::remember, clock = clock)
    }

    private fun remember(v: ShortArray) {
        val take = minOf(v.size, recent.size)
        recent.copyInto(recent, 0, take, recent.size)
        v.copyInto(recent, recent.size - take, v.size - take, v.size)
        recentCount = minOf(recent.size, recentCount + take)
    }

    /** Die letzten [seconds] Sekunden vom Gurt (für Vorschau und Kontaktprüfung). */
    @JvmSync fun recentSamples(seconds: Int): ShortArray {
        val n = minOf(recentCount, seconds * sampleRateHz)
        return recent.copyOfRange(recent.size - n, recent.size)
    }

    /** Geänderte Einstellungen oder ein anderer Gurt gelten sofort, solange nicht aufgezeichnet wird. */
    @JvmSync fun applySettings() { if (!active()) reset() }

    private fun begin(start: () -> Unit) {
        if (active()) return
        reset()
        openJournal?.let { session.openJournal = it }
        start()
        if (!active()) return
        // nur Beiwerk: scheitert das, läuft die Aufzeichnung trotzdem
        val unused = runCatching { dir.child("${session.id}.journal.strap").writeAll(strapName().encodeToByteArray()) }
        newPipeline(); savedAt = clock(); pipeline.tick()
    }

    @JvmSync fun rideState(next: Ride) {
        val before = ride
        ride = next
        if (next == Ride.IDLE) {
            if (before != Ride.IDLE && active()) { session.onRideEnd(); reset() }
            return
        }
        if (before == Ride.IDLE) begin { session.onRideStart() }
        when (next) {
            Ride.PAUSED_AUTO -> session.onRidePause(manual = false)
            Ride.PAUSED_MANUAL -> session.onRidePause(manual = true)
            else -> session.onRideResume()
        }
    }

    /** Wirft [IOException], wenn sich die Datei nicht anlegen lässt (Speicher voll). */
    @Throws(IOException::class)
    @JvmSync fun startManual() = begin { session.startManual() }
    @JvmSync fun stopTap(): StopResult = session.stopTap()
    @JvmSync fun disarmStop() { session.disarmStop() }
    @JvmSync fun resumeRecording() { session.resume() }
    /** „Fertig“ nach STOPP: die angehaltene Aufzeichnung sofort abschließen; eine laufende bleibt. */
    @JvmSync fun finish() { if (session.state == SessionState.STOPPED_RESUMABLE) { session.shutdown(); reset() } }
    @JvmSync fun dismissStorage() { storageDismissed = true }

    @JvmSync fun marker(source: MarkerSource): Boolean {
        val ok = session.marker(source)
        if (ok) lastMarkerAt = elapsed()
        return ok
    }

    @JvmSync fun tick() {
        pipeline.tick()
        strapAdapter.batteryPercent?.let { lastBattery = it }
        if (session.state == SessionState.CLOSED) reset() // 5 Minuten „Weiter aufzeichnen“ abgelaufen
        if (session.savedSamples != savedSeen) { savedSeen = session.savedSamples; savedAt = clock() }
    }

    private fun elapsed() = if (active()) (clock() - session.startEpochMs) / 1000.0 else 0.0

    /** How long the strap has been away, in seconds; 0 while it delivers or without a recording. */
    @JvmSync fun silentSeconds(): Long = if (active()) silentSec() else 0

    /** Sekunden seit dem letzten Wert, wenn der Gurt gerade fehlt, sonst 0. */
    private fun silentSec(): Long {
        if (session.state == SessionState.STOPPED_RESUMABLE) return 0 // nothing is being recorded, no gap is running
        val lost = pipeline.link == LinkState.RECONNECTING || pipeline.contact.state() == ContactState.NONE
        if (!lost) return 0
        val since = if (pipeline.contact.lastDataAt >= 0) pipeline.contact.lastDataAt else session.startEpochMs
        return (clock() - since) / 1000
    }

    @JvmSync fun contactState(): ContactState = pipeline.contact.state()
    @JvmSync fun linked(): Boolean = pipeline.link == LinkState.CONNECTED
    /** Pulse from the strap, only while its values arrive; shown as it is, never rated. */
    @JvmSync fun pulse(): Int? = if (!linked() || silentSec() > 0) null else strapAdapter.pulseBpm

    @JvmSync fun field(): Field {
        val strap = strapName()
        if (!active()) return Field(
            FieldKind.OFF, "EKG · aus",
            if (linked()) "$strap bereit" else "$strap wird gesucht …",
            actions = listOf(FieldAction.START),
        )
        val stats = session.stats()
        val silent = silentSec()
        val gaps = stats.gapCount + if (silent > 0) 1 else 0
        val gapText = when {
            silent > 0 -> "$gaps (läuft, ${Format.short(silent.toDouble())})"
            gaps > 0 -> "$gaps (${Format.short(stats.gapSeconds)})"
            else -> "keine"
        }
        val markerText = "${stats.markerCount} Marker" +
            if (lastMarkerAt >= 0) " · letzter bei ${Format.short(lastMarkerAt)}" else ""
        val st = storage.status()
        val warningKind = when {
            stats.writeError -> StorageWarning.WRITE_FAILED
            st.low && !storageDismissed -> StorageWarning.LOW_SPACE
            else -> null
        }
        val warning = when (warningKind) {
            StorageWarning.WRITE_FAILED -> "Speichern scheitert gerade. Werte bleiben im Arbeitsspeicher."
            StorageWarning.LOW_SPACE -> "Nur noch ${st.freeBytes / 1_000_000} MB frei."
            null -> null
        }
        val sinceSave = if (savedSeen > 0) (clock() - savedAt) / 1000 else null
        val saved = sinceSave?.let { "gesichert vor $it s" } ?: "gesichert wird schon"
        val title = "REC ${Format.duration(elapsed())}"
        strapAdapter.batteryPercent?.let { lastBattery = it }
        // bei Funkverlust nie den alten Wert als aktuell zeigen
        val battery = when {
            lastBattery == null -> "unbekannt"
            silent > 0 -> "unbekannt (zuletzt $lastBattery %)"
            else -> "$lastBattery %"
        }
        val running = listOf(FieldAction.STOP, FieldAction.MARKER)
        val base = Field(FieldKind.RUNNING, title, "", contact = pipeline.contact.state(), savedText = saved,
            gapText = gapText, markerText = markerText, markerCount = stats.markerCount, storageWarning = warning, batteryText = battery,
            actions = running, gapCount = gaps, storageWarningKind = warningKind, secondsSinceSave = sinceSave)

        return when {
            session.state == SessionState.STOPPED_RESUMABLE -> {
                val left = ((session.resumeRemainingMs() + 999) / 1000).toInt()
                base.copy(
                    kind = FieldKind.STOPPED, title = "EKG gestoppt",
                    headline = "${Format.duration(stats.durationSec)} gespeichert",
                    detail = "Noch ${left / 60}:${(left % 60).pad()} min: gleiche Aufzeichnung.",
                    contact = null, actions = listOf(FieldAction.RESUME),
                    savedDurationSec = stats.durationSec, resumeRemainingSec = left,
                )
            }
            session.state == SessionState.STOP_ARMED -> {
                val left = ((session.armedRemainingMs() + 999) / 1000).toInt()
                base.copy(
                    kind = FieldKind.STOP_ARMED,
                    headline = "Wirklich stoppen? Noch $left s.",
                    detail = "Ohne zweites Tippen läuft die Aufzeichnung weiter.",
                    stopConfirmRemainingSec = left,
                )
            }
            session.paused -> base.copy(
                kind = FieldKind.MANUAL_PAUSE, headline = "Pause von Hand: EKG angehalten",
                detail = "Läuft weiter, sobald die Fahrt weiterläuft.", contact = null,
            )
            silent > 0 && pipeline.contact.state() != ContactState.CHECKING -> base.copy(
                kind = FieldKind.STRAP_LOST, title = "REC läuft weiter",
                headline = "Kein Signal vom Gurt, schon " +
                    (if (silent < 60) "$silent s." else "${Format.short(silent.toDouble())} min."),
                detail = "Neu verbinden: Versuch ${maxOf(1, pipeline.reconnectAttempts)}. " +
                    "In dieser Zeit geht EKG verloren, der Gurt speichert nichts.",
                contact = null,
            )
            pipeline.contact.state() == ContactState.CHECKING -> base.copy(
                kind = FieldKind.CHECKING,
                headline = "Kontakt wird geprüft … noch ${maxOf(1, 10 - elapsed().toLong())} s",
                detail = "$strap · $saved",
            )
            pipeline.contact.state() == ContactState.POOR -> base.copy(
                kind = FieldKind.POOR, headline = "Kontakt schlecht", detail = "Gurt anfeuchten, Sitz prüfen",
            )
            else -> base.copy(
                kind = if (ride == Ride.PAUSED_AUTO) FieldKind.AUTO_PAUSE else FieldKind.RUNNING,
                headline = "Kontakt gut",
                detail = if (ride == Ride.PAUSED_AUTO) "EKG läuft trotz Auto-Pause weiter" else null,
            )
        }
    }
}
