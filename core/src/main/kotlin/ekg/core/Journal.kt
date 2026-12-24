package ekg.core

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.CRC32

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
 * Journal format (all big endian), append only:
 *   header  : "EKGJ" | version u8 | sample rate u16 | start (epoch ms) i64 | CRC32 u32    = 19 bytes
 *   block   : type u8 | length u32 | payload | CRC32 u32 (over type, length, payload)
 *   type 1  : values = first index i64 | per value i16 (µV)
 *   type 2  : marker = index i64 | source u8
 *   type 255: end    = reason u8
 * Gaps are not a block of their own but a jump in the index between two value blocks.
 */
object JournalFormat {
    val MAGIC = byteArrayOf('E'.code.toByte(), 'K'.code.toByte(), 'G'.code.toByte(), 'J'.code.toByte())
    const val VERSION = 1
    const val HEADER_SIZE = 19
    const val T_SAMPLES = 1
    const val T_MARKER = 2
    const val T_END = 255
    const val MAX_PAYLOAD = 1 shl 24

    fun crc(b: ByteArray, off: Int, len: Int): Int = CRC32().also { it.update(b, off, len) }.value.toInt()

    fun header(rate: Int, startMs: Long): ByteArray {
        val bb = ByteBuffer.allocate(HEADER_SIZE)
        bb.put(MAGIC).put(VERSION.toByte()).putShort(rate.toShort()).putLong(startMs)
        bb.putInt(crc(bb.array(), 0, HEADER_SIZE - 4))
        return bb.array()
    }

    fun block(type: Int, payload: ByteArray): ByteArray {
        val bb = ByteBuffer.allocate(1 + 4 + payload.size + 4)
        bb.put(type.toByte()).putInt(payload.size).put(payload)
        bb.putInt(crc(bb.array(), 0, bb.position()))
        return bb.array()
    }
}

/** Target for blocks; replaceable in tests. */
interface JournalSink {
    fun appendSamples(firstIndex: Long, values: ShortArray)
    fun appendMarker(sampleIndex: Long, source: MarkerSource)
    fun close(reason: CloseReason)
}

class JournalWriter internal constructor(private val raf: RandomAccessFile) : JournalSink {
    private var closed = false

    companion object {
        fun create(file: File, sampleRateHz: Int, startEpochMs: Long): JournalWriter {
            require(sampleRateHz in 1..65535)
            val raf = RandomAccessFile(file, "rw")
            raf.setLength(0)
            val w = JournalWriter(raf)
            try { w.write(JournalFormat.header(sampleRateHz, startEpochMs)) } catch (e: IOException) {
                raf.close()
                file.delete() // without a header nobody could read it
                throw e
            }
            return w
        }

        /** Appends to an existing file, already recovered or open (the end then follows the start). */
        internal fun openAtEnd(file: File): JournalWriter {
            val raf = RandomAccessFile(file, "rw")
            raf.seek(raf.length())
            return JournalWriter(raf)
        }
    }

    /** A block is written with a single write call and then forced to storage. */
    @Synchronized private fun write(bytes: ByteArray) {
        check(!closed) { "Journal closed" }
        val at = raf.filePointer
        try {
            raf.write(bytes)
            raf.fd.sync()
        } catch (e: IOException) {
            // half a block would end the readable part: everything written later would be lost
            runCatching { raf.seek(at); raf.setLength(at) }
            throw e
        }
    }

    override fun appendSamples(firstIndex: Long, values: ShortArray) {
        val bb = ByteBuffer.allocate(8 + values.size * 2)
        bb.putLong(firstIndex)
        values.forEach { bb.putShort(it) }
        write(JournalFormat.block(JournalFormat.T_SAMPLES, bb.array()))
    }

    override fun appendMarker(sampleIndex: Long, source: MarkerSource) {
        val bb = ByteBuffer.allocate(9).putLong(sampleIndex).put(source.code.toByte())
        write(JournalFormat.block(JournalFormat.T_MARKER, bb.array()))
    }

    @Synchronized override fun close(reason: CloseReason) {
        if (closed) return
        write(JournalFormat.block(JournalFormat.T_END, byteArrayOf(reason.code.toByte())))
        closed = true
        raf.close()
    }
}

/** A piece of EKG to look at; [markers] are offset in [samples] to number of the marker. Missing values are [JournalContents.MISSING]. */
class Strip(val samples: ShortArray, val markers: List<Pair<Int, Int>> = emptyList())

