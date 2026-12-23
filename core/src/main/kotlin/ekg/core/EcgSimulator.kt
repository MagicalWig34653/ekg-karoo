package ekg.core

import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Our own ECG generator (synthetic, no patient data). Values in microvolts like the Polar H10.
 *
 * Deterministic: the same parameters give the same sequence, no matter in which pieces it
 * is read or whether [skip] (radio dropout) was used in between.
 * Beat times come only from `seed`, noise only from `(seed, index)`.
 */
class EcgSimulator(
    private val seed: Long,
    override val sampleRateHz: Int = 130,
    private val bpm: Int = 60,
    private val noiseUv: Double = 15.0,
    private val bpmVariation: Double = 0.04,
) : SampleSource {
    /** Index of the next value. */
    override var position: Long = 0
        private set

    private val rng = Random(seed)
    private val beats = ArrayDeque<Double>() // R peaks in seconds
    private var lastBeat = 0.4
    private val wanderPhase = Random(seed xor 0x5DEECE66DL).nextDouble() * 2 * PI

    init { beats.addLast(lastBeat) }

    private fun ensureBeatsUntil(t: Double) {
        while (lastBeat < t + 1.0) {
            val v = (rng.nextGaussian().coerceIn(-3.0, 3.0)) * bpmVariation
            lastBeat += (60.0 / bpm) * (1.0 + v)
            beats.addLast(lastBeat)
        }
        while (beats.size > 1 && beats.first() < t - 1.5) beats.removeFirst()
    }

    private fun g(dt: Double, mu: Double, amp: Double, sigma: Double): Double {
        val x = (dt - mu) / sigma
        return amp * exp(-0.5 * x * x)
    }

    private fun noise(i: Long): Double {
        var z = seed * -0x61c8864680b583ebL + i * -0x4b47d4e6a2f63b25L
        fun mix(): Double {
            z += -0x61c8864680b583ebL
            var y = z
            y = (y xor (y ushr 30)) * -0x40a7b892e31b1a47L
            y = (y xor (y ushr 27)) * -0x6b2fb644ecceee15L
            y = y xor (y ushr 31)
            return (y ushr 11).toDouble() / (1L shl 53)
        }
        return (mix() + mix() - 1.0) * 2.4 // roughly normal, standard deviation ≈ 1
    }

    /** Reads [count] values. */
    override fun next(count: Int): ShortArray {
        val out = ShortArray(count)
        for (k in 0 until count) {
            val i = position + k
            val t = i.toDouble() / sampleRateHz
            ensureBeatsUntil(t)
            var v = 80.0 * sin(2 * PI * 0.25 * t + wanderPhase) // breathing and strap movement
            for (b in beats) {
                val dt = t - b
                if (dt < -0.5 || dt > 0.6) continue
                v += g(dt, -0.20, 120.0, 0.025) + g(dt, -0.04, -150.0, 0.010) +
                    g(dt, 0.0, 1200.0, 0.010) + g(dt, 0.04, -250.0, 0.012) + g(dt, 0.25, 300.0, 0.045)
            }
            v += noise(i) * noiseUv
            out[k] = v.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        position += count
        return out
    }

    /** Radio dropout: [count] values are lost (not delivered). */
    override fun skip(count: Int) {
        position += count
    }
}

/** Source of strap data; later the H10 adapter replaces the simulator. */
interface SampleSource {
    val position: Long
    val sampleRateHz: Int
    fun next(count: Int): ShortArray
    fun skip(count: Int)
}
