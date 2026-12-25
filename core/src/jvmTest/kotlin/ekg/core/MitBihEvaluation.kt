package ekg.core

import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.*

/**
 * How well the search does on the MIT-BIH Arrhythmia Database (PhysioNet, ODC-By 1.0; not part of this repository).
 * Runs only with MITDB_DIR pointing at the .hea, .dat and .atr files and writes the report to MITDB_REPORT.
 * The records are split as usual (de Chazal 2004): thresholds may be tuned on DS1 only, DS2 is the honest figure.
 */
class MitBihEvaluation {
    private val ds1 = "101 106 108 109 112 114 115 116 118 119 122 124 201 203 205 207 208 209 215 220 223 230".split(" ")
    private val ds2 = "100 103 105 111 113 117 121 123 200 202 210 212 213 214 219 221 222 228 231 232 233 234".split(" ")
    private val rate = 130

    private class Record(val name: String, val values: ShortArray, val beats: IntArray, val premature: IntArray, val afib: BooleanArray)

    private fun load(dir: File, name: String): Record {
        val header = dir.resolve("$name.hea").readLines()
        val (_, _, fs, count) = header[0].split(" ")
        check(fs == "360")
        val spec = header[1].split(" ")
        check(spec[1] == "212")
        val gain = spec[2].substringBefore("/").substringBefore("(").toDouble()
        val zero = spec[4].toInt()
        val bytes = dir.resolve("$name.dat").readBytes()
        // format 212: two 12 bit values in three bytes, the two channels alternate; the first one is read
        val raw = DoubleArray(count.toInt()) {
            val low = bytes[3 * it].toInt() and 0xFF
            var v = low or ((bytes[3 * it + 1].toInt() and 0x0F) shl 8)
            if (v > 2047) v -= 4096
            (v - zero) * 1000.0 / gain
        }
        val values = ShortArray((raw.size * rate.toLong() / 360).toInt()) { i ->
            val at = i * 360.0 / rate
            fun smooth(k: Int) = (raw[maxOf(0, k - 1)] + raw[k] + raw[minOf(raw.size - 1, k + 1)]) / 3
            val k = at.toInt()
            (smooth(k) + (smooth(minOf(raw.size - 1, k + 1)) - smooth(k)) * (at - k)).roundToInt().toShort()
        }

        val atr = dir.resolve("$name.atr").readBytes()
        fun word(i: Int) = (atr[i].toInt() and 0xFF) or ((atr[i + 1].toInt() and 0xFF) shl 8)
        val beatCodes = setOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 25, 34, 35, 38, 41)
        val prematureCodes = setOf(4, 5, 7, 8, 9) // a, V, J, A, S
        val beats = ArrayList<Int>()
        val premature = ArrayList<Int>()
        val afib = BooleanArray(values.size)
        var time = 0L
        var i = 0
        var afibFrom = -1
        fun at() = (time * rate / 360).toInt().coerceIn(0, values.size - 1)
        while (i + 1 < atr.size) {
            val w = word(i)
            i += 2
            val type = w shr 10
            val n = w and 0x3FF
            if (w == 0) break
            when (type) {
                59 -> { time += (word(i).toLong() shl 16) + word(i + 2); i += 4 }
                60, 61, 62 -> {}
                63 -> {
                    val text = String(atr, i, n).trimEnd('\u0000')
                    i += n + (n and 1)
                    if (text.startsWith("(")) { // rhythm change
                        if (afibFrom >= 0) { for (k in afibFrom until at()) afib[k] = true; afibFrom = -1 }
                        if (text.startsWith("(AFIB") || text.startsWith("(AFL")) afibFrom = at()
                    }
                }
                else -> {
                    time += n
                    if (type in beatCodes) beats += at()
                    if (type in prematureCodes) premature += at()
                }
            }
        }
        if (afibFrom >= 0) for (k in afibFrom until values.size) afib[k] = true
        return Record(name, values, beats.toIntArray(), premature.toIntArray(), afib)
    }

    private class Count(var truth: Int = 0, var found: Int = 0, var reported: Int = 0, var right: Int = 0) {
        fun add(truthAt: IntArray, reportedAt: IntArray, tolerance: Int) {
            truth += truthAt.size
            reported += reportedAt.size
            found += truthAt.count { near(reportedAt, it, tolerance) }
            right += reportedAt.count { near(truthAt, it, tolerance) }
        }

        private fun near(sorted: IntArray, at: Int, tolerance: Int): Boolean {
            val k = sorted.binarySearch(at - tolerance).let { if (it < 0) -it - 1 else it }
            return k < sorted.size && sorted[k] <= at + tolerance
        }

        private fun percent(a: Int, b: Int) = if (b == 0) "-" else "%.1f %%".format(100.0 * a / b)
        override fun toString() = "found $found/$truth (${percent(found, truth)}), false alarms ${reported - right}/$reported " +
            "(right ${percent(right, reported)})"
    }

    private class Score {
        val early = Count()
        val pause = Count()
        val jump = Count()
        var afibTruth = 0L; var afibFound = 0L; var irregularTotal = 0L; var irregularRight = 0L
        var spots = 0; var hours = 0.0; var excluded = 0L; var samples = 0L
    }

    private fun evaluate(records: List<Record>, excluded: (Record) -> List<IntRange>): Score {
        val s = Score()
        val tolerance = rate * 15 / 100
        for (r in records) {
            val out = excluded(r)
            val findings = ReviewSpots.findings(r.values, rate, out)
            fun at(kind: SpotKind, pick: (ReviewSpot) -> Int) = findings.filter { it.kind == kind }.map(pick).sorted().toIntArray()
            s.early.add(r.premature, at(SpotKind.EARLY_BEAT) { it.start }, tolerance)
            // the reference for pauses and jumps: the same rule on the annotated beats
            s.pause.add(ReviewSpots.pauses(r.beats, rate).map { it.start }.toIntArray(), at(SpotKind.LONG_PAUSE) { it.start }, tolerance)
            s.jump.add(ReviewSpots.jumps(r.beats, rate).map { it.start }.toIntArray(), at(SpotKind.PULSE_JUMP) { it.start }, 5 * rate)
            val irregular = BooleanArray(r.values.size)
            for (f in findings) if (f.kind == SpotKind.IRREGULAR) for (i in f.start..minOf(f.end, irregular.size - 1)) irregular[i] = true
            for (i in irregular.indices) {
                if (r.afib[i]) { s.afibTruth++; if (irregular[i]) s.afibFound++ }
                if (irregular[i]) { s.irregularTotal++; if (r.afib[i]) s.irregularRight++ }
            }
            s.spots += ReviewSpots.find(r.values, rate, out).size
            s.hours += r.values.size / (3600.0 * rate)
            s.excluded += out.sumOf { (it.last - it.first + 1).toLong() }
            s.samples += r.values.size
        }
        return s
    }

    private fun report(title: String, s: Score) = buildString {
        appendLine("## $title")
        appendLine("early beat (truth: annotated premature beats A a J S V): ${s.early}")
        appendLine("long pause (truth: rule on annotated beats): ${s.pause}")
        appendLine("pulse jump (truth: rule on annotated beats, no annotation exists): ${s.jump}")
        appendLine("irregular (truth: AFIB/AFL seconds): found ${s.afibFound / rate}/${s.afibTruth / rate} s, " +
            "outside AFIB/AFL ${(s.irregularTotal - s.irregularRight) / rate} of ${s.irregularTotal / rate} s reported")
        appendLine("spots per hour: %.1f, excluded as disturbed: %.1f %%".format(s.spots / s.hours, 100.0 * s.excluded / s.samples))
    }

    @Test fun `report against MIT-BIH`() {
        val dir = System.getenv("MITDB_DIR")?.let(::File) ?: return
        val out = StringBuilder()
        for ((split, names) in listOf("DS1 (tuning)" to ds1, "DS2 (held out)" to ds2)) {
            val records = names.map { load(dir, it) }
            val beats = Count()
            for (r in records) beats.add(r.beats, ReviewSpots.beats(r.values, rate), rate * 15 / 100)
            out.appendLine("# $split, ${records.size} records")
            out.appendLine("beats: $beats")
            if (System.getenv("MITDB_DUMP") != null) for (r in records) {
                val disturbed = SignalQuality.pattern(r.values, rate)?.let { SignalQuality.disturbed(r.values, rate, it) } ?: listOf(r.values.indices)
                var afibFrom = -1
                val afib = ArrayList<String>()
                for (i in 0..r.afib.size) {
                    val on = i < r.afib.size && r.afib[i]
                    if (on && afibFrom < 0) afibFrom = i
                    if (!on && afibFrom >= 0) { afib += "$afibFrom-$i"; afibFrom = -1 }
                }
                println("DUMP ${r.name} ${r.values.size}|${ReviewSpots.beats(r.values, rate).joinToString(",")}|" +
                    "${r.beats.joinToString(",")}|${r.premature.joinToString(",")}|" +
                    "${disturbed.joinToString(",") { "${it.first}-${it.last}" }}|${afib.joinToString(",")}")
            }
            out.append(report("without the signal check", evaluate(records) { emptyList() }))
            out.append(report("with the signal check", evaluate(records) { r ->
                SignalQuality.pattern(r.values, rate)?.let { SignalQuality.disturbed(r.values, rate, it) } ?: listOf(r.values.indices)
            }))
        }
        File(System.getenv("MITDB_REPORT") ?: "mitdb-report.txt").writeText(out.toString())
        assertTrue(out.isNotEmpty())
    }
}
