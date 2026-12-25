package ekg.core

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class SpotKind { EARLY_BEAT, LONG_PAUSE, IRREGULAR, PULSE_JUMP }

/** A place worth looking at: sample indices [start]..[end], [count] findings of this kind merged into it. */
data class ReviewSpot(val kind: SpotKind, val start: Int, val end: Int, val count: Int = 1)

/** Result of a search. Without a quiet stretch to learn the beat from, nothing is [searched]. */
data class ReviewResult(val searched: Boolean, val spots: List<ReviewSpot>, val unreadable: List<IntRange>)

/**
 * Searches a single-lead trace for places worth looking at. It only compares the times of the beats; it names what
 * can be seen in the trace and judges nothing. No medical device: it raises false alarms and it misses things.
 *
 * Disturbed stretches and gaps cut the recording into pieces. Every rule looks only at beats of one piece, so
 * nothing inside a disturbed stretch, and no interval across one, can raise a spot.
 */
object ReviewSpots {
    private const val EARLY_RATIO = 0.8
    private const val PAUSE_S = 2.0
    private const val IRREGULAR_S = 30.0
    private const val IRREGULAR_STEP = 0.1 // successive intervals differ by more than this share of the median
    private const val IRREGULAR_SHARE = 0.7
    private const val JUMP_BPM = 30.0
    private const val JUMP_BEATS = 5
    private const val JUMP_WITHIN_S = 12.0
    private const val MERGE_S = 20.0
    private const val LOOK_BACK = 0.25
    private const val DISTURBED_S = 3.0
    private const val FLAT_UV = 40
    private const val HUGE_UV = 12_000
    /** Two intervals that add up to the expected one, within this share: an extra deflection, the rhythm went on. */
    private const val EXTRA = 0.1

    /** The search as the apps use it: what cannot be read is left out and reported. */
    fun analyse(values: ShortArray, rate: Int, excluded: List<IntRange> = emptyList()): ReviewResult {
        val pattern = SignalQuality.pattern(values, rate) ?: return ReviewResult(false, emptyList(), emptyList())
        val unreadable = joined(unreadable(values, rate, pattern) + excluded)
        return ReviewResult(true, find(values, rate, unreadable), unreadable)
    }

    fun analyse(contents: JournalContents, excluded: List<IntRange>): ReviewResult =
        analyse(contents.window(0, contents.sampleCount), contents.sampleRateHz, excluded)

    /**
     * Stretches in which nothing is searched: disturbed by the signal check for three seconds or longer (shorter ones
     * are mostly single beats of another shape, which are what is looked for), flat (no contact), full of noise or far
     * larger than a heartbeat (overdriven).
     */
    private fun unreadable(values: ShortArray, rate: Int, pattern: BeatPattern): List<IntRange> {
        val out = SignalQuality.disturbed(values, rate, pattern, quietPauses = false)
            .filter { it.last - it.first + 1 >= DISTURBED_S * rate }.toMutableList()
        val step = rate / 2
        for (from in 0..values.size - rate step step) {
            val w = values.copyOfRange(from, from + rate)
            if (w.any { it == JournalContents.MISSING }) continue
            val range = w.max() - w.min()
            val bends = IntArray(rate - 2) { abs(w[it + 2] - 2 * w[it + 1] + w[it]) }.also { it.sort() }
            if (range < FLAT_UV || range > HUGE_UV || bends[bends.size / 2] > ContactMonitor.NOISE_UV) out.add(from until from + rate)
        }
        return out
    }

    /** Sorted, overlapping and touching ranges made one. */
    private fun joined(ranges: List<IntRange>): List<IntRange> {
        val joined = ArrayList<IntRange>()
        for (r in ranges.sortedBy { it.first }) {
            val last = joined.lastOrNull()
            if (last != null && r.first <= last.last + 1) joined[joined.size - 1] = last.first..maxOf(last.last, r.last)
            else joined.add(r)
        }
        return joined
    }

    fun find(values: ShortArray, rate: Int, excluded: List<IntRange>): List<ReviewSpot> {
        val spots = merge(findings(values, rate, excluded), (MERGE_S * rate).toInt())
        // inside a stretch of irregular rhythm "earlier than expected" adds nothing
        val irregular = spots.filter { it.kind == SpotKind.IRREGULAR }
        return spots.filterNot { s -> s.kind == SpotKind.EARLY_BEAT && irregular.any { s.end in it.start..it.end } }
    }

