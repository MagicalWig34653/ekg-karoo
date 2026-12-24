package de.ekgkaroo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.util.Log
import ekg.core.H10Radio
import ekg.core.H10Strap
import ekg.core.PolarPmd
import java.util.UUID

private val PMD_SERVICE = UUID.fromString(PolarPmd.SERVICE)
private val PMD_CONTROL = UUID.fromString(PolarPmd.CONTROL)
private val PMD_DATA = UUID.fromString(PolarPmd.DATA)
private val BATTERY_SERVICE = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
private val BATTERY_LEVEL = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
private val CLIENT_CONFIG = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

/**
 * The radio side of a Polar H10: one GATT link, every step on [handler]. What the answers mean is up to [H10Strap].
 * Order: link, MTU, services, subscribe control, subscribe data, start ECG, read battery. GATT does one thing at a time.
 */
@SuppressLint("MissingPermission") // MainActivity asks before a strap can be chosen; SecurityException is handled
class H10Adapter(
    private val context: Context,
    private val address: String,
    private val handler: Handler,
    private val now: () -> Long,
) : H10Radio {
    val strap = H10Strap(this)
    /** Written on the handler and by [open]/[close], which the engine calls under its lock. */
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var ready = false
    /** A link that still gets its goodbye: no second one to the same strap until it is gone. */
    @Volatile private var closing: BluetoothGatt? = null
    private var discovering = false
    private var retries = 0

    override fun open(lowPower: Boolean): Boolean {
        val bt = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (closing != null || bt == null || !bt.isEnabled) return false
        ready = false
        gatt = guarded {
            bt.getRemoteDevice(address).connectGatt(context, lowPower, callback,
                BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
        }
        return gatt != null
    }

    override fun close() {
        val g = gatt ?: return
        gatt = null
        if (!ready) { guarded { g.disconnect(); g.close() }; return }
        // Without STOP the H10 stays awake until its battery is empty (Polar, KnownIssues.md)
        ready = false
        closing = g
        handler.post {
            guarded { g.getService(PMD_SERVICE)?.getCharacteristic(PMD_CONTROL)?.let { write(g, it, PolarPmd.STOP_ECG) } }
            handler.postDelayed({ guarded { g.disconnect(); g.close() }; closing = null }, 1000)
        }
    }

    private fun <T> guarded(step: () -> T): T? =
        try { step() } catch (e: SecurityException) { Log.w(TAG, "Bluetooth permission is missing", e); null }

    private fun lost(why: String) { Log.w(TAG, "H10: $why"); ready = false; strap.onLost() }

    /** Every callback of an older link is ignored; without the permission the link counts as lost. */
    private inline fun on(g: BluetoothGatt, step: () -> Unit) {
        if (g !== gatt) return
        try { step() } catch (e: SecurityException) { lost("permission is missing") }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = on(g) {
            Log.i(TAG, "H10 link: state $newState, status $status")
            if (newState != BluetoothProfile.STATE_CONNECTED || status != BluetoothGatt.GATT_SUCCESS) return@on lost("link closed")
            strap.onLinked(now())
            discovering = false
            retries = 0
            // Polar's own SDK also gives the strap this moment before it asks for anything
            handler.postDelayed({ on(g) { if (!g.requestMtu(PolarPmd.MTU)) discover(g) } }, 500)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = on(g) { discover(g) }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = on(g) { subscribe(g, PMD_CONTROL) }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = on(g) {
            val channel = d.characteristic.uuid
            when {
                // the strap wants the pairing first; Android shows its dialog meanwhile
                status in PAIRING_NEEDED && retries++ < 15 -> handler.postDelayed({ on(g) { subscribe(g, channel) } }, 2000)
                status != BluetoothGatt.GATT_SUCCESS -> lost("subscribing failed with status $status")
                channel == PMD_CONTROL -> subscribe(g, PMD_DATA)
                else -> {
                    ready = true
                    val control = g.getService(PMD_SERVICE)?.getCharacteristic(PMD_CONTROL)
                    if (control == null || !write(g, control, PolarPmd.START_ECG)) lost("ECG start not written")
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = on(g) {
            if (status != BluetoothGatt.GATT_SUCCESS) return@on lost("ECG start failed with status $status")
            g.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL)?.let { g.readCharacteristic(it) }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = on(g) {
            if (c.uuid == BATTERY_LEVEL && status == BluetoothGatt.GATT_SUCCESS) c.value?.firstOrNull()?.let { strap.onBattery(it.toInt()) }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) = on(g) {
            val value = c.value ?: return@on
            when (c.uuid) {
                PMD_DATA -> strap.onData(value, now())
                PMD_CONTROL -> { Log.i(TAG, "H10 answers ${value.joinToString(" ") { "%02x".format(it) }}"); strap.onControl(value) }
            }
        }
    }

    /** Some Androids report the MTU twice; discovering twice would restart the whole setup. */
    private fun discover(g: BluetoothGatt) {
        if (discovering) return
        discovering = true
        if (!g.discoverServices()) lost("service discovery refused")
    }

    @Suppress("DEPRECATION")
    private fun subscribe(g: BluetoothGatt, channel: UUID) {
        val c = g.getService(PMD_SERVICE)?.getCharacteristic(channel) ?: return lost("no ECG service")
        val d = c.getDescriptor(CLIENT_CONFIG) ?: return lost("channel cannot be subscribed")
        val indicate = c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
        d.value = if (indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (!g.setCharacteristicNotification(c, true) || !g.writeDescriptor(d)) lost("subscribing refused")
    }

    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray): Boolean {
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        c.value = value
        return g.writeCharacteristic(c)
    }

    private companion object {
        const val TAG = "EKG"
        /** Insufficient authentication, authorization, encryption, and Android's own "authentication failed". */
        val PAIRING_NEEDED = setOf(5, 8, 15, 137)
    }
}
