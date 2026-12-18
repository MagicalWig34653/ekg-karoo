package ekg.core

/** Polar Measurement Data (PMD) des H10, nach der Doku des Polar BLE SDK. Am Gurt noch ungeprüft. */
object PolarPmd {
    const val SERVICE = "fb005c80-02e7-f387-1cad-8acd2d8df0c8"
    const val CONTROL = "fb005c81-02e7-f387-1cad-8acd2d8df0c8"
    const val DATA = "fb005c82-02e7-f387-1cad-8acd2d8df0c8"

    /** EKG starten: 130 Hz, 14 Bit. */
    val START_ECG = byteArrayOf(0x02, 0x00, 0x00, 0x01, 0x82.toByte(), 0x00, 0x01, 0x01, 0x0E, 0x00)

    /** Ein EKG-Datenpaket wie vom Gurt (für das Nachspielen): 10 Byte Kopf, je Wert 3 Byte Little Endian. */
    fun frame(values: ShortArray): ByteArray {
        val out = ByteArray(10 + values.size * 3)
        values.forEachIndexed { i, v -> repeat(3) { b -> out[10 + i * 3 + b] = (v.toInt() shr (8 * b)).toByte() } }
        return out
    }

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

/** Die Funkseite eines H10 (Android-GATT, CoreBluetooth oder Nachspielen). Antworten gehen an [H10Strap]. */
interface H10Radio {
    /** Verbindungsaufbau anstoßen; false, wenn Funk gerade gar nicht geht. */
    fun open(): Boolean
    fun close()
}

/** Alles am H10 außer dem Funk, für beide Plattformen: Zustand, Pakete lesen, zeitlich einordnen, Akku. */
class H10Strap(private val radio: H10Radio) : StrapAdapter {
    private val indexer = PacketIndexer(130)
    private val inbox = ArrayList<Pair<Long, ShortArray>>()
    private var origin = -1L
    private var startedAt = 0L
    private var opened = false
    private var streaming = false
    private var lost = false

    override var batteryPercent: Int? = null
        private set

    /** Der Gurt hat den EKG-Start angenommen. */
    fun onStreaming() = locked(inbox) { streaming = true }

    fun onData(data: ByteArray, atMs: Long) {
        val values = PolarPmd.parseEcg(data) ?: return
        locked(inbox) { inbox += atMs to values }
    }

    fun onBattery(percent: Int) { if (percent in 0..100) batteryPercent = percent }

    fun onLost() = locked(inbox) { lost = true; streaming = false }

    /** Baut die Verbindung nebenläufig auf; true, sobald Werte kommen können. Nach 10 s ohne Antwort neu. */
    override fun connect(nowMs: Long): Boolean {
        if (streaming) return true
        if (opened && !lost && nowMs - startedAt < 10_000) return false
        close()
        startedAt = nowMs
        opened = radio.open()
        return false
    }

    override fun read(nowMs: Long, originMs: Long): List<Packet> {
        if (lost) throw StrapDisconnected()
        if (originMs != origin) { origin = originMs; indexer.reset() }
        val got = locked(inbox) { inbox.toList().also { inbox.clear() } }
        return got.filter { it.first >= originMs }.map { (at, values) -> Packet(indexer.place(at - originMs, values.size), values) }
    }

    fun close() {
        if (opened) radio.close()
        opened = false
        locked(inbox) { streaming = false; lost = false; inbox.clear() }
    }
}

/**
 * Nachgespielter H10 ohne Gurt: liefert die Werte aus [source] als echte PMD-Pakete (73 Werte, etwa alle 0,56 s)
 * an einen [H10Strap], so geht alles hinter dem Funk denselben Weg wie beim echten Gurt. Der Aufrufer treibt es
 * mit [pump] an. Aussetzer ([outagesMs], ab [mark]) und Zeiten, in denen niemand pumpt, sind verlorene Werte.
 */
class ReplayH10(private val source: SampleSource, private val outagesMs: List<LongRange> = emptyList()) : H10Radio {
    val strap = H10Strap(this)
    private var wanted = false
    private var live = false
    private var zero = -1L
    private var due = -1L
    private var sent = 0L
    private var clockStart = -1L

    override fun open(): Boolean { wanted = true; live = false; return true }
    override fun close() { wanted = false; live = false }

    /** Ab jetzt zählen die Aussetzer (Beginn der Aufzeichnung). */
    fun mark(nowMs: Long) { zero = nowMs }

    fun pump(nowMs: Long) {
        if (clockStart < 0) {
            if (!wanted) return
            clockStart = nowMs
            if (zero < 0) zero = nowMs
            due = nowMs + frameEnd(1)
        }
        val out = outagesMs.any { nowMs - zero in it }
        if (out) {
            if (live) { strap.onLost(); live = false; wanted = false }
        } else if (wanted && !live) {
            live = true
            strap.onStreaming()
            strap.onBattery(BATTERY)
        }
        while (due <= nowMs) {
            // zu spät (App angehalten), im Aussetzer oder ohne Verbindung: weg wie beim Gurt
            if (live && nowMs - due < STALE_MS) strap.onData(PolarPmd.frame(source.next(FRAME)), due)
            else source.skip(FRAME)
            sent++
            due = clockStart + frameEnd(sent + 1)
        }
    }

    /** Zeitpunkt in ms, zu dem das n-te Paket voll ist. */
    private fun frameEnd(n: Long) = n * FRAME * 1000 / source.sampleRateHz

    private companion object {
        const val FRAME = 73
        const val STALE_MS = 2000L
        /** Beispielwert, überall als Beispiel beschriftet (wie beim Simulator). */
        const val BATTERY = 87
    }
}
