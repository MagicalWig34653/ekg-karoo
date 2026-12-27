package ekg.core

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.*

/** All signals are synthetic: the own generator plus artificial disturbances. No recorded ECG. */
class SignalQualityTest {
    private val rate = 130
    private fun sec(s: Double) = (s * rate).toInt()
    private fun ecg(seconds: Int = 60, bpm: Int = 66, seed: Long = 11) = EcgSimulator(seed, rate, bpm).next(seconds * rate)

    private fun ShortArray.change(from: Double, to: Double, f: (Int, Int) -> Int): ShortArray {
        for (i in sec(from) until sec(to)) this[i] = f(i, this[i].toInt()).coerceIn(-32767, 32767).toShort()
        return this
    }

    private fun muscle(x: ShortArray, from: Double, to: Double, ampUv: Int = 700): ShortArray {
        val r = Random(5)
        return x.change(from, to) { _, v -> v + r.nextInt(-ampUv, ampUv + 1) }
    }

    private fun analyse(x: ShortArray): List<IntRange> {
        val pattern = assertNotNull(SignalQuality.pattern(x, rate), "no beat pattern")
        return SignalQuality.disturbed(x, rate, pattern)
    }

    /** Share of [from, to) seconds that is marked. */
    private fun List<IntRange>.share(from: Double, to: Double) =
        (sec(from) until sec(to)).count { i -> any { i in it } }.toDouble() / (sec(to) - sec(from))

    /** The disturbance is marked, and nothing further away than [margin] seconds. */
    private fun assertOnly(marked: List<IntRange>, from: Double, to: Double, length: Double = 60.0, margin: Double = 1.2) {
        assertTrue(marked.share(from, to) > 0.9, "disturbance marked to ${marked.share(from, to)}: $marked")
        assertTrue(marked.share(0.0, from - margin) < 0.02, "marked before: $marked")
        assertTrue(marked.share(to + margin, length) < 0.02, "marked after: $marked")
    }

    @Test fun `quiet signal stays unmarked`() {
        for (bpm in listOf(48, 66, 120, 170)) assertEquals(emptyList(), analyse(ecg(bpm = bpm)), "bpm $bpm")
    }

    @Test fun `strong baseline drift alone is no disturbance`() {
        val x = ecg().change(0.0, 60.0) { i, v -> v + (900 * sin(2 * PI * 0.35 * i / rate)).roundToInt() }
        assertEquals(emptyList(), analyse(x))
    }

    @Test fun `muscle noise is marked`() = assertOnly(analyse(muscle(ecg(), 20.0, 27.0)), 20.0, 27.0)

    @Test fun `lost contact is marked`() = assertOnly(analyse(ecg().change(30.0, 36.0) { _, _ -> 0 }), 30.0, 36.0)

    @Test fun `overdriven signal is marked`() =
        assertOnly(analyse(ecg().change(40.0, 44.0) { i, _ -> if (i / 40 % 2 == 0) 32767 else -32767 }), 40.0, 44.0)

    @Test fun `jolts of the strap are marked`() {
        val r = Random(9)
        var level = 0
        val x = ecg().change(15.0, 22.0) { i, v -> if (i % 17 == 0) level = r.nextInt(-2500, 2501); v + level }
        assertOnly(analyse(x), 15.0, 22.0)
    }

    @Test fun `a single jolt between two beats is marked`() {
        val x = ecg(bpm = 50)
        val peak = (sec(20.0) until sec(22.0)).maxBy { x[it].toInt() }
        val at = (peak + sec(0.6)) / rate.toDouble()
        x.change(at, at + 0.08) { _, v -> v + 1800 }
        val marked = analyse(x)
        assertTrue(marked.share(at, at + 0.08) > 0.9, "$marked")
        assertTrue(marked.share(0.0, 60.0) < 0.05, "$marked")
    }

    @Test fun `faster heart than in the quiet part stays unmarked`() {
        val x = ecg(30, bpm = 62) + ecg(30, bpm = 150, seed = 12)
        assertTrue(analyse(x).share(0.0, 60.0) < 0.03, "${analyse(x)}")
    }

    @Test fun `inverted strap works the same`() {
        val x = muscle(ecg(), 20.0, 27.0).also { it.change(0.0, 60.0) { _, v -> -v } }
        assertOnly(analyse(x), 20.0, 27.0)
    }

    @Test fun `recording that starts disturbed takes the pattern from a later quiet part`() =
        assertOnly(analyse(muscle(ecg(), 0.0, 25.0)), 0.0, 25.0)

    /** Known limit: a clean beat of another shape cannot be told apart from a disturbance. */
    @Test fun `a beat of another shape is marked too`() {
        val x = ecg(bpm = 60)
        val peak = (sec(30.0) until sec(31.5)).maxBy { x[it].toInt() }
        for (i in peak - sec(0.15)..peak + sec(0.2)) {
            val t = (i - peak) / (0.05 * rate)
            x[i] = (-1100 * kotlin.math.exp(-0.5 * t * t)).roundToInt().toShort()
        }
        val at = peak / rate.toDouble()
        assertTrue(analyse(x).share(at - 0.1, at + 0.1) > 0.9, "${analyse(x)}")
    }

    @Test fun `no quiet part gives no pattern`() {
        val r = Random(3)
        assertNull(SignalQuality.pattern(ShortArray(60 * rate) { r.nextInt(-800, 801).toShort() }, rate))
        assertNull(SignalQuality.pattern(muscle(ecg(), 0.0, 60.0, 1500), rate))
        assertNull(SignalQuality.pattern(ShortArray(60 * rate), rate))
        assertNull(SignalQuality.pattern(ecg(4), rate))
        assertNull(SignalQuality.pattern(ShortArray(0), rate))
    }

    @Test fun `a gap of the recording is not a disturbance`() {
        val x = ecg().change(20.0, 30.0) { _, _ -> 0 }
        for (i in sec(20.0) until sec(30.0)) x[i] = JournalContents.MISSING
        assertEquals(emptyList(), analyse(x))
    }

    @Test fun `a pattern from before judges a later window, as needed while recording`() {
        val pattern = assertNotNull(SignalQuality.pattern(ecg(20), rate))
        val window = muscle(ecg(12, seed = 13), 5.0, 8.0)
        assertOnly(SignalQuality.disturbed(window, rate, pattern), 5.0, 8.0, length = 12.0)
    }

    @Test fun `ranges are sorted, apart and inside the signal`() {
        val x = muscle(muscle(ecg(), 0.0, 3.0), 50.0, 60.0)
        val marked = analyse(x)
        assertTrue(marked.size >= 2, "$marked")
        assertTrue(marked.all { it.first >= 0 && it.last < x.size && !it.isEmpty() }, "$marked")
        assertTrue(marked.zipWithNext().all { (a, b) -> a.last + 1 < b.first }, "$marked")
    }
}
