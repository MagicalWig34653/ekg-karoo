package ekg.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.*

/** All signals are invented: beats at times the test chooses, so what is in the trace is known exactly. */
class ReviewSpotsTest {
    private val rate = 130

    /** A trace with a beat at each of [beats] (seconds): P, QRS and T wave, slight drift and noise. */
    private fun trace(beats: List<Double>, seconds: Double = beats.last() + 1, amplitude: Double = 1200.0): ShortArray {
        val r = Random(7)
        val out = DoubleArray((seconds * rate).toInt()) { 60 * sin(2 * PI * 0.25 * it / rate) + r.nextDouble(-15.0, 15.0) }
        for (b in beats) for (i in ((b - 0.5) * rate).toInt()..((b + 0.6) * rate).toInt()) {
            if (i !in out.indices) continue
            val t = i.toDouble() / rate - b
            fun g(mu: Double, amp: Double, sigma: Double) = amp * exp(-0.5 * ((t - mu) / sigma).let { it * it })
            out[i] += g(-0.2, 120.0, 0.025) + g(-0.04, -150.0, 0.01) + g(0.0, amplitude, 0.01) +
                g(0.04, -250.0, 0.012) + g(0.25, 300.0, 0.045)
        }
        return ShortArray(out.size) { out[it].roundToInt().toShort() }
    }

    /** Beat times from intervals in seconds. */
    private fun times(intervals: List<Double>) = intervals.runningFold(0.5, Double::plus)
    private fun steady(count: Int, rr: Double = 0.9) = List(count) { rr }

    private fun find(x: ShortArray, excluded: List<IntRange> = emptyList()) = ReviewSpots.find(x, rate, excluded)
    private fun ReviewSpot.seconds() = start.toDouble() / rate..end.toDouble() / rate

    private fun assertOne(spots: List<ReviewSpot>, kind: SpotKind, at: Double) {
        assertEquals(listOf(kind), spots.map { it.kind }, spots.toString())
        assertTrue(at in spots[0].seconds().let { it.start - 1.0..it.endInclusive + 1.0 }, "at $at: ${spots[0].seconds()}")
    }

    @Test fun `every beat is found once, at any pulse and upside down`() {
        for (rr in listOf(1.4, 0.9, 0.5, 0.35)) for (sign in listOf(1, -1)) {
            val beats = times(steady(60, rr))
            val x = trace(beats).let { t -> ShortArray(t.size) { (t[it] * sign).toShort() } }
            val found = ReviewSpots.beats(x, rate)
            assertEquals(beats.size, found.size, "rr $rr sign $sign")
            for ((b, i) in beats.zip(found.toList())) assertTrue(abs(i.toDouble() / rate - b) < 0.06, "rr $rr beat $b at $i")
        }
    }

    @Test fun `smaller beats after large ones are still found`() {
        val beats = times(steady(60))
        val x = trace(beats)
        for (i in x.size / 2 until x.size) x[i] = (x[i] * 0.4).roundToInt().toShort()
        assertEquals(beats.size, ReviewSpots.beats(x, rate).size)
    }

    @Test fun `a regular trace has no spot`() {
        for (rr in listOf(1.5, 0.9, 0.5, 0.36)) assertEquals(emptyList(), find(trace(times(steady(120, rr)))), "rr $rr")
    }

    @Test fun `a slowly changing pulse has no spot`() {
        val intervals = List(200) { 0.9 - 0.45 * it / 200 } // 67 to 133 per minute within two and a half minutes
        assertEquals(emptyList(), find(trace(times(intervals))))
    }

    @Test fun `a beat earlier than expected`() {
        val beats = times(steady(20) + 0.55 + 1.25 + steady(20))
        assertOne(find(trace(beats)), SpotKind.EARLY_BEAT, beats[21])
    }

    @Test fun `an early beat spot covers the short interval, so that there is something to mark`() {
        val beats = times(steady(20) + 0.55 + 1.25 + steady(20))
        val spot = find(trace(beats)).single()
        assertEquals(beats[20], spot.seconds().start, 0.06)
        assertEquals(beats[21], spot.seconds().endInclusive, 0.06)
    }

    @Test fun `several early beats close together are one spot`() {
        val beats = times(steady(20) + 0.55 + 1.25 + steady(3) + 0.55 + 1.25 + steady(20))
        val spots = find(trace(beats))
        assertEquals(listOf(SpotKind.EARLY_BEAT), spots.map { it.kind }, spots.toString())
        assertEquals(2, spots[0].count)
    }

