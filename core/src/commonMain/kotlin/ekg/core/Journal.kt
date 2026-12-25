package ekg.core

enum class MarkerSource(val code: Int) {
    LAP_BUTTON(1), FIELD_TAP(2), CONTROLLER_BUTTON(3);
    companion object { fun of(c: Int) = entries.firstOrNull { it.code == c } }
}

enum class CloseReason(val code: Int) {
    NORMAL(0), RECOVERED(1), MANUAL_PAUSE(2);
    companion object { fun of(c: Int) = entries.firstOrNull { it.code == c } }
}

enum class JournalStatus { COMPLETE, OPEN, DAMAGED }

data class Marker(val sampleIndex: Long, val source: MarkerSource)
data class GapInfo(val afterIndex: Long, val nextIndex: Long)
class SampleBlock(val firstIndex: Long, val values: ShortArray)

class JournalException(msg: String) : Exception(msg)

/**
 * Journal-Format (alles Big Endian), nur anhängend:
 *   Kopf   : "EKGJ" | Version u8 | Abtastrate u16 | Start (Epoch-ms) i64 | CRC32 u32      = 19 Byte
 *   Block  : Typ u8 | Länge u32 | Nutzlast | CRC32 u32 (über Typ, Länge, Nutzlast)
 *   Typ 1  : Werte  = erster Index i64 | je Wert i16 (µV)
 *   Typ 2  : Marker = Index i64 | Quelle u8
 *   Typ 255: Ende   = Grund u8
 * Lücken sind kein eigener Block, sondern ein Indexsprung zwischen zwei Werte-Blöcken.
 *   Silence at the start is the index of the first block; silence at the end is an empty values block at the end index.
 */
object JournalFormat {
    val MAGIC = byteArrayOf('E'.code.toByte(), 'K'.code.toByte(), 'G'.code.toByte(), 'J'.code.toByte())
    const val VERSION = 1
    const val HEADER_SIZE = 19
    const val T_SAMPLES = 1
    const val T_MARKER = 2
    const val T_END = 255
    const val MAX_PAYLOAD = 1 shl 24
    /** Missing signal at the start or the end of a recording counts as a gap from this long on (as "no signal"). */
    const val SILENCE_SECONDS = 3

    fun crc(b: ByteArray, off: Int, len: Int): Int = Crc32.of(b, off, len)

    fun header(rate: Int, startMs: Long): ByteArray {
        val bb = ByteWriter(HEADER_SIZE)
        bb.put(MAGIC); bb.put(VERSION); bb.putShort(rate); bb.putLong(startMs)
        bb.putInt(crc(bb.bytes, 0, HEADER_SIZE - 4))
        return bb.bytes
    }

    fun block(type: Int, payload: ByteArray): ByteArray {
        val bb = ByteWriter(1 + 4 + payload.size + 4)
        bb.put(type); bb.putInt(payload.size); bb.put(payload)
        bb.putInt(crc(bb.bytes, 0, bb.position))
        return bb.bytes
    }
}

/** Ziel für Blöcke; im Test austauschbar. */
interface JournalSink {
    fun appendSamples(firstIndex: Long, values: ShortArray)
    fun appendMarker(sampleIndex: Long, source: MarkerSource)
    fun close(reason: CloseReason)
}

class JournalWriter private constructor(private val raf: AppendFile) : JournalSink {
    private var closed = false

    companion object {
        fun create(file: PlatformFile, sampleRateHz: Int, startEpochMs: Long): JournalWriter {
            require(sampleRateHz in 1..65535)
            val raf = AppendFile(file)
            raf.truncate(0)
            val w = JournalWriter(raf)
            w.write(JournalFormat.header(sampleRateHz, startEpochMs))
            return w
        }

        /** Hängt an eine bestehende, bereits gerettete oder offene Datei an (Ende steht danach hinter dem Anfang). */
        internal fun openAtEnd(file: PlatformFile): JournalWriter {
            val raf = AppendFile(file)
            raf.seekEnd()
            return JournalWriter(raf)
        }
    }

    /** Ein Block wird mit einem einzigen Schreibaufruf geschrieben und danach auf den Speicher gezwungen. */
    private fun write(bytes: ByteArray) = locked(this) {
        check(!closed) { "Journal geschlossen" }
        raf.write(bytes)
    }

    override fun appendSamples(firstIndex: Long, values: ShortArray) {
        val bb = ByteWriter(8 + values.size * 2)
        bb.putLong(firstIndex)
        values.forEach { bb.putShort(it.toInt()) }
        write(JournalFormat.block(JournalFormat.T_SAMPLES, bb.bytes))
    }

    override fun appendMarker(sampleIndex: Long, source: MarkerSource) {
        val bb = ByteWriter(9)
        bb.putLong(sampleIndex); bb.put(source.code)
        write(JournalFormat.block(JournalFormat.T_MARKER, bb.bytes))
    }

    override fun close(reason: CloseReason) = locked(this) {
        if (!closed) {
            write(JournalFormat.block(JournalFormat.T_END, byteArrayOf(reason.code.toByte())))
            closed = true
            raf.close()
        }
    }
}

