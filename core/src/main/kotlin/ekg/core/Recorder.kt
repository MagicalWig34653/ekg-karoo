package ekg.core

/**
 * Sammelt Gurt-Daten zu Blöcken von [blockSeconds] Sekunden und schreibt sie ins Journal.
 * Hält nie von selbst an: Auto-Pause ändert nichts; nur wer [stopOnManualPause] einschaltet (ab Werk aus),
 * pausiert bei einer Pause von Hand. Fehlende Werte werden nie erfunden: Ein Indexsprung bleibt ein Sprung.
 */
class Recorder(
    private val writer: JournalWriter,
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

    @Synchronized fun feed(firstIndex: Long, values: ShortArray) {
        check(!stopped) { "gestoppt" }
        if (paused || values.isEmpty()) return
        if (pending.isNotEmpty() && firstIndex != pendingFirst + pending.size) flush() // Lücke: Rest vorher sichern
        if (pending.isEmpty()) pendingFirst = firstIndex
        pending += values
        nextIndex = firstIndex + values.size
        while (pending.size >= blockSamples) {
            writer.appendSamples(pendingFirst, pending.copyOfRange(0, blockSamples))
            pending = pending.copyOfRange(blockSamples, pending.size)
            pendingFirst += blockSamples
        }
    }

    /** Marker an der aktuellen Position, sofort auf dem Speicher. */
    @Synchronized fun marker(source: MarkerSource) {
        check(!stopped) { "gestoppt" }
        writer.appendMarker(nextIndex, source)
    }

    @Synchronized fun onRidePause(manual: Boolean) {
        if (manual && stopOnManualPause) pause()
    }

    @Synchronized fun onRideResume() = resume()

    /** Hält die Aufnahme an (Werte werden verworfen), das Journal bleibt offen. */
    @Synchronized fun pause() { flush(); paused = true }

    @Synchronized fun resume() { paused = false }

    @Synchronized fun stop(reason: CloseReason) {
        if (stopped) return
        flush()
        writer.close(reason)
        stopped = true
    }

    private fun flush() {
        if (pending.isNotEmpty()) {
            writer.appendSamples(pendingFirst, pending)
            pendingFirst += pending.size
            pending = ShortArray(0)
        }
    }
}
