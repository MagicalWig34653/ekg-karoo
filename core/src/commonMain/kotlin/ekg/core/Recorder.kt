package ekg.core

/**
 * Sammelt Gurt-Daten zu Blöcken von [blockSeconds] Sekunden und schreibt sie ins Journal.
 * Hält nie von selbst an: Auto-Pause ändert nichts; nur wer [stopOnManualPause] einschaltet (ab Werk aus),
 * pausiert bei einer Pause von Hand. Fehlende Werte werden nie erfunden: Ein Indexsprung bleibt ein Sprung.
 * Schreibfehler (z. B. Speicher voll) werfen nicht in den Funk-Thread: Die Werte bleiben im Speicher und
 * werden beim nächsten Aufruf nachgeschrieben ([writeError] zeigt den Zustand).
 */
class Recorder(
    private val writer: JournalSink,
    private val sampleRateHz: Int = 130,
    blockSeconds: Int = 5,
    private val stopOnManualPause: Boolean = false,
) {
    private val blockSamples = sampleRateHz * blockSeconds
    private val silentSamples = sampleRateHz * JournalFormat.SILENCE_SECONDS
    /** The last thing written is silence up to [nextIndex]: what follows extends that gap instead of opening another. */
    private var endsSilent = false
    private var pending = ShortArray(0)
    private var pendingFirst = 0L
    private var nextIndex = 0L

    var paused = false
        private set
    private var stopped = false

    /** Das letzte Schreiben ist gescheitert; die Werte sind noch im Speicher. */
    var writeError = false
        private set

    /** Index hinter dem letzten gelieferten Wert. */
    val position: Long @JvmSync get() = nextIndex
    /** Werte, die schon im Journal stehen (für „gesichert vor … s“). */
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

    @JvmSync fun feed(firstIndex: Long, values: ShortArray) {
        check(!stopped) { "gestoppt" }
        if (paused || values.isEmpty()) return
        if (firstIndex > nextIndex && (recordedSamples > 0 || endsSilent || firstIndex > silentSamples)) {
            gapSamples += firstIndex - nextIndex
            if (!endsSilent) gapCount++
        }
        endsSilent = false
        if (pending.isNotEmpty() && firstIndex != pendingFirst + pending.size) flushAll() // Lücke: Rest vorher sichern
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

    /** Marker an der aktuellen Position, sofort auf dem Speicher. false bei Schreibfehler. */
    @JvmSync fun marker(source: MarkerSource): Boolean {
        check(!stopped) { "gestoppt" }
        return try { writer.appendMarker(nextIndex, source); markerCount++; true } catch (e: IOException) { writeError = true; false }
    }

    /**
     * The signal is expected up to [endIndex] but stopped earlier: an empty block there keeps the silence in the file,
     * or the recording would end with its last value and look complete.
     */
    @JvmSync fun silentUntil(endIndex: Long) {
        if (paused || stopped || endIndex - nextIndex <= silentSamples) return
        flushAll()
        if (writeError) return
        try {
            writer.appendSamples(endIndex, ShortArray(0))
            gapSamples += endIndex - nextIndex
            if (!endsSilent) gapCount++
            nextIndex = endIndex
            endsSilent = true
        } catch (e: IOException) { writeError = true }
    }

    @JvmSync fun onRidePause(manual: Boolean) {
        if (manual && stopOnManualPause) pause()
    }

    @JvmSync fun onRideResume() = resume()

    /** Hält die Aufnahme an (Werte werden verworfen), das Journal bleibt offen. */
    @JvmSync fun pause() { flushAll(); paused = true }

    @JvmSync fun resume() { paused = false }

    @JvmSync fun stop(reason: CloseReason) {
        if (stopped) return
        flushAll()
        try { writer.close(reason) } catch (e: IOException) { writeError = true } // Datei bleibt offen und wird gerettet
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