    /** The single findings before those close together are merged into spots. */
    internal fun findings(values: ShortArray, rate: Int, excluded: List<IntRange>): List<ReviewSpot> {
        val out = BooleanArray(values.size) { values[it] == JournalContents.MISSING }
        for (r in excluded) for (i in maxOf(0, r.first)..minOf(values.size - 1, r.last)) out[i] = true
        val spots = ArrayList<ReviewSpot>()
        var from = 0
        while (from < values.size) {
            if (out[from]) { from++; continue }
            var to = from
            while (to < values.size && !out[to]) to++
            val beats = beats(values.copyOfRange(from, to), rate).map { it + from }.toIntArray()
            spots += early(beats, rate) + pauses(beats, rate) + irregular(beats, rate) + jumps(beats, rate)
            from = to
        }
        return spots
    }

    /**
     * Positions of the beats (QRS complexes). Band pass of about 5 to 20 Hz, slope, mean over 120 ms; a peak counts
     * if it reaches a third of the recent beats. After a long silence it looks back with a lower bar, so that a
     * single small beat does not read as a pause.
     */
    fun beats(values: ShortArray, rate: Int): IntArray {
        val n = values.size
        if (n < rate) return IntArray(0)
        val high = DoubleArray(n)
        val wide = mean(DoubleArray(n) { values[it].toDouble() }, rate / 5)
        for (i in 0 until n) high[i] = values[i] - wide[i]
        val band = mean(high, maxOf(1, rate / 40))
        val slope = DoubleArray(n) { if (it < 2 || it >= n - 2) 0.0 else abs(band[it + 2] - band[it - 2]) }
        val energy = mean(slope, maxOf(1, rate * 12 / 100))

        val refractory = rate / 4
        val candidates = ArrayList<Int>()
        for (i in 1 until n - 1) {
            if (energy[i] <= 0 || energy[i] < energy[i - 1] || energy[i] < energy[i + 1]) continue
            val last = candidates.lastOrNull()
            if (last == null || i - last >= refractory) candidates += i
            else if (energy[i] > energy[last]) candidates[candidates.size - 1] = i
        }
        if (candidates.isEmpty()) return IntArray(0)

        // start level: median of the largest peak of each 2 s
        val tops = candidates.groupBy { it / (2 * rate) }.values.map { g -> g.maxOf { energy[it] } }.sorted()
        var level = tops[tops.size / 2]
        val floor = level * 0.08
        val beats = ArrayList<Int>()
        val rr = ArrayList<Int>()
        fun accept(i: Int) {
            beats.lastOrNull()?.let { rr += i - it }
            beats += i
            level = 0.875 * level + 0.125 * minOf(energy[i], 2 * level)
        }
        var k = 0
        var open = 0 // first candidate that can follow the last accepted beat
        while (k < candidates.size) {
            val i = candidates[k]
            val usual = if (rr.size < 3) rate else rr.takeLast(8).sorted()[minOf(rr.size, 8) / 2]
            val since = i - (beats.lastOrNull() ?: 0)
            // the T wave of the beat before is not a beat
            fun isWave(at: Int) = beats.isNotEmpty() && at - beats.last() < rate * 36 / 100 && energy[at] < 0.5 * energy[beats.last()]
            if (since > usual * 1.6) { // look back for a beat that was below the bar
                val last = beats.lastOrNull() ?: -refractory
                while (open < k && candidates[open] < last + refractory) open++
                var missed = -1
                var j = open
                while (j < k && candidates[j] <= i - refractory) {
                    val c = candidates[j++]
                    if (energy[c] > maxOf(floor, level * LOOK_BACK) && !isWave(c) && (missed < 0 || energy[c] > energy[missed])) missed = c
                }
                if (missed >= 0) { accept(missed); continue }
                // nothing for this long: the signal has become weaker, not the heart silent
                if (since > 8 * rate) level = maxOf(floor * 4, level * 0.7)
            }
            if (energy[i] > maxOf(floor, level * 0.33) && !isWave(i)) accept(i)
            k++
        }
        // the sharpest point of each beat
        val reach = rate * 8 / 100
        return IntArray(beats.size) { b ->
            var best = beats[b]
            for (i in maxOf(0, beats[b] - reach)..minOf(n - 1, beats[b] + reach)) if (abs(high[i]) > abs(high[best])) best = i
            best
        }
    }

