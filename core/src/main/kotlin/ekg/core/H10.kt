package ekg.core

import kotlin.math.abs

/**
 * Polar Measurement Data (PMD) of the H10. Checked on 2026-12-23 against Polar's `online_measurement.pdf` (v1.0) and the
 * sources of the Polar BLE SDK, not yet against a real strap.
 */
object PolarPmd {
    const val SERVICE = "fb005c80-02e7-f387-1cad-8acd2d8df0c8"
    const val CONTROL = "fb005c81-02e7-f387-1cad-8acd2d8df0c8"
    const val DATA = "fb005c82-02e7-f387-1cad-8acd2d8df0c8"

    /** Largest packet is 73 values: 10 bytes header + 73 * 3 bytes, plus 3 bytes ATT header. */
    const val MTU = 232

    /** Start the ECG: 130 Hz, 14 bit. */
    val START_ECG = byteArrayOf(0x02, 0x00, 0x00, 0x01, 0x82.toByte(), 0x00, 0x01, 0x01, 0x0E, 0x00)

    /** Stop the ECG. Without it (or a disconnect from our side) the H10 stays on until its battery is empty (Polar, KnownIssues.md). */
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

    /** An ECG packet as the strap sends it (for replays): type, time of the last value in ns, frame type, 3 bytes per value (little endian). */
    fun frame(values: ShortArray, timestampNs: Long = 0): ByteArray {
        val out = ByteArray(10 + values.size * 3)
        repeat(8) { b -> out[1 + b] = (timestampNs shr (8 * b)).toByte() }
        values.forEachIndexed { i, v -> repeat(3) { b -> out[10 + i * 3 + b] = (v.toInt() shr (8 * b)).toByte() } }
        return out
    }

    /** Values in µV from a data packet; null if it is not a raw ECG packet. */
    fun parseEcg(data: ByteArray): ShortArray? {
        if (data.size < 13 || data[0].toInt() != 0 || data[9].toInt() != 0 || (data.size - 10) % 3 != 0) return null
        return ShortArray((data.size - 10) / 3) { i ->
            val o = 10 + i * 3
            val v = (data[o].toInt() and 0xFF) or ((data[o + 1].toInt() and 0xFF) shl 8) or (data[o + 2].toInt() shl 16)
            v.coerceIn(-32767, 32767).toShort()
        }
    }

    /** The strap's own time of the last value in the packet, in ns. */
    fun timestampNs(data: ByteArray): Long = (0..7).fold(0L) { t, b -> t or ((data[1 + b].toLong() and 0xFF) shl (8 * b)) }
}

/**
 * Places packets on the time line since the start of the recording. Consecutive packets join without a gap; how much is
 * missing between two packets comes from the strap's own time stamps, or from the arrival times if those cannot be compared
 * (strap was off in between).
 *
 * Always measured from the previous packet, never from the start: the H10 samples at 130 Hz ± 2 % (± 5 % in the cold), so a
 * comparison with the clock since the start would report a gap of one second every minute although nothing is missing.
 * So the index falls behind the clock during a ride; [Recorder] writes down how far.
 */
class PacketIndexer(private val sampleRateHz: Int) {
    private var end = -1L
    private var lastAt = 0L
    private var lastStrapNs = 0L

    fun reset() { end = -1 }

    /** Index of the first value of a packet with [count] values that arrived [msSinceOrigin] ms after the start. */
    fun place(msSinceOrigin: Long, count: Int, strapNs: Long = 0): Long {
        val first = if (end < 0) maxOf(0, msSinceOrigin * sampleRateHz / 1000 - count) else end + missing(msSinceOrigin, count, strapNs)
        end = first + count
        lastAt = msSinceOrigin
        lastStrapNs = strapNs
        return first
    }

    private fun missing(at: Long, count: Int, strapNs: Long): Long {
        val arrivalMs = at - lastAt
        val strapMs = (strapNs - lastStrapNs) / 1_000_000
        val comparable = strapNs > 0 && lastStrapNs > 0 && strapMs > 0 && abs(strapMs - arrivalMs) < 10_000 + arrivalMs / 20
        // a lost packet is 0.56 s; arrival times alone may be off by more than that
        val (elapsedUs, tolerance) = if (comparable) (strapNs - lastStrapNs) / 1000 to sampleRateHz / 4 else arrivalMs * 1000 to sampleRateHz
        val missing = (elapsedUs * sampleRateHz + 500_000) / 1_000_000 - count
        return if (missing > tolerance) missing else 0
    }
}

/** The radio side of an H10 (Android GATT or a replay). Answers go to [H10Strap]. */
interface H10Radio {
    /**
     * Start connecting; false if there is no radio right now. With [lowPower] the radio only listens now and then and
     * keeps the request open until the strap shows up.
     */
    fun open(lowPower: Boolean): Boolean
    fun close()
}

