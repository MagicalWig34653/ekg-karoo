package ekg.core

/** Anzeigeformate wie in den Mockups (deutsch). */
object Format {
    /** `1:12:05` */
    fun duration(sec: Double): String {
        val s = sec.toLong()
        return "${s / 3600}:${(s / 60 % 60).toInt().pad()}:${(s % 60).toInt().pad()}"
    }

    /** Wie [duration], unter einer Stunde `0:30` bzw. `1:05`. */
    fun short(sec: Double): String {
        val s = sec.toLong()
        return if (s < 3600) "${s / 60}:${(s % 60).toInt().pad()}" else duration(sec)
    }

    fun bytes(n: Long): String = when {
        n >= 1_000_000_000 -> tenths(n, 1_000_000_000) + " GB"
        n >= 1_000_000 -> tenths(n, 1_000_000) + " MB"
        else -> "${maxOf(1, (n + 500) / 1000)} kB"
    }

    /** `n / unit` mit einer Nachkommastelle, kaufmännisch gerundet. */
    private fun tenths(n: Long, unit: Long): String {
        val t = (n * 10 + unit / 2) / unit
        return "${t / 10},${t % 10}"
    }
}
