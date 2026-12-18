package ekg.core

/** Kleine Byte-Helfer statt java.nio, für beide Plattformen. Big Endian, wenn nicht anders genannt. */
internal class ByteWriter(size: Int) {
    val bytes = ByteArray(size)
    var position = 0
        private set

    fun put(b: Int) { bytes[position++] = b.toByte() }
    fun put(b: ByteArray) { b.copyInto(bytes, position); position += b.size }
    private fun be(v: Long, n: Int) { for (i in n - 1 downTo 0) put((v ushr (8 * i)).toInt()) }
    fun putShort(v: Int) = be(v.toLong(), 2)
    fun putShortLE(v: Int) { put(v); put(v shr 8) }
    fun putInt(v: Int) = be(v.toLong(), 4)
    fun putLong(v: Long) = be(v, 8)
}

private fun ByteArray.beAt(off: Int, n: Int): Long {
    var v = 0L
    for (i in 0 until n) v = (v shl 8) or (this[off + i].toLong() and 0xFF)
    return v
}

internal fun ByteArray.shortAt(off: Int): Short = beAt(off, 2).toShort()
internal fun ByteArray.intAt(off: Int): Int = beAt(off, 4).toInt()
internal fun ByteArray.longAt(off: Int): Long = beAt(off, 8)

/** CRC-32 wie java.util.zip.CRC32. */
internal object Crc32 {
    private val table = IntArray(256) { n ->
        var c = n
        repeat(8) { c = if (c and 1 != 0) 0xEDB88320.toInt() xor (c ushr 1) else c ushr 1 }
        c
    }

    fun of(b: ByteArray, off: Int, len: Int): Int {
        var c = -1
        for (i in off until off + len) c = table[(c xor b[i].toInt()) and 0xFF] xor (c ushr 8)
        return c.inv()
    }
}
