package ekg.core

import kotlin.math.roundToInt

/**
 * The "cleaned" copy of a recording for looking at it: baseline drift taken out, gently smoothed, disturbed stretches
 * (see [SignalQuality.disturbed]) and gaps left empty. Nothing is filled in or made up, the raw values stay as they are,
 * and the result is **not fit for any medical judgement**. It is never stored or exported.
 */
object Cleaning {
    /**
     * Everything the cleaned view needs. The beat shape is [known] or learned from [values]; null if there is none,
     * then there is nothing to clean and only the raw values can be shown.
     */
    fun view(values: ShortArray, rate: Int, known: BeatPattern? = null): CleanedSignal? {
        val pattern = known ?: SignalQuality.pattern(values, rate) ?: return null
        val disturbed = SignalQuality.disturbed(values, rate, pattern)
        val clean = clean(values, rate, disturbed)
        val beats = SignalQuality.beats(values, rate, pattern).filter { clean[it] != JournalContents.MISSING }
        return CleanedSignal(clean, disturbed, beats, pattern)
    }

    fun clean(values: ShortArray, rate: Int, disturbed: List<IntRange>): ShortArray {
        val x = SignalQuality.withoutDrift(values, rate)
        val out = ShortArray(values.size) { i ->
            if (values[i] == JournalContents.MISSING) return@ShortArray JournalContents.MISSING
            // weights 1-2-1; a missing neighbour is replaced by the value itself
            val before = if (i > 0 && values[i - 1] != JournalContents.MISSING) x[i - 1] else x[i]
            val after = if (i + 1 < values.size && values[i + 1] != JournalContents.MISSING) x[i + 1] else x[i]
            ((before + 2 * x[i] + after) / 4).roundToInt().coerceIn(-32767, 32767).toShort()
        }
        for (range in disturbed) {
            for (i in maxOf(0, range.first)..minOf(out.size - 1, range.last)) out[i] = JournalContents.MISSING
        }
        return out
    }
}

/** What the cleaned view shows: [values] is the cleaned copy, [beats] are the recognised R peaks. Indices count samples. */
class CleanedSignal(
    val values: ShortArray,
    val disturbed: List<IntRange>,
    val beats: List<Int>,
    val pattern: BeatPattern,
)
