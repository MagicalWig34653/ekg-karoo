package ekg.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.test.*

/** Eigener, unabhängiger EDF+-Leser nur für den Test. */
private class Edf(val bytes: ByteArray) {
    fun txt(off: Int, len: Int) = String(bytes, off, len, Charsets.US_ASCII)
    val version = txt(0, 8).trim()
    val patient = txt(8, 80).trim()
    val recording = txt(88, 80).trim()
    val startDate = txt(168, 8)
    val startTime = txt(176, 8)
    val headerBytes = txt(184, 8).trim().toInt()
    val reserved = txt(192, 44).trim()
    val records = txt(236, 8).trim().toInt()
    val recDuration = txt(244, 8).trim().toDouble()
    val ns = txt(252, 4).trim().toInt()
    val labels = (0 until ns).map { txt(256 + it * 16, 16).trim() }
    val physMin = (0 until ns).map { txt(256 + ns * 104 + it * 8, 8).trim().toDouble() }
    val physMax = (0 until ns).map { txt(256 + ns * 112 + it * 8, 8).trim().toDouble() }
    val digMin = (0 until ns).map { txt(256 + ns * 120 + it * 8, 8).trim().toInt() }
    val digMax = (0 until ns).map { txt(256 + ns * 128 + it * 8, 8).trim().toInt() }
    val spr = (0 until ns).map { txt(256 + ns * 216 + it * 8, 8).trim().toInt() }
    val recSamples = spr.sum()

    fun ecg(): ShortArray {
        val out = ArrayList<Short>()
        for (r in 0 until records) {
            var off = headerBytes + r * recSamples * 2
            for (s in 0 until ns) {
                if (labels[s] == "ECG") {
                    val bb = ByteBuffer.wrap(bytes, off, spr[s] * 2).order(ByteOrder.LITTLE_ENDIAN)
                    repeat(spr[s]) { out += bb.short }
                }
                off += spr[s] * 2
            }
        }
        return out.toShortArray()
    }

    /** (Beginn s, Dauer s oder null, Text) */
    fun annotations(): List<Triple<Double, Double?, String>> {
        val res = ArrayList<Triple<Double, Double?, String>>()
        val idx = labels.indexOf("EDF Annotations")
        for (r in 0 until records) {
            var off = headerBytes + r * recSamples * 2
            for (s in 0 until idx) off += spr[s] * 2
            val raw = bytes.copyOfRange(off, off + spr[idx] * 2)
            // TALs durch 0x00 getrennt
            String(raw, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }.forEach { tal ->
                val parts = tal.split('\u0014')
                val head = parts[0].split('\u0015')
                val onset = head[0].toDouble()
                val dur = head.getOrNull(1)?.toDouble()
                parts.drop(1).filter { it.isNotEmpty() }.forEach { res += Triple(onset, dur, it) }
            }
        }
        return res
    }
}

class ExportTest {
    private fun dir() = File.createTempFile("ekgexp", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }
    private fun journal(build: (Recorder) -> Unit): File {
        val f = File(dir(), "20261209-070000.journal")
        val rec = Recorder(JournalWriter.create(f, 130, 1_796_799_600_000L)) // 2026-12-09 07:00:00 UTC
        build(rec); rec.stop(CloseReason.NORMAL)
        return f
    }

    @Test fun `EDF plus Kopf Signale und Werte stimmen`() {
        val sim = EcgSimulator(seed = 11)
        val data = sim.next(130 * 12 + 17) // nicht ganzzahlige Sekunden
        val f = journal { it.feed(0, data) }
        val out = dir()
        val res = Exporter.export(f, out, "fahrt")
        val e = Edf(res.edf.readBytes())
        assertEquals("0", e.version)
        assertEquals("EDF+C", e.reserved)
        assertEquals("09.12.26", e.startDate)
        assertEquals("07.00.00", e.startTime)
        assertEquals(256 * (e.ns + 1), e.headerBytes)
        assertEquals(listOf("ECG", "EDF Annotations"), e.labels)
        assertEquals(13, e.records)      // 12 s + Rest aufgerundet
        assertEquals(1.0, e.recDuration)
        assertEquals(130, e.spr[0])
        assertEquals(-32768, e.digMin[0]); assertEquals(32767, e.digMax[0])
        assertEquals(-32768.0, e.physMin[0]); assertEquals(32767.0, e.physMax[0])
        assertTrue(e.patient.startsWith("X X X X"), e.patient)
        assertTrue(e.recording.startsWith("Startdate 09-DEC-2026"), e.recording)
        val ecg = e.ecg()
        assertEquals(13 * 130, ecg.size)
        assertContentEquals(data, ecg.copyOf(data.size))
        // Rest nach dem letzten echten Wert ist als Lücke markiert, nicht als Signal
        assertTrue(ecg.drop(data.size).all { it == Short.MIN_VALUE })
        assertTrue(e.annotations().any { it.third == "Luecke" && Math.abs(it.first - data.size / 130.0) < 1e-5 })
    }

