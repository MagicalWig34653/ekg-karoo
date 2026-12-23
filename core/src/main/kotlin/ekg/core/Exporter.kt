package ekg.core

import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

class ExportException(msg: String, cause: Throwable? = null) : Exception(msg, cause)

class ExportResult(val edf: File, val csv: File, val events: File, val checksums: File)

fun MarkerSource.label() = when (this) {
    MarkerSource.LAP_BUTTON -> "Rundentaste"
    MarkerSource.FIELD_TAP -> "Feldtaste"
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

    fun wasExported(journal: File) = File(journal.path + ".exported").exists()

    fun export(journal: File, outDir: File, baseName: String): ExportResult {
        val c = try { JournalReader.read(journal) } catch (e: JournalException) { throw ExportException("Datei nicht lesbar: ${e.message}", e) }
        if (c.status != JournalStatus.COMPLETE) throw ExportException("Aufzeichnung nicht abgeschlossen (${c.status}); erst retten")
        val rate = c.sampleRateHz
        val total = c.samples.maxOfOrNull { it.firstIndex + it.values.size } ?: 0L
        if (total == 0L) throw ExportException("Aufzeichnung ist leer")
        val records = ((total + rate - 1) / rate).toInt()
        val padded = records.toLong() * rate

        // Lücken (Indexbereiche) inkl. Anfang und Auffüllung am Ende
        val first = c.samples.minOf { it.firstIndex }
        val gaps = ArrayList<GapInfo>()
        if (first > 0) gaps += GapInfo(0, first)
        gaps += c.gaps
        if (padded > total) gaps += GapInfo(total, padded)

        val digital = ShortArray(padded.toInt()) { GAP_VALUE }
        for (b in c.samples) b.values.forEachIndexed { i, v ->
            digital[(b.firstIndex + i).toInt()] = if (v == GAP_VALUE) (GAP_VALUE + 1).toShort() else v
        }

        outDir.mkdirs()
        val names = listOf("$baseName.edf", "$baseName.csv", "$baseName.ereignisse.csv", "$baseName.sha256")
        val tmps = names.map { File(outDir, "$it.tmp") }
        val finals = names.map { File(outDir, it) }
        val moved = ArrayList<File>()
        try {
            tmps[0].writeBytes(edf(c, rate, records, digital, gaps))
            tmps[1].bufferedWriter().use { w -> csv(w, c, rate) }
            tmps[2].bufferedWriter().use { w -> events(w, c, rate, gaps) }
            val sums = (0..2).joinToString("") { "${sha256(tmps[it])}  ${names[it]}\n" }
            tmps[3].writeText(sums)
            for (i in 0..3) {
                Files.move(tmps[i].toPath(), finals[i].toPath(), StandardCopyOption.REPLACE_EXISTING)
                moved += finals[i]
            }
            File(journal.path + ".exported").writeText("${Instant.now()}\n${outDir.path}/$baseName\n")
        } catch (e: IOException) {
            moved.forEach { it.delete() }
            tmps.forEach { it.delete() }
            throw ExportException("Export gescheitert: ${e.message}", e)
        }
        return ExportResult(finals[0], finals[1], finals[2], finals[3])
    }

    /** In pieces: the CSV of a day's ride does not fit into the memory of the Karoo. */
    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** `index / rate` in seconds with six decimals. By hand: a long ride has millions of lines and String.format is slow. */
    internal fun t6(index: Long, rate: Int): String {
        val micros = (index * 1_000_000 + rate / 2) / rate
        return "${micros / 1_000_000}.${(micros % 1_000_000).toString().padStart(6, '0')}"
    }

    private fun csv(w: BufferedWriter, c: JournalContents, rate: Int) {
        w.write("index,t_s,uv\n")
        for (b in c.samples) b.values.forEachIndexed { i, v ->
            val idx = b.firstIndex + i
            w.write("$idx,${t6(idx, rate)},$v\n")
        }
    }

    private fun events(w: BufferedWriter, c: JournalContents, rate: Int, gaps: List<GapInfo>) {
        w.write("art,index,t_s,dauer_s,detail\n")
        data class Ev(val idx: Long, val line: String)
        val evs = ArrayList<Ev>()
        c.markers.forEach { evs += Ev(it.sampleIndex, "marker,${it.sampleIndex},${t6(it.sampleIndex, rate)},,${it.source.label()}") }
        gaps.forEach { evs += Ev(it.afterIndex, "luecke,${it.afterIndex},${t6(it.afterIndex, rate)},${t6(it.nextIndex - it.afterIndex, rate)},fehlende Werte") }
        evs.sortedBy { it.idx }.forEach { w.write(it.line + "\n") }
    }

    private fun pad(s: String, n: Int): ByteArray {
        require(s.length <= n) { "Feld zu lang: $s" }
        return (s + " ".repeat(n - s.length)).toByteArray(Charsets.US_ASCII)
    }

    private fun tal(onset: Double, dur: Double?, text: String?): ByteArray {
        val sb = StringBuilder()
        sb.append(String.format(Locale.ROOT, "+%.6f", onset))
        if (dur != null) sb.append('\u0015').append(String.format(Locale.ROOT, "%.6f", dur))
        sb.append('\u0014')
        if (text != null) sb.append(text).append('\u0014')
        sb.append('\u0000')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun edf(c: JournalContents, rate: Int, records: Int, digital: ShortArray, gaps: List<GapInfo>): ByteArray {
        val start = Instant.ofEpochMilli(c.startEpochMs).atOffset(ZoneOffset.UTC)
        // Anmerkungen je Datensatz
        val perRecord = Array(records) { ArrayList<ByteArray>() }
        for (r in 0 until records) perRecord[r] += "+$r\u0014\u0014\u0000".toByteArray(Charsets.UTF_8) // Zeitmarke des Datensatzes
        fun recOf(idx: Long) = minOf(records - 1, (idx / rate).toInt())
        c.markers.forEach { perRecord[recOf(it.sampleIndex)] += tal(it.sampleIndex.toDouble() / rate, null, "Marker (${it.source.label()})") }
        gaps.forEach { perRecord[recOf(it.afterIndex)] += tal(it.afterIndex.toDouble() / rate, (it.nextIndex - it.afterIndex).toDouble() / rate, "Luecke") }
        val annBytes = perRecord.map { l -> l.sumOf { it.size } }.max()
        val annSpr = (annBytes + 1) / 2

        val ns = 2
        val hdr = ByteBuffer.allocate(256 * (ns + 1))
        fun put(s: String, n: Int) = hdr.put(pad(s, n))
        put("0", 8)
        put("X X X X", 80)
        put("Startdate ${"%02d".format(start.dayOfMonth)}-${MONTHS[start.monthValue - 1]}-${start.year} X X Karoo-EKG", 80)
        put("%02d.%02d.%02d".format(start.dayOfMonth, start.monthValue, start.year % 100), 8)
        put("%02d.%02d.%02d".format(start.hour, start.minute, start.second), 8)
        put((256 * (ns + 1)).toString(), 8)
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
        check(hdr.position() == hdr.capacity())

        val out = ByteBuffer.allocate(hdr.capacity() + records * (rate + annSpr) * 2).order(ByteOrder.LITTLE_ENDIAN)
        out.put(hdr.array())
        for (r in 0 until records) {
            for (i in 0 until rate) out.putShort(digital[r * rate + i])
            var n = 0
            perRecord[r].forEach { out.put(it); n += it.size }
            repeat(annSpr * 2 - n) { out.put(0) }
        }
        return out.array()
    }
}
