package ekg.transfer

import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** The Karoo said no, with this reason. */
class Refused(val reason: String) : IOException(reason)

fun readQrCode(text: String): QrCode {
    require(text.startsWith(QrCode.PREFIX))
    val b = ByteBuffer.wrap(Base64.getUrlDecoder().decode(text.removePrefix(QrCode.PREFIX)))
    require(b.remaining() == QrCode.SIZE)
    fun bytes(n: Int) = ByteArray(n).also { b.get(it) }
    val kind = b.get().toInt().let { k -> QrCode.Kind.entries.first { it.code == k } }
    return QrCode(kind, InetAddress.getByAddress(bytes(4)) as Inet4Address, b.short.toInt() and 0xFFFF,
        b.int.toLong() and 0xFFFFFFFFL, bytes(QrCode.CODE_SIZE), bytes(32))
}

/** The phone's side of the protocol in Kotlin, only for tests. The real one is in the repo ekg-ios. */
class TestPhone(val keys: KeyPair = newKeys(), private val name: String = "iPhone") {
    companion object {
        /** Small, so that a phone that stops reading soon stops the Karoo too. */
        const val BUFFER = 64 * 1024

        fun newKeys(curve: String = "secp256r1"): KeyPair =
            KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()
        private fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    }

    fun open(qr: QrCode) = open(qr.address, qr.port, qr.fingerprint, qr.code)

    /** Connects and signs in. */
    fun open(address: InetAddress, port: Int, fingerprint: ByteArray, code: ByteArray? = null): Session =
        greet(address, port, fingerprint).let { try { it.signIn(code) } catch (e: Exception) { it.close(); throw e } }

    /** Connects and stops where the Karoo waits for the phone to sign in. */
    fun greet(address: InetAddress, port: Int, fingerprint: ByteArray, protocol: String = "TLSv1.3"): Session {
        val pinned = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException()
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String?) {
                if (!MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).contentEquals(fingerprint)) throw CertificateException("another Karoo")
            }
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(pinned), null) }
        val socket = context.socketFactory.createSocket() as SSLSocket
        try {
            socket.enabledProtocols = arrayOf(protocol)
            socket.soTimeout = 15_000
            socket.receiveBufferSize = BUFFER
            socket.connect(InetSocketAddress(address, port), 5_000)
            socket.startHandshake()
            return Session(socket, fingerprint)
        } catch (e: IOException) { socket.close(); throw e }
    }

    inner class Session(val socket: SSLSocket, private val fingerprint: ByteArray) : AutoCloseable {
        private val input = DataInputStream(socket.inputStream.buffered())
        val nonce: ByteArray = Base64.getDecoder().decode(read().getString("nonce"))

        fun signature(nonce: ByteArray = this.nonce, fingerprint: ByteArray = this.fingerprint, code: ByteArray? = null): ByteArray =
            Signature.getInstance("SHA256withECDSA").run {
                initSign(keys.private)
                update("ekg-transfer-1".toByteArray()); update(nonce); update(fingerprint); update(code ?: ByteArray(0))
                sign()
            }

        fun signIn(code: ByteArray? = null, signature: ByteArray = signature(code = code)): Session {
            ask(JSONObject().put("key", b64(keys.public.encoded)).put("signature", b64(signature)).put("name", name)
                .apply { code?.let { put("code", b64(it)) } })
            return this
        }

        fun ask(o: JSONObject): JSONObject { write(o.toString().toByteArray()); return read() }

        fun write(message: ByteArray) {
            socket.outputStream.write(ByteBuffer.allocate(4 + message.size).putInt(message.size).put(message).array())
        }

        fun read(): JSONObject {
            val b = ByteArray(input.readInt().also { require(it in 0..(4 shl 20)) }).also { input.readFully(it) }
            val o = JSONObject(b.decodeToString())
            if (o.has("error")) throw Refused(o.getString("error"))
            return o
        }

        fun list(): List<JSONObject> = ask(JSONObject().put("op", "list")).getJSONArray("recordings").let { a -> (0 until a.length()).map(a::getJSONObject) }

        /** The rest of a recording from [offset]; [most] stops early, like a lost connection. */
        fun get(id: String, offset: Long = 0, most: Int = Int.MAX_VALUE): ByteArray {
            val size = ask(JSONObject().put("op", "get").put("id", id).put("offset", offset)).getLong("size")
            return ByteArray(minOf(size - offset, most.toLong()).toInt()).also { input.readFully(it) }
        }

        fun received(id: String, sha256: String) = ask(JSONObject().put("op", "received").put("id", id).put("sha256", sha256))
        fun unpair() = ask(JSONObject().put("op", "unpair"))

        /** True once the Karoo has hung up; what was still on its way is read first. */
        fun hungUp(): Boolean = try { while (input.read() >= 0); true } catch (e: SocketTimeoutException) { false } catch (e: IOException) { true }

        override fun close() = socket.close()
    }
}
