package de.ekgkaroo

import android.util.Log
import ekg.core.Release
import ekg.core.parseManifest
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

private const val EVERY_MS = 6 * 3_600_000L
private const val MAX_CHARS = 64 * 1024

/**
 * Prüft selbst, ob es eine neuere Version gibt: holt die eingestellte manifest.json (nur lesend, es wird nichts
 * gesendet). Ohne Adresse passiert nichts. Installiert wird über die App-Verwaltung des Karoo.
 */
class Updates(private val app: App) {
    @Volatile var release: Release? = null
        private set
    @Volatile var error: String? = null
        private set
    @Volatile var running = false
        private set
    @Volatile var onChange: (() -> Unit)? = null
    private var checkedAt = 0L

    val available: Release? get() = release?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }

    fun status(): String? = when {
        app.prefs.manifestUrl.isEmpty() -> "Keine Adresse eingetragen: es wird nicht gesucht."
        running -> "Suche läuft …"
        error != null -> error!!
        available != null -> null // steht schon in der Überschrift
        release != null -> "✓ Du hast die neueste Version."
        else -> "Noch nicht gesucht."
    }

    @Synchronized fun check(force: Boolean = false) {
        val url = app.prefs.manifestUrl
        if (url.isEmpty()) { release = null; error = null; checkedAt = 0; return }
        if (running || !force && System.currentTimeMillis() - checkedAt < EVERY_MS) return
        running = true
        checkedAt = System.currentTimeMillis()
        thread {
            val result = runCatching { parseManifest(fetch(url), app.packageName) }
            release = result.getOrNull()
            error = result.exceptionOrNull()?.let {
                Log.w("EKG", "Update-Prüfung", it)
                if (it is IllegalArgumentException) "⚠ Unter der Adresse liegt keine passende manifest.json."
                else "⚠ Adresse nicht erreichbar. Ist der Karoo im WLAN?"
            }
            running = false
            onChange?.invoke()
        }
    }

    private fun fetch(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val buf = CharArray(MAX_CHARS)
            var n = 0
            c.inputStream.reader().use { r ->
                while (n < buf.size) { val k = r.read(buf, n, buf.size - n); if (k < 0) break; n += k }
            }
            return String(buf, 0, n)
        } finally { c.disconnect() }
    }
}
