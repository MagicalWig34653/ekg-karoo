package ekg.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DATE = DateTimeFormatter.ofPattern("d.M.yyyy · HH:mm", Locale.GERMANY)

/** Datum wie in den Mockups; das iPhone formatiert selbst. */
fun Format.dateTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    DATE.format(Instant.ofEpochMilli(epochMs).atZone(zone))
