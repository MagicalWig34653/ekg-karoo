package ekg.core

class StrapDisconnected(msg: String = "Gurt getrennt") : Exception(msg)

class Packet(val firstIndex: Long, val values: ShortArray)

/**
 * Austauschbare Gurt-Anbindung (Konzept §6): später der Polar-H10-Adapter, hier der Simulator.
 * Die Indizes zählen von [read]s `originMs` (Beginn der Aufzeichnung) in Abtastwerten. Was während einer
 * Trennung nicht ankommt, ist weg (der H10 speichert nichts selbst).
 */
interface StrapAdapter {
    fun connect(nowMs: Long): Boolean
    /** Gurt-Akku in Prozent, null solange der Gurt keinen gemeldet hat. */
    val batteryPercent: Int? get() = null
    /** Heart rate as the strap reports it, null if it has none right now. */
    val pulseBpm: Int? get() = null
    /** Neue Pakete seit dem letzten Aufruf; wirft [StrapDisconnected]. */
    fun read(nowMs: Long, originMs: Long): List<Packet>
}

/** Simulator als Gurt; `outagesMs` sind Funkaussetzer in ms seit Beginn der Aufzeichnung. */
class SimulatedStrap(private val sim: SampleSource, private val outagesMs: List<LongRange>) : StrapAdapter {
    override val batteryPercent = 87 // Beispielwert, überall als Beispiel beschriftet
    private var origin = 0L
    private fun inOutage(rel: Long) = outagesMs.any { rel in it }
    private fun idx(relMs: Long) = relMs * sim.sampleRateHz / 1000

    override fun connect(nowMs: Long): Boolean = !inOutage(nowMs - origin)

    override fun read(nowMs: Long, originMs: Long): List<Packet> {
        origin = originMs
        val rel = nowMs - originMs
        if (inOutage(rel)) throw StrapDisconnected()
        var from = sim.position
        for (o in outagesMs) if (o.last < rel) from = maxOf(from, idx(o.last + 1))
        if (from > sim.position) sim.skip((from - sim.position).toInt())
        val target = idx(rel)
        if (target <= from) return emptyList()
        return listOf(Packet(from, sim.next((target - from).toInt())))
    }
}

enum class LinkState { CONNECTED, RECONNECTING }

data class SessionStats(
    val state: SessionState, val durationSec: Double, val gapSeconds: Double,
    val gapCount: Int, val markerCount: Int, val writeError: Boolean,
)

/**
 * Holt Daten vom Gurt, füttert die Aufzeichnung und verbindet bei Abbruch selbst neu
 * (Wartezeit 1, 2, 4, 8, dann 15 s). Die Aufzeichnung läuft dabei weiter; die Lücke bleibt sichtbar.
 */
class StrapPipeline(
    private val adapter: StrapAdapter,
    private val session: RecordingSession,
    private val sampleRateHz: Int = 130,
    private val backoffMs: List<Long> = listOf(1000, 2000, 4000, 8000, 15000),
    private val onSamples: (ShortArray) -> Unit = {},
    private val clock: () -> Long,
) {
    private val createdAt = clock()
    var link = LinkState.RECONNECTING
        private set
    val contact = ContactMonitor(sampleRateHz, clock)
    var reconnectAttempts = 0
        private set
    private var nextAttemptAt = 0L

    fun tick() {
        session.tick()
        val recording = session.state == SessionState.RECORDING || session.state == SessionState.STOP_ARMED
        val now = clock()
        if (link == LinkState.RECONNECTING && now >= nextAttemptAt) {
            if (adapter.connect(now)) { link = LinkState.CONNECTED; reconnectAttempts = 0 }
            else {
                nextAttemptAt = now + backoffMs[minOf(reconnectAttempts, backoffMs.size - 1)]
                reconnectAttempts++
            }
        }
        if (link != LinkState.CONNECTED) return
        try {
            // ohne laufende Aufzeichnung zählen die Indizes ab Bau der Pipeline (Kontakt ausprobieren)
            val origin = if (session.state == SessionState.IDLE) createdAt else session.startEpochMs
            for (p in adapter.read(now, origin)) {
                contact.feed(p.values)
                if (recording) session.feed(p.firstIndex, p.values)
                onSamples(p.values)
            }
        } catch (e: StrapDisconnected) {
            link = LinkState.RECONNECTING
            reconnectAttempts = 1
            nextAttemptAt = now + backoffMs[0]
        }
    }
}
