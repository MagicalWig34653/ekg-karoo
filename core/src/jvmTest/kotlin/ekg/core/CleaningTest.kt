package ekg.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.*

/** Synthetic signals only, see [SignalQualityTest]. */
class CleaningTest {
    private val rate = 130
    private val gap = JournalContents.MISSING
    private fun ecg(noise: Double = 15.0) = EcgSimulator(11, rate, 66, noise).next(30 * rate)
    private fun ShortArray.drifting() =
        ShortArray(size) { (this[it] + 900 * sin(2 * PI * 0.35 * it / rate)).roundToInt().toShort() }

    @Test fun `drift is taken out and the beats stay`() {
        val x = ecg()
        val clean = Cleaning.clean(x.drifting(), rate, emptyList())
        // one second stretches sit on the zero line
        for (s in 0 until 30) {
            val part = clean.copyOfRange(s * rate, (s + 1) * rate).sorted()
            assertTrue(abs(part[part.size / 2].toInt()) < 60, "second $s: median ${part[part.size / 2]}")
        }
        val before = x.max().toInt()
        assertTrue(clean.max() > before * 0.75, "R peak ${clean.max()} of $before")
    }

    @Test fun `fine noise gets smaller`() {
        val quiet = ecg(0.0)
        val noisy = ecg(60.0)
        fun rough(v: ShortArray) = (1 until v.size).sumOf { abs(v[it] - v[it - 1]).toDouble() }
        val added = rough(noisy) - rough(quiet)
        val left = rough(Cleaning.clean(noisy, rate, emptyList())) - rough(Cleaning.clean(quiet, rate, emptyList()))
        assertTrue(left < added * 0.6, "$left of $added")
    }

    @Test fun `disturbed stretches are interrupted and nothing is filled in`() {
        val x = ecg()
        for (i in 1000 until 1200) x[i] = gap
        val clean = Cleaning.clean(x, rate, listOf(500 until 700, 3800 until x.size))
        assertEquals(x.size, clean.size)
        for (i in x.indices) {
            val interrupted = i in 500 until 700 || i in 1000 until 1200 || i >= 3800
            assertEquals(interrupted, clean[i] == gap, "sample $i")
        }
    }

    @Test fun `the raw values stay as they are`() {
        val x = ecg().drifting()
        val before = x.copyOf()
        Cleaning.clean(x, rate, listOf(100 until 200))
        assertContentEquals(before, x)
    }

    @Test fun `values next to a gap are not pulled towards it`() {
        val x = ShortArray(rate) { 100 }
        x[60] = gap
        val clean = Cleaning.clean(x, rate, emptyList())
        assertTrue(clean.indices.all { it == 60 || clean[it].toInt() == 0 }, clean.joinToString())
    }

    @Test fun `ranges outside the signal and an empty signal are fine`() {
        assertEquals(0, Cleaning.clean(ShortArray(0), rate, emptyList()).size)
        assertTrue(Cleaning.clean(ShortArray(10), rate, listOf(-5 until 100)).all { it == gap })
    }

    @Test fun `full scale values do not overflow`() {
        val r = Random(1)
        val x = ShortArray(rate * 5) { if (r.nextBoolean()) 32767 else -32767 }
        assertTrue(Cleaning.clean(x, rate, emptyList()).none { it == gap })
    }

    @Test fun `the view brings beats, disturbed stretches and the cleaned copy together`() {
        val x = ecg()
        val r = Random(5)
        for (i in 10 * rate until 14 * rate) x[i] = (x[i] + r.nextInt(-700, 701)).toShort()
        val view = assertNotNull(Cleaning.view(x, rate))
        assertTrue(view.disturbed.any { 12 * rate in it }, "${view.disturbed}")
        assertTrue(view.disturbed.all { range -> range.all { view.values[it] == gap } })
        assertTrue(view.beats.none { b -> view.disturbed.any { b in it } }, "a beat inside a disturbed stretch")
        // 66 bpm, 26 readable seconds
        assertTrue(view.beats.size in 24..30, "${view.beats.size} beats")
        for (b in view.beats) assertTrue(x[b] > 700, "beat $b is not on an R peak: ${x[b]}")
    }

    @Test fun `no view without a quiet stretch to learn from`() {
        val r = Random(3)
        assertNull(Cleaning.view(ShortArray(30 * rate) { r.nextInt(-900, 901).toShort() }, rate))
    }

    @Test fun `a short window works with the pattern learned before`() {
        val x = ecg()
        val short = x.copyOfRange(0, 3 * rate)
        assertNull(Cleaning.view(short, rate))
        val view = assertNotNull(Cleaning.view(short, rate, assertNotNull(Cleaning.view(x, rate)).pattern))
        assertTrue(view.beats.size in 2..4, "${view.beats}")
    }

    @Test fun `the simulator can shake the strap now and then`() {
        val x = EcgSimulator(11, rate, 66, shaken = true).next(40 * rate)
        val view = assertNotNull(Cleaning.view(x, rate))
        fun share(from: Int, to: Int) =
            (from * rate until to * rate).count { i -> view.disturbed.any { i in it } }.toDouble() / ((to - from) * rate)
        assertTrue(share(13, 16) > 0.9 && share(33, 36) > 0.9, "${view.disturbed}")
        assertTrue(share(1, 10) < 0.02 && share(19, 30) < 0.02, "${view.disturbed}")
    }
}
