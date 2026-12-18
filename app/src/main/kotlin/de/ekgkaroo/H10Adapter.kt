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
import ekg.core.H10Radio
import ekg.core.H10Strap
import ekg.core.PolarPmd
import java.util.UUID

/**
 * Android-Funkseite des Polar H10 (PMD); Zustand und Pakete in [H10Strap] aus `:core`. Nach der Doku gebaut,
 * am echten Gurt noch nicht geprüft (Tests H1 bis H4).
 */
@SuppressLint("MissingPermission") // Rechte holt MainActivity vor der Gurtwahl; SecurityException wird gefangen
class H10Adapter(private val context: Context, val address: String) : H10Radio {
    private companion object {
        val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    }
    val strap = H10Strap(this)
    @Volatile private var gatt: BluetoothGatt? = null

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
                if (g.writeCharacteristic(c)) strap.onStreaming() else drop()
            }
        }
        // GATT erlaubt nur eine Operation zur Zeit: der Akku kommt nach dem Start-Befehl dran
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = readBattery(g)
        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (c.uuid == BATTERY_LEVEL && status == BluetoothGatt.GATT_SUCCESS) c.value?.firstOrNull()?.let { strap.onBattery(it.toInt()) }
        }
        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (c.uuid != UUID.fromString(PolarPmd.DATA)) return
            strap.onData(c.value, System.currentTimeMillis())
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

    private fun drop() = strap.onLost()

    @Synchronized override fun open(): Boolean {
        try {
            val bt = context.getSystemService(BluetoothManager::class.java).adapter ?: return false
            if (!bt.isEnabled) return false
            gatt = bt.getRemoteDevice(address).connectGatt(context, false, callback)
        } catch (e: SecurityException) { Log.w("EKG", "Bluetooth-Recht fehlt", e); return false }
        return true
    }

    @Synchronized override fun close() {
        try { gatt?.close() } catch (e: SecurityException) { Log.w("EKG", "Bluetooth-Recht fehlt", e) }
        gatt = null
    }
}
