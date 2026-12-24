package ekg.core

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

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
    /** What it was recorded with, so sample data never looks like real data; null = unknown. */
    val strap: String? = null,
    /** Six seconds for the list: around the first marker, otherwise from the middle. */
    val preview: Strip? = null,
    /** The phone that has said last that it has the whole file. */
    val phone: String? = null,
) {
    /** Can leave the Karoo: a closed file never changes again. Without a single value there is nothing to hand over. */
    val canLeave: Boolean get() = (state == RecordingState.COMPLETE || state == RecordingState.RECOVERED) && durationSec > 0
}

class RecordingDetail(val summary: RecordingSummary, val contents: JournalContents?) {
    val gaps: List<GapInfo> get() = contents?.gaps ?: emptyList()
    val markers: List<Marker> get() = contents?.markers ?: emptyList()
}

/** For the question before deleting: date, duration, and where else it is. */
data class DeletePrompt(val id: String, val startEpochMs: Long, val durationSec: Double, val exported: Boolean, val phone: String?)

/**
 * List and care of the recordings (`<id>.journal` in one directory).
 * Only an explicit [delete] with `confirmed = true` deletes anything; nothing is ever tidied up by itself.
 */
class RecordingStore(private val dir: File) {
    /** Reading a long ride takes a moment, so a file that has not changed is read once. */
    private class Known(val length: Long, val modified: Long, val summary: RecordingSummary)
    private val known = ConcurrentHashMap<String, Known>()

    /** The file of a recording. */
    fun file(id: String): File {
        if (!id.matches(Regex("[A-Za-z0-9._-]+")) || id.startsWith(".")) throw NoSuchElementException(id)
        val f = File(dir, "$id.journal")
        if (!f.isFile) throw NoSuchElementException(id)
        return f
    }

    private fun summary(f: File): RecordingSummary {
        val k = known[f.name]
        if (k == null || k.length != f.length() || k.modified != f.lastModified()) return read(f).first
        return withNotes(k.summary, f)
    }

    /** These come from small files next to the journal and can change without it. */
    private fun withNotes(s: RecordingSummary, f: File) = s.copy(
        exported = Exporter.wasExported(f),
        strap = File(f.path + ".strap").takeIf { it.isFile }?.readText()?.ifBlank { null },
        phone = phone(f),
    )

    private fun phone(f: File): String? = File(f.path + ".phone").takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null }

    /** [RecordingSummary.phone] alone, without reading the recording. */
    fun phone(id: String): String? = phone(file(id))

    private fun read(f: File): Pair<RecordingSummary, JournalContents?> {
        val id = f.name.removeSuffix(".journal")
        val length = f.length()
        val modified = f.lastModified()
        val (s, c) = try {
            val c = JournalReader.read(f)
            val rate = c.sampleRateHz
            val state = when {
                c.status == JournalStatus.OPEN -> RecordingState.OPEN
                c.status == JournalStatus.DAMAGED -> RecordingState.DAMAGED
                c.closeReason == CloseReason.RECOVERED -> RecordingState.RECOVERED
                else -> RecordingState.COMPLETE
            }
            RecordingSummary(id, c.startEpochMs, c.seconds(c.sampleCount.toLong()), c.gapSamples.toDouble() / rate,
                c.markers.size, state, false, length, preview = preview(c)) to c
        } catch (e: JournalException) {
            RecordingSummary(id, modified, 0.0, 0.0, 0, RecordingState.UNREADABLE, false, length) to null
        }
        known[f.name] = Known(length, modified, s)
        return withNotes(s, f) to c
    }

    private fun preview(c: JournalContents): Strip {
        val count = c.sampleRateHz * 6
        val marker = c.markers.firstOrNull()?.sampleIndex?.toInt()
        val from = if (marker != null) marker - count / 3 else (c.sampleCount - count) / 2
        return c.strip(from.coerceIn(0, maxOf(0, c.sampleCount - count)), count)
    }

    private fun files(): List<File> = dir.listFiles { x -> x.isFile && x.name.endsWith(".journal") }?.toList() ?: emptyList()

    /** How many there are, without reading them. */
    val count: Int get() = files().size

    /** Newest first. */
    fun list(): List<RecordingSummary> = files().mapNotNull { f ->
        try { summary(f) } catch (e: IOException) { if (f.exists()) throw e else null } // deleted meanwhile
    }.sortedByDescending { it.startEpochMs }

    /** What can leave the Karoo. The running recording belongs into [exclude]. */
    fun finished(exclude: String? = null): List<RecordingSummary> = list().filter { it.id != exclude && it.canLeave }

    fun markOnPhone(id: String, phone: String) = File(file(id).path + ".phone").writeText("$phone\n")

    fun detail(id: String): RecordingDetail = read(file(id)).let { (s, c) -> RecordingDetail(s, c) }

    /** Rescues open or damaged files at the start; the running recording belongs into [exclude]. */
    fun recoverAll(exclude: Set<String> = emptySet()): List<String> {
        val done = ArrayList<String>()
        for (f in files().sortedBy { it.name }) {
            val id = f.name.removeSuffix(".journal")
            if (id in exclude) continue
            val s = summary(f)
            if (s.state != RecordingState.OPEN && s.state != RecordingState.DAMAGED) continue
            // without room for the end it stays open until the next time
            try { if (Journal.recover(f).changed) done += id } catch (e: IOException) { continue }
            known.remove(f.name)
        }
        return done
    }

    fun deletePrompt(id: String): DeletePrompt {
        val s = summary(file(id))
        return DeletePrompt(id, s.startEpochMs, s.durationSec, s.exported, s.phone)
    }

    fun delete(id: String, confirmed: Boolean) {
        check(confirmed) { "Deleting needs the confirmation" }
        val f = file(id)
        check(f.delete()) { "Deleting failed" } // first: whoever reads the list right now finds it whole or not at all
        for (note in listOf(".exported", ".strap", ".phone")) File(f.path + note).delete()
        known.remove(f.name)
    }
}
