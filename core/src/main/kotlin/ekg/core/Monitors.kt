package ekg.core

import kotlin.math.abs

enum class ContactState { CHECKING, GOOD, POOR, NONE }

/**
 * Kontaktampel: in den ersten 10 Sekunden „wird geprüft“ (die Aufzeichnung läuft schon), danach gut oder schlecht
 * nach dem Signal (flache Linie oder starkes Rauschen), „kein Signal“ bei ausbleibenden Daten. Die Meldung bei
 * schlechtem Kontakt kommt höchstens einmal je Aufzeichnung und steht 8 Sekunden. Kein Medizinprodukt: Das ist
 * nur eine Signalgüte-Schätzung, keine Aussage über das Herz.
 */
class ContactMonitor(private val sampleRateHz: Int = 130, private val clock: () -> Long) {
    companion object {
        const val CHECK_MS = 10_000L
        const val NO_DATA_MS = 3_000L
        const val NOTICE_MS = 8_000L
        const val FLAT_RANGE_UV = 200
        const val NOISE_UV = 200.0
        const val HOLD_WINDOWS = 3
    }

    private val createdAt = clock()
    private var firstDataAt = -1L
    var lastDataAt = -1L
        private set
    private val buffer = ArrayList<Short>()
    private val flags = ArrayDeque<Boolean>() // true = Fenster schlecht
    private var current = ContactState.CHECKING
    private var seen = 0L
    private var noticeShownAt = -1L
    var noticeCount = 0
        private set

    fun feed(values: ShortArray) {
        if (values.isEmpty()) return
        val t = clock()
        if (firstDataAt < 0) firstDataAt = t
        lastDataAt = t
        seen += values.size
        values.forEach { buffer += it }
        val win = sampleRateHz * 2
        // alle 1 s ein Fenster von 2 s bewerten
        while (buffer.size >= win) {
            flags.addLast(bad(buffer.subList(0, win)))
            while (flags.size > HOLD_WINDOWS) flags.removeFirst()
            repeat(sampleRateHz) { buffer.removeAt(0) }
            update(t)
        }
    }

    private fun bad(w: List<Short>): Boolean {
        val range = w.max() - w.min()
        if (range < FLAT_RANGE_UV) return true
        val d2 = (2 until w.size).map { abs(w[it] - 2 * w[it - 1] + w[it - 2]) }.sorted()
        return d2[d2.size / 2] > NOISE_UV
    }

    private fun update(t: Long) {
        if (seen < CHECK_MS / 1000 * sampleRateHz) return
        if (flags.size == HOLD_WINDOWS && flags.all { it }) current = ContactState.POOR
        else if (flags.size == HOLD_WINDOWS && flags.none { it }) current = ContactState.GOOD
        else if (current == ContactState.CHECKING) current = if (flags.last()) ContactState.POOR else ContactState.GOOD
        if (current == ContactState.POOR && noticeCount == 0) { noticeShownAt = t; noticeCount = 1 }
    }

    fun state(): ContactState {
        val t = clock()
        if (lastDataAt < 0) return if (t - createdAt < CHECK_MS) ContactState.CHECKING else ContactState.NONE
        if (t - lastDataAt > NO_DATA_MS) return ContactState.NONE
        if (seen < CHECK_MS / 1000 * sampleRateHz) return ContactState.CHECKING
        return if (current == ContactState.CHECKING) ContactState.GOOD else current
    }

    fun noticeVisible(): Boolean = noticeShownAt >= 0 && clock() - noticeShownAt < NOTICE_MS
}

class StorageStatus(val freeBytesOrNull: Long?, val low: Boolean, val hoursLeft: Double) {
    val freeBytes: Long get() = freeBytesOrNull ?: error("unbekannt")
}

/** Speicherwarnung ab weniger als 500 MB frei. Die Aufzeichnung hat Vorrang: Das hier hält nie etwas an. */
class StorageMonitor(private val freeBytes: () -> Long, private val thresholdBytes: Long = 500_000_000L, private val sampleRateHz: Int = 130) {
    // 2 Byte je Wert, dazu Blockkopf (9 Byte je 5 s)
    private val bytesPerHour = (sampleRateHz * 2.0 + 9.0 / 5) * 3600

    fun status(): StorageStatus = try {
        val f = freeBytes()
        StorageStatus(f, f < thresholdBytes, f / bytesPerHour)
    } catch (e: java.io.IOException) {
        StorageStatus(null, false, Double.NaN)
    }
}