/** Everything about the H10 except the radio: state, reading packets, placing them in time, battery. */
class H10Strap(private val radio: H10Radio) : StrapAdapter {
    private class Arrival(var atMs: Long, val strapNs: Long, val values: ShortArray)

    private val indexer = PacketIndexer(130)
    private val inbox = ArrayList<Arrival>()
    private var origin = -1L
    private var startedAt = 0L
    private var opened = false
    private var openedLowPower = false
    /** Since when the strap has been searched without a stream, otherwise -1. */
    private var missingSince = -1L
    private var linked = false
    private var lost = false
    private var lastDataAt = -1L

    /** The strap has accepted the ECG start. */
    var streaming = false
        private set

    @Volatile override var batteryPercent: Int? = null
        private set

    /** The link is up; subscribing and starting the ECG follow. */
    fun onLinked(nowMs: Long) = synchronized(inbox) { startedAt = nowMs; linked = true; lost = false }

    fun onStreaming() = synchronized(inbox) { streaming = true; lost = false; lastDataAt = -1; missingSince = -1 }

    /** Message on the control channel: only the strap's answer tells whether the ECG really runs. */
    fun onControl(data: ByteArray) {
        when (PolarPmd.parseControl(data)) {
            PolarPmd.Control.STARTED -> onStreaming()
            PolarPmd.Control.REFUSED, PolarPmd.Control.STOPPED -> onLost()
            null -> {}
        }
    }

    fun onData(data: ByteArray, atMs: Long) {
        val values = PolarPmd.parseEcg(data) ?: return
        synchronized(inbox) { inbox += Arrival(atMs, PolarPmd.timestampNs(data), values); lastDataAt = atMs }
    }

    fun onBattery(percent: Int) { if (percent in 0..100) batteryPercent = percent }

    /** The clock behind all `nowMs` was set: what has arrived already moves along. */
    fun clockMoved(byMs: Long) = synchronized(inbox) {
        inbox.forEach { it.atMs += byMs }
        startedAt += byMs
        if (missingSince >= 0) missingSince += byMs
        if (lastDataAt >= 0) lastDataAt += byMs
    }

    fun onLost() = synchronized(inbox) { lost = true; streaming = false; linked = false }

    /**
     * Connects in the background; true as soon as values can arrive. For [ECO_AFTER_MS] it tries directly and starts over
     * without an answer after 10 s, or after 45 s once the link is up (the first subscription can wait for the pairing
     * dialog). A strap that is still missing then is waited for in low power mode, with one request that stays open.
     */
    override fun connect(nowMs: Long): Boolean {
        val lowPower: Boolean
        synchronized(inbox) {
            if (streaming) { missingSince = -1; return true }
            if (missingSince < 0) missingSince = nowMs
            lowPower = nowMs - missingSince >= ECO_AFTER_MS
            if (opened && !lost) {
                val patient = if (linked) nowMs - startedAt < SETUP_MS
                    else lowPower == openedLowPower && (lowPower || nowMs - startedAt < ANSWER_MS)
                if (patient) return false
            }
        }
        drop()
        startedAt = nowMs
        openedLowPower = lowPower
        opened = radio.open(lowPower)
        return false
    }

    override fun searchAgain(nowMs: Long) = synchronized(inbox) {
        if (missingSince >= 0) missingSince = maxOf(missingSince, nowMs - (ECO_AFTER_MS - SEARCH_AGAIN_MS))
    }

    override fun release() = close()

    override fun read(nowMs: Long, originMs: Long): List<Packet> {
        val got = synchronized(inbox) {
            if (lastDataAt < 0) lastDataAt = nowMs // the stream has only just started
            if (inbox.isEmpty() && nowMs - lastDataAt >= SILENCE_MS) onLost()
            if (lost) throw StrapDisconnected()
            inbox.toList().also { inbox.clear() }
        }
        if (originMs != origin) { origin = originMs; indexer.reset() }
        return got.filter { it.atMs >= originMs }
            .map { Packet(indexer.place(it.atMs - originMs, it.values.size, it.strapNs), it.values, it.atMs - originMs) }
    }

    fun close() {
        drop()
        synchronized(inbox) { missingSince = -1 }
    }

    private fun drop() {
        if (opened) radio.close()
        opened = false
        synchronized(inbox) { streaming = false; linked = false; lost = false; inbox.clear() }
    }

    private companion object {
        /** Short dropouts are searched at full strength; after this the radio listens only now and then. */
        const val ECO_AFTER_MS = 2 * 60_000L
        const val SEARCH_AGAIN_MS = 30_000L
        const val ANSWER_MS = 10_000L
        const val SETUP_MS = 45_000L
        /** The H10 sends a packet about every 0.6 s, also with bad contact. */
        const val SILENCE_MS = 10_000L
    }
}
