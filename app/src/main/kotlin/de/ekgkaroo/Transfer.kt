package de.ekgkaroo

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import ekg.core.RecordingSummary
import ekg.transfer.Access
import ekg.transfer.LocalNet
import ekg.transfer.QrCode
import ekg.transfer.Recording
import ekg.transfer.Recordings
import ekg.transfer.ServerIdentity
import ekg.transfer.TransferEvent
import ekg.transfer.TransferServer
import ekg.transfer.phoneId
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID

/** The one phone that may come back without a QR code. [alias] is the key of the Karoo for it, [port] where it was last. */
class Pairing(val alias: String, val phoneKey: ByteArray, val name: String, val sinceMs: Long, val port: Int) {
    fun json(): String = JSONObject().put("alias", alias).put("phoneKey", Base64.getEncoder().encodeToString(phoneKey))
        .put("name", name).put("since", sinceMs).put("port", port).toString()

    companion object {
        fun of(json: String?): Pairing? = try {
            json?.let(::JSONObject)?.run {
                Pairing(getString("alias"), Base64.getDecoder().decode(getString("phoneKey")), getString("name"), getLong("since"), getInt("port"))
            }
        } catch (e: JSONException) { null } catch (e: IllegalArgumentException) { null }
    }
}

/**
 * Lets the iPhone fetch recordings. Reachable only while the app is open, there is Wi-Fi, nothing is being recorded, and
 * either a QR code is on the screen or a phone is paired. Otherwise there is no open port at all.
 * Everything here runs on the clockwork thread of the app.
 */
class Transfer(private val app: App) {
    private companion object {
        /** Says neither "EKG" nor "Karoo" to the rest of the Wi-Fi. */
        const val SERVICE = "_krsync._tcp"
        const val KEYS = "ekg-transfer-"
    }

    /** A QR code on the screen. */
    private class Shown(val access: Access, val alias: String, val identity: ServerIdentity)

    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val nsd = app.getSystemService(NsdManager::class.java)
    private val multicast = app.getSystemService(WifiManager::class.java).createMulticastLock("ekg:transfer").apply { setReferenceCounted(false) }

    @Volatile var pairing: Pairing? = Pairing.of(app.prefs.pairing)
        private set
    /** What happens to the page; called on some thread. */
    @Volatile var onEvent: ((TransferEvent) -> Unit)? = null
    /** Where the server listens right now; null = the Karoo cannot be reached. */
    @Volatile var port: Int? = null
        private set
    /** Tests only: the emulator is reached through a tunnel that ends elsewhere. */
    @Volatile var testNet: LocalNet? = null

    /** Whether the iPhone has this recording: the paired one, or without a pairing the one that got it by QR code. */
    fun onPhone(r: RecordingSummary): Boolean = r.phone != null && pairing.let { it == null || phoneId(it.phoneKey) == r.phone }

    private var open = false
    private var net: LocalNet? = null
    @Volatile private var shown: Shown? = null
    private var server: TransferServer? = null
    /** What [server] was started with; anything else needs a new one. */
    private var serving: Any? = null
    private var announced: NsdManager.RegistrationListener? = null

