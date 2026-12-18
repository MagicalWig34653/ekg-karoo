package ekg.core

import java.util.zip.CRC32
import kotlin.test.*

/** Die eigenen Ersatzstücke für java.* (fürs iPhone) verhalten sich wie die Originale. */
class PortTest {
    @Test fun `CRC32 wie java util zip`() {
        val data = ByteArray(5000) { (it * 31 + 7).toByte() }
        assertEquals(CRC32().apply { update(data, 3, 4000) }.value.toInt(), Crc32.of(data, 3, 4000))
    }

    @Test fun `Zufallsfolge wie java util Random`() {
        val a = java.util.Random(42)
        val b = JavaRandom(42)
        repeat(200) { assertEquals(a.nextGaussian(), b.nextGaussian(), 1e-12) }
        assertEquals(a.nextDouble(), b.nextDouble())
    }

    @Test fun `UTC Kalender wie java time`() {
        for (ms in listOf(0L, 951_826_553_000L, 1_796_799_600_123L, 4_107_542_399_000L)) {
            val j = java.time.Instant.ofEpochMilli(ms).atOffset(java.time.ZoneOffset.UTC)
            val u = UtcTime(ms)
            assertEquals(listOf(j.year, j.monthValue, j.dayOfMonth, j.hour, j.minute, j.second),
                listOf(u.year, u.month, u.day, u.hour, u.minute, u.second))
        }
    }

    @Test fun `Groessenangaben wie bisher`() {
        assertEquals(listOf("1 kB", "1 kB", "600 kB", "1,3 MB", "2,0 GB"),
            listOf(1L, 600L, 600_000L, 1_250_000L, 1_999_999_999L).map { Format.bytes(it) })
    }
}