    @Test fun `a pause of more than two seconds`() {
        val beats = times(steady(20) + 2.6 + steady(20))
        assertOne(find(trace(beats)), SpotKind.LONG_PAUSE, beats[20] + 1.3)
    }

    @Test fun `small waves inside a long pause do not count as beats`() {
        val beats = times(steady(20) + 5.0 + steady(20))
        val x = trace(beats)
        for (k in 1..4) { // P waves without a beat behind them
            val at = beats[20] + 0.9 * k
            for (i in ((at - 0.1) * rate).toInt()..((at + 0.1) * rate).toInt()) {
                val t = i.toDouble() / rate - at
                x[i] = (x[i] + 220 * exp(-0.5 * (t / 0.025) * (t / 0.025))).roundToInt().toShort()
            }
        }
        assertOne(find(x), SpotKind.LONG_PAUSE, beats[20] + 2.5)
    }

    @Test fun `early beats in a row of alternating intervals are still found`() {
        val beats = times(steady(20) + List(6) { listOf(0.55, 1.25) }.flatten() + steady(20))
        val spots = find(trace(beats)).filter { it.kind == SpotKind.EARLY_BEAT }
        assertEquals(6, spots.sumOf { it.count }, find(trace(beats)).toString())
    }

    @Test fun `half a minute of strongly varying intervals`() {
        val r = Random(4)
        val beats = times(steady(30) + List(60) { r.nextDouble(0.5, 1.1) } + steady(30))
        val spots = find(trace(beats)).filter { it.kind == SpotKind.IRREGULAR }
        assertEquals(1, spots.size, find(trace(beats)).toString())
        val (from, to) = spots[0].seconds().let { it.start to it.endInclusive }
        assertTrue(from in beats[30] - 15..beats[30] + 15 && to in beats[90] - 15..beats[90] + 15, "$from..$to")
    }

    @Test fun `ten seconds of varying intervals are too short to be called irregular`() {
        val r = Random(4)
        val beats = times(steady(30) + List(12) { r.nextDouble(0.5, 1.1) } + steady(30))
        assertTrue(find(trace(beats)).none { it.kind == SpotKind.IRREGULAR })
    }

    @Test fun `a sudden jump of the pulse, up and down`() {
        val beats = times(steady(30, 0.9) + steady(60, 0.5) + steady(30, 0.9)) // 67 to 120 and back
        val spots = find(trace(beats)).filter { it.kind == SpotKind.PULSE_JUMP }
        assertEquals(2, spots.size, find(trace(beats)).toString())
        assertTrue(abs(spots[0].seconds().start - beats[30]) < 5, spots.toString())
        assertTrue(abs(spots[1].seconds().start - beats[90]) < 5, spots.toString())
    }

    @Test fun `nothing inside a disturbed stretch gives a spot`() {
        val r = Random(4)
        val wild = times(steady(20) + 0.45 + 2.8 + List(50) { r.nextDouble(0.35, 1.3) } + steady(20))
        val x = trace(wild)
        assertTrue(find(x).isNotEmpty(), "without the exclusion there would be spots")
        val disturbed = listOf(((wild[19]) * rate).toInt()..(wild[73] * rate).toInt())
        assertEquals(emptyList(), find(x, disturbed))
    }

    @Test fun `a gap of the recording is neither a pause nor a jump`() {
        val x = trace(times(steady(60)))
        for (i in 20 * rate until 30 * rate) x[i] = JournalContents.MISSING
        assertEquals(emptyList(), find(x))
    }

    // the disturbances of the signal check, put into the trace: none of them may raise a spot

    private fun sec(s: Double) = (s * rate).toInt()
    private fun quiet() = trace(times(steady(80)))
    private fun ShortArray.change(from: Double, to: Double, f: (Int, Int) -> Int): ShortArray {
        for (i in sec(from) until sec(to)) this[i] = f(i, this[i].toInt()).coerceIn(-32767, 32767).toShort()
        return this
    }

    private fun assertNothing(x: ShortArray) {
        val result = ReviewSpots.analyse(x, rate)
        assertTrue(result.searched)
        assertEquals(emptyList(), result.spots)
    }

    @Test fun `muscle noise, long or short, raises no spot`() {
        for (to in listOf(27.0, 21.5)) {
            val r = Random(5)
            assertNothing(quiet().change(20.0, to) { _, v -> v + r.nextInt(-700, 701) })
        }
    }