class JournalContents(
    val sampleRateHz: Int,
    val startEpochMs: Long,
    val samples: List<SampleBlock>,
    val markers: List<Marker>,
    val gaps: List<GapInfo>,
    val closeReason: CloseReason?,
    val status: JournalStatus,
    /** Länge des heilen Anfangs (Kopf + gültige Blöcke bis zum Ende-Block oder bis vor die erste kaputte Stelle). */
    val validBytes: Long,
    val fileBytes: Long,
) {
    val gapSamples: Long get() = gaps.sumOf { it.nextIndex - it.afterIndex }

    /** Länge in Abtastwerten einschließlich der Lücken. */
    val sampleCount: Int get() = samples.maxOfOrNull { it.firstIndex + it.values.size }?.toInt() ?: 0

    /** Ausschnitt zum Anzeigen: [count] Werte ab [from], fehlende als [MISSING]. */
    fun window(from: Int, count: Int): ShortArray {
        val out = ShortArray(count) { MISSING }
        for (b in samples) {
            val first = maxOf(from.toLong(), b.firstIndex)
            val end = minOf(from.toLong() + count, b.firstIndex + b.values.size)
            for (i in first until end) out[(i - from).toInt()] = b.values[(i - b.firstIndex).toInt()]
        }
        return out
    }

    companion object { const val MISSING = Short.MIN_VALUE }
}

object JournalReader {
    @Throws(JournalException::class, IOException::class)
    fun read(file: PlatformFile): JournalContents {
        val b = file.readAll()
        if (b.size < JournalFormat.HEADER_SIZE) throw JournalException("Kopf unvollständig")
        if (!b.copyOfRange(0, 4).contentEquals(JournalFormat.MAGIC)) throw JournalException("keine EKG-Journal-Datei")
        val version = b[4].toInt()
        if (version != JournalFormat.VERSION) throw JournalException("Version $version unbekannt")
        val rate = b.shortAt(5).toInt() and 0xFFFF
        val start = b.longAt(7)
        if (b.intAt(15) != JournalFormat.crc(b, 0, JournalFormat.HEADER_SIZE - 4)) throw JournalException("Kopf beschädigt")

        val samples = ArrayList<SampleBlock>()
        val markers = ArrayList<Marker>()
        val gaps = ArrayList<GapInfo>()
        var pos = JournalFormat.HEADER_SIZE
        var reason: CloseReason? = null
        var status = JournalStatus.OPEN
        var nextExpected = 0L
        while (pos < b.size) {
            if (b.size - pos < 5) break // abgeschnitten
            val type = b[pos].toInt() and 0xFF
            val len = b.intAt(pos + 1)
            if (len < 0 || len > JournalFormat.MAX_PAYLOAD || type !in listOf(1, 2, 255)) { status = JournalStatus.DAMAGED; break }
            val end = pos + 5 + len + 4
            if (end > b.size) break // abgeschnitten
            if (b.intAt(end - 4) != JournalFormat.crc(b, pos, 5 + len)) { status = JournalStatus.DAMAGED; break }
            when (type) {
                JournalFormat.T_SAMPLES -> {
                    if (len < 8 || (len - 8) % 2 != 0) { status = JournalStatus.DAMAGED; break }
                    val first = b.longAt(pos + 5)
                    val vals = ShortArray((len - 8) / 2) { b.shortAt(pos + 13 + 2 * it) }
                    val silentBefore = samples.lastOrNull()?.values?.isEmpty() == true && gaps.isNotEmpty()
                    val atStart = samples.isEmpty()
                    if (first > nextExpected && (!atStart || first > JournalFormat.SILENCE_SECONDS.toLong() * rate)) {
                        if (silentBefore) gaps[gaps.lastIndex] = GapInfo(gaps.last().afterIndex, first)
                        else gaps += GapInfo(nextExpected, first)
                    }
                    nextExpected = first + vals.size
                    samples += SampleBlock(first, vals)
                }
                JournalFormat.T_MARKER -> {
                    val src = if (len == 9) MarkerSource.of(b[pos + 5 + 8].toInt()) else null
                    if (src == null) { status = JournalStatus.DAMAGED; break }
                    markers += Marker(b.longAt(pos + 5), src)
                }
                else -> {
                    reason = CloseReason.of(b[pos + 5].toInt()) ?: run { status = JournalStatus.DAMAGED; null }
                    if (reason == null) break
                    pos = end
                    status = JournalStatus.COMPLETE
                    return JournalContents(rate, start, samples, markers, gaps, reason, status, pos.toLong(), b.size.toLong())
                }
            }
            pos = end
        }
        return JournalContents(rate, start, samples, markers, gaps, null, status, pos.toLong(), b.size.toLong())
    }
}

class RecoveryResult(val changed: Boolean, val discardedBytes: Long, val samplesKept: Int)

object Journal {
    /**
     * Rettung nach Absturz: schneidet hinter dem letzten heilen Block ab und schließt mit Grund RECOVERED.
     * Eine bereits abgeschlossene Datei bleibt unverändert. Ein beschädigter Kopf wirft [JournalException].
     * Kaputte Stelle mitten in der Datei: alles dahinter wird verworfen (Anhängen kennt keine Reparatur).
     */
    fun recover(file: PlatformFile): RecoveryResult {
        val c = JournalReader.read(file)
        val kept = c.samples.sumOf { it.values.size }
        if (c.status == JournalStatus.COMPLETE) return RecoveryResult(false, 0, kept)
        val discarded = c.fileBytes - c.validBytes
        AppendFile(file).run { truncate(c.validBytes); close() }
        JournalWriter.openAtEnd(file).close(CloseReason.RECOVERED)
        return RecoveryResult(true, discarded, kept)
    }
}
