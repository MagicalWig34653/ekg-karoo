package ekg.core

/** Polar Measurement Data (PMD) des H10, nach der Doku des Polar BLE SDK. Am Gurt noch ungeprüft. */
object PolarPmd {
    const val SERVICE = "fb005c80-02e7-f387-1cad-8acd2d8df0c8"
    const val CONTROL = "fb005c81-02e7-f387-1cad-8acd2d8df0c8"
    const val DATA = "fb005c82-02e7-f387-1cad-8acd2d8df0c8"

    /** EKG starten: 130 Hz, 14 Bit. */
    val START_ECG = byteArrayOf(0x02, 0x00, 0x00, 0x01, 0x82.toByte(), 0x00, 0x01, 0x01, 0x0E, 0x00)

    /** Stop the ECG. Without it (or a disconnect by the phone) the H10 stays on until its battery is empty (Polar, KnownIssues.md). */
    val STOP_ECG = byteArrayOf(0x03, 0x00)

    enum class Control { STARTED, REFUSED, STOPPED }

    /**
     * What a message on the control channel says about the ECG stream, null if it is about something else.
     * Answer: F0, command, measurement type, status (0 success, 6 already in state). Stopped by the strap: 01, types.
     */
    fun parseControl(data: ByteArray): Control? = when {
        data.size >= 4 && data[0] == 0xF0.toByte() && data[1].toInt() == 2 && data[2].toInt() == 0 ->
            if (data[3].toInt() == 0 || data[3].toInt() == 6) Control.STARTED else Control.REFUSED
        data.size >= 2 && data[0].toInt() == 1 && data.drop(1).any { it.toInt() == 0 } -> Control.STOPPED
        else -> null
    }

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

/** The standard Bluetooth heart rate service. The strap works out the pulse itself; it is passed on as sent. */
object HeartRate {
    const val SERVICE = "180D"
    const val MEASUREMENT = "2A37"

    /** Beats per minute from a heart rate measurement; null if there is none or the strap reports no skin contact. */
    fun parse(data: ByteArray): Int? {
        if (data.size < 2) return null
        val flags = data[0].toInt()
        if (flags and 0x06 == 0x04) return null
        val bpm = if (flags and 0x01 == 0) data[1].toInt() and 0xFF
        else if (data.size < 3) return null
        else (data[1].toInt() and 0xFF) or ((data[2].toInt() and 0xFF) shl 8)
        return bpm.takeIf { it > 0 }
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
    /**
     * An attempt is under way that the system itself keeps open without a time limit and completes as soon as the strap
     * shows up (iOS, also with the screen off). Such an attempt is never restarted.
     */
    val connecting: Boolean get() = false
}

/** Alles am H10 außer dem Funk, für beide Plattformen: Zustand, Pakete lesen, zeitlich einordnen, Akku. */
class H10Strap(private val radio: H10Radio) : StrapAdapter {
    private val indexer = PacketIndexer(130)
    private val inbox = ArrayList<Pair<Long, ShortArray>>()
    private var origin = -1L
    private var startedAt = 0L
    private var opened = false
    private var linked = false
    private var lost = false
    private var lastDataAt = -1L

    /** Der Gurt hat den EKG-Start angenommen. */
    var streaming = false
        private set

    override var batteryPercent: Int? = null
        private set

    override var pulseBpm: Int? = null
        private set
    private var pulseAt = 0L

    /** The link is up; subscribing and starting the ECG follow. */
    fun onLinked(nowMs: Long) = locked(inbox) { startedAt = nowMs; linked = true; lost = false }

    fun onStreaming() = locked(inbox) { streaming = true; lost = false; lastDataAt = -1 }

    /** Message on the control channel: only the strap's answer tells whether the ECG really runs. */
    fun onControl(data: ByteArray): PolarPmd.Control? = PolarPmd.parseControl(data).also {
        when (it) {
            PolarPmd.Control.STARTED -> onStreaming()
            PolarPmd.Control.REFUSED, PolarPmd.Control.STOPPED -> onLost()
            null -> {}
        }
    }

    fun onData(data: ByteArray, atMs: Long) {
        val values = PolarPmd.parseEcg(data) ?: return
        locked(inbox) { inbox += atMs to values; lastDataAt = atMs }
    }

    fun onBattery(percent: Int) { if (percent in 0..100) batteryPercent = percent }

    fun onHeartRate(data: ByteArray, atMs: Long) = locked(inbox) { pulseBpm = HeartRate.parse(data); pulseAt = atMs }

    fun onLost() = locked(inbox) { lost = true; streaming = false; linked = false; pulseBpm = null }

    /**
     * Baut die Verbindung nebenläufig auf; true, sobald Werte kommen können. Ohne Antwort neu: nach 10 s, bei stehender
     * Verbindung nach 25 s (the first subscription can wait for the pairing dialog).
     */
    override fun connect(nowMs: Long): Boolean {
        if (streaming) return true
        if (radio.connecting) {
            locked(inbox) { opened = true; lost = false; startedAt = nowMs }
            return false
        }
        if (opened && !lost && nowMs - startedAt < (if (linked) SETUP_MS else ANSWER_MS)) return false
        close()
        startedAt = nowMs
        opened = radio.open()
        return false
    }

    override fun read(nowMs: Long, originMs: Long): List<Packet> {
        locked(inbox) {
            if (lastDataAt < 0) lastDataAt = nowMs // the stream has only just started
            if (inbox.isEmpty() && nowMs - lastDataAt >= SILENCE_MS) { lost = true; streaming = false; linked = false }
            if (lost || nowMs - pulseAt >= PULSE_MS) pulseBpm = null
        }
        if (lost) throw StrapDisconnected()
        if (originMs != origin) { origin = originMs; indexer.reset() }
        val got = locked(inbox) { inbox.toList().also { inbox.clear() } }
        return got.filter { it.first >= originMs }.map { (at, values) -> Packet(indexer.place(at - originMs, values.size), values) }
    }

    fun close() {
        if (opened) radio.close()
        opened = false
        locked(inbox) { streaming = false; linked = false; lost = false; inbox.clear(); pulseBpm = null }
    }

    private companion object {
        const val ANSWER_MS = 10_000L
        const val SETUP_MS = 25_000L
        /** The H10 sends a packet about every 0.6 s, also with bad contact. */
        const val SILENCE_MS = 10_000L
        /** It sends its heart rate about once a second; older values are not shown. */
        const val PULSE_MS = 5_000L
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
            if (live && nowMs - due < STALE_MS) {
                strap.onData(PolarPmd.frame(source.next(FRAME)), due)
                strap.onHeartRate(byteArrayOf(0, PULSE), due)
            } else source.skip(FRAME)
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
        /** Example value, labelled as sample data everywhere. */
        const val PULSE: Byte = 72
    }
}
