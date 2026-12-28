package de.ekgkaroo

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.RemoteException
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import ekg.core.EcgSimulator
import ekg.core.EkgEngine
import ekg.core.H10Strap
import ekg.core.MarkerSource
import ekg.core.MitBihSource
import ekg.core.Ride
import ekg.core.Settings
import ekg.core.SimulatedStrap
import ekg.core.StartMode
import ekg.core.StrapAdapter
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/** Settings and the chosen strap. Without an H10 there is sample data, labelled as such everywhere. */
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
    /** The live curve in the big field costs battery, so it is off until somebody wants it. */
    var curveInField: Boolean
        get() = p.getBoolean("curve", false)
        set(v) { p.edit().putBoolean("curve", v).apply() }
    var searchUpdates: Boolean
        get() = p.getBoolean("updates", true)
        set(v) { p.edit().putBoolean("updates", v).apply() }
    /** The last manifest.json and when the app last asked for it. */
    var manifest: String?
        get() = p.getString("manifestText", null)
        set(v) { p.edit().putString("manifestText", v).apply() }
    var manifestAt: Long
        get() = p.getLong("manifestAt", 0)
        set(v) { p.edit().putLong("manifestAt", v).apply() }
    /** Bluetooth address of the H10; null = generated sample data, [MITBIH] = sample data from MIT-BIH. */
    var strapAddress: String?
        get() = p.getString("strap", null)
        set(v) { p.edit().putString("strap", v).apply() }
    /** The paired iPhone ([Pairing]); no secret, the key of the Karoo is in the Keystore. */
    var pairing: String?
        get() = p.getString("pairing", null)
        set(v) { p.edit().putString("pairing", v).commit() }
    /** The name of the [Lost] that ended the last pairing; null = none did. */
    var pairingLost: String?
        get() = p.getString("pairingLost", null)
        set(v) { p.edit().putString("pairingLost", v).commit() }

    /** When the paired iPhone last got a recording; 0 = none yet. */
    var lastSentMs: Long
        get() = p.getLong("lastSent", 0)
        set(v) { p.edit().putLong("lastSent", v).apply() }
}

const val MITBIH = "mitbih"

/** Without anybody looking, the strap is let go after this time (not at once: riders flip through their pages). */
private const val LINGER_MS = 60_000L
/** After a recording the processor stays awake until the strap has been told to stop, at most this long. */
private const val LETTING_GO_MS = LINGER_MS + 5_000
/** The strap link says goodbye for a second. */
private const val GOODBYE_MS = 1_500L

