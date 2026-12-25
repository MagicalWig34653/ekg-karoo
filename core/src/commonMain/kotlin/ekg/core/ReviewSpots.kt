package ekg.core

enum class SpotKind { EARLY_BEAT, LONG_PAUSE, IRREGULAR, PULSE_JUMP }

/** A place worth looking at: sample indices [start]..[end], [count] findings of this kind merged into it. */
data class ReviewSpot(val kind: SpotKind, val start: Int, val end: Int, val count: Int = 1)

/** Stub. */
object ReviewSpots {
    fun beats(values: ShortArray, rate: Int): IntArray = IntArray(0)
    fun find(values: ShortArray, rate: Int, excluded: List<IntRange>): List<ReviewSpot> = emptyList()
}
