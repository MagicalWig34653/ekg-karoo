package ekg.core

/** Kalenderdatum und Uhrzeit in UTC (Algorithmus „civil from days“), ohne weitere Bibliothek. */
internal class UtcTime(epochMs: Long) {
    val year: Int
    val month: Int
    val day: Int
    val hour: Int
    val minute: Int
    val second: Int

    init {
        val secs = epochMs.floorDiv(1000)
        val days = secs.floorDiv(86_400)
        val rest = secs.mod(86_400)
        hour = rest / 3600
        minute = rest / 60 % 60
        second = rest % 60
        val z = days + 719_468
        val era = z.floorDiv(146_097)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        day = (doy - (153 * mp + 2) / 5 + 1).toInt()
        month = (if (mp < 10) mp + 3 else mp - 9).toInt()
        year = (yoe + era * 400 + if (month <= 2) 1 else 0).toInt()
    }
}

internal fun Int.pad(n: Int = 2) = toString().padStart(n, '0')