    private val wifi = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            val own = properties.linkAddresses.firstOrNull { it.address is Inet4Address }
            val next = own?.let { LocalNet(it.address as Inet4Address, it.prefixLength) }
            onTicks { if (next?.address != net?.address || next?.prefixLength != net?.prefixLength) net = next; update() }
        }
        override fun onLost(network: Network) = onTicks { net = null; update() }
    }

    /** The app comes to the front or leaves it. */
    fun appOpen(now: Boolean) = onTicks {
        if (now == open) return@onTicks
        open = now
        if (now) {
            // keys of QR codes whose app was ended before it could clean up
            Keys.all().filter { it.startsWith(KEYS) && it != pairing?.alias }.forEach(Keys::delete)
            connectivity.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifi)
        } else {
            connectivity.unregisterNetworkCallback(wifi)
            net = null
            hide()
        }
        update()
    }

    /** A QR code for this one recording. [done] gets null if there is no Wi-Fi or a recording is running. */
    fun showOne(id: String, done: (QrCode?) -> Unit) = show(Access.oneRecording(id, SystemClock::elapsedRealtime), done)

    /** A QR code that pairs; the phone that uses it takes the place of the one before. */
    fun showPairing(done: (QrCode?) -> Unit) = show(Access.pairing(SystemClock::elapsedRealtime), done)

    private fun show(access: Access, done: (QrCode?) -> Unit) = onTicks {
        hide()
        val alias = KEYS + UUID.randomUUID()
        shown = try { Shown(access, alias, Keys.create(alias)) } catch (e: Exception) { Log.w("EKG", "No key for the QR code", e); null }
        update()
        val net = testNet ?: net
        val at = port
        val identity = shown?.identity
        if (identity == null || net == null || at == null) { hide(); update(); done(null); return@onTicks }
        val until = (System.currentTimeMillis() + (access.remainingMs() ?: 0)) / 1000
        done(QrCode(access.kind!!, net.address, at, until, access.code!!, identity.fingerprint))
    }

    /** The page with the QR code is left. */
    fun hideCode() = onTicks { hide(); update() }

    @Synchronized private fun hide() {
        shown?.let { if (it.alias != pairing?.alias) Keys.delete(it.alias) }
        shown = null
    }

    /** Also ends a QR code that is still on the screen, and with it the connection of the phone that used it. */
    fun unpair() = onTicks { hide(); forget(); update() }

    /** First the pairing: it has to be gone even if the key store fails. */
    @Synchronized private fun forget() {
        val before = pairing
        app.prefs.pairing = null
        pairing = null
        before?.let { Keys.delete(it.alias) }
    }

    /** Opens, closes or changes the server to what applies now. Called with every tick, so a recording that begins closes it. */
    fun update() {
        val net = testNet ?: net
        val free = app.engine.activeId == null && !app.engine.waiting
        val wanted: Any? = if (!open || net == null || !free) null else shown ?: pairing
        if (wanted === serving && (server == null || server?.net == net)) return
        stop()
        serving = wanted
        if (wanted == null || net == null) return
        try {
            when (wanted) {
                is Shown -> start(net, wanted.identity, 0, wanted.access)
                is Pairing -> {
                    val identity = Keys.load(wanted.alias)
                    if (identity == null) forget() else start(net, identity, wanted.port, Access.paired(wanted.phoneKey))
                }
            }
        } catch (e: IOException) {
            Log.w("EKG", "Transfer cannot start", e)
            serving = null // the next tick tries again
        } catch (e: Exception) { // the key store has many ways to fail; it stays closed until the app is opened again
            Log.w("EKG", "Transfer has no key", e)
        }
    }

    private fun start(net: LocalNet, identity: ServerIdentity, port: Int, access: Access) {
        val started = TransferServer(identity, net, port, access, recordings, { app.engine.activeId == null && !app.engine.waiting }) { event(it, access) }
        server = started
        this.port = started.port
        if (access.kind == null) announce(identity.serviceName, started.port)
        Log.i("EKG", "Transfer reachable on port ${started.port}")
    }

    private fun stop() {
        announced?.let { runCatching { nsd.unregisterService(it) } }
        announced = null
        if (multicast.isHeld) multicast.release()
        port = null
        val s = server ?: return
        server = null
        s.close()
        Log.i("EKG", "Transfer closed")
    }

    /** Comes from the threads of the server. */
    private fun event(e: TransferEvent, access: Access) {
        when (e) {
            is TransferEvent.Connected -> if (e.pairedNow) keep(e, access)
            is TransferEvent.Unpaired -> { forget(); onTicks { hide(); update() } }
            is TransferEvent.Closed -> if (e.reason != TransferEvent.Reason.CLOSED) onTicks { if (shown?.access === access) { hide(); update() } }
            else -> Unit
        }
        onEvent?.invoke(e)
    }

    /** The pairing is stored before the phone hears that it worked; if the page was left just now, it does not work. */
    @Synchronized private fun keep(e: TransferEvent.Connected, access: Access) {
        val s = shown?.takeIf { it.access === access } ?: throw IOException("the QR code is gone")
        val before = pairing
        val next = Pairing(s.alias, e.phoneKey, e.name, System.currentTimeMillis(), port ?: 0)
        app.prefs.pairing = next.json()
        pairing = next
        if (before != null && before.alias != next.alias) Keys.delete(before.alias)
    }

    /** By Bonjour, so the phone finds the Karoo also after it got another address. */
    private fun announce(name: String, port: Int) {
        multicast.acquire()
        val info = NsdServiceInfo().apply { serviceName = name; serviceType = SERVICE; this.port = port }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { Log.w("EKG", "Not announced: $code") }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        announced = listener
    }

    private val recordings = object : Recordings {
        private val store get() = app.engine.store
        override fun finished() = store.finished(exclude = app.engine.activeId).map { Recording(it.id, store.file(it.id), it.startEpochMs, it.strap) }
        override fun received(id: String, phoneKey: ByteArray) = store.markOnPhone(id, phoneId(phoneKey))
    }

    private fun onTicks(block: () -> Unit) { app.ticks.post(block) }
}

/** Keys in the Android Keystore: nobody can read them out, not even this app. */
private object Keys {
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun all(): List<String> = try { store.aliases().toList() } catch (e: Exception) { Log.w("EKG", "Key store", e); emptyList() }

    fun create(alias: String): ServerIdentity {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                // TLS signs a hash that is already made (NONE)
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256).build())
            generateKeyPair()
        }
        return load(alias)!!
    }

    fun load(alias: String): ServerIdentity? = store.run {
        ServerIdentity(getKey(alias, null) as? PrivateKey ?: return null, getCertificate(alias) as X509Certificate)
    }

    /** What stays because of an error is tidied up the next time the app is opened. */
    fun delete(alias: String) { try { store.deleteEntry(alias) } catch (e: Exception) { Log.w("EKG", "Key not deleted", e) } }
}
