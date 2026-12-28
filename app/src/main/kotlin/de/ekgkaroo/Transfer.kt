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

/** Why there is no pairing any more, although nobody has ended it on the Karoo. */
enum class Lost { PHONE_NOT_SAVED, PHONE_ENDED, KEY_LOST }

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
    /** Said on the settings page until the next pairing. */
    val lost: Lost? get() = app.prefs.pairingLost?.let { name -> Lost.entries.firstOrNull { it.name == name } }
    /** The pairing is stored, but the key store does not hand out its key: the phone cannot get in. */
    @Volatile var keyUnreadable = false
        private set
    /** What the page has to know: of the QR code it shows (true), or of the paired phone (false). Called on some thread. */
    @Volatile var onEvent: ((TransferEvent, Boolean) -> Unit)? = null
    /** On its way to the phone right now. */
    @Volatile var sending: TransferEvent.Progress? = null
        private set
    /** Where the server listens right now; null = the Karoo cannot be reached. */
    @Volatile var port: Int? = null
        private set
    /** Tests only: the emulator is reached through a tunnel that ends elsewhere. */
    @Volatile var testNet: LocalNet? = null
    /** Tests only: the key store cannot be made to fail from outside. */
    @Volatile var testKeyError: Exception? = null
    /** How long a QR code is good; tests take less. */
    @Volatile var validMs = Access.VALID_MS

    val hasWifi: Boolean get() = (testNet ?: net) != null
    /** While recording nothing is transferred. */
    val busy: Boolean get() = app.engine.activeId != null || app.engine.waiting

    /**
     * Whether the iPhone has a recording: the paired one, or without a pairing the one that got it by QR code.
     * [phone] is what the recording remembers ([ekg.core.RecordingSummary.phone]).
     */
    fun onPhone(phone: String?): Boolean = phone != null && pairing.let { it == null || phoneId(it.phoneKey) == phone }

    /** The pages that are open: for a moment there are two when one takes the place of the other. */
    private val pages = HashSet<Any>()
    @Volatile private var net: LocalNet? = null
    @Volatile private var shown: Shown? = null
    private var server: TransferServer? = null
    /** What [server] was started with; anything else needs a new one. */
    private var serving: Any? = null
    private var announced: NsdManager.RegistrationListener? = null

    private val wifi = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            val next = own(properties)
            onTicks { if (next?.address != net?.address || next?.prefixLength != net?.prefixLength) net = next; update() }
        }
        override fun onLost(network: Network) = onTicks { net = netNow(lost = network); update() } // perhaps there is already another one
    }

    private fun own(properties: LinkProperties): LocalNet? =
        properties.linkAddresses.firstOrNull { it.address is Inet4Address }?.let { LocalNet(it.address as Inet4Address, it.prefixLength) }

    /** The callback takes a moment, and until then the page would say that there is no Wi-Fi. */
    @Suppress("DEPRECATION") // its replacement only answers later
    private fun netNow(lost: Network? = null): LocalNet? = connectivity.allNetworks
        // Android may still list the network it has just reported as lost
        .filter { it != lost && connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        .firstNotNullOfOrNull { connectivity.getLinkProperties(it)?.let(::own) }

    /** A [page] of the app comes to the front or leaves it. */
    fun appOpen(page: Any, now: Boolean) = onTicks {
        val before = pages.isNotEmpty()
        if (now) pages += page else pages -= page
        if (pages.isNotEmpty() == before) return@onTicks
        if (now) {
            // keys of QR codes whose app was ended before it could clean up
            Keys.all().filter { it.startsWith(KEYS) && it != pairing?.alias }.forEach(Keys::delete)
            net = netNow()
            connectivity.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifi)
        } else {
            connectivity.unregisterNetworkCallback(wifi)
            net = null
            hide()
        }
        update()
    }

    /** A QR code for this one recording. [done] gets null if there is no Wi-Fi or a recording is running. */
    fun showOne(id: String, done: (QrCode?) -> Unit) = show({ Access.oneRecording(id, SystemClock::elapsedRealtime, validMs) }, done)

    /** A QR code that pairs; the phone that uses it takes the place of the one before. */
    fun showPairing(done: (QrCode?) -> Unit) = show({ Access.pairing(SystemClock::elapsedRealtime, validMs) }, done)

    private fun show(newAccess: () -> Access, done: (QrCode?) -> Unit) = onTicks {
        hide()
        if (!hasWifi || busy) { update(); done(null); return@onTicks }
        val access = newAccess()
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
    fun unpair(done: () -> Unit = {}) = onTicks { hide(); forget(null); update(); done() }

    /** First the pairing: it has to be gone even if the key store fails. */
    @Synchronized private fun forget(why: Lost?) {
        val before = pairing
        app.prefs.pairingLost = why?.name
        if (why != null) Log.w("EKG", "Pairing removed: $why")
        app.prefs.pairing = null
        pairing = null
        keyUnreadable = false
        before?.let { Keys.delete(it.alias) }
    }

    /** Opens, closes or changes the server to what applies now. Called with every tick, so a recording that begins closes it. */
    fun update() {
        val net = testNet ?: net
        val wanted: Any? = if (pages.isEmpty() || net == null || busy) null else shown ?: pairing
        if (wanted === serving && (server == null || server?.net == net)) return
        // The server of the QR code that has paired is the one for the paired phone, which comes back at once: it stays.
        val code = serving as? Shown
        val running = server
        if (wanted is Pairing && code?.alias == wanted.alias && running != null && running.net == net) {
            code.access.settle()
            serving = wanted
            announce(code.identity.serviceName, running.port)
            return
        }
        stop()
        serving = wanted
        if (wanted == null || net == null) return
        try {
            when (wanted) {
                is Shown -> start(net, wanted.identity, 0, wanted.access)
                is Pairing -> {
                    testKeyError?.let { throw it }
                    val identity = Keys.load(wanted.alias)
                    if (identity == null) {
                        forget(Lost.KEY_LOST)
                        onEvent?.invoke(TransferEvent.Unpaired(), false) // the page still says "paired"
                    } else {
                        if (keyUnreadable) {
                            keyUnreadable = false
                            onEvent?.invoke(TransferEvent.Unpaired(), false) // and now it says "not reachable"
                        }
                        start(net, identity, wanted.port, Access.paired(wanted.phoneKey))
                        keepPort(wanted)
                    }
                }
            }
        } catch (e: IOException) {
            Log.w("EKG", "Transfer cannot start", e)
            serving = null // the next tick tries again
        } catch (e: Exception) { // the key store has many ways to fail; it stays closed until the app is opened again
            Log.w("EKG", "Transfer has no key: ${e.javaClass.simpleName}") // the type only: a message may name the alias
            if (wanted is Pairing) {
                keyUnreadable = true
                onEvent?.invoke(TransferEvent.Unpaired(), false) // the page still says "paired"
            }
        }
    }

    private fun start(net: LocalNet, identity: ServerIdentity, port: Int, access: Access) {
        val started = TransferServer(identity, net, port, access, recordings, { !busy }) { event(it, access) }
        server = started
        this.port = started.port
        if (access.kind == null) announce(identity.serviceName, started.port)
        Log.i("EKG", "Transfer reachable on port ${started.port}")
    }

    /** The old port was taken: the phone will look at the new one the next time. */
    @Synchronized private fun keepPort(used: Pairing) {
        val at = port ?: return
        if (pairing !== used || at == used.port) return
        val next = Pairing(used.alias, used.phoneKey, used.name, used.sinceMs, at)
        app.prefs.pairing = next.json()
        pairing = next
        serving = next
    }

    private fun stop() {
        announced?.let { runCatching { nsd.unregisterService(it) } }
        announced = null
        if (multicast.isHeld) multicast.release()
        port = null
        val s = server ?: return
        server = null
        s.close()
        sending = null
        Log.i("EKG", "Transfer closed")
    }

    /** Comes from the threads of the server. */
    private fun event(e: TransferEvent, access: Access) {
        // a QR code that the page has already replaced or left is over, whatever still comes of it
        val current = access.kind == null || shown?.access === access
        when (e) {
            is TransferEvent.Connected -> if (e.pairedNow) keep(e, access)
            is TransferEvent.Unpaired -> { forget(if (e.phoneCannotKeep) Lost.PHONE_NOT_SAVED else Lost.PHONE_ENDED); onTicks { hide(); update() } }
            is TransferEvent.NotIn -> Unit
            is TransferEvent.Progress -> sending = e
            is TransferEvent.Received, is TransferEvent.Left -> sending = null
            is TransferEvent.Closed -> if (e.reason != TransferEvent.Reason.CLOSED) onTicks { if (shown?.access === access) { hide(); update() } }
        }
        if (current) onEvent?.invoke(e, access.kind != null)
    }

    /** The pairing is stored before the phone hears that it worked; if the page was left just now, it does not work. */
    @Synchronized private fun keep(e: TransferEvent.Connected, access: Access) {
        val s = shown?.takeIf { it.access === access } ?: throw IOException("the QR code is gone")
        val before = pairing
        val next = Pairing(s.alias, e.phoneKey, e.name, System.currentTimeMillis(), port ?: 0)
        app.prefs.pairing = next.json()
        app.prefs.pairingLost = null
        keyUnreadable = false
        app.prefs.lastSentMs = 0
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
        override fun received(id: String, phoneKey: ByteArray) {
            val paired = pairing?.phoneKey
            if (paired.contentEquals(phoneKey)) app.prefs.lastSentMs = System.currentTimeMillis()
            // the paired phone says it only once: a QR code for the same recording must not take that away
            else if (paired != null && store.phone(id) == phoneId(paired)) return
            store.markOnPhone(id, phoneId(phoneKey))
        }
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