    @Test fun `Luecken und Marker werden zu Anmerkungen`() {
        val sim = EcgSimulator(seed = 12)
        val f = journal {
            it.feed(0, sim.next(130 * 4))
            it.marker(MarkerSource.LAP_BUTTON)
            sim.skip(130 * 2 + 13)
            it.feed(130 * 6L + 13, sim.next(130 * 4))
            it.marker(MarkerSource.CONTROLLER_BUTTON)
        }
        val res = Exporter.export(f, dir(), "fahrt")
        val e = Edf(res.edf.readBytes())
        val ann = e.annotations()
        val m = ann.filter { it.third.startsWith("Marker") }
        assertEquals(2, m.size)
        assertEquals(4.0, m[0].first); assertTrue(m[0].third.contains("Rundentaste"))
        assertTrue(m[1].third.contains("Controller"))
        val gap = ann.single { it.third == "Luecke" && it.first == 4.0 }
        assertEquals(2.0 + 13 / 130.0, gap.second!!, 1e-4)
        val ecg = e.ecg()
        assertEquals(Short.MIN_VALUE, ecg[130 * 4])
        assertEquals(Short.MIN_VALUE, ecg[130 * 6 + 12])
        assertNotEquals(Short.MIN_VALUE, ecg[130 * 6 + 13]) // echter Wert wieder da
    }

    @Test fun `CSV enthaelt nur echte Werte und Ereignisse`() {
        val sim = EcgSimulator(seed = 13)
        val a = sim.next(300); sim.skip(100); val b = sim.next(200)
        val f = journal { it.feed(0, a); it.marker(MarkerSource.LAP_BUTTON); it.feed(400, b) }
        val res = Exporter.export(f, dir(), "fahrt")
        val lines = res.csv.readLines()
        assertEquals("index,t_s,uv", lines[0])
        assertEquals(1 + 500, lines.size)  // keine Zeilen für die Lücke
        assertEquals("0,0.000000,${a[0]}", lines[1])
        assertEquals("400,${"%.6f".format(java.util.Locale.ROOT, 400 / 130.0)},${b[0]}", lines[1 + 300])
        val ev = res.events.readLines()
        assertEquals("art,index,t_s,dauer_s,detail", ev[0])
        assertTrue(ev.any { it.startsWith("marker,300,") && it.endsWith("Rundentaste") })
        assertTrue(ev.any { it.startsWith("luecke,300,") && it.contains(",${"%.6f".format(java.util.Locale.ROOT, 100 / 130.0)},") })
    }

    @Test fun `Pruefsummendatei passt zu allen Dateien`() {
        val f = journal { it.feed(0, EcgSimulator(seed = 1).next(1000)) }
        val out = dir()
        val res = Exporter.export(f, out, "fahrt")
        val lines = res.checksums.readLines()
        assertEquals(listOf("fahrt.csv", "fahrt.edf", "fahrt.ereignisse.csv"), lines.map { it.substringAfter("  ") }.sorted())
        for (l in lines) {
            val (hash, name) = l.split("  ")
            val d = MessageDigest.getInstance("SHA-256").digest(File(out, name).readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals(d, hash, name)
        }
    }

    @Test fun `export names the device and marker key of the app`() {
        val f = journal { it.feed(0, ShortArray(300)); it.marker(MarkerSource.FIELD_TAP) }
        fun check(res: ExportResult, device: String, tapLabel: String) {
            val e = Edf(res.edf.readBytes())
            assertEquals("Startdate 09-DEC-2026 X X $device", e.recording)
            assertEquals(listOf("Marker ($tapLabel)"), e.annotations().map { it.third }.filter { it.startsWith("Marker") })
            assertTrue(res.events.readLines().single { it.startsWith("marker,") }.endsWith(",$tapLabel"))
        }
        check(Exporter.export(f, dir(), "karoo"), "Karoo-EKG", "Feldtaste") // the Karoo app passes nothing
        check(Exporter.export(f, dir(), "iphone", "iPhone-EKG", "Marker-Taste"), "iPhone-EKG", "Marker-Taste")
    }

    @Test fun `Export merkt sich fuer die Liste`() {
        val f = journal { it.feed(0, ShortArray(300)) }
        assertFalse(Exporter.wasExported(f))
        Exporter.export(f, dir(), "x")
        assertTrue(Exporter.wasExported(f))
    }

    @Test fun `Fehler beim Schreiben ist eine klare Ausnahme und hinterlaesst nichts Halbes`() {
        val f = journal { it.feed(0, ShortArray(300)) }
        val out = dir()
        File(out, "x.edf/block").also { it.parentFile.mkdirs() }.writeText("") // blockiert das Ziel
        assertFailsWith<ExportException> { Exporter.export(f, out, "x") }
        assertFalse(File(out, "x.sha256").exists())
        assertFalse(Exporter.wasExported(f))
        assertTrue(out.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun `beschaedigte oder offene Datei wird nicht still exportiert`() {
        val f = File(dir(), "a.journal")
        val w = JournalWriter.create(f, 130, 0); w.appendSamples(0, ShortArray(10)) // offen
        assertFailsWith<ExportException> { Exporter.export(f, dir(), "x") }
    }
}