    /** Centred moving mean over about [width] values. */
    private fun mean(x: DoubleArray, width: Int): DoubleArray {
        val sum = DoubleArray(x.size + 1)
        for (i in x.indices) sum[i + 1] = sum[i] + x[i]
        val half = width / 2
        return DoubleArray(x.size) {
            val a = maxOf(0, it - half)
            val b = minOf(x.size, it + half + 1)
            (sum[b] - sum[a]) / (b - a)
        }
    }

    private fun median(values: List<Int>): Double = values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2.0 }

    /** Interval k lies between beats k-1 and k. */
    private fun intervals(beats: IntArray) = List(maxOf(0, beats.size - 1)) { beats[it + 1] - beats[it] }

    /**
     * Expected is the mean of the up to eight intervals before, pauses left out. A deflection that only splits one
     * expected interval in two, as a jolt of the strap does, is no early beat.
     */
    internal fun early(beats: IntArray, rate: Int): List<ReviewSpot> {
        val rr = intervals(beats)
        return (4 until rr.size).filter { k ->
            val before = rr.subList(maxOf(0, k - 8), k).filter { it <= PAUSE_S * rate }
            if (before.size < 4) return@filter false
            val expected = before.average()
            fun whole(sum: Int) = abs(sum - expected) <= EXTRA * expected
            val split = whole(rr[k - 1] + rr[k]) || k + 1 < rr.size && whole(rr[k] + rr[k + 1])
            rr[k] < EARLY_RATIO * expected && !split
        // from the beat before to the early one: the short interval is what there is to see
        }.map { ReviewSpot(SpotKind.EARLY_BEAT, beats[it], beats[it + 1]) }
    }

    internal fun pauses(beats: IntArray, rate: Int) = intervals(beats).withIndex()
        .filter { it.value > PAUSE_S * rate }
        .map { ReviewSpot(SpotKind.LONG_PAUSE, beats[it.index], beats[it.index + 1]) }

    private fun varies(rr: List<Int>): Boolean {
        if (rr.size < 6) return false
        val step = IRREGULAR_STEP * median(rr)
        return (1 until rr.size).count { abs(rr[it] - rr[it - 1]) > step } >= IRREGULAR_SHARE * (rr.size - 1)
    }

    internal fun irregular(beats: IntArray, rate: Int): List<ReviewSpot> {
        val rr = intervals(beats)
        val window = (IRREGULAR_S * rate).toInt()
        val found = ArrayList<ReviewSpot>()
        var end = 0
        for (start in rr.indices) {
            while (end < beats.size - 1 && beats[end] - beats[start] < window) end++
            if (beats[end] - beats[start] < window) break
            if (!varies(rr.subList(start, end))) continue
            val last = found.lastOrNull()
            if (last != null && beats[start] <= last.end) found[found.size - 1] = last.copy(end = beats[end])
            else found += ReviewSpot(SpotKind.IRREGULAR, beats[start], beats[end])
        }
        return found
    }

    /** The median of five intervals against the five before: single early beats do not count as a jump. */
    internal fun jumps(beats: IntArray, rate: Int): List<ReviewSpot> {
        val rr = intervals(beats)
        val found = ArrayList<ReviewSpot>()
        var k = JUMP_BEATS
        while (k + JUMP_BEATS <= rr.size) {
            val before = 60.0 * rate / median(rr.subList(k - JUMP_BEATS, k))
            val after = 60.0 * rate / median(rr.subList(k, k + JUMP_BEATS))
            val span = (beats[k + JUMP_BEATS] - beats[k - JUMP_BEATS]).toDouble() / rate
            if (abs(after - before) > JUMP_BPM && span <= JUMP_WITHIN_S && !varies(rr.subList(k - JUMP_BEATS, k + JUMP_BEATS))) {
                found += ReviewSpot(SpotKind.PULSE_JUMP, beats[k], beats[k + JUMP_BEATS])
                k += 2 * JUMP_BEATS
            } else k++
        }
        return found
    }

    /** Findings of one kind that are close together are one spot. */
    internal fun merge(spots: List<ReviewSpot>, within: Int): List<ReviewSpot> {
        val out = ArrayList<ReviewSpot>()
        val last = HashMap<SpotKind, Int>()
        for (s in spots.sortedBy { it.start }) {
            val at = last[s.kind]
            if (at != null && s.start - out[at].end <= within) {
                out[at] = out[at].copy(end = maxOf(out[at].end, s.end), count = out[at].count + s.count)
            } else {
                last[s.kind] = out.size
                out += s
            }
        }
        return out
    }
}
