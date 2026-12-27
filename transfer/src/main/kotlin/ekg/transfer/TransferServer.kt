package ekg.transfer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** A finished recording; the file never changes again. [source] = what it was recorded with. */
class Recording(val id: String, val file: File, val startEpochMs: Long, val source: String?)

interface Recordings {
    /** Never the running one. */
    fun finished(): List<Recording>
    /** The phone has the whole file and has checked it. */
    fun received(id: String, phoneKey: ByteArray)
}

/** Short for the key of a phone, to remember which one it was. */
fun phoneId(key: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(key).take(8).joinToString("") { "%02x".format(it) }

/** What the page shows. Called from the threads of the server. */
sealed interface TransferEvent {
    /** A phone was let in; [phoneKey] is what a pairing has to keep. The phone hears of it only afterwards, and not at all if this throws. */
    class Connected(val phoneKey: ByteArray, val name: String, val pairedNow: Boolean) : TransferEvent
    /** The phone has at least the first [sent] bytes; what is still on its way does not count, so it is never quite everything. */
    class Progress(val id: String, val sent: Long, val size: Long) : TransferEvent
    class Received(val id: String) : TransferEvent
    /** The phone that was let in has hung up or was lost. */
    object Left : TransferEvent
    /** The phone has ended the pairing; [phoneCannotKeep]: it could not store what it needs to come back. */
    class Unpaired(val phoneCannotKeep: Boolean = false) : TransferEvent
    /** A phone has connected and has not got in: it was turned away, or it gave up. */
    object NotIn : TransferEvent
    /** Nobody can connect any more. */
    class Closed(val reason: Reason) : TransferEvent
    enum class Reason { DONE, EXPIRED, CLOSED }
}

/**
 * Hands finished recordings to one phone in the same Wi-Fi. It can only read: there is no way to delete or change anything.
 *
 * TLS 1.3, the phone knows the certificate from the QR code. Then messages of `length u32 | JSON`:
 *   Karoo  {"nonce"}
 *   phone  {"key", "signature", "code"?, "name"}   signature over "ekg-transfer-1" | nonce | fingerprint | code
 *   Karoo  {"ok": true}
 *   phone  {"op": "list"}                          -> {"recordings": [{"id", "size", "sha256", "start", "source"}]}
 *   phone  {"op": "get", "id", "offset"}           -> {"size", "sha256"} and then the bytes from offset on
 *   phone  {"op": "received", "id", "sha256"}      -> {"ok": true}
 *   phone  {"op": "unpair", "reason"?}             -> {"ok": true}       reason "not_saved": it cannot keep the pairing
 * or {"error": "denied" | "expired" | "used" | "gone" | "range" | "changed" | "unknown"}. Binary values are base64.
 *
 * [allowed] is asked again and again: a recording that begins ends everything at once.
 */
class TransferServer(
    private val identity: ServerIdentity,
    val net: LocalNet,
    preferredPort: Int,
    private val access: Access,
    private val recordings: Recordings,
    private val allowed: () -> Boolean,
    private val signInMs: Long = 10_000,
    private val onEvent: (TransferEvent) -> Unit,
) : AutoCloseable {
    private companion object {
        /** A phone needs one connection; more are only for coming back while the old one is not noticed as lost yet. */
        const val MAX_CONNECTIONS = 8
        /** Of these from one address before it has signed in, so nobody takes all the places. */
        const val MAX_WAITING = 2
        const val MAX_REQUEST = 1024
        const val IDLE_MS = 30_000
        /** As much may be on its way unread; little, so that the page knows how far the phone really is. */
        const val ON_ITS_WAY = 64 * 1024
        const val MAX_NAME = 40
        /** How every uncompressed P-256 public key begins (X.509). */
        val P256 = byteArrayOf(0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01, 0x06, 0x08, 0x2a,
            0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00, 0x04)
        val log: Logger = Logger.getLogger("EKG")
        /** Finished files do not change, so each is only read once for its checksum. */
        val checksums = ConcurrentHashMap<String, String>()
    }

    private class No(val answer: String) : Exception()

    private val listener = bind(preferredPort)
    val port: Int = listener.localPort
    private val closed = AtomicBoolean()
    private val connections = ConcurrentHashMap.newKeySet<SSLSocket>()
    private val waiting = ConcurrentHashMap.newKeySet<SSLSocket>()
    private val timers = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "ekg-transfer-timer").apply { isDaemon = true } }
    private var signedIn: SSLSocket? = null
    private val acceptor = thread(name = "ekg-transfer", isDaemon = true) { accept() }

    init {
        access.remainingMs()?.let { left ->
            timers.schedule({ if (access.remainingMs() != null) close(TransferEvent.Reason.EXPIRED) }, left, TimeUnit.MILLISECONDS)
        }
    }

    private fun bind(preferred: Int): SSLServerSocket {
        val sockets = identity.context().serverSocketFactory
        fun at(port: Int) = sockets.createServerSocket(port, MAX_CONNECTIONS, net.address) as SSLServerSocket
        return (if (preferred == 0) at(0) else try { at(preferred) } catch (e: IOException) { at(0) }).apply { enabledProtocols = arrayOf("TLSv1.3") }
    }

    override fun close() = close(TransferEvent.Reason.CLOSED)

    private fun close(reason: TransferEvent.Reason) {
        if (!closed.compareAndSet(false, true)) return
        listener.close()
        connections.forEach(::abort)
        acceptor.join(200) // it holds the port until it has noticed, and the next server wants the same one
        timers.shutdownNow() // interrupts this very thread if the time is over, so nothing may wait after it
        onEvent(TransferEvent.Closed(reason))
    }

    /** At once, without waiting for what is still on its way; never blocks the caller. */
    private fun abort(socket: SSLSocket) {
        thread(isDaemon = true) {
            runCatching { socket.setSoLinger(true, 0) }
            runCatching { socket.close() }
        }
    }

    private fun accept() {
        while (!closed.get()) {
            val socket = try { listener.accept() as SSLSocket } catch (e: IOException) {
                if (!closed.get()) Thread.sleep(100)
                continue
            }
            if (!allowed() || socket.inetAddress !in net || connections.size >= MAX_CONNECTIONS ||
                waiting.count { it.inetAddress == socket.inetAddress } >= MAX_WAITING) { abort(socket); continue }
            connections += socket
            waiting += socket
            if (closed.get()) abort(socket)
            thread(name = "ekg-transfer-phone", isDaemon = true) {
                val end = try { serve(socket) } catch (e: Exception) {
                    // only the kind of error: the message could quote what the phone has sent
                    if (e is IOException || e is JSONException) log.info("Transfer connection ended: ${e.javaClass.simpleName}") else log.warning("Transfer: ${e.javaClass.name}")
                    null
                } finally {
                    connections -= socket
                    if (waiting.remove(socket) && !closed.get()) onEvent(TransferEvent.NotIn)
                    runCatching { socket.close() }
                }
                if (synchronized(this) { (signedIn === socket).also { if (it) signedIn = null } }) onEvent(TransferEvent.Left)
                end?.let(::close)
            }
        }
    }

    /** Returns why the whole server is done with this connection, null if it goes on. */
    private fun serve(socket: SSLSocket): TransferEvent.Reason? {
        val hurry = try { timers.schedule({ abort(socket) }, signInMs, TimeUnit.MILLISECONDS) } catch (e: java.util.concurrent.RejectedExecutionException) { return null }
        socket.soTimeout = signInMs.toInt()
        socket.sendBufferSize = ON_ITS_WAY
        socket.startHandshake()
        val input = DataInputStream(BufferedInputStream(socket.inputStream))
        val out = socket.outputStream
        val nonce = ByteArray(32).also { SecureRandom().nextBytes(it) }
        out.reply(JSONObject().put("nonce", Base64.getEncoder().encodeToString(nonce)))

        val hello = input.request()
        signIn(hello, nonce)?.let { log.info("Transfer: a phone was turned away: ${it.wire}"); out.refuse(it.wire); return null }
        val phoneKey = Base64.getDecoder().decode(hello.getString("key"))
        hurry.cancel(false)
        waiting -= socket
        socket.soTimeout = IDLE_MS
        synchronized(this) { signedIn.also { signedIn = socket } }?.let(::abort)
        out.reply(JSONObject().put("ok", true))

        while (true) {
            val request = input.request()
            if (!allowed()) return null
            try {
                when (request.optString("op")) {
                    "list" -> out.reply(JSONObject().put("recordings", JSONArray(visible().map(::describe))))
                    "get" -> send(find(request), request.optLong("offset", -1), out, socket.sendBufferSize) // some systems take twice of what they are told
                    "received" -> {
                        val r = find(request)
                        if (request.optString("sha256") != sha256(r.file)) throw No("changed")
                        recordings.received(r.id, phoneKey)
                        onEvent(TransferEvent.Received(r.id))
                        out.reply(JSONObject().put("ok", true))
                        if (access.onlyId != null) return TransferEvent.Reason.DONE
                    }
                    "unpair" -> {
                        if (access.onlyId != null) throw No("unknown")
                        // the answer first: whoever hears of the end closes this connection
                        try { out.reply(JSONObject().put("ok", true)) } finally { onEvent(TransferEvent.Unpaired(request.optString("reason") == "not_saved")) }
                        return TransferEvent.Reason.CLOSED
                    }
                    else -> throw No("unknown")
                }
            } catch (e: No) { out.refuse(e.answer) }
        }
    }

    // --- Who is it ---

    private fun signIn(m: JSONObject, nonce: ByteArray): Refusal? {
        val key: ByteArray
        val signature: ByteArray
        val code: ByteArray?
        try {
            fun bytes(name: String) = Base64.getDecoder().decode(m.optString(name))
            key = bytes("key")
            signature = bytes("signature")
            code = if (m.has("code")) bytes("code") else null
        } catch (e: IllegalArgumentException) { return Refusal.DENIED }
        if (!signed(key, signature, nonce, code ?: ByteArray(0))) return Refusal.DENIED
        access.admit(key, code)?.let { return it }
        // invisible characters could make the name look like something else
        val name = m.optString("name").filter { it.isLetterOrDigit() || it in " -_.()’'" }.take(MAX_NAME)
        onEvent(TransferEvent.Connected(key, name, pairedNow = access.kind == QrCode.Kind.PAIRING && code != null))
        return null
    }

    private fun signed(key: ByteArray, signature: ByteArray, nonce: ByteArray, code: ByteArray): Boolean {
        if (key.size != 91 || !key.copyOf(P256.size).contentEquals(P256)) return false
        return try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)))
                update("ekg-transfer-1".toByteArray()); update(nonce); update(identity.fingerprint); update(code)
                verify(signature)
            }
        } catch (e: GeneralSecurityException) { false }
    }

    // --- The recordings ---

    private fun visible() = recordings.finished().filter { access.sees(it.id) }

    /** Only what is in the list can be asked for, so an id never becomes a path. */
    private fun find(request: JSONObject): Recording = visible().firstOrNull { it.id == request.optString("id") } ?: throw No("gone")

    private fun describe(r: Recording) = JSONObject().put("id", r.id).put("size", r.file.length()).put("sha256", sha256(r.file))
        .put("start", r.startEpochMs).put("source", r.source)

    private fun send(r: Recording, offset: Long, out: OutputStream, onItsWay: Int) {
        val size = r.file.length()
        if (offset !in 0..size) throw No("range")
        val sha256 = sha256(r.file)
        val file = try { FileInputStream(r.file) } catch (e: FileNotFoundException) { throw No("gone") }
        file.use {
            file.channel.position(offset)
            out.reply(JSONObject().put("size", size).put("sha256", sha256))
            val buffer = ByteArray(32 * 1024)
            var at = offset
            var percent = -1L
            while (at < size) {
                if (!allowed()) throw IOException("a recording has begun")
                val n = file.read(buffer, 0, minOf(buffer.size.toLong(), size - at).toInt())
                if (n < 0) throw IOException("the file got shorter")
                out.write(buffer, 0, n)
                at += n
                val there = maxOf(offset, at - onItsWay)
                if (there * 100 / size != percent) { percent = there * 100 / size; onEvent(TransferEvent.Progress(r.id, there, size)) }
            }
        }
    }

    private fun sha256(f: File): String = checksums.getOrPut("${f.path}|${f.length()}|${f.lastModified()}") {
        val md = MessageDigest.getInstance("SHA-256")
        try { f.inputStream().use { s -> val b = ByteArray(64 * 1024); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } } }
        catch (e: FileNotFoundException) { throw No("gone") }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    // --- Messages ---

    private fun DataInputStream.request(): JSONObject {
        val length = readInt()
        if (length !in 2..MAX_REQUEST) throw IOException("message of $length bytes")
        return JSONObject(ByteArray(length).also { readFully(it) }.decodeToString())
    }

    private fun OutputStream.reply(o: JSONObject) {
        val b = o.toString().toByteArray()
        write(ByteBuffer.allocate(4 + b.size).putInt(b.size).put(b).array())
        flush()
    }

    private fun OutputStream.refuse(why: String) = reply(JSONObject().put("error", why))
}
