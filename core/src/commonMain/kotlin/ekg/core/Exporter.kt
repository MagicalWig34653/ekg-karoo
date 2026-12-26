package ekg.core

import kotlin.time.Clock

class ExportException(msg: String, cause: Throwable? = null) : Exception(msg, cause)

class ExportResult(val edf: PlatformFile, val csv: PlatformFile, val events: PlatformFile, val checksums: PlatformFile)

/** [tapLabel]: what the app calls its own marker key; the default is the key of the Karoo data field. */
fun MarkerSource.label(tapLabel: String = "Feldtaste") = when (this) {
    MarkerSource.LAP_BUTTON -> "Rundentaste"
    MarkerSource.FIELD_TAP -> tapLabel
    MarkerSource.CONTROLLER_BUTTON -> "Controller-Taste"
}

/**
 * Erzeugt aus einem abgeschlossenen Journal: `<name>.edf` (EDF+C), `<name>.csv`, `<name>.ereignisse.csv`
 * und `<name>.sha256` (Format wie `sha256sum`). Alles oder nichts: erst Dateien mit Endung .tmp, dann Umbenennen.
 *
 * EDF+: Eine Datei kennt keine echten Lücken (EDF+C). Fehlende Werte stehen als Digitalwert −32768 und sind
 * zusätzlich als Anmerkung „Luecke“ mit Beginn und Dauer eingetragen; ein echter Messwert −32768 wird zu −32767.
 * Die CSV enthält dagegen nur echte Werte (Lücke = Indexsprung). Zeiten in UTC.
 */
object Exporter {
    private val MONTHS = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    private const val GAP_VALUE = Short.MIN_VALUE

    /** Dateiname ohne Endung: Zeitstempel (Ortszeit, `yyyy-MM-dd_HHmm`) und woher die Werte kommen. */
    fun baseName(localStamp: String, strap: String?) = localStamp + when (Origin.of(strap)) {
        Origin.REAL -> "_H10"
        Origin.SAMPLE -> "_Beispiel"
        Origin.UNKNOWN -> "_Unbekannt"
    }

    fun wasExported(journal: PlatformFile) = journal.sibling(".exported").isPresent

    @Throws(ExportException::class)
    fun export(
        journal: PlatformFile, outDir: PlatformFile, baseName: String,
        // the recording device in the EDF header (no spaces, EDF+ subfield) and the name of its marker key
        device: String = "Karoo-EKG", tapLabel: String = "Feldtaste",
    ): ExportResult {
        val c = try { JournalReader.read(journal) } catch (e: Exception) { throw ExportException("Datei nicht lesbar: ${e.message}", e) }
        if (c.status != JournalStatus.COMPLETE) throw ExportException("Aufzeichnung nicht abgeschlossen (${c.status}); erst retten")
        val rate = c.sampleRateHz
        val total = c.samples.maxOfOrNull { it.firstIndex + it.values.size } ?: 0L
        if (total == 0L) throw ExportException("Aufzeichnung ist leer")
        val records = ((total + rate - 1) / rate).toInt()
        val padded = records.toLong() * rate

        // Lücken (Indexbereiche) inkl. Anfang und Auffüllung am Ende
        val first = c.samples.minOf { it.firstIndex }
        val gaps = ArrayList<GapInfo>()
        if (first > 0 && c.gaps.firstOrNull()?.afterIndex != 0L) gaps += GapInfo(0, first) // too short for the list, still marked
        gaps += c.gaps
        if (padded > total) gaps += GapInfo(total, padded)

        val digital = ShortArray(padded.toInt()) { GAP_VALUE }
        for (b in c.samples) b.values.forEachIndexed { i, v ->
            digital[(b.firstIndex + i).toInt()] = if (v == GAP_VALUE) (GAP_VALUE + 1).toShort() else v
        }

        val names = listOf("$baseName.edf", "$baseName.csv", "$baseName.ereignisse.csv", "$baseName.sha256")
        val tmps = names.map { outDir.child("$it.tmp") }
        val finals = names.map { outDir.child(it) }
        val moved = ArrayList<PlatformFile>()
        try {
            outDir.makeDirs()
            tmps[0].writeAll(edf(c, rate, records, digital, gaps, device, tapLabel))
            tmps[1].writeAll(csv(c, rate).encodeToByteArray())
            tmps[2].writeAll(events(c, rate, gaps, tapLabel).encodeToByteArray())
            val sums = (0..2).joinToString("") { "${sha256Hex(tmps[it].readAll())}  ${names[it]}\n" }
            tmps[3].writeAll(sums.encodeToByteArray())
            for (i in 0..3) {
                tmps[i].moveTo(finals[i])
                moved += finals[i]
            }
            journal.sibling(".exported").writeAll("${Clock.System.now()}\n${outDir.pathString}/$baseName\n".encodeToByteArray())
        } catch (e: IOException) {
            moved.forEach { it.remove() }
            tmps.forEach { it.remove() }
            throw ExportException("Export gescheitert: ${e.message}", e)
        }
        return ExportResult(finals[0], finals[1], finals[2], finals[3])
    }

