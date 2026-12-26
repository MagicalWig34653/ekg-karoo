package de.ekgkaroo

import android.content.Context
import android.util.Log
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.KarooEffect
import io.hammerhead.karooext.models.ReleaseBluetooth
import io.hammerhead.karooext.models.RequestBluetooth

/** The Karoo system service as far as Bluetooth needs it; tests put a replayed one here. */
interface KarooLink {
    /** [onChange] gets true on every new connection and false when it is lost. */
    fun connect(onChange: (Boolean) -> Unit)
    /** False while there is no connection. */
    fun dispatch(effect: KarooEffect): Boolean
}

class KarooServiceLink(context: Context) : KarooLink {
    private val karoo = KarooSystemService(context)
    override fun connect(onChange: (Boolean) -> Unit) = karoo.connect(onChange)
    override fun dispatch(effect: KarooEffect): Boolean =
        runCatching { karoo.dispatch(effect) }.onFailure { Log.w("EKG", "Karoo system", it) }.getOrDefault(false)
}

private const val RESOURCE = "ekg"
/** This long the pages wait for Bluetooth to come on before they say that it is off. */
private const val SWITCHING_MS = 8_000L
/** While Bluetooth stays off, the Karoo is asked again this often. */
private const val ASK_AGAIN_MS = 30_000L

/**
 * The Karoo switches Bluetooth itself and may have it off unless an app asks for it. This holds the app's one claim:
 * made while [need] says so, repeated on every new connection to the Karoo service, handed back afterwards.
 */
class BluetoothClaim(private val link: KarooLink, private val now: () -> Long) {
    private var needed = false
    private var bound = false
    private var neededAt = 0L
    private var askedAt = 0L

    /** Asked a moment ago: Bluetooth may still be on its way. */
    val switchingOn: Boolean @Synchronized get() = needed && now() - neededAt < SWITCHING_MS

    @Synchronized fun need(needed: Boolean) {
        if (needed == this.needed) return
        this.needed = needed
        if (!needed) { link.dispatch(ReleaseBluetooth(RESOURCE)); return }
        neededAt = now()
        if (bound) return ask()
        // the request follows as soon as the service answers
        bound = true
        askedAt = neededAt
        link.connect(::connected)
    }

    /** Bluetooth has just gone off, or the rider wants another try. */
    @Synchronized fun lost() {
        if (!needed) return
        neededAt = now()
        askAnew()
    }

    /** Bluetooth is still off; called every now and then. */
    @Synchronized fun stillOff() {
        if (needed && now() - askedAt >= ASK_AGAIN_MS) askAnew()
    }

    @Synchronized private fun connected(up: Boolean) {
        if (!up || !needed) return
        neededAt = now()
        ask()
    }

    private fun ask() {
        askedAt = now()
        link.dispatch(RequestBluetooth(RESOURCE))
    }

    /** A claim that is still standing is handed back first, so the request counts as new. */
    private fun askAnew() {
        link.dispatch(ReleaseBluetooth(RESOURCE))
        ask()
    }
}

enum class BluetoothState { NO_PERMISSION, SWITCHING_ON, OFF, READY }

/** In this order: without the permission the app neither asks the Karoo nor says anything about the radio. */
fun bluetoothState(permitted: Boolean, radioOn: Boolean, switchingOn: Boolean) = when {
    !permitted -> BluetoothState.NO_PERMISSION
    radioOn -> BluetoothState.READY
    switchingOn -> BluetoothState.SWITCHING_ON
    else -> BluetoothState.OFF
}