class App : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var engine: EkgEngine
        private set
    val recordings: File get() = File(filesDir, "recordings")
    val demo: Boolean get() = prefs.strapAddress.let { it == null || it == MITBIH }
    val strapName: String get() = when (prefs.strapAddress) { null -> "Beispieldaten"; MITBIH -> "Beispieldaten MIT-BIH"; else -> "Polar H10" }

    /** Tests only: another sample signal (e.g. bad contact). */
    @Volatile var demoNoiseUv = 15.0
    /** Tests only: slows reading and exporting down, to see the pages that wait for it. */
    @Volatile var delayMs = 0L
    /** Tests only: lets this much time pass at once, to get through a long pause. */
    @Volatile var testTimePassedMs = 0L
    /** Tests only: taking a permission away would end the app. */
    @Volatile var testDenied = false
    /** Tests only: the emulator cannot switch Bluetooth off reliably. */
    @Volatile var testBluetoothOff = false
    /** Tests only: straps the search "finds" in the emulator (address to name). */
    @Volatile var testStraps: Map<String, String> = emptyMap()
    /** The H10 at an address; tests put a replayed one here, everything behind the radio stays the same. */
    @Volatile var h10At: (String) -> H10Strap = { H10Adapter(this, it, ticks, ::now).strap }

    // --- Bluetooth: the Karoo switches it on only for apps that ask ---

    /** Tests put a replayed Karoo service behind it. */
    @Volatile lateinit var bluetooth: BluetoothClaim
    /** The strap page is in front. */
    @Volatile private var searching = false

    val bluetoothPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    val bluetoothPermitted: Boolean
        get() = bluetoothPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } && !testDenied
    val bluetoothState get() = bluetoothState(bluetoothPermitted, radioOn, bluetooth.switchingOn)

    val radioOn: Boolean
        get() = getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true && !testBluetoothOff

    fun searchPage(open: Boolean) {
        searching = open
        updateBluetooth()
    }

    /** Needed for the search, and as long as the clockwork holds a real strap; not while the recording rests. */
    private fun updateBluetooth() = bluetooth.need(bluetoothPermitted && (searching || (awake && !demo && !engine.resting)))

    val updates by lazy { Updates(this) }
    val transfer by lazy { Transfer(this) }
    /** The one clockwork: engine, Bluetooth and field updates all run here. */
    val ticks = Handler(HandlerThread("ekg-tick").apply { start() }.looper)
    private val viewers = CopyOnWriteArraySet<() -> Unit>()
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val lock by lazy { power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ekg:recording").apply { setReferenceCounted(false) } }
    private var h10: Pair<String, H10Strap>? = null
    @Volatile private var awake = false
    private var holding = false
    private var neededAt = 0L
    /** Called after every tick while recording (the extension shows its alert). */
    @Volatile var onTick: (() -> Unit)? = null

    /**
     * The clock of all recordings: wall time that does not jump while recording. The Karoo sets its clock from GPS during
     * the ride, and a jump would look like a gap.
     */
    @Volatile private var bootEpochMs = 0L
    fun now(): Long = bootEpochMs + SystemClock.elapsedRealtime() + testTimePassedMs
    private fun syncClock() {
        val before = bootEpochMs
        bootEpochMs = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        h10?.second?.clockMoved(bootEpochMs - before)
    }

    override fun onCreate() {
        super.onCreate()
        syncClock()
        prefs = Prefs(this)
        bluetooth = BluetoothClaim(KarooServiceLink(this), SystemClock::elapsedRealtime)
        engine = EkgEngine(
            recordings, ::now,
            { Settings(prefs.startMode, prefs.stopOnManualPause) },
            ::adapter,
            { StatFs(filesDir.path).availableBytes },
            { strapName },
            strapChosen = { !demo },
        )
        updates.check()
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_OFF) bluetooth.lost()
                // Bluetooth coming back may have dropped the waiting request without a word, so it is made anew
                ticks.post { engine.searchAgain() }
                if (viewers.isNotEmpty()) wake()
            }
        }, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(BluetoothAdapter.ACTION_STATE_CHANGED) })
    }

    // --- When there is something to do ---

    val screenOn: Boolean get() = power.isInteractive

    /** [update] runs after every tick while the screen is on. A viewer keeps the strap connected, also without a recording. */
    fun addViewer(update: () -> Unit) { viewers += update; wake() }
    fun removeViewer(update: () -> Unit) { viewers -= update }
    fun removeViewers() = viewers.clear()

    /** Ticks only run while recording or while somebody looks; everything else would only cost battery. */
    fun wake() {
        ticks.post {
            neededAt = SystemClock.elapsedRealtime()
            if (awake) { ticks.removeCallbacks(tick); tick.run(); return@post }
            awake = true
            // also starts a fresh connection, the last one was let go
            if (engine.activeId == null) { syncClock(); engine.applySettings() }
            tick.run()
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            updateBluetooth() // before the engine, so the strap is not asked for in vain
            if (!radioOn) bluetooth.stillOff()
            engine.tick()
            updateBluetooth()
            transfer.update() // a recording that has begun ends every transfer
            val recording = engine.activeId != null || engine.waiting
            keepProcessorAwake(recording)
            val watched = viewers.isNotEmpty() && screenOn
            if (watched) for (v in viewers) try { v() } catch (e: RemoteException) {
                Log.w("EKG", "The page with the field is gone", e)
                viewers -= v
            }
            if (recording) onTick?.invoke()
            val now = SystemClock.elapsedRealtime()
            if (recording || watched) neededAt = now
            if (now - neededAt < LINGER_MS) ticks.postDelayed(this, 1000) else sleep()
        }
    }

    /** Awake while recording, but not while the recording rests; afterwards until the strap is let go. */
    private fun keepProcessorAwake(recording: Boolean) {
        if (recording && !engine.resting) {
            if (!holding || !lock.isHeld) lock.acquire(12 * 3_600_000L)
            holding = true
        } else if (recording) {
            if (lock.isHeld) lock.release()
        } else if (holding) {
            holding = false
            lock.acquire(LETTING_GO_MS)
        }
    }

    private fun sleep() {
        Log.i("EKG", "Nobody is looking and nothing is recorded: strap released")
        awake = false
        h10?.second?.close()
        // the strap has to hear its goodbye before Bluetooth is handed back
        ticks.postDelayed({
            if (awake) return@postDelayed
            updateBluetooth()
            if (lock.isHeld) lock.release()
        }, GOODBYE_MS)
    }

    /** A running clockwork, for tests. */
    val ticking: Boolean get() = awake

    fun rideState(ride: Ride) {
        if (engine.activeId == null) syncClock() // the recording that may begin now gets the right time
        engine.rideState(ride)
        if (engine.activeId != null || engine.waiting) wake()
    }

    private fun adapter(): StrapAdapter {
        val address = prefs.strapAddress
        val old = h10
        if (address != null && old?.first == address) return old.second
        old?.second?.close()
        h10 = null
        return when (address) {
            null -> SimulatedStrap(EcgSimulator(now(), bpm = 72, noiseUv = demoNoiseUv), emptyList())
            MITBIH -> SimulatedStrap(MitBihSource(), emptyList())
            else -> h10At(address).also { h10 = address to it }
        }
    }

    fun act(action: String) {
        when (action) {
            "start" -> { if (engine.activeId == null) syncClock(); engine.startManual() }
            "stop" -> engine.stopTap()
            "resume" -> engine.resumeRecording()
            "marker" -> engine.marker(MarkerSource.FIELD_TAP)
            "storage_ok" -> engine.dismissStorage()
        }
        wake() // the field answers at once
    }
}

/** Buttons in the data field. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as App).act(intent.action ?: return)
    }
}