    /** `index / rate` in Sekunden mit sechs Nachkommastellen, kaufmännisch gerundet, immer mit Punkt. */
    private fun t6(index: Long, rate: Int): String {
        val micro = (index * 2_000_000 + rate) / (2L * rate)
        return "${micro / 1_000_000}.${(micro % 1_000_000).toString().padStart(6, '0')}"
    }

    private fun csv(c: JournalContents, rate: Int) = buildString {
        append("index,t_s,uv\n")
        for (b in c.samples) b.values.forEachIndexed { i, v ->
            val idx = b.firstIndex + i
            append(idx).append(',').append(t6(idx, rate)).append(',').append(v.toInt()).append('\n')
        }
    }

    private fun events(c: JournalContents, rate: Int, gaps: List<GapInfo>, tapLabel: String): String {
        class Ev(val idx: Long, val line: String)
        val evs = ArrayList<Ev>()
        c.markers.forEach { evs += Ev(it.sampleIndex, "marker,${it.sampleIndex},${t6(it.sampleIndex, rate)},,${it.source.label(tapLabel)}") }
        gaps.forEach { evs += Ev(it.afterIndex, "luecke,${it.afterIndex},${t6(it.afterIndex, rate)},${t6(it.nextIndex - it.afterIndex, rate)},fehlende Werte") }
        return "art,index,t_s,dauer_s,detail\n" + evs.sortedBy { it.idx }.joinToString("") { it.line + "\n" }
    }

    private fun pad(s: String, n: Int): ByteArray {
        require(s.length <= n) { "Feld zu lang: $s" }
        return (s + " ".repeat(n - s.length)).encodeToByteArray()
    }

    /** Zeitstempel-Anmerkung (TAL); Zeiten in Abtastwerten. */
    private fun tal(onset: Long, dur: Long?, rate: Int, text: String): ByteArray {
        val d = if (dur != null) "\u0015" + t6(dur, rate) else ""
        return "+${t6(onset, rate)}$d\u0014$text\u0014\u0000".encodeToByteArray()
    }

    private fun edf(
        c: JournalContents, rate: Int, records: Int, digital: ShortArray, gaps: List<GapInfo>, device: String, tapLabel: String,
    ): ByteArray {
        val start = UtcTime(c.startEpochMs)
        // Anmerkungen je Datensatz
        val perRecord = Array(records) { ArrayList<ByteArray>() }
        for (r in 0 until records) perRecord[r] += "+$r\u0014\u0014\u0000".encodeToByteArray() // Zeitmarke des Datensatzes
        fun recOf(idx: Long) = minOf(records - 1, (idx / rate).toInt())
        c.markers.forEach { perRecord[recOf(it.sampleIndex)] += tal(it.sampleIndex, null, rate, "Marker (${it.source.label(tapLabel)})") }
        gaps.forEach { perRecord[recOf(it.afterIndex)] += tal(it.afterIndex, it.nextIndex - it.afterIndex, rate, "Luecke") }
        val annBytes = perRecord.maxOf { l -> l.sumOf { it.size } }
        val annSpr = (annBytes + 1) / 2

        val ns = 2
        val headerSize = 256 * (ns + 1)
        val out = ByteWriter(headerSize + records * (rate + annSpr) * 2)
        fun put(s: String, n: Int) = out.put(pad(s, n))
        put("0", 8)
        put("X X X X", 80)
        put("Startdate ${start.day.pad()}-${MONTHS[start.month - 1]}-${start.year} X X $device", 80)
        put("${start.day.pad()}.${start.month.pad()}.${(start.year % 100).pad()}", 8)
        put("${start.hour.pad()}.${start.minute.pad()}.${start.second.pad()}", 8)
        put(headerSize.toString(), 8)
        put("EDF+C", 44)
        put(records.toString(), 8)
        put("1", 8)
        put(ns.toString(), 4)
        // je Feld alle Signale hintereinander
        put("ECG", 16); put("EDF Annotations", 16)
        put("Brustgurt", 80); put("", 80)
        put("uV", 8); put("", 8)
        put("-32768", 8); put("-1", 8)
        put("32767", 8); put("1", 8)
        put("-32768", 8); put("-32768", 8)
        put("32767", 8); put("32767", 8)
        put("ungefiltert", 80); put("", 80)
        put(rate.toString(), 8); put(annSpr.toString(), 8)
        put("", 32); put("", 32)
        check(out.position == headerSize)

        for (r in 0 until records) {
            for (i in 0 until rate) out.putShortLE(digital[r * rate + i].toInt())
            var n = 0
            perRecord[r].forEach { out.put(it); n += it.size }
            repeat(annSpr * 2 - n) { out.put(0) }
        }
        return out.bytes
    }
}
