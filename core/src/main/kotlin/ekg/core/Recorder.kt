package ekg.core

import java.io.IOException

/**
 * Collects strap data into blocks of [blockSeconds] seconds and writes them to the journal.
 * Never stops on its own: auto-pause changes nothing; only with [stopOnManualPause] switched on (off by default)
 * does a manual pause pause the recording. Missing values are never made up: a jump in the index stays a jump.
 * Write errors (e.g. storage full) are not thrown into the radio thread: the values stay in memory and are
 * written by the next call ([writeError] shows the state).
 */
class Recorder(
    private val writer: JournalSink,
    private val sampleRateHz: Int = 130,
    blockSeconds: Int = 5,
    private val stopOnManualPause: Boolean = false,
) {
    private val blockSamples = sampleRateHz * blockSeconds
    private var pending = ShortArray(0)
    private var pendingFirst = 0L
    private var nextIndex = 0L

    var paused = false
        private set
    private var stopped = false

    /** The last write failed; the values are still in memory. */
    var writeError = false
        private set

    /** Index after the last delivered value. */
    val position: Long @Synchronized get() = nextIndex
    /** Values already in the journal (for the "saved … s ago" line). */
    var savedSamples = 0L
        private set
    var recordedSamples = 0
        private set
    var gapSamples = 0L
        private set
    var gapCount = 0
        private set
    var markerCount = 0
        private set

    @Synchronized fun feed(firstIndex: Long, values: ShortArray) {
        check(!stopped) { "stopped" }
        if (paused || values.isEmpty()) return
        if (recordedSamples > 0 && firstIndex > nextIndex) { gapSamples += firstIndex - nextIndex; gapCount++ }
        if (pending.isNotEmpty() && firstIndex != pendingFirst + pending.size) flushAll() // gap: save the rest first
        if (pending.isEmpty()) pendingFirst = firstIndex
        pending += values
        recordedSamples += values.size
        nextIndex = firstIndex + values.size
        writeFullBlocks()
    }

    private fun writeFullBlocks() {
        try {
            while (pending.size >= blockSamples) {
                writer.appendSamples(pendingFirst, pending.copyOfRange(0, blockSamples))
                savedSamples += blockSamples
                pending = pending.copyOfRange(blockSamples, pending.size)
                pendingFirst += blockSamples
            }
            writeError = false
        } catch (e: IOException) { writeError = true }
    }

    /** Marker at the current position, written to storage at once. false on a write error. */
    @Synchronized fun marker(source: MarkerSource): Boolean {
        check(!stopped) { "stopped" }
        return try { writer.appendMarker(nextIndex, source); markerCount++; true } catch (e: IOException) { writeError = true; false }
    }

    @Synchronized fun onRidePause(manual: Boolean) {
        if (manual && stopOnManualPause) pause()
    }

    @Synchronized fun onRideResume() = resume()

    /** Pauses the recording (values are discarded), the journal stays open. */
    @Synchronized fun pause() { flushAll(); paused = true }

    @Synchronized fun resume() { paused = false }

    @Synchronized fun stop(reason: CloseReason) {
        if (stopped) return
        flushAll()
        // with values still unsaved there is no clean end: the file stays open and gets marked as recovered
        if (!writeError) try { writer.close(reason) } catch (e: IOException) { writeError = true }
        stopped = true
    }

    private fun flushAll() {
        writeFullBlocks()
        if (pending.isEmpty() || writeError) return
        try {
            writer.appendSamples(pendingFirst, pending)
            savedSamples += pending.size
            pendingFirst += pending.size
            pending = ShortArray(0)
        } catch (e: IOException) { writeError = true }
    }
}
