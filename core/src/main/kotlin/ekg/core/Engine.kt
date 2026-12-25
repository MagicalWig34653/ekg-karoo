package ekg.core

import java.io.File

/** State of the ride on the Karoo (mirrors `RideState` of karoo-ext). */
enum class Ride { IDLE, RECORDING, PAUSED_AUTO, PAUSED_MANUAL }

data class Settings(val startMode: StartMode = StartMode.WITH_RIDE, val stopOnManualPause: Boolean = false)

enum class FieldKind { OFF, CHECKING, RUNNING, AUTO_PAUSE, MANUAL_PAUSE, POOR, STRAP_LOST, RESTING, STOP_ARMED, STOPPED }
enum class FieldAction { START, STOP, MARKER, RESUME }

/** Everything the data field shows; `contact == null` means unknown (never guess). */
data class Field(
    val kind: FieldKind,
    val title: String,
    val headline: String,
    val detail: String? = null,
    val contact: ContactState? = null,
    val savedText: String? = null,
    /** Like [savedText], but without counting seconds: the field is only drawn again when something changes. Null if saving is in trouble. */
    val savedSteady: String? = null,
    /** Time since the start while recording; the field lets a clock run from here. */
    val elapsedMs: Long? = null,
    /** Time left to continue the same recording after STOP; the field lets a clock count down from here. */
    val resumeMs: Long? = null,
    val gapText: String = "keine",
    val markerText: String = "0 Marker",
    /** Gaps in [gapText], a running outage included. */
    val gapCount: Int = 0,
    val markerCount: Int = 0,
    /** Time of the last marker since the start, null without one. */
    val lastMarkerSec: Double? = null,
    /** How often the recording reaches the disk, null while nothing is there yet or saving is in trouble. */
    val savedIntervalSec: Int? = null,
    val batteryText: String = "unbekannt",
    val storageWarning: String? = null,
    val actions: List<FieldAction> = emptyList(),
) {
    /** What has to change before the field is drawn again: everything except the clocks, which run by themselves. */
    fun withoutClocks(): Field = copy(
        title = if (elapsedMs != null) "" else title, savedText = null, elapsedMs = null, resumeMs = null,
        detail = if (resumeMs != null) null else detail,
    )
}

/** Automatic laps (distance, time, place …) are no markers; everything else (lap button) is. */
fun isManualLap(trigger: String): Boolean =
    listOf("distance", "time", "position", "session", "auto", "climb", "workout").none { trigger.lowercase().startsWith(it) }

/** Beats in the excerpt: peaks above 60 % of the swing, at least 0.3 s apart. Only a contact check, no analysis. */
fun countBeats(samples: ShortArray, sampleRateHz: Int): Int {
    if (samples.isEmpty() || samples.any { it == JournalContents.MISSING }) return 0
    val base = samples.sorted()[samples.size / 2]
    val peak = samples.max() - base
    if (peak < ContactMonitor.FLAT_RANGE_UV) return 0
    var n = 0
    var last = -sampleRateHz
    for (i in samples.indices) if (samples[i] - base > peak * 0.6 && i - last > sampleRateHz * 0.3) { n++; last = i }
    return n
}

/**
 * The extension without Android: ride states, buttons and time in, recording and [Field] out.
 * The app calls [tick] regularly. One object per process.
 */