    @Test fun `lost contact, long or short, is no pause`() {
        for (to in listOf(36.0, 32.5)) assertNothing(quiet().change(30.0, to) { _, _ -> 0 })
    }

    @Test fun `an overdriven signal raises no spot`() =
        assertNothing(quiet().change(40.0, 44.0) { i, _ -> if (i / 40 % 2 == 0) 32767 else -32767 })

    @Test fun `jolts of the strap raise no spot`() {
        val r = Random(9)
        var level = 0
        assertNothing(quiet().change(15.0, 22.0) { i, v -> if (i % 17 == 0) level = r.nextInt(-2500, 2501); v + level })
    }

    @Test fun `a single jolt between two beats is no early beat`() {
        val beats = times(steady(80))
        for (at in listOf(beats[25] + 0.35, beats[40] + 0.5)) {
            assertNothing(trace(beats).change(at, at + 0.08) { _, v -> v + 1800 })
        }
    }

    @Test fun `the unreadable stretches are reported`() {
        val result = ReviewSpots.analyse(quiet().change(30.0, 36.0) { _, _ -> 0 }, rate)
        assertTrue(result.unreadable.any { sec(33.0) in it }, result.unreadable.toString())
        assertTrue(result.unreadable.none { sec(10.0) in it || sec(50.0) in it }, result.unreadable.toString())
    }

    @Test fun `a real pause and a real early beat survive the signal check`() {
        val beats = times(steady(30) + 4.5 + steady(30) + 0.55 + 1.25 + steady(30))
        val result = ReviewSpots.analyse(trace(beats), rate)
        assertEquals(listOf(SpotKind.LONG_PAUSE, SpotKind.EARLY_BEAT), result.spots.map { it.kind }, result.toString())
    }

    @Test fun `what the app already shows as poor signal is not searched either`() {
        val beats = times(steady(30) + 0.55 + 1.25 + steady(30))
        val at = sec(beats[31])
        val result = ReviewSpots.analyse(trace(beats), rate, listOf(at - rate..at + rate))
        assertTrue(result.searched)
        assertEquals(emptyList(), result.spots)
        assertTrue(result.unreadable.any { at in it }, result.unreadable.toString())
    }

    @Test fun `without a quiet stretch nothing is searched, and it says so`() {
        val r = Random(3)
        for (x in listOf(ShortArray(0), ShortArray(60 * rate), ShortArray(60 * rate) { r.nextInt(-800, 801).toShort() })) {
            val result = ReviewSpots.analyse(x, rate)
            assertFalse(result.searched)
            assertEquals(emptyList(), result.spots)
        }
    }

    @Test fun `empty, short, flat and pure noise give nothing and do not fail`() {
        val r = Random(3)
        assertEquals(emptyList(), find(ShortArray(0)))
        assertEquals(emptyList(), find(ShortArray(3) { 5 }))
        assertEquals(emptyList(), find(ShortArray(60 * rate)))
        assertEquals(emptyList(), find(ShortArray(60 * rate) { r.nextInt(-800, 801).toShort() }, listOf(0 until 60 * rate)))
    }

    @Test fun `spots are in the order of the recording and inside it`() {
        val beats = times(steady(20) + 2.6 + steady(20) + 0.55 + 1.25 + steady(20))
        val x = trace(beats)
        val spots = find(x)
        assertEquals(listOf(SpotKind.LONG_PAUSE, SpotKind.EARLY_BEAT), spots.map { it.kind }, spots.toString())
        assertTrue(spots.all { it.start >= 0 && it.end <= x.size && it.start <= it.end })
    }

    /**
     * The sample recording of the apps has no beat that is clearly early in its first minute. The iPhone UI test cuts
     * 0.3 s out of a pause between two beats, which makes the next one early.
     */
    @Test fun `the MIT-BIH sample with a piece cut out has one early beat`() {
        val x = MitBihSource().next(25 * 130)
        assertEquals(emptyList(), ReviewSpots.analyse(x, 130).spots)
        val spots = ReviewSpots.analyse(x.copyOfRange(0, 1450) + x.copyOfRange(1490, x.size), 130).spots
        assertEquals(listOf(SpotKind.EARLY_BEAT), spots.map { it.kind }, spots.toString())
        // where it is: from the beat before the cut to the one that now comes too early
        assertTrue(abs(spots[0].start - 1395) <= 10 && abs(spots[0].end - 1466) <= 10, spots.toString())
    }
}
