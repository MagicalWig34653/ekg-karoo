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
    /** When the last value arrived, on the clock of the recording; -1 as long as nobody told. */
    private var lastAt = -1L
    private var clockIndex = -1L
    private var clockAt = -1L

    var paused = false
        private set
    private var stopped = false

    /** The last write failed; the values are still in memory. */
    var writeError = false
        private set

    /** Seconds from the start to the last value. */
    val seconds: Double @Synchronized get() = if (lastAt >= 0) lastAt / 1000.0 else nextIndex.toDouble() / sampleRateHz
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
    var lastMarker: Marker? = null
        private set

    /** Values whose last one arrived [atMs] ms after the start. */
    @Synchronized fun feed(firstIndex: Long, values: ShortArray, atMs: Long = -1) {
        check(!stopped) { "stopped" }
        if (paused || values.isEmpty()) return
        if (atMs >= 0) keepTime(firstIndex, values.size, atMs)
        if (recordedSamples > 0 && firstIndex > nextIndex) { gapSamples += firstIndex - nextIndex; gapCount++ }
        if (pending.isNotEmpty() && firstIndex != pendingFirst + pending.size) flushAll() // gap: save the rest first
        if (pending.isEmpty()) pendingFirst = firstIndex
        pending += values
        recordedSamples += values.size
        nextIndex = firstIndex + values.size
        writeFullBlocks()
    }

    /**
     * Writes down what the clock says: at the start, on both sides of a radio loss and every five minutes in between. More often
     * would only add the jitter of the radio, and for the same reason a packet that comes late (or early after a late one) is skipped.
     */
    private fun keepTime(firstIndex: Long, count: Int, atMs: Long) {
        val duration = count * 1000L / sampleRateHz
        if (recordedSamples == 0 || firstIndex - nextIndex >= 2 * sampleRateHz) {
            if (lastAt >= 0) clock(nextIndex, lastAt)
            clock(firstIndex, maxOf(0, atMs - duration))
        } else if (atMs - clockAt >= 5 * 60_000 && atMs - lastAt in duration / 2..duration * 3 / 2) clock(firstIndex + count, atMs)
        lastAt = atMs
    }

    private fun clock(index: Long, atMs: Long) {
        if (index <= clockIndex || atMs <= clockAt) return
        // only an extra: if this fails, the values count all the same
        try { writer.appendClock(index, atMs); clockIndex = index; clockAt = atMs } catch (_: IOException) {}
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

    /**
     * Marker at the moment [atMs], written to storage at once. false on a write error.
     * The strap delivers about every 0.6 s, so the value of that moment is still on its way.
     */
    @Synchronized fun marker(source: MarkerSource, atMs: Long = -1): Boolean {
        check(!stopped) { "stopped" }
        val m = Marker(if (atMs < 0) nextIndex else nextIndex + maxOf(0, atMs - maxOf(0, lastAt)) * sampleRateHz / 1000, source, atMs)
        return try { writer.appendMarker(m.sampleIndex, source, atMs); markerCount++; lastMarker = m; true }
            catch (e: IOException) { writeError = true; false }
    }

    @Synchronized fun onRidePause(manual: Boolean) {
        if (manual && stopOnManualPause) pause()
    }

    @Synchronized fun onRideResume() = resume()

    /** Writes a started block out now, before the processor is allowed to sleep. */
    @Synchronized fun flush() { if (!stopped) flushAll() }

    /** Pauses the recording (values are discarded), the journal stays open. */
    @Synchronized fun pause() { flushAll(); paused = true }

    @Synchronized fun resume() { paused = false }

    @Synchronized fun stop(reason: CloseReason) {
        if (stopped) return
        flushAll()
        if (lastAt >= 0) clock(nextIndex, lastAt)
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