class EkgEngine(
    private val dir: File,
    private val clock: () -> Long,
    private val settings: () -> Settings,
    private val adapter: () -> StrapAdapter,
    private val freeBytes: () -> Long,
    private val strapName: () -> String,
    private val sampleRateHz: Int = 130,
    /** False while no real strap is chosen: the ride then records nothing, sample data only starts by hand. */
    private val strapChosen: () -> Boolean = { true },
) {
    private companion object {
        const val RETRY_MS = 5_000L
        const val SAVE_INTERVAL_SEC = 5
        /** Ride paused and strap missing for this long: the recording rests. */
        const val REST_AFTER_MS = 30 * 60_000L
    }

    val store = RecordingStore(dir)
    private lateinit var session: RecordingSession
    private lateinit var strapAdapter: StrapAdapter
    private var lastBattery: Int? = null
    private lateinit var pipeline: StrapPipeline
    private val storage = StorageMonitor(freeBytes, sampleRateHz = sampleRateHz)
    private var ride = Ride.IDLE
    private val recent = ShortArray(sampleRateHz * 10)
    private var recentCount = 0
    /** Index behind the last value in [recent], on the time line of the running pipeline. */
    private var recentEnd = -1L
    private val recentMarkers = ArrayDeque<Pair<Long, Int>>()
    private var savedSeen = 0L
    private var savedAt = 0L
    private var storageDismissed = false
    /** When the last start failed for lack of storage, otherwise -1. */
    private var failedAt = -1L
    /** Since when the ride is paused and the strap missing at the same time, otherwise -1. */
    private var idleSince = -1L
    private var isResting = false
    /** The ride began without a chosen strap, so nothing was started. */
    private var skippedNoStrap = false

    /** The ride is on, but the recording could not start yet; [tick] keeps trying. */
    val waiting: Boolean @Synchronized get() = failedAt >= 0 && ride != Ride.IDLE

    /** Ride paused and strap gone for a long time: nothing searches and the processor may sleep. The recording stays open. */
    val resting: Boolean @Synchronized get() = isResting

    /** The screen came on: a missing strap is searched at full strength again. */
    @Synchronized fun searchAgain() { if (!isResting) pipeline.searchAgain() }

    val activeId: String? @Synchronized get() = if (active()) session.id else null
    /** Becomes 1 at most once per recording: the extension then shows the alert of the Karoo. */
    val contactNoticeCount: Int @Synchronized get() = if (active()) pipeline.contact.noticeCount else 0

    init {
        dir.mkdirs()
        store.recoverAll()
        reset()
    }

    private fun active() = session.state != SessionState.IDLE && session.state != SessionState.CLOSED

    /** New session and connection; while idle it delivers values for the contact check. */
    private fun reset() {
        val s = settings()
        session = RecordingSession(dir, clock, sampleRateHz, s.startMode, s.stopOnManualPause)
        newPipeline()
        savedSeen = 0; storageDismissed = false
        idleSince = -1; isResting = false
    }

    private fun newPipeline() {
        recentCount = 0; recentEnd = -1; recentMarkers.clear()
        val next = adapter()
        if (!::strapAdapter.isInitialized || next !== strapAdapter) lastBattery = null
        strapAdapter = next
        pipeline = StrapPipeline(next, session, sampleRateHz, onPacket = ::remember, clock = clock)
    }

    private fun remember(p: Packet) {
        // what is missing in between stays missing, also in the live strip
        val gap = if (recentEnd < 0) 0 else (p.firstIndex - recentEnd).coerceIn(0, recent.size.toLong()).toInt()
        if (gap > 0) push(ShortArray(gap) { JournalContents.MISSING })
        push(p.values)
        recentEnd = p.firstIndex + p.values.size
        while (recentMarkers.isNotEmpty() && recentMarkers.first().first < recentEnd - recent.size) recentMarkers.removeFirst()
    }

    private fun push(v: ShortArray) {
        val take = minOf(v.size, recent.size)
        System.arraycopy(recent, take, recent, 0, recent.size - take)
        System.arraycopy(v, v.size - take, recent, recent.size - take, take)
        recentCount = minOf(recent.size, recentCount + take)
    }

    /** The last [seconds] seconds from the strap (preview and contact check). */
    @Synchronized fun recentSamples(seconds: Int): ShortArray = last(seconds * sampleRateHz)

    private fun last(count: Int): ShortArray = recent.copyOfRange(recent.size - count.coerceIn(0, recentCount), recent.size)

    /** The last [count] values with the markers set in that time; a marker whose value is still on its way is at the end. */
    @Synchronized fun recentStrip(count: Int): Strip {
        val samples = last(count)
        val from = recentEnd - samples.size
        return Strip(samples, recentMarkers.filter { recentEnd >= 0 && it.first >= from }
            .map { (at, number) -> (minOf(at, recentEnd) - from).toInt() to number })
    }

    /** Changed settings or another strap apply at once, unless a recording is running. */
    @Synchronized fun applySettings() {
        if (active()) return
        reset()
        // the strap was chosen during the ride: record the rest of it
        if (skippedNoStrap && ride != Ride.IDLE && strapChosen()) { startWithRide(); forwardRide() }
    }

    private fun startWithRide() {
        skippedNoStrap = settings().startMode == StartMode.WITH_RIDE && !strapChosen()
        if (!skippedNoStrap) begin { session.onRideStart() }
    }

    private fun forwardRide() = when (ride) {
        Ride.PAUSED_AUTO -> session.onRidePause(manual = false)
        Ride.PAUSED_MANUAL -> session.onRidePause(manual = true)
        else -> session.onRideResume()
    }

    private fun Ride.paused() = this == Ride.PAUSED_AUTO || this == Ride.PAUSED_MANUAL

    private fun begin(start: () -> Unit) {
        if (active()) return
        reset()
        start()
        failedAt = if (session.startFailed) clock() else -1
        if (!active()) return
        // only an extra: if this fails, the recording runs all the same
        runCatching { File(dir, "${session.id}.journal.strap").writeText(strapName()) }
        newPipeline(); savedAt = clock(); pipeline.tick()
    }

    @Synchronized fun rideState(next: Ride) {
        val before = ride
        ride = next
        if (next == Ride.IDLE) {
            if (before != Ride.IDLE && active()) { session.onRideEnd(); finished() }
            failedAt = -1
            skippedNoStrap = false
            return
        }
        if (before == Ride.IDLE) startWithRide()
        forwardRide()
        if (before.paused() && !next.paused()) { idleSince = -1; isResting = false; pipeline.searchAgain() }
    }

    /** After the end of a recording. If the last values could not be saved, the file has no end yet. */
    private fun finished() {
        val incomplete = session.stats().writeError
        reset()
        if (incomplete) store.recoverAll()
    }

    @Synchronized fun startManual() = begin { session.startManual() }
    @Synchronized fun stopTap(): StopResult = session.stopTap()
    @Synchronized fun resumeRecording() { session.resume() }
    @Synchronized fun dismissStorage() { storageDismissed = true }

    @Synchronized fun marker(source: MarkerSource): Boolean {
        if (!session.marker(source)) return false
        session.lastMarker?.let { recentMarkers.addLast(it.sampleIndex to session.stats().markerCount) }
        return true
    }

    /**
     * Ride paused and strap missing, both for [REST_AFTER_MS]: everything measured goes to storage and the search stops.
     * The recording stays open; riding on (or anything else that ends one of the two) brings the search back.
     */
    private fun restIfForgotten() {
        val recording = session.state == SessionState.RECORDING || session.state == SessionState.STOP_ARMED
        if (!recording || !ride.paused() || pipeline.link == LinkState.CONNECTED) { idleSince = -1; isResting = false; return }
        if (idleSince < 0) idleSince = clock()
        // ask the strap itself once more: the link state may lag one retry behind
        if (!isResting && clock() - idleSince >= REST_AFTER_MS && !strapAdapter.connect(clock())) {
            isResting = true
            session.flush()
            pipeline.release()
        }
    }

    @Synchronized fun tick() {
        if (isResting) session.tick() else pipeline.tick()
        restIfForgotten()
        strapAdapter.batteryPercent?.let { lastBattery = it }
        if (waiting && clock() - failedAt >= RETRY_MS) begin { session.startManual() }
        if (session.state == SessionState.CLOSED) finished() // the 5 minutes for continuing are over
        if (session.savedSamples != savedSeen) { savedSeen = session.savedSamples; savedAt = clock() }
    }

    /** Whole minutes from one minute on, so a long outage does not redraw the field every second. */
    private fun lasting(sec: Long) = if (sec < 60) "$sec s" else "${sec / 60} min"

    private fun elapsed() = if (active()) (clock() - session.startEpochMs) / 1000.0 else 0.0

    /** Seconds since the last value while the strap is missing, otherwise 0. */
    private fun silentSec(): Long {
        val lost = pipeline.link == LinkState.RECONNECTING || pipeline.contact.state() == ContactState.NONE
        if (!lost) return 0
        val since = if (pipeline.contact.lastDataAt >= 0) pipeline.contact.lastDataAt else session.startEpochMs
        return (clock() - since) / 1000
    }

    @Synchronized fun contactState(): ContactState = pipeline.contact.state()
    @Synchronized fun linked(): Boolean = pipeline.link == LinkState.CONNECTED

    @Synchronized fun field(): Field {
        val strap = strapName()
        if (!active() && failedAt < 0 && !strapChosen()) return Field(
            FieldKind.OFF, "EKG · aus", "Kein Gurt gewählt", detail = "Gurt in der App wählen, sonst Beispieldaten.",
            actions = listOf(FieldAction.START),
        )
        if (!active()) return Field(
            FieldKind.OFF, "EKG · aus",
            if (failedAt >= 0) "Speichern geht gerade nicht." else if (linked()) "$strap bereit" else "$strap wird gesucht …",
            detail = if (waiting) "Speicher voll? Beginnt, sobald es geht."
                else if (failedAt >= 0) "Speicher voll? Dann erst Platz schaffen."
                else if (settings().startMode == StartMode.WITH_RIDE) "Beginnt von selbst mit der Fahrt." else "Beginnt erst mit „Starten“.",
            actions = listOf(FieldAction.START),
        )
        val stats = session.stats()
        val silent = silentSec()
        val gaps = stats.gapCount + if (silent > 0) 1 else 0
        val gapText = when {
            silent > 0 -> "$gaps (läuft, ${lasting(silent)})"
            gaps > 0 -> "$gaps (${Format.short(stats.gapSeconds)})"
            else -> "keine"
        }
        val markerText = "${stats.markerCount} Marker" +
            (session.lastMarker?.let { " · letzter bei ${Format.short(it.atMs / 1000.0)}" } ?: "")
        val st = storage.status()
        val warning = when {
            stats.writeError -> "Speichern scheitert gerade. Werte bleiben im Arbeitsspeicher."
            st.low && !storageDismissed -> "Nur noch ${st.freeBytes / 1_000_000} MB frei."
            else -> null
        }
        val saved = if (savedSeen > 0) "gesichert vor ${(clock() - savedAt) / 1000} s" else "gesichert wird schon"
        val steady = if (stats.writeError || silent > 0) null else if (savedSeen > 0) "alle $SAVE_INTERVAL_SEC s gesichert" else saved
        val title = "REC ${Format.duration(elapsed())}"
        strapAdapter.batteryPercent?.let { lastBattery = it }
        // without a link never show the old value as the current one
        val battery = when {
            lastBattery == null -> "unbekannt"
            silent > 0 -> "unbekannt (zuletzt $lastBattery %)"
            else -> "$lastBattery %"
        }
        val running = listOf(FieldAction.STOP, FieldAction.MARKER)
        val base = Field(FieldKind.RUNNING, title, "", contact = pipeline.contact.state(), savedText = saved,
            savedSteady = steady, elapsedMs = (elapsed() * 1000).toLong(),
            gapText = gapText, markerText = markerText, gapCount = gaps, markerCount = stats.markerCount,
            lastMarkerSec = session.lastMarker?.let { it.atMs / 1000.0 },
            savedIntervalSec = SAVE_INTERVAL_SEC.takeIf { steady != null && savedSeen > 0 }, storageWarning = warning, batteryText = battery, actions = running)

        return when {
            session.state == SessionState.STOPPED_RESUMABLE -> base.copy(
                kind = FieldKind.STOPPED, title = "EKG gestoppt",
                headline = "${Format.duration(stats.durationSec)} gespeichert",
                detail = ((session.resumeRemainingMs() + 999) / 1000).let {
                    "Noch %d:%02d min: gleiche Aufzeichnung.".format(it / 60, it % 60)
                },
                contact = null, elapsedMs = null, resumeMs = session.resumeRemainingMs(), actions = listOf(FieldAction.RESUME),
            )
            session.state == SessionState.STOP_ARMED -> base.copy(
                kind = FieldKind.STOP_ARMED,
                headline = "Wirklich stoppen? Noch ${((session.armedRemainingMs() + 999) / 1000)} s.",
                detail = "Sonst läuft die Aufzeichnung weiter.",
            )
            isResting -> base.copy(
                kind = FieldKind.RESTING, headline = "Gurt fehlt, Suche ruht",
                detail = "Aufnahme offen. Weiterfahren sucht wieder.", contact = null,
            )
            session.paused -> base.copy(
                kind = FieldKind.MANUAL_PAUSE, headline = "Pause von Hand: EKG angehalten",
                detail = "Läuft weiter, sobald die Fahrt weiterläuft.", contact = null,
            )
            silent > 0 && pipeline.contact.state() != ContactState.CHECKING -> base.copy(
                kind = FieldKind.STRAP_LOST, title = "REC läuft weiter",
                headline = "Kein Signal vom Gurt, schon ${lasting(silent)}.",
                detail = "Neu verbinden läuft. In dieser Zeit geht EKG verloren, der Gurt speichert nichts.",
                contact = null,
            )
            pipeline.contact.state() == ContactState.CHECKING -> base.copy(
                kind = FieldKind.CHECKING,
                headline = "Kontakt wird geprüft … noch ${maxOf(1, 10 - elapsed().toLong())} s",
                detail = "$strap · ${steady ?: saved}",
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
