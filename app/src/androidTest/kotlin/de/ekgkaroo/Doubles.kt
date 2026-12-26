package de.ekgkaroo

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.widget.RemoteViews
import ekg.core.H10Radio
import ekg.core.H10Strap
import ekg.core.MitBihSource
import ekg.core.PolarPmd
import io.hammerhead.karooext.aidl.IHandler
import io.hammerhead.karooext.aidl.IKarooExtension
import io.hammerhead.karooext.models.KarooEffect
import io.hammerhead.karooext.models.ReleaseBluetooth
import io.hammerhead.karooext.models.RequestBluetooth
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A Polar H10 without radio: answers like the real one, sends its packets, and its clock runs 2 % slow. */
class ReplayedH10(private val app: App) : H10Radio {
    val strap = H10Strap(this)
    private val source = MitBihSource()
    private var strapNs = 850_000_000_000_000_000L
    private var sending = false
    @Volatile private var present = true
    private var lastPacketAt = -1L
    /** Values sent, and values sent while a ride may have recorded them. */
    @Volatile var sent = 0; private set
    @Volatile var received = 0; private set
    @Volatile var closed = false; private set

    private val packet = object : Runnable {
        override fun run() {
            if (!sending) return
            strap.onData(PolarPmd.frame(source.next(73), strapNs), app.now())
            sent += 73
            if (app.engine.activeId != null) received += 73
            strapNs += 73 * 1_000_000_000L * 100 / (130 * 98)
            lastPacketAt = app.now()
            app.ticks.postDelayed(this, 73_000L * 100 / (130 * 98))
        }
    }

    /** The heart beats on and the clock of the strap runs on while nobody listens. */
    private fun catchUp() {
        val missed = if (lastPacketAt < 0) 0 else app.now() - lastPacketAt - 73_000L * 100 / (130 * 98)
        if (missed <= 0) return
        source.skip((missed * 130 * 98 / 100_000).toInt())
        strapNs += missed * 1_000_000
    }

    /** How the radio was asked to connect, in order: true = low power. */
    val opens = java.util.concurrent.CopyOnWriteArrayList<Boolean>()

    override fun open(lowPower: Boolean): Boolean {
        opens += lowPower
        if (!present) return false
        closed = false
        app.ticks.postDelayed({
            strap.onLinked(app.now())
            strap.onControl(byteArrayOf(0xF0.toByte(), 2, 0, 0, 0))
            strap.onBattery(91)
            sending = true
            catchUp()
            packet.run()
        }, 300)
        return true
    }

    override fun close() { sending = false; closed = true; app.ticks.removeCallbacks(packet) }

    /** The strap is in range again (ends [loseLink] early). */
    fun back() = app.ticks.post { present = true }

    /** Out of range for a while; the values of that time are gone, like with the real strap. */
    fun loseLink(ms: Long) = app.ticks.post {
        present = false
        sending = false
        app.ticks.removeCallbacks(packet)
        strap.onLost()
        app.ticks.postDelayed({ present = true }, ms)
    }
}

/** Plays the ride page of the Karoo: binds the extension over the real interface of karoo-ext and takes its views. */
class KarooHost(private val app: App, private val onViews: (RemoteViews) -> Unit) {
    private val binders = LinkedBlockingQueue<IBinder>()
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) { binders += service }
        override fun onServiceDisconnected(name: ComponentName) {}
    }
    private val extension: IKarooExtension
    @Volatile var updates = 0; private set

    init {
        app.bindService(Intent("io.hammerhead.karooext.KAROO_EXTENSION").setPackage(app.packageName), connection, Context.BIND_AUTO_CREATE)
        extension = IKarooExtension.Stub.asInterface(checkNotNull(binders.poll(20, TimeUnit.SECONDS)) { "extension not bound" })
    }

    private val handler = object : IHandler.Stub() {
        override fun onNext(bundle: Bundle) {
            // through a parcel, like between two processes
            val p = Parcel.obtain()
            bundle.writeToParcel(p, 0)
            p.setDataPosition(0)
            val copy = Bundle.CREATOR.createFromParcel(p).apply { classLoader = RemoteViews::class.java.classLoader }
            p.recycle()
            @Suppress("DEPRECATION")
            val views = copy.getParcelable<RemoteViews>("view") ?: return
            onViews(views)
            updates++
        }
        override fun onError(msg: String?) {}
        override fun onComplete() {}
    }

    /** Full width, half or a quarter of the page, on the 480 x 800 screen of the Karoo 3. */
    fun show(big: Boolean) {
        val (rows, height) = if (big) 30 to 400 else 15 to 200
        extension.startView("view", "ekg", Bundle().apply {
            putString("value", """{"gridSize":{"first":60,"second":$rows},"viewSize":{"first":480,"second":$height},"textSize":40}""")
            putString("package", "io.hammerhead.rideapp")
        }, handler)
    }

    /** A button of a controller or the field itself. */
    fun press(action: String) = extension.onBonusAction(action)

    fun close() {
        extension.stopView("view")
        app.unbindService(connection)
    }
}

/** The Karoo system service as far as Bluetooth goes: notes what the app asks for; the test switches the radio. */
class ReplayedKarooSystem(private val app: App) : KarooLink {
    val sent = CopyOnWriteArrayList<String>()

    override fun connect(onChange: (Boolean) -> Unit) = onChange(true)

    override fun dispatch(effect: KarooEffect): Boolean {
        when (effect) {
            is RequestBluetooth -> sent += "request"
            is ReleaseBluetooth -> sent += "release"
            else -> {}
        }
        return true
    }

    fun switchOn() { app.testBluetoothOff = false }
}
