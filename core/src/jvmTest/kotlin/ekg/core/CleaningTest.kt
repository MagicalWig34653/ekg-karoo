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
}
