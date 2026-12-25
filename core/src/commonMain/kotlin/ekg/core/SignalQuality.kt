package ekg.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The beat shape of one recording, taken from its own quietest stretch. [shape] is the median beat without its mean,
 * [swing] its peak to peak amplitude in microvolts. [anchor] is the index of the R peak inside [shape].
 */
class BeatPattern internal constructor(internal val shape: FloatArray, internal val anchor: Int, internal val swing: Float)

/**
 * Finds stretches that cannot be read: a stretch is fine where beats of the recording's own shape follow each other and
 * nothing large happens between them. It judges nothing else; a clean beat of another shape counts as disturbed too.
 *
 * All thresholds below were chosen on synthetic signals only and are **unverified** on recorded ECGs.
 * Raw values are never changed.
 */
object SignalQuality {
    // window around the R peak that is compared, in seconds
    private const val BEFORE = 0.12
    private const val AFTER = 0.25
    private const val PATTERN_BEATS = 8
    /** Mean correlation the beats of a quiet stretch need with their median. */
    private const val PATTERN_MATCH = 0.9f
    private const val BEAT_MATCH = 0.8f
    private const val MIN_SWING_RATIO = 0.5f
    private const val MAX_SWING_RATIO = 1.8f
    private const val MIN_PATTERN_SWING_UV = 150f
    private const val MIN_RR = 0.25
    private const val MAX_RR = 2.0
    /** A pause longer than this times the recent beat distance means a beat is missing. */
    private const val MISSED_BEAT = 1.7
    /** Peak to peak between two beats, as a share of the pattern's, above which the pause is disturbed. */
    private const val NOISE_BETWEEN = 0.6f
    // around a good beat: the whole wave from P to T belongs to it
    private const val OWN_BEFORE = 0.28
    private const val OWN_AFTER = 0.45

    /** Null if there is no quiet stretch to learn the shape from. */
    fun pattern(values: ShortArray, rate: Int): BeatPattern? {
        val x = withoutDrift(values, rate)
        val before = samples(BEFORE, rate)
        val length = before + samples(AFTER, rate) + 1
        val beats = candidates(x, rate).filter { it - before >= 0 && it - before + length <= x.size }
        var best: BeatPattern? = null
        var bestScore = PATTERN_MATCH
        for (first in 0..beats.size - PATTERN_BEATS) {
            val run = beats.subList(first, first + PATTERN_BEATS)
            val distances = run.zipWithNext { a, b -> b - a }
            if (distances.min() < samples(MIN_RR, rate) || distances.max() > samples(MAX_RR, rate) ||
                distances.max() > distances.min() * 1.6) continue
            val shape = FloatArray(length) { k -> median(FloatArray(PATTERN_BEATS) { x[run[it] - before + k] }) }
            val swing = shape.max() - shape.min()
            if (swing < MIN_PATTERN_SWING_UV) continue
            removeMean(shape)
            val score = run.sumOf { correlation(x, it - before, shape).toDouble() }.toFloat() / PATTERN_BEATS
            if (score > bestScore) {
                bestScore = score
                best = BeatPattern(shape, before, swing)
            }
        }
        return best
    }

    /**
     * Disturbed stretches as sample ranges, sorted and apart. Missing values (gaps) are not counted as disturbed.
     * With [quietPauses] false, a long stretch without a beat counts only if there is something large in it: the
     * search for places worth looking at needs the quiet ones, they are what it calls a long pause.
     */
    fun disturbed(values: ShortArray, rate: Int, pattern: BeatPattern, quietPauses: Boolean = true): List<IntRange> {
        val x = withoutDrift(values, rate)
        val beats = beats(x, rate, pattern)
        val ranges = ArrayList<IntRange>()
        val distances = ArrayList<Int>() // the last few beat distances, to know how fast the heart beats here
        var next = 0 // index into beats
        for (part in parts(values)) {
            val inside = ArrayList<Int>()
            while (next < beats.size && beats[next] <= part.last) {
                if (beats[next] >= part.first) inside.add(beats[next])
                next++
            }
            // the stretches between good beats, including the ones before the first and after the last
            var end = part.first // no range may start before this: the previous one reaches up to here
            for (i in 0..inside.size) {
                val left = inside.getOrNull(i - 1)
                val right = inside.getOrNull(i)
                val from = max(end, if (left == null) part.first else left + samples(OWN_AFTER, rate))
                val to = if (right == null) part.last + 1 else right - samples(OWN_BEFORE, rate)
                val distance = (right ?: (part.last + 1)) - (left ?: part.first)
                val usual = if (distances.isEmpty()) samples(1.0, rate) else distances.sorted()[distances.size / 2]
                val tooLong = distance > min(samples(MAX_RR, rate), (usual * MISSED_BEAT).roundToInt())
                if (left != null && right != null && !tooLong) {
                    distances.add(distance)
                    if (distances.size > PATTERN_BEATS) distances.removeAt(0)
                }
                if (to <= from) continue
                // a beat cut off at the edge of a part cannot match: the edge alone never counts as noise
                val noisy = swing(x, if (left == null) from + pattern.shape.size else from,
                    if (right == null) to - pattern.shape.size else to) > NOISE_BETWEEN * pattern.swing
                if (!(tooLong && quietPauses) && !noisy) continue
                val joins = ranges.isNotEmpty() && ranges.last().last + 1 >= from
                if (joins) ranges[ranges.size - 1] = ranges.last().first until to else ranges.add(from until to)
                end = to
            }
        }
        return ranges
    }

