package ekg.core

import kotlin.test.*

class SimulatorTest {
    @Test fun `gleicher Startwert ergibt gleiche Daten`() {
        val a = EcgSimulator(seed = 7).next(2000)
        val b = EcgSimulator(seed = 7).next(2000)
        assertContentEquals(a, b)
    }

    @Test fun `anderer Startwert ergibt andere Daten`() {
        assertFalse(EcgSimulator(seed = 1).next(2000).contentEquals(EcgSimulator(seed = 2).next(2000)))
    }

    @Test fun `Stuecke ergeben dieselbe Folge wie ein grosses Stueck`() {
        val ganz = EcgSimulator(seed = 3).next(1000)
        val s = EcgSimulator(seed = 3)
        val teile = s.next(333) + s.next(333) + s.next(334)
        assertContentEquals(ganz, teile)
    }

    @Test fun `Schlagzahl passt zur Herzfrequenz`() {
        val bpm = 72
        val sim = EcgSimulator(seed = 5, bpm = bpm, noiseUv = 10.0, bpmVariation = 0.0)
        val x = sim.next(130 * 60)
        val thr = 600
        var peaks = 0; var i = 1
        while (i < x.size - 1) {
            if (x[i] > thr && x[i] >= x[i - 1] && x[i] > x[i + 1]) { peaks++; i += 30 } else i++
        }
        assertTrue(peaks in (bpm - 2)..(bpm + 2), "Spitzen: $peaks")
    }

    @Test fun `R-Zacke im Bereich eines Brustgurts`() {
        val x = EcgSimulator(seed = 9).next(130 * 10)
        val max = x.max().toInt(); val min = x.min().toInt()
        assertTrue(max in 800..2500, "max $max")
        assertTrue(min > -1500, "min $min")
    }

    @Test fun `Aussetzer ueberspringt Werte statt sie zu erfinden`() {
        val s = EcgSimulator(seed = 4)
        s.next(100)
        s.skip(500)
        assertEquals(600L, s.position)
        val ref = EcgSimulator(seed = 4); ref.next(600)
        assertContentEquals(ref.next(50), s.next(50))
    }
}