class JournalContents(
    val sampleRateHz: Int,
    val startEpochMs: Long,
    val samples: List<SampleBlock>,
    val markers: List<Marker>,
    val gaps: List<GapInfo>,
    val closeReason: CloseReason?,
    val status: JournalStatus,
    /** Length of the intact start (header + valid blocks up to the end block or up to the first broken spot). */
    val validBytes: Long,
    val fileBytes: Long,
) {
    val gapSamples: Long get() = gaps.sumOf { it.nextIndex - it.afterIndex }

    /** Length in samples including gaps. */
    val sampleCount: Int get() = samples.maxOfOrNull { it.firstIndex + it.values.size }?.toInt() ?: 0

    /** Excerpt for display: [count] values from [from] on, missing ones as [MISSING]. */
    fun window(from: Int, count: Int): ShortArray {
        val out = ShortArray(count) { MISSING }
        for (b in samples) {
            val first = maxOf(from.toLong(), b.firstIndex)
            val end = minOf(from.toLong() + count, b.firstIndex + b.values.size)
            for (i in first until end) out[(i - from).toInt()] = b.values[(i - b.firstIndex).toInt()]
        }
        return out
    }

    /** [window] with the markers in it. */
    fun strip(from: Int, count: Int) = Strip(window(from, count),
        markers.mapIndexed { i, m -> (m.sampleIndex - from).toInt() to i + 1 }.filter { it.first in 0..count })

    /**
     * Lowest and highest value for each of [columns] equal slices of the whole recording (overview strip), as pairs
     * `[low, high, low, high, …]`; a slice without values is [MISSING].
     */
    fun envelope(columns: Int): ShortArray {
        val out = ShortArray(columns * 2) { MISSING }
        val total = sampleCount
        for (b in samples) b.values.forEachIndexed { i, v ->
            val c = ((b.firstIndex + i) * columns / total).toInt() * 2
            if (out[c] == MISSING || v < out[c]) out[c] = v
            if (out[c + 1] == MISSING || v > out[c + 1]) out[c + 1] = v
        }
        return out
    }

    /** No value here. Never drawn, never counted; a real value is at least -32767. */
    companion object { const val MISSING = Short.MIN_VALUE }
}

object JournalReader {
    fun read(file: File): JournalContents {
        val b = file.readBytes()
        if (b.size < JournalFormat.HEADER_SIZE) throw JournalException("Header incomplete")
        val hb = ByteBuffer.wrap(b, 0, JournalFormat.HEADER_SIZE)
        val magic = ByteArray(4).also { hb.get(it) }
        if (!magic.contentEquals(JournalFormat.MAGIC)) throw JournalException("not an EKG journal file")
        val version = hb.get().toInt()
        if (version != JournalFormat.VERSION) throw JournalException("Unknown version $version")
        val rate = hb.short.toInt() and 0xFFFF
        val start = hb.long
        if (hb.int != JournalFormat.crc(b, 0, JournalFormat.HEADER_SIZE - 4)) throw JournalException("Header damaged")

        val samples = ArrayList<SampleBlock>()
        val markers = ArrayList<Marker>()
        val gaps = ArrayList<GapInfo>()
        var pos = JournalFormat.HEADER_SIZE
        var reason: CloseReason? = null
        var status = JournalStatus.OPEN
        var nextExpected = -1L
        while (pos < b.size) {
            if (b.size - pos < 5) break // truncated
            val type = b[pos].toInt() and 0xFF
            val len = ByteBuffer.wrap(b, pos + 1, 4).int
            if (len < 0 || len > JournalFormat.MAX_PAYLOAD || type !in listOf(1, 2, 255)) { status = JournalStatus.DAMAGED; break }
            val end = pos + 5 + len + 4
            if (end > b.size) break // truncated
            if (ByteBuffer.wrap(b, end - 4, 4).int != JournalFormat.crc(b, pos, 5 + len)) { status = JournalStatus.DAMAGED; break }
            val p = ByteBuffer.wrap(b, pos + 5, len)
            when (type) {
                JournalFormat.T_SAMPLES -> {
                    if (len < 8 || (len - 8) % 2 != 0) { status = JournalStatus.DAMAGED; break }
                    val first = p.long
                    val vals = ShortArray((len - 8) / 2) { p.short }
                    if (nextExpected >= 0 && first > nextExpected) gaps += GapInfo(nextExpected, first)
                    nextExpected = first + vals.size
                    samples += SampleBlock(first, vals)
                }
                JournalFormat.T_MARKER -> {
                    val src = if (len == 9) MarkerSource.of(b[pos + 5 + 8].toInt()) else null
                    if (src == null) { status = JournalStatus.DAMAGED; break }
                    markers += Marker(p.long, src)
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
     * Recovery after a crash: cuts off after the last intact block and closes with reason RECOVERED.
     * An already closed file stays unchanged. A damaged header throws [JournalException].
     * Broken spot in the middle of the file: everything after it is discarded (appending knows no repair).
     */
    fun recover(file: File): RecoveryResult {
        val c = JournalReader.read(file)
        val kept = c.samples.sumOf { it.values.size }
        if (c.status == JournalStatus.COMPLETE) return RecoveryResult(false, 0, kept)
        val discarded = c.fileBytes - c.validBytes
        RandomAccessFile(file, "rw").use { it.setLength(c.validBytes); it.fd.sync() }
        JournalWriter.openAtEnd(file).close(CloseReason.RECOVERED)
        return RecoveryResult(true, discarded, kept)
    }
}
