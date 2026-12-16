package de.ekgkaroo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.util.Log
import ekg.core.Packet
import ekg.core.PacketIndexer
import ekg.core.PolarPmd
import ekg.core.StrapAdapter
import ekg.core.StrapDisconnected
import java.util.UUID

/** Polar H10 über PMD. Nach der Doku gebaut, am echten Gurt noch nicht geprüft (Tests H1 bis H4). */
@SuppressLint("MissingPermission") // Rechte holt MainActivity vor der Gurtwahl; SecurityException wird gefangen
class H10Adapter(private val context: Context, val address: String) : StrapAdapter {
    private companion object {
        val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    }
    private val indexer = PacketIndexer(130)
    private var origin = -1L
    private var gatt: BluetoothGatt? = null
    private val inbox = ArrayList<Pair<Long, ShortArray>>()
    @Volatile private var streaming = false
    @Volatile private var lost = false
    private var startedAt = 0L
    @Volatile override var batteryPercent: Int? = null
        private set

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            Log.i("EKG", "H10 Verbindung $newState Status $status")
            if (newState == BluetoothProfile.STATE_CONNECTED) g.requestMtu(232) else drop()
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { g.discoverServices() }
        // Reihenfolge: Steuerkanal abonnieren, Datenkanal abonnieren, dann EKG starten
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = subscribe(g, PolarPmd.CONTROL, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
        @Suppress("DEPRECATION")
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (d.characteristic.uuid == UUID.fromString(PolarPmd.CONTROL)) {
                subscribe(g, PolarPmd.DATA, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                val c = characteristic(g, PolarPmd.CONTROL) ?: return drop()
                c.value = PolarPmd.START_ECG
                if (g.writeCharacteristic(c)) streaming = true else drop()
            }
        }
        // GATT erlaubt nur eine Operation zur Zeit: der Akku kommt nach dem Start-Befehl dran
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = readBattery(g)
        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (c.uuid == BATTERY_LEVEL && status == BluetoothGatt.GATT_SUCCESS) batteryPercent = c.value?.firstOrNull()?.toInt()?.takeIf { it in 0..100 }
        }
        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (c.uuid != UUID.fromString(PolarPmd.DATA)) return
            val values = PolarPmd.parseEcg(c.value) ?: return
            synchronized(inbox) { inbox += System.currentTimeMillis() to values }
        }
    }

    private fun characteristic(g: BluetoothGatt, uuid: String): BluetoothGattCharacteristic? =
        g.getService(UUID.fromString(PolarPmd.SERVICE))?.getCharacteristic(UUID.fromString(uuid))

    @Suppress("DEPRECATION")
    private fun subscribe(g: BluetoothGatt, uuid: String, value: ByteArray) {
        val c = characteristic(g, uuid) ?: return drop()
        val d = c.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")) ?: return drop()
        g.setCharacteristicNotification(c, true)
        d.value = value
        if (!g.writeDescriptor(d)) drop()
    }

    private fun readBattery(g: BluetoothGatt) {
        val c = g.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL) ?: return
        g.readCharacteristic(c)
    }

    private fun drop() { lost = true; streaming = false }

    /** Baut die Verbindung nebenläufig auf; true, sobald Werte kommen können. */
    @Synchronized override fun connect(nowMs: Long): Boolean {
        if (streaming) return true
        if (gatt != null && !lost && nowMs - startedAt < 10_000) return false
        close()
        try {
            val bt = context.getSystemService(BluetoothManager::class.java).adapter ?: return false
            if (!bt.isEnabled) return false
            lost = false
            startedAt = nowMs
            gatt = bt.getRemoteDevice(address).connectGatt(context, false, callback)
        } catch (e: SecurityException) { Log.w("EKG", "Bluetooth-Recht fehlt", e) }
        return false
    }

    @Synchronized override fun read(nowMs: Long, originMs: Long): List<Packet> {
        if (lost) throw StrapDisconnected()
        if (originMs != origin) { origin = originMs; indexer.reset() }
        val got = synchronized(inbox) { inbox.toList().also { inbox.clear() } }
        return got.filter { it.first >= originMs }.map { (at, values) -> Packet(indexer.place(at - originMs, values.size), values) }
    }

    @Synchronized fun close() {
        try { gatt?.close() } catch (e: SecurityException) { Log.w("EKG", "Bluetooth-Recht fehlt", e) }
        gatt = null
        streaming = false
        lost = false
        synchronized(inbox) { inbox.clear() }
    }
}
