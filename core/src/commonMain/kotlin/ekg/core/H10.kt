package ekg.core

/** Polar Measurement Data (PMD) des H10, nach der Doku des Polar BLE SDK. Am Gurt noch ungeprüft. */
object PolarPmd {
    const val SERVICE = "fb005c80-02e7-f387-1cad-8acd2d8df0c8"
    const val CONTROL = "fb005c81-02e7-f387-1cad-8acd2d8df0c8"
    const val DATA = "fb005c82-02e7-f387-1cad-8acd2d8df0c8"

    /** EKG starten: 130 Hz, 14 Bit. */
    val START_ECG = byteArrayOf(0x02, 0x00, 0x00, 0x01, 0x82.toByte(), 0x00, 0x01, 0x01, 0x0E, 0x00)

    /** Werte in µV aus einem Datenpaket; null, wenn es kein unverändertes EKG-Paket ist. */
    fun parseEcg(data: ByteArray): ShortArray? {
        if (data.size < 13 || data[0].toInt() != 0 || data[9].toInt() != 0 || (data.size - 10) % 3 != 0) return null
        return ShortArray((data.size - 10) / 3) { i ->
            val o = 10 + i * 3
            val v = (data[o].toInt() and 0xFF) or ((data[o + 1].toInt() and 0xFF) shl 8) or (data[o + 2].toInt() shl 16)
            v.coerceIn(-32767, 32767).toShort()
        }
    }
}

/**
 * Ordnet Pakete ohne eigene Position in die Zeit seit Beginn ein: Weicht die Ankunft um weniger als eine Sekunde
 * ab, schließt das Paket lückenlos an (Funkschwankung), sonst ist es eine Lücke.
 */
class PacketIndexer(private val sampleRateHz: Int) {
    private var end = -1L

    fun reset() { end = -1 }

    fun place(msSinceOrigin: Long, count: Int): Long {
        val byClock = maxOf(0, msSinceOrigin * sampleRateHz / 1000 - count)
        val first = when {
            end < 0 -> byClock
            byClock - end > sampleRateHz -> byClock
            else -> end
        }
        end = first + count
        return first
    }
}
