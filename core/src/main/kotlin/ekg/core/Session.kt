package ekg.core

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class SessionState { IDLE, RECORDING, STOP_ARMED, STOPPED_RESUMABLE, CLOSED }
enum class StartMode { WITH_RIDE, MANUAL }
enum class StopResult { ARMED, STOPPED, IGNORED }

/**
 * Life cycle of a recording for the Karoo extension (without Android):
 * start with the ride (default) or by hand, STOP only on the second tap, then "resume recording" into the same
 * file for [RESUME_WINDOW_MS]. The journal stays open during that time (crash safe,
 * [RecordingStore.recoverAll] recovers it). The end of the ride closes at once. The time comes from [clock].
 */
class RecordingSession(
    private val dir: File,
    private val clock: () -> Long,
    private val sampleRateHz: Int = 130,
    private val startMode: StartMode = StartMode.WITH_RIDE,
    private val stopOnManualPause: Boolean = false,
) {
    companion object {
        const val ARM_WINDOW_MS = 5_000L
        const val RESUME_WINDOW_MS = 5 * 60_000L
        private val NAME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)
    }

    var state = SessionState.IDLE
        private set
    var id: String? = null
        private set
    var startEpochMs: Long = 0
        private set
    private var recorder: Recorder? = null
    private var armedAt = 0L
    private var stoppedAt = 0L

    /** The last start failed because nothing could be written (e.g. storage full). */
    var startFailed = false
        private set

    val savedSamples: Long @Synchronized get() = recorder?.savedSamples ?: 0
    val paused: Boolean @Synchronized get() = recorder?.paused ?: false
    val lastMarker: Marker? @Synchronized get() = recorder?.lastMarker

    private fun begin() {
        dir.mkdirs()
        val startedAt = clock()
        val base = NAME.format(Instant.ofEpochMilli(startedAt))
        var n = 1
        var name = base
        while (File(dir, "$name.journal").exists()) name = "$base-${++n}"
        val writer = try { JournalWriter.create(File(dir, "$name.journal"), sampleRateHz, startedAt) }
            catch (e: IOException) { startFailed = true; return }
        startFailed = false
        startEpochMs = startedAt
        id = name
        recorder = Recorder(writer, sampleRateHz, stopOnManualPause = stopOnManualPause)
        state = SessionState.RECORDING
    }

    private fun idle() = state == SessionState.IDLE || state == SessionState.CLOSED

    @Synchronized fun onRideStart() { if (startMode == StartMode.WITH_RIDE && idle()) begin() }
    @Synchronized fun startManual() { if (idle()) begin() }

    @Synchronized fun feed(firstIndex: Long, values: ShortArray, atMs: Long = -1) {
        if (state == SessionState.RECORDING || state == SessionState.STOP_ARMED) recorder!!.feed(firstIndex, values, atMs)
    }

    @Synchronized fun marker(source: MarkerSource): Boolean {
        if (state != SessionState.RECORDING && state != SessionState.STOP_ARMED) return false
        return recorder!!.marker(source, clock() - startEpochMs)
    }

    @Synchronized fun flush() { recorder?.flush() }

    @Synchronized fun onRidePause(manual: Boolean) { if (state == SessionState.RECORDING) recorder!!.onRidePause(manual) }
    @Synchronized fun onRideResume() { if (state == SessionState.RECORDING) recorder!!.onRideResume() }

    @Synchronized fun stopTap(): StopResult {
        tick()
        return when (state) {
            SessionState.RECORDING -> { state = SessionState.STOP_ARMED; armedAt = clock(); StopResult.ARMED }
            SessionState.STOP_ARMED -> {
                recorder!!.pause(); state = SessionState.STOPPED_RESUMABLE; stoppedAt = clock(); StopResult.STOPPED
            }
            else -> StopResult.IGNORED
        }
    }

    /** "Resume recording"; only within [RESUME_WINDOW_MS] after STOP. */
    @Synchronized fun resume(): Boolean {
        tick()
        if (state != SessionState.STOPPED_RESUMABLE) return false
        recorder!!.resume(); state = SessionState.RECORDING
        return true
    }

    @Synchronized fun onRideEnd() = close()
    @Synchronized fun shutdown() = close()

    @Synchronized fun resumeRemainingMs(): Long =
        if (state == SessionState.STOPPED_RESUMABLE) maxOf(0, RESUME_WINDOW_MS - (clock() - stoppedAt)) else 0

    @Synchronized fun armedRemainingMs(): Long =
        if (state == SessionState.STOP_ARMED) maxOf(0, ARM_WINDOW_MS - (clock() - armedAt)) else 0

    /** Expires the time limits; the extension calls this regularly. */
    @Synchronized fun tick() {
        val t = clock()
        if (state == SessionState.STOP_ARMED && t - armedAt > ARM_WINDOW_MS) state = SessionState.RECORDING
        if (state == SessionState.STOPPED_RESUMABLE && t - stoppedAt > RESUME_WINDOW_MS) close()
    }

    @Synchronized fun stats(): SessionStats {
        val r = recorder
        return SessionStats(state, r?.seconds ?: 0.0, (r?.gapSamples ?: 0L).toDouble() / sampleRateHz,
            r?.gapCount ?: 0, r?.markerCount ?: 0, r?.writeError ?: false)
    }

    private fun close() {
        if (state == SessionState.IDLE || state == SessionState.CLOSED) return
        recorder!!.stop(CloseReason.NORMAL)
        state = SessionState.CLOSED
    }
}
