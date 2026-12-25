package ekg.core

enum class RecordingState { COMPLETE, RECOVERED, OPEN, DAMAGED, UNREADABLE }

data class RecordingSummary(
    val id: String,
    val startEpochMs: Long,
    val durationSec: Double,
    val gapSeconds: Double,
    val markerCount: Int,
    val state: RecordingState,
    val exported: Boolean,
    val sizeBytes: Long,
    /** Womit aufgezeichnet wurde, damit Beispieldaten nie wie echte aussehen; null = unbekannt. */
    val strap: String? = null,
)

class RecordingDetail(val summary: RecordingSummary, val gaps: List<GapInfo>, val markers: List<Marker>)

/** Angaben für die Rückfrage vor dem Löschen: Datum, Dauer, „exportiert ja/nein“. */
data class DeletePrompt(val id: String, val startEpochMs: Long, val durationSec: Double, val exported: Boolean)

/**
 * Liste und Verwaltung der Aufzeichnungen (`<id>.journal` in einem Ordner).
 * Gelöscht wird nur auf ausdrücklichen Aufruf von [delete] mit `confirmed = true`; es gibt kein Aufräumen von selbst.
 */
class RecordingStore(private val dir: PlatformFile) {
    private fun file(id: String): PlatformFile {
        if (!id.matches(Regex("[A-Za-z0-9._-]+")) || id.startsWith(".")) throw NoSuchElementException(id)
        val f = dir.child("$id.journal")
        if (!f.isPlainFile) throw NoSuchElementException(id)
        return f
    }

    private class Known(val size: Long, val modifiedMs: Long, val summary: RecordingSummary)

    /** What each file said when it was last read; valid while its size and modification time stay the same. */
    private val known = HashMap<String, Known>()

    private fun strapOf(f: PlatformFile) = f.sibling(".strap").takeIf { it.isPlainFile }?.readAll()?.decodeToString()?.ifBlank { null }

    /** Summary of a file, read only if it changed. Export mark and strap name are small files of their own: always asked. */
    private fun summary(f: PlatformFile): RecordingSummary {
        val size = f.sizeBytes
        val modified = f.modifiedMs
        val cached = locked(known) { known[f.fileName] }
        if (cached != null && cached.size == size && cached.modifiedMs == modified)
            return cached.summary.copy(exported = Exporter.wasExported(f), strap = strapOf(f))
        // size and time were taken before reading: a file that grows meanwhile is read again next time
        val s = summarize(f).first
        locked(known) { known[f.fileName] = Known(size, modified, s) }
        return s
    }

    private fun summarize(f: PlatformFile): Pair<RecordingSummary, JournalContents?> {
        val id = f.fileName.removeSuffix(".journal")
        val exported = Exporter.wasExported(f)
        val strap = strapOf(f)
        return try {
            val c = JournalReader.read(f)
            val rate = c.sampleRateHz
            val end = c.samples.maxOfOrNull { it.firstIndex + it.values.size } ?: 0L
            val state = when {
                c.status == JournalStatus.OPEN -> RecordingState.OPEN
                c.status == JournalStatus.DAMAGED -> RecordingState.DAMAGED
                c.closeReason == CloseReason.RECOVERED -> RecordingState.RECOVERED
                else -> RecordingState.COMPLETE
            }
            RecordingSummary(id, c.startEpochMs, end.toDouble() / rate, c.gapSamples.toDouble() / rate,
                c.markers.size, state, exported, f.sizeBytes, strap) to c
        } catch (e: JournalException) {
            RecordingSummary(id, f.modifiedMs, 0.0, 0.0, 0, RecordingState.UNREADABLE, exported, f.sizeBytes, strap) to null
        }
    }

    private fun files(): List<PlatformFile> = dir.entries().filter { it.fileName.endsWith(".journal") && it.isPlainFile }

    /** Newest first. May run beside the thread that records and deletes: a file that vanishes meanwhile is left out. */
    fun list(): List<RecordingSummary> = files().mapNotNull {
        try { summary(it) } catch (e: IOException) { if (it.isPresent) throw e else null }
    }.sortedByDescending { it.startEpochMs }

    @Throws(NoSuchElementException::class)
    fun detail(id: String): RecordingDetail {
        val (s, c) = summarize(file(id))
        return RecordingDetail(s, c?.gaps ?: emptyList(), c?.markers ?: emptyList())
    }

    /** The recordings there are now. */
    fun ids(): Set<String> = files().map { it.fileName.removeSuffix(".journal") }.toSet()

    /** Rettet offene oder beschädigte Dateien beim Start; die gerade laufende Aufzeichnung gehört in [exclude]. */
    fun recoverAll(exclude: Set<String> = emptySet()): List<String> = recover(ids() - exclude)

    /**
     * Repairs those of [ids] that were left open or damaged and returns them. For an app that does this beside its main
     * thread: take [ids] before a new recording can start, so that the running one is never touched.
     */
    @Throws(IOException::class)
    fun recover(ids: Set<String>): List<String> {
        val done = ArrayList<String>()
        for (f in files().sortedBy { it.fileName }) {
            val id = f.fileName.removeSuffix(".journal")
            if (id !in ids) continue
            val state = summary(f).state
            if (state != RecordingState.OPEN && state != RecordingState.DAMAGED) continue
            if (Journal.recover(f).changed) done += id
        }
        return done
    }

    @Throws(NoSuchElementException::class)
    fun deletePrompt(id: String): DeletePrompt {
        val s = summarize(file(id)).first
        return DeletePrompt(id, s.startEpochMs, s.durationSec, s.exported)
    }

    @Throws(NoSuchElementException::class, IllegalStateException::class)
    fun delete(id: String, confirmed: Boolean) {
        check(confirmed) { "Löschen braucht die Bestätigung" }
        val f = file(id)
        f.sibling(".exported").remove()
        f.sibling(".strap").remove()
        check(f.remove()) { "Löschen gescheitert" }
    }
}
