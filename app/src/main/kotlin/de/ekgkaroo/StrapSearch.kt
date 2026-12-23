package de.ekgkaroo

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

private const val SCAN_MS = 10_000L

/** Looks for a Polar H10 for ten seconds, then the radio rests again. [changed] is called whenever there is something new to show. */
@SuppressLint("MissingPermission") // only runs with [permitted]; SecurityException is handled
class StrapSearch(private val activity: Activity, private val app: App, private val changed: () -> Unit) {
    val found = LinkedHashMap<String, String>() // address to name
    var running = false
        private set
    var failed = false
        private set
    private var searched = false
    private val handler = Handler(Looper.getMainLooper())
    private val end = Runnable { stop(); changed() }
    private val bluetooth get() = activity.getSystemService(BluetoothManager::class.java)

    val permissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    val permitted: Boolean get() = permissions.all { activity.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } && !app.testDenied
    val radioOn: Boolean get() = bluetooth?.adapter?.isEnabled == true && !app.testBluetoothOff

    private val scan = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            if (offer(result.device.address, result.scanRecord?.deviceName ?: result.device.name)) changed()
        }
        override fun onScanFailed(errorCode: Int) {
            Log.w("EKG", "Scan failed with $errorCode")
            failed = true
            stop()
            changed()
        }
    }

    private fun offer(address: String, name: String?) = name?.startsWith("Polar H10") == true && found.put(address, name) == null

    /** The first time the page opens it searches by itself, after that only when asked to. */
    fun startOnce() { if (!searched) start() }

    fun start() {
        stop()
        found.clear()
        found.putAll(app.testStraps)
        failed = false
        searched = true
        try {
            // a strap that is already connected (e.g. as heart rate sensor of the Karoo) may not advertise any more
            for (d in bluetooth.getConnectedDevices(BluetoothProfile.GATT)) offer(d.address, d.name)
            bluetooth.adapter.bluetoothLeScanner?.startScan(null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan)
        } catch (e: SecurityException) { Log.w("EKG", "Scan", e) }
        running = true
        handler.postDelayed(end, SCAN_MS)
    }

    fun stop() {
        handler.removeCallbacks(end)
        if (!running) return
        running = false
        try { bluetooth.adapter?.bluetoothLeScanner?.stopScan(scan) } catch (e: SecurityException) { Log.w("EKG", "Scan", e) }
    }

    /** Leaving the page: the next visit searches again. */
    fun leave() { stop(); searched = false; found.clear() }
}
