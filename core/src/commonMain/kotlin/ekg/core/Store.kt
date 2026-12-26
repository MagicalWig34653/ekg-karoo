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
    /** Reading a long ride takes a moment, so a file that has not changed is read once. */
    private class Known(val sizeBytes: Long, val modifiedMs: Long, val summary: RecordingSummary)
    private val known = HashMap<String, Known>()

    private fun file(id: String): PlatformFile {
        if (!id.matches(Regex("[A-Za-z0-9._-]+")) || id.startsWith(".")) throw NoSuchElementException(id)
        val f = dir.child("$id.journal")
        if (!f.isPlainFile) throw NoSuchElementException(id)
        return f
    }

    private fun summary(f: PlatformFile): RecordingSummary {
        val k = known[f.fileName]
        if (k == null || k.sizeBytes != f.sizeBytes || k.modifiedMs != f.modifiedMs) return summarize(f).first
        return withNotes(k.summary, f)
    }

    /** These come from small files next to the journal and can change without it. */
    private fun withNotes(s: RecordingSummary, f: PlatformFile) = s.copy(
        exported = Exporter.wasExported(f),
        strap = f.sibling(".strap").takeIf { it.isPlainFile }?.readAll()?.decodeToString()?.ifBlank { null },
    )

    private fun summarize(f: PlatformFile): Pair<RecordingSummary, JournalContents?> {
        val id = f.fileName.removeSuffix(".journal")
        val sizeBytes = f.sizeBytes
        val modifiedMs = f.modifiedMs
        val (s, contents) = try {
            val c = JournalReader.read(f)
            val rate = c.sampleRateHz
            val end = c.samples.maxOfOrNull { it.firstIndex + it.values.size } ?: 0L
            val state = when {
                c.status == JournalStatus.OPEN -> RecordingState.OPEN
                c.status == JournalStatus.DAMAGED -> RecordingState.DAMAGED
                c.closeReason == CloseReason.RECOVERED -> RecordingState.RECOVERED
                else -> RecordingState.COMPLETE
            }
            RecordingSummary(id, c.startEpochMs, c.seconds(end), c.gapSamples.toDouble() / rate,
                c.markers.size, state, false, sizeBytes) to c
        } catch (e: JournalException) {
            RecordingSummary(id, modifiedMs, 0.0, 0.0, 0, RecordingState.UNREADABLE, false, sizeBytes) to null
        }
        known[f.fileName] = Known(sizeBytes, modifiedMs, s)
        return withNotes(s, f) to contents
    }

    private fun files(): List<PlatformFile> = dir.entries().filter { it.fileName.endsWith(".journal") && it.isPlainFile }

    /** Neueste zuerst. */
    fun list(): List<RecordingSummary> = files().map(::summary).sortedByDescending { it.startEpochMs }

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
            val s = summary(f)
            if (s.state != RecordingState.OPEN && s.state != RecordingState.DAMAGED) continue
            if (Journal.recover(f).changed) done += id
            known.remove(f.fileName)
        }
        return done
    }

    @Throws(NoSuchElementException::class)
    fun deletePrompt(id: String): DeletePrompt {
        val s = summary(file(id))
        return DeletePrompt(id, s.startEpochMs, s.durationSec, s.exported)
    }

    @Throws(NoSuchElementException::class, IllegalStateException::class)
    fun delete(id: String, confirmed: Boolean) {
        check(confirmed) { "Löschen braucht die Bestätigung" }
        val f = file(id)
        f.sibling(".exported").remove()
        f.sibling(".strap").remove()
        check(f.remove()) { "Löschen gescheitert" }
        known.remove(f.fileName)
    }
}
