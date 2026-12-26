package ekg.core

enum class RecordingState { COMPLETE, RECOVERED, OPEN, DAMAGED, UNREADABLE }

/** Whether the values came from a strap. Decided here and nowhere else: list, views and file name follow it. */
enum class Origin {
    REAL, SAMPLE, UNKNOWN;

    companion object {
        /** [strap] is the note next to a recording. Writing it may fail: a missing or unexpected note says nothing. */
        fun of(strap: String?) = when (strap) {
            "Polar H10" -> REAL
            "Beispieldaten", "Beispieldaten MIT-BIH" -> SAMPLE
            else -> UNKNOWN
        }
    }
}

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
) {
    val origin get() = Origin.of(strap)
}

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

    private fun summarize(f: PlatformFile): Pair<RecordingSummary, JournalContents?> {
        val id = f.fileName.removeSuffix(".journal")
        val exported = Exporter.wasExported(f)
        val strap = f.sibling(".strap").takeIf { it.isPlainFile }?.readAll()?.decodeToString()?.ifBlank { null }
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

    /** Neueste zuerst. */
    fun list(): List<RecordingSummary> = files().map { summarize(it).first }.sortedByDescending { it.startEpochMs }

    @Throws(NoSuchElementException::class)
    fun detail(id: String): RecordingDetail {
        val (s, c) = summarize(file(id))
        return RecordingDetail(s, c?.gaps ?: emptyList(), c?.markers ?: emptyList())
    }

    /** Rettet offene oder beschädigte Dateien beim Start; die gerade laufende Aufzeichnung gehört in [exclude]. */
    fun recoverAll(exclude: Set<String> = emptySet()): List<String> {
        val done = ArrayList<String>()
        for (f in files().sortedBy { it.fileName }) {
            val id = f.fileName.removeSuffix(".journal")
            if (id in exclude) continue
            val s = summarize(f).first
            if (s.state != RecordingState.OPEN && s.state != RecordingState.DAMAGED) continue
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
