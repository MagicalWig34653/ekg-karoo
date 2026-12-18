package ekg.core

import kotlin.math.ln
import kotlin.math.sqrt

/** Dieselbe Zahlenfolge wie java.util.Random, damit Beispieldaten überall gleich sind. */
internal class JavaRandom(seed: Long) {
    private var state = (seed xor 0x5DEECE66DL) and MASK
    private var spare: Double? = null

    private fun next(bits: Int): Int {
        state = (state * 0x5DEECE66DL + 0xBL) and MASK
        return (state ushr (48 - bits)).toInt()
    }

    fun nextDouble(): Double = ((next(26).toLong() shl 27) + next(27)) * (1.0 / (1L shl 53))

    fun nextGaussian(): Double {
        spare?.let { spare = null; return it }
        while (true) {
            val v1 = 2 * nextDouble() - 1
            val v2 = 2 * nextDouble() - 1
            val s = v1 * v1 + v2 * v2
            if (s >= 1 || s == 0.0) continue
            val f = sqrt(-2 * ln(s) / s)
            spare = v2 * f
            return v1 * f
        }
    }

    private companion object { const val MASK = (1L shl 48) - 1 }
}
