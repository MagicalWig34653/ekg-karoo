package de.ekgkaroo

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.StatFs
import ekg.core.EcgSimulator
import ekg.core.EkgEngine
import ekg.core.MarkerSource
import ekg.core.MitBihSource
import ekg.core.Settings
import ekg.core.SimulatedStrap
import ekg.core.StartMode
import ekg.core.StrapAdapter
import java.io.File

/** Einstellungen und gewählter Gurt. Ohne gewählten H10 kommen Beispieldaten, überall so beschriftet. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("ekg", Context.MODE_PRIVATE)
    var noticeAccepted: Boolean
        get() = p.getBoolean("notice", false)
        set(v) { p.edit().putBoolean("notice", v).apply() }
    var startMode: StartMode
        get() = if (p.getBoolean("manual", false)) StartMode.MANUAL else StartMode.WITH_RIDE
        set(v) { p.edit().putBoolean("manual", v == StartMode.MANUAL).apply() }
    var stopOnManualPause: Boolean
        get() = p.getBoolean("pause", false)
        set(v) { p.edit().putBoolean("pause", v).apply() }
    /** Bluetooth-Adresse des H10; null = Beispieldaten vom Generator, [MITBIH] = Beispieldaten aus MIT-BIH. */
    /** Adresse der manifest.json für die eigene Update-Prüfung; leer = nie ins Netz. */
    var manifestUrl: String
        get() = p.getString("manifest", null) ?: BuildConfig.MANIFEST_URL
        set(v) { p.edit().putString("manifest", v).apply() }
    var strapAddress: String?
        get() = p.getString("strap", null)
        set(v) { p.edit().putString("strap", v).apply() }
}

const val MITBIH = "mitbih"

class App : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var engine: EkgEngine
        private set
    val recordings: File get() = File(filesDir, "recordings")
    val demo: Boolean get() = prefs.strapAddress.let { it == null || it == MITBIH }
    val strapName: String get() = when (prefs.strapAddress) { null -> "Beispieldaten"; MITBIH -> "Beispieldaten MIT-BIH"; else -> "Polar H10" }

    /** Nur für Tests im Emulator: anderes Beispielsignal (z. B. schlechter Kontakt). */
    @Volatile var demoNoiseUv = 15.0
    /** Nur für Tests: Export künstlich verzögern, um „Export läuft“ zu sehen. */
    @Volatile var exportDelayMs = 0L
    /** Nur für Tests: Der Emulator lässt Bluetooth nicht zuverlässig abschalten. */
    @Volatile var testBluetoothOff = false
    /** Nur für Tests: Gurte, die die Suche im Emulator „findet“ (Adresse zu Name). */
    @Volatile var testStraps: Map<String, String> = emptyMap()

    val updates by lazy { Updates(this) }
    private var h10: H10Adapter? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        engine = EkgEngine(
            recordings, System::currentTimeMillis,
            { Settings(prefs.startMode, prefs.stopOnManualPause) },
            ::adapter,
            { StatFs(filesDir.path).availableBytes },
            { strapName },
        )
        updates.check()
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ekg:aufzeichnung")
        lock.setReferenceCounted(false)
        wake = lock
        val handler = Handler(HandlerThread("ekg-tick").apply { start() }.looper)
        handler.post(object : Runnable {
            override fun run() {
                engine.tick()
                // wach halten nur während der Aufzeichnung (Strom)
                if (engine.activeId != null) { if (!lock.isHeld) lock.acquire(12 * 3_600_000L) } else if (lock.isHeld) lock.release()
                handler.postDelayed(this, 500)
            }
        })
    }

    private fun adapter(): StrapAdapter {
        val address = prefs.strapAddress
        if (demo) {
            h10?.strap?.close(); h10 = null
            val source = if (address == MITBIH) MitBihSource() else EcgSimulator(System.currentTimeMillis(), bpm = 72, noiseUv = demoNoiseUv)
            return SimulatedStrap(source, emptyList())
        }
        val old = h10
        if (old != null && old.address == address) return old.strap
        old?.strap?.close()
        return H10Adapter(this, address!!).also { h10 = it }.strap
    }

    fun act(action: String) {
        when (action) {
            "start" -> engine.startManual()
            "stop" -> engine.stopTap()
            "resume" -> engine.resumeRecording()
            "marker" -> engine.marker(MarkerSource.FIELD_TAP)
            "storage_ok" -> engine.dismissStorage()
        }
    }
}

/** Tasten im Datenfeld. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as App).act(intent.action ?: return)
    }
}