    /** The stretches of [values] without gaps. */
    private fun parts(values: ShortArray): List<IntRange> {
        val parts = ArrayList<IntRange>()
        var from = 0
        while (from < values.size) {
            if (values[from] == JournalContents.MISSING) {
                from++
                continue
            }
            var to = from
            while (to < values.size && values[to] != JournalContents.MISSING) to++
            parts.add(from until to)
            from = to
        }
        return parts
    }

    /** R peaks whose surroundings look like the pattern, sorted. */
    private fun beats(x: FloatArray, rate: Int, pattern: BeatPattern): List<Int> {
        val n = pattern.shape.size
        if (x.size < n) return emptyList()
        val score = FloatArray(x.size)
        for (start in 0..x.size - n) {
            var lo = x[start]
            var hi = x[start]
            for (k in 1 until n) {
                lo = min(lo, x[start + k])
                hi = max(hi, x[start + k])
            }
            val ratio = (hi - lo) / pattern.swing
            if (ratio < MIN_SWING_RATIO || ratio > MAX_SWING_RATIO) continue
            val match = correlation(x, start, pattern.shape)
            if (match >= BEAT_MATCH) score[start + pattern.anchor] = match
        }
        return peaks(score, samples(MIN_RR, rate))
    }

    /** Sharp, large deflections, judged against their own surroundings: possible R peaks for the pattern search. */
    private fun candidates(x: FloatArray, rate: Int): List<Int> {
        val half = max(1, samples(0.05, rate))
        val steep = FloatArray(x.size)
        var sum = 0f
        fun slope(i: Int) = if (i in 1 until x.size) abs(x[i] - x[i - 1]) else 0f
        for (i in -half until x.size) {
            sum += slope(i + half) - slope(i - half - 1)
            if (i >= 0) steep[i] = sum
        }
        val around = samples(1.5, rate)
        val peaks = peaks(steep, samples(MIN_RR, rate)).filter { p ->
            var top = 0f
            for (i in max(0, p - around)..min(x.size - 1, p + around)) top = max(top, steep[i])
            steep[p] >= 0.5f * top
        }
        val reach = samples(0.06, rate)
        return peaks.map { p ->
            (max(0, p - reach)..min(x.size - 1, p + reach)).maxBy { abs(x[it]) }
        }.distinct()
    }

    /** Indices of the positive local maxima that are at least [apart] samples from a higher one. */
    private fun peaks(score: FloatArray, apart: Int): List<Int> {
        val picked = ArrayList<Int>()
        for (i in score.indices) {
            val v = score[i]
            if (v <= 0f) continue
            var top = true
            var k = max(0, i - apart + 1)
            while (top && k < min(score.size, i + apart)) {
                if (score[k] > v || (score[k] == v && k < i)) top = false
                k++
            }
            if (top) picked.add(i)
        }
        return picked
    }

    /** Peak to peak of `x[from until to]`, 0 for an empty stretch. */
    private fun swing(x: FloatArray, from: Int, to: Int): Float {
        if (to <= from) return 0f
        var lo = x[from]
        var hi = x[from]
        for (i in from until to) {
            lo = min(lo, x[i])
            hi = max(hi, x[i])
        }
        return hi - lo
    }

    /** Pearson correlation of `x[start until start + shape.size]` with a shape that has no mean. */
    private fun correlation(x: FloatArray, start: Int, shape: FloatArray): Float {
        var mean = 0f
        for (k in shape.indices) mean += x[start + k]
        mean /= shape.size
        var both = 0f
        var a = 0f
        var b = 0f
        for (k in shape.indices) {
            val v = x[start + k] - mean
            both += v * shape[k]
            a += v * v
            b += shape[k] * shape[k]
        }
        return if (a == 0f || b == 0f) 0f else both / sqrt(a * b)
    }

    private fun removeMean(v: FloatArray) {
        var mean = 0f
        for (e in v) mean += e
        mean /= v.size
        for (i in v.indices) v[i] -= mean
    }

    private fun median(v: FloatArray): Float {
        v.sort()
        return (v[(v.size - 1) / 2] + v[v.size / 2]) / 2
    }

    internal fun samples(seconds: Double, rate: Int) = (seconds * rate).roundToInt()

    /**
     * The values minus their baseline: a median over 0.2 s removes the beats' peaks, a second one over 0.6 s the T waves,
     * what remains is the drift. Missing values stay 0.
     */
    internal fun withoutDrift(values: ShortArray, rate: Int): FloatArray {
        val x = FloatArray(values.size)
        for (range in parts(values)) {
            val part = FloatArray(range.last - range.first + 1) { values[range.first + it].toFloat() }
            val baseline = runningMedian(runningMedian(part, samples(0.1, rate)), samples(0.3, rate))
            for (i in part.indices) x[range.first + i] = part[i] - baseline[i]
        }
        return x
    }

    /** Median of `v[i - half .. i + half]`, the ends repeated. The window is kept sorted while it moves. */
    private fun runningMedian(v: FloatArray, half: Int): FloatArray {
        fun at(i: Int) = v[i.coerceIn(0, v.size - 1)]
        val window = FloatArray(2 * half + 1) { at(it - half) }
        window.sort()
        val out = FloatArray(v.size)
        for (i in v.indices) {
            out[i] = window[half]
            val leaving = at(i - half)
            val entering = at(i + half + 1)
            var k = 0 // where the leaving value sits (binarySearch for arrays exists on the JVM only)
            while (window[k] < leaving) k++
            while (k + 1 < window.size && window[k + 1] < entering) {
                window[k] = window[k + 1]
                k++
            }
            while (k > 0 && window[k - 1] > entering) {
                window[k] = window[k - 1]
                k--
            }
            window[k] = entering
        }
        return out
    }
}
