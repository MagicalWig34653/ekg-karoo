package ekg.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How values are shown (German, like in the design). */
object Format {
    private val DATE = DateTimeFormatter.ofPattern("d.M.yyyy · HH:mm", Locale.GERMANY)
    private val THIS_YEAR = DateTimeFormatter.ofPattern("d.M. · HH:mm", Locale.GERMANY)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.GERMANY)

    /** `1:12:05` */
    fun duration(sec: Double): String {
        val s = sec.toLong()
        return "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    }

    /** Like [duration], under an hour `0:30` or `1:05`. */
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

    /** `Heute · 07:52`, `Gestern · 18:05`, `20.12. · 09:30`, with the year only if it is another one. */
    fun day(epochMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val at = Instant.ofEpochMilli(epochMs).atZone(zone)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return when (at.toLocalDate()) {
            today -> "Heute · ${TIME.format(at)}"
            today.minusDays(1) -> "Gestern · ${TIME.format(at)}"
            else -> (if (at.year == today.year) THIS_YEAR else DATE).format(at)
        }
    }
}
