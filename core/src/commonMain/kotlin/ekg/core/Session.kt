package ekg.core

enum class SessionState { IDLE, RECORDING, STOP_ARMED, STOPPED_RESUMABLE, CLOSED }
enum class StartMode { WITH_RIDE, MANUAL }
enum class StopResult { ARMED, STOPPED, IGNORED }

/**
 * Ablauf einer Aufzeichnung für die Karoo-Erweiterung (ohne Android):
 * Start mit der Fahrt (Standard) oder von Hand, STOPP erst beim zweiten Tippen, danach [RESUME_WINDOW_MS]
 * lang „Weiter aufzeichnen“ in derselben Datei. Das Journal bleibt in dieser Zeit offen (absturzsicher,
 * [RecordingStore.recoverAll] rettet es). Das Ende der Fahrt schließt sofort. Die Zeit kommt von [clock].
 */
class RecordingSession(
    private val dir: PlatformFile,
    private val clock: () -> Long,
    private val sampleRateHz: Int = 130,
    private val startMode: StartMode = StartMode.WITH_RIDE,
    private val stopOnManualPause: Boolean = false,
) {
    companion object {
        const val ARM_WINDOW_MS = 5_000L
        const val RESUME_WINDOW_MS = 5 * 60_000L

        /** `yyyyMMdd-HHmmss` in UTC. */
        private fun name(epochMs: Long) = UtcTime(epochMs).run { "${year.pad(4)}${month.pad()}${day.pad()}-${hour.pad()}${minute.pad()}${second.pad()}" }
    }

    var state = SessionState.IDLE
        private set
    var id: String? = null
        private set
    var startEpochMs: Long = 0
        private set
    private var recorder: Recorder? = null
    /** Opens the journal of a new recording; replaced in tests to let writing fail. */
    internal var openJournal: (PlatformFile, Int, Long) -> JournalSink = { file, rate, start -> JournalWriter.create(file, rate, start) }
    private var armedAt = 0L
    private var stoppedAt = 0L

    val savedSamples: Long @JvmSync get() = recorder?.savedSamples ?: 0
    val paused: Boolean @JvmSync get() = recorder?.paused ?: false

    private fun begin() {
        dir.makeDirs()
        startEpochMs = clock()
        val base = name(startEpochMs)
        var n = 1
        var name = base
        while (dir.child("$name.journal").isPresent) name = "$base-${++n}"
        id = name
        recorder = Recorder(openJournal(dir.child("$name.journal"), sampleRateHz, startEpochMs),
            sampleRateHz, stopOnManualPause = stopOnManualPause)
        state = SessionState.RECORDING
    }

    private fun idle() = state == SessionState.IDLE || state == SessionState.CLOSED

    @JvmSync fun onRideStart() { if (startMode == StartMode.WITH_RIDE && idle()) begin() }
    @JvmSync fun startManual() { if (idle()) begin() }

    @JvmSync fun feed(firstIndex: Long, values: ShortArray) {
        if (state == SessionState.RECORDING || state == SessionState.STOP_ARMED) recorder!!.feed(firstIndex, values)
    }

    @JvmSync fun marker(source: MarkerSource): Boolean {
        if (state != SessionState.RECORDING && state != SessionState.STOP_ARMED) return false
        return recorder!!.marker(source)
    }

    @JvmSync fun onRidePause(manual: Boolean) { if (state == SessionState.RECORDING) recorder!!.onRidePause(manual) }
    @JvmSync fun onRideResume() { if (state == SessionState.RECORDING) recorder!!.onRideResume() }

    @JvmSync fun stopTap(): StopResult {
        tick()
        return when (state) {
            SessionState.RECORDING -> { state = SessionState.STOP_ARMED; armedAt = clock(); StopResult.ARMED }
            SessionState.STOP_ARMED -> {
                recordSilence(); recorder!!.pause(); state = SessionState.STOPPED_RESUMABLE; stoppedAt = clock(); StopResult.STOPPED
            }
            else -> StopResult.IGNORED
        }
    }

    /** Takes the stop question back ("Weiter aufzeichnen" instead of the second tap): the next STOPP asks anew. */
    @JvmSync fun disarmStop() {
        tick()
        if (state == SessionState.STOP_ARMED) state = SessionState.RECORDING
    }

    /** „Weiter aufzeichnen“; nur innerhalb von [RESUME_WINDOW_MS] nach STOPP. */
    @JvmSync fun resume(): Boolean {
        tick()
        if (state != SessionState.STOPPED_RESUMABLE) return false
        recorder!!.resume(); state = SessionState.RECORDING
        return true
    }

    @JvmSync fun onRideEnd() = close()
    @JvmSync fun shutdown() = close()

    @JvmSync fun resumeRemainingMs(): Long =
        if (state == SessionState.STOPPED_RESUMABLE) maxOf(0, RESUME_WINDOW_MS - (clock() - stoppedAt)) else 0

    @JvmSync fun armedRemainingMs(): Long =
        if (state == SessionState.STOP_ARMED) maxOf(0, ARM_WINDOW_MS - (clock() - armedAt)) else 0

    /** Läuft die Fristen ab; die Erweiterung ruft das regelmäßig auf. */
    @JvmSync fun tick() {
        val t = clock()
        if (state == SessionState.STOP_ARMED && t - armedAt > ARM_WINDOW_MS) state = SessionState.RECORDING
        if (state == SessionState.STOPPED_RESUMABLE && t - stoppedAt > RESUME_WINDOW_MS) close()
    }

    @JvmSync fun stats(): SessionStats {
        val r = recorder
        return SessionStats(state, (r?.position ?: 0L).toDouble() / sampleRateHz, (r?.gapSamples ?: 0L).toDouble() / sampleRateHz,
            r?.gapCount ?: 0, r?.markerCount ?: 0, r?.writeError ?: false)
    }

    private fun recordSilence() = recorder!!.silentUntil((clock() - startEpochMs) * sampleRateHz / 1000)

    private fun close() {
        if (state == SessionState.IDLE || state == SessionState.CLOSED) return
        if (state != SessionState.STOPPED_RESUMABLE) recordSilence() // after STOP nothing is expected any more
        recorder!!.stop(CloseReason.NORMAL)
        state = SessionState.CLOSED
    }
}
