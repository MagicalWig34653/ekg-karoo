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
 * Looks for a newer version: reads the manifest.json of the latest release, nothing is sent along. Never disturbs a
 * recording: it runs on its own thread, and without a network it just tries again later. The Karoo installs, not this app.
 */
class Updates(private val app: App) {
    /** Where the manifest.json is; empty = this build never goes online. Tests put their own server here. */
    @Volatile var source: String = BuildConfig.MANIFEST_URL
    @Volatile var release: Release? = parse(app.prefs.manifest)
        private set
    @Volatile var error: String? = null
        private set
    @Volatile var running = false
        private set
    @Volatile var onChange: (() -> Unit)? = null

    val available: Release? get() = release?.takeIf { on && it.versionCode > BuildConfig.VERSION_CODE }
    private val on: Boolean get() = source.isNotEmpty() && app.prefs.searchUpdates

    fun status(): String? = when {
        !on -> null
        running -> "Suche läuft …"
        error != null -> error
        available != null -> null // already in the heading
        release != null -> "✓ Du hast die neueste Version."
        else -> "Noch nicht gesucht."
    }

    @Synchronized fun check(force: Boolean = false) {
        if (!on) { error = null; return }
        val now = System.currentTimeMillis()
        if (running || !force && now - app.prefs.manifestAt in 0 until EVERY_MS) return
        running = true
        app.prefs.manifestAt = now
        thread {
            val result = runCatching { fetch(source).also { parseManifest(it, app.packageName) } }
            result.onSuccess { app.prefs.manifest = it; release = parse(it) }
            error = result.exceptionOrNull()?.let {
                Log.w("EKG", "Update check", it)
                if (it is IllegalArgumentException) "Die Antwort ist keine Versionsangabe. Die App sucht später noch einmal."
                else "Gerade nicht erreichbar. Die App sucht später noch einmal."
            }
            running = false
            onChange?.invoke()
        }
    }

    private fun parse(json: String?): Release? = json?.let { runCatching { parseManifest(it, app.packageName) }.getOrNull() }

    private fun fetch(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "EKG") // the default would name the device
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
