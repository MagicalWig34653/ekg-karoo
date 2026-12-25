package ekg.core

/** Stub. */
class BeatPattern

object SignalQuality {
    fun pattern(values: ShortArray, rate: Int): BeatPattern? = null
    fun disturbed(values: ShortArray, rate: Int, pattern: BeatPattern): List<IntRange> = emptyList()
}
