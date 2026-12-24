package ekg.core

class StrapDisconnected(msg: String = "strap disconnected") : Exception(msg)

/** [atMs] is when it arrived, that is when its last value was measured, in ms since the start of the recording. */
class Packet(val firstIndex: Long, val values: ShortArray, val atMs: Long)

/**
 * Exchangeable strap: [H10Strap] or the simulator. Indices count samples from `originMs` of [read] (start of the recording).
 * Whatever does not arrive while disconnected is gone (the H10 does not store anything itself).
 */
interface StrapAdapter {
    fun connect(nowMs: Long): Boolean
    /** Strap battery in percent, null until the strap has reported one. */
    val batteryPercent: Int? get() = null
    /** Somebody looks or the ride goes on: search a missing strap at full strength again for a while. */
    fun searchAgain(nowMs: Long) {}
    /** Stop searching and let go of the radio; the next [connect] starts fresh. */
    fun release() {}
    /** New packets since the last call; throws [StrapDisconnected]. */
    fun read(nowMs: Long, originMs: Long): List<Packet>
}

/** The simulator as a strap; `outagesMs` are radio outages in ms since the start of the recording. */
class SimulatedStrap(private val sim: SampleSource, private val outagesMs: List<LongRange>) : StrapAdapter {
    override val batteryPercent = 87 // sample value, labelled as sample data everywhere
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
        return listOf(Packet(from, sim.next((target - from).toInt()), rel))
    }
}

enum class LinkState { CONNECTED, RECONNECTING }

data class SessionStats(
    val state: SessionState, val durationSec: Double, val gapSeconds: Double,
    val gapCount: Int, val markerCount: Int, val writeError: Boolean,
)

/**
 * Fetches data from the strap, feeds the recording and reconnects by itself after a loss (waiting 1, 2, 4, 8, then 15 s).
 * The recording goes on meanwhile; the gap stays visible.
 */
class StrapPipeline(
    private val adapter: StrapAdapter,
    private val session: RecordingSession,
    private val sampleRateHz: Int = 130,
    private val backoffMs: List<Long> = listOf(1000, 2000, 4000, 8000, 15000),
    private val onPacket: (Packet) -> Unit = {},
    private val clock: () -> Long,
) {
    private val createdAt = clock()
    var link = LinkState.RECONNECTING
        private set
    val contact = ContactMonitor(sampleRateHz, clock)
    var reconnectAttempts = 0
        private set
    private var nextAttemptAt = 0L

    /** See [StrapAdapter.searchAgain]; a missing strap is asked for at the next tick. */
    fun searchAgain() {
        adapter.searchAgain(clock())
        if (link != LinkState.CONNECTED) nextAttemptAt = 0
    }

    /** See [StrapAdapter.release]. */
    fun release() {
        adapter.release()
        link = LinkState.RECONNECTING
        reconnectAttempts = 0
        nextAttemptAt = 0
    }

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
            // without a recording the indices count from the creation of the pipeline (contact check)
            val origin = if (session.state == SessionState.IDLE) createdAt else session.startEpochMs
            for (p in adapter.read(now, origin)) {
                contact.feed(p.values)
                if (recording) session.feed(p.firstIndex, p.values, p.atMs)
                onPacket(p)
            }
        } catch (e: StrapDisconnected) {
            link = LinkState.RECONNECTING
            reconnectAttempts = 1
            nextAttemptAt = now + backoffMs[0]
        }
    }
}
