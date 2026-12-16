package ekg.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Anzeigeformate wie in den Mockups (deutsch). */
object Format {
    private val DATE = DateTimeFormatter.ofPattern("d.M.yyyy · HH:mm", Locale.GERMANY)

    /** `1:12:05` */
    fun duration(sec: Double): String {
        val s = sec.toLong()
        return "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    }

    /** Wie [duration], unter einer Stunde `0:30` bzw. `1:05`. */
    fun short(sec: Double): String {
        val s = sec.toLong()
        return if (s < 3600) "%d:%02d".format(s / 60, s % 60) else duration(sec)
    }

    fun bytes(n: Long): String = when {
        n >= 1_000_000_000 -> String.format(Locale.GERMANY, "%.1f GB", n / 1e9)
        n >= 1_000_000 -> String.format(Locale.GERMANY, "%.1f MB", n / 1e6)
        else -> "${maxOf(1, (n + 500) / 1000)} kB"
    }

    fun dateTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DATE.format(Instant.ofEpochMilli(epochMs).atZone(zone))
}
